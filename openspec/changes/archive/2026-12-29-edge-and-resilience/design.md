## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Situación de partida:

- `order-service` limita a 3 s la espera de una conexión libre, pero no la de una consulta. Si Oracle se cuelga sin cerrar la conexión, el hilo espera sin plazo.
- `operations-service` ya limita sus llamadas al procesador (2 s para conectar, 5 s para leer) y espera cada vez más entre fallos.
- Las órdenes tienen clave de idempotencia: el cliente puede reintentar sin riesgo.

Se probó una aplicación mínima con Spring Boot 4.2.1 y Spring Cloud 2026.0.1 (29-12-2026):

| Comprobación | Resultado |
| --- | --- |
| Destino que tarda 6 s, con plazo de 2 s | Corta a los 2,0 s |
| Tras 5 fallos | Responde en 3 a 7 ms, sin llamar al destino |
| Límite por cliente superado | 429, **sin** `Retry-After`; otro cliente sigue en 200 |
| `traceparent` externo que pide no registrar | Se propaga y **se obedece** |
| Arranque sin Config Server | **Falla**, salvo que se declare opcional |
| Cambio de un valor sin reiniciar | Funciona con `/actuator/refresh` |
| Memoria del gateway | 0,23 GB, con el montículo limitado a 256 MB |

La prueba no midió bien el aislamiento entre destinos, porque el servidor simulado era un cuello de botella. Lo comprobará un escenario de fallo.

## Goals / Non-Goals

**Goals:**

- Que cada espera tenga un plazo y que los plazos encajen entre sí.
- Que el gateway y el servidor de configuración no añadan puntos únicos de fallo evitables.

**Non-Goals:**

- Alta disponibilidad del gateway: en local hay una instancia. La etapa 9 la añadirá.
- Sustituir la seguridad de cada servicio.

## Recorrido de una petición

```
cliente ─> traza nueva ─> token ─> límite por cliente ─> llamadas simultáneas ─> disyuntor ─> servicio
                           401          429                      503                 503        504 si vence
```

El orden importa: lo más barato va primero, y lo que se rechaza antes no cuenta como fallo del servicio.

## Decisions

### 1. Gateway sobre Spring MVC con hilos virtuales

`spring-cloud-starter-gateway-server-webmvc` usa el mismo modelo que los demás servicios. Con hilos virtuales, esperar a un destino lento no agota un grupo de hilos.

- **Versión reactiva (WebFlux)**: más extendida y con más filtros, pero obliga a otro modelo de programación y a otra configuración de seguridad.

### 2. Plazos encadenados

Cada nivel espera menos que el que lo llama. Si no, el exterior abandona mientras el interior sigue trabajando, y nadie recibe el error que explica la causa.

| Espera | Plazo inicial |
| --- | --- |
| Conexión libre del grupo | 2 s |
| Comprobar que esa conexión sigue viva | 1 s |
| Consulta suelta a Oracle | 3 s |
| Transacción completa, consultas incluidas | 4 s |
| Lectura del socket de Oracle | 5 s |
| Respuesta de un servicio al gateway | 8 s |

En el peor caso, un servicio contesta a los 8 s: 2 de espera, 1 de comprobación y 5 de lectura. Las tareas que publican lotes tienen 15 s por transacción, porque esperan las confirmaciones de RabbitMQ y nadie aguarda su respuesta.

El plazo de consulta pide a Oracle que la cancele, lo que no sirve si Oracle está colgado. Para ese caso está el del socket, que cierra la conexión.

Se midió además que esta imagen de Oracle (`DISABLE_OOB=ON`) atiende la cancelación mientras ejecuta, pero no mientras espera un bloqueo. Por eso los `SELECT ... FOR UPDATE` llevan `WAIT 3`: el límite lo aplica el servidor y la conexión se conserva. En una inserción que espera a otra sesión no hay equivalente, y actúa el corte a los 5 s. En `event-processor`, un plazo vencido es un fallo transitorio y sigue los reintentos de siempre. Si Oracle confirmó antes del corte, `processed_event` evita repetir el efecto.

El plazo del gateway es el de su cliente HTTP. No se usa el `TimeLimiter` de Resilience4j, que ejecuta la llamada en otro hilo y complica la traza.

Es un plazo sin recibir datos, no un plazo total. Un servicio que enviara su respuesta a goteo podría superarlo; los de este sistema envían respuestas pequeñas de una vez. El cuerpo de la petición sí tiene un plazo total, de 5 s, y se lee antes de llamar al servicio: así un cliente lento no cuenta como un fallo del servicio.

### 3. Un disyuntor por servicio de destino

Cuentan como fallo los errores de conexión, los plazos vencidos y las respuestas 500, 502, 503 y 504. Una llamada de más de 3 s cuenta como lenta. Con al menos 10 llamadas recientes y la mitad fallidas o lentas, se abre 10 s y después prueba con 3 peticiones.

Se usan los módulos de Resilience4j directamente, no los filtros de Spring Cloud Gateway: estos no distinguen en la respuesta entre una petición que no llegó al servicio (503) y otra que pudo completarse (504), ni indican `Retry-After`.

`operations-service` no lleva disyuntor hacia el procesador: es una sola tarea periódica que ya espera más tras cada fallo.

### 4. Llamadas simultáneas limitadas

Con hilos virtuales el gateway puede acumular miles de esperas, y todas llegarían al servicio en cuanto se recupere. Un semáforo por destino admite 50; el resto recibe 503 sin esperar. Protege durante los segundos en que el disyuntor aún no se ha abierto.

### 5. El gateway no reintenta

Repetir peticiones multiplica la carga justo cuando el servicio está saturado. Reintenta el cliente, que conoce su clave de idempotencia y recibe `Retry-After`.

Los clientes HTTP también reintentan sin decirlo. El del JDK repite las consultas cuando se corta la conexión y no permite evitarlo, así que se usa Apache HttpClient con sus reintentos desactivados.

Un 504 es un resultado incierto: la orden pudo registrarse. La respuesta lo dice y recomienda repetir con la misma clave.

### 6. Límite por cliente en memoria

Un *token bucket* (Bucket4j) por cada sistema, identificado con el `sub` del token: 50 peticiones por segundo y ráfagas de 100. Con el `azp` compartirían límite todos los usuarios de una misma aplicación. El `azp` sí sirve para dar a un sistema un límite propio.

- **Redis**: necesario para compartir el límite entre instancias. Con una sola, añade memoria y otra dependencia que puede fallar.

Con varias instancias, el límite real se multiplicaría por su número. La memoria guarda un máximo de 10 000 clientes y olvida los inactivos.

Las peticiones con un token inválido no tienen cliente al que limitar. Se rechazan pronto, pero un ataque de ese tipo debe pararse antes, en la red.

### 7. Traza propia

El gateway ignora el `traceparent` recibido, para que nadie externo decida qué se registra ni mezcle sus trazas con las nuestras. El `X-Correlation-Id` se conserva: es el identificador pensado para el cliente.

### 8. Config Server opcional al arrancar

Los valores están en `config/`, dentro del repositorio, y `config-server` los lee de ahí. Cada servicio incluye además valores por defecto.

- **Obligatorio al arrancar**: evita usar valores antiguos sin saberlo, pero un servicio que se reinicia durante un incidente no volvería. Contradice lo garantizado en las etapas anteriores.

El riesgo de usar un valor por defecto sin notarlo se cubre haciéndolo visible: una métrica por servicio y un aviso en el panel.

En Kubernetes, un ConfigMap cumple esta función. La etapa 9 decidirá si `config-server` sigue teniendo sentido.

### 9. Solo los límites cambian en marcha

`POST /api/v1/config/refresh` en el gateway, con el permiso `config:refresh`, vuelve a leer los límites en un entorno aparte. Solo si son válidos sustituyen a los vigentes; un nombre mal escrito también es un error. No se usa `/actuator/refresh`, que cambia la configuración en uso antes de poder validarla. Plazos y disyuntores se aplican al reiniciar: cambiarlos con llamadas en curso es más difícil de razonar y se necesita menos.

Quién cambió un valor y por qué queda en el historial de Git.

### 10. Secretos fuera de la configuración central

Las contraseñas siguen en `.env`. El servidor exige credenciales propias y no publica su puerto.

### 11. Puertos internos

Los servicios dejan de publicar puertos. Un archivo de Compose aparte los abre para depurar, y las pruebas de fallo lo usan para distinguir un error del servicio de uno del gateway.

## Qué ocurre si algo cae

| Cae | Efecto |
| --- | --- |
| `api-gateway` | No entran peticiones; los eventos aceptados se siguen procesando. Contadores y disyuntores empiezan de cero |
| `config-server` | Nadie lo nota hasta que se quiera cambiar un valor |
| `order-service` durante una petición | 504 o 503; repetir con la misma clave es seguro |
| Keycloak | Los tokens vigentes siguen valiendo también en el gateway |

El gateway no escribe en ningún sistema, así que no puede quedar a medias entre dos escrituras.

## Risks / Trade-offs

- [El gateway es un punto único de fallo] → No guarda estado y arranca en segundos; varias instancias en la etapa 9.
- [Un plazo demasiado corto convierte lentitud en errores] → Valores ajustables desde la configuración central; la etapa 8 los revisará con carga.
- [El disyuntor de `order-service` corta también las consultas] → Aceptado: comparten Oracle, que suele ser la causa.
- [Un cambio de puertos rompe comandos ya escritos] → Se actualizan el README, la demostración y las guías.
- [Cada petición añade un salto] → Se mide y se anota en la guía.

## Migration Plan

1. Añadir a `.env` la contraseña del servidor de configuración.
2. `docker compose up -d --build --wait`. No hay cambios de datos. Keycloak importa el permiso nuevo al recrear su contenedor, lo que provoca el cambio de `EIRP_REALM_VERSION` en `compose.yaml`.
3. Usar `http://localhost:8080` en lugar de los puertos anteriores.

Para volver atrás se despliega la versión anterior.
