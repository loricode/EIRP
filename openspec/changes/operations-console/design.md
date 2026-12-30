## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Situación de partida:

- Las API de incidentes, fallos, catálogo y auditoría existen y ya comprueban los permisos. La consola no necesita ninguna nueva.
- El gateway usa Spring MVC, corta las respuestas a los 8 s y no admite WebSocket.
- Los tokens de usuario se piden con contraseña mediante el cliente `eirp-cli`, que se marcó como provisional en la etapa 2.
- Los límites del gateway ya se cuentan por persona, no por aplicación.

Se comprobó con un Keycloak temporal, un proyecto de Angular recién creado y Edge (30-12-2026):

| Comprobación | Resultado |
| --- | --- |
| Inicio de sesión con código y PKCE | Funciona; sin PKCE, Keycloak lo rechaza |
| Usar dos veces el mismo token de renovación | **Termina toda la sesión**, también para el token nuevo |
| Token con contraseña, desactivado en el cliente | 400 `unauthorized_client` |
| Aprobación desde el navegador para la terminal | Funciona |
| Angular 22.3 con una política de contenido sin `unsafe-inline` | Funciona si cada respuesta lleva un valor único (`nonce`); sin él, se pierden los estilos |
| Cookie `__Host-`, `Secure` y `SameSite=Strict` en `http://localhost` | Edge la acepta y la envía también al abrir un WebSocket |
| Compilación y prueba de Angular | Unos 8 s cada una |

## Goals / Non-Goals

**Goals:**

- Que un operador recupere un fallo sin conocer las API.
- Que un fallo de la consola o de sus avisos no afecte a la plataforma.
- Que un código malicioso en la página no pueda llevarse un acceso.

**Non-Goals:**

- Sustituir a Grafana: la consola enlaza a sus paneles y trazas.
- Garantizar la entrega de los avisos. Son una mejora, no una fuente de datos.

## Estructura

```
Navegador ── cookie ──> web-console (Node.js) ── token ──> api-gateway ──> servicios
    ▲                        │        ▲
    └──── WebSocket ─────────┘        └── RabbitMQ <── operations-service
```

`web-console` es un solo contenedor con cuatro módulos: archivos de Angular, sesión, reenvío y avisos.

## Decisions

### 1. El servidor guarda los tokens (BFF)

Node.js inicia la sesión, conserva los tokens y añade el de cada persona al reenviar sus peticiones. El navegador solo tiene una cookie que su código no puede leer.

- **Tokens en el navegador**: es lo más habitual en Angular y ahorra el reenvío. Pero un código malicioso puede llevárselos y usarlos desde fuera. La [RFC 10017](https://www.rfc-editor.org/rfc/rfc10017) desaconseja ese diseño en aplicaciones de empresa y recomienda este.

No elimina el riesgo: un código malicioso aún puede actuar mientras la página esté abierta. Por eso se añade la política de contenido.

### 2. Un proceso en lugar de `notification-service` aparte

La arquitectura preveía un servicio de avisos independiente. Se une al servidor de la consola porque ambos necesitan la misma sesión: separado, el WebSocket exigiría otra forma de identificarse, otro puerto y otro contenedor.

- **Servicio aparte**: permitiría escalarlo por separado. Con decenas de operadores no hace falta, y el módulo puede extraerse.

### 3. Los avisos dicen «mira esto», no qué ha cambiado

Un aviso es `{ "type": "incident", "id": "..." }`. La consola pide entonces los datos a la API. Así hay una sola fuente de verdad y una sola comprobación de permisos, el orden de llegada no importa, y los repetidos no molestan.

- **Enviar los datos**: ahorra una petición, pero obliga a filtrar campos por permiso en otro sitio y a resolver avisos desordenados o perdidos.

El servidor agrupa los avisos y envía como máximo un lote por segundo.

### 4. Avisos sin outbox

`operations-service` publica después de confirmar en Oracle, en segundo plano, con una cola en memoria limitada y sin reintentos. Si RabbitMQ no responde, el aviso se descarta.

En la etapa 1 perder un evento era perder una reserva, y por eso existe el outbox. Aquí la siguiente consulta corrige la pérdida. Usar el outbox añadiría escrituras en Oracle para un dato que caduca en segundos.

Se usa un *exchange* `fanout`, y cada servidor crea su propia cola temporal, exclusiva y con longitud máxima: todos reciben todo y no queda nada al desconectarse.

- **Consultar Oracle desde Node.js**: acoplaría la consola a las tablas de otro servicio.

### 5. WebSocket

- **Eventos enviados por el servidor (SSE)**: bastaría, porque los avisos van en un solo sentido, y se reconecta solo. Es una alternativa razonable.
- **Consulta periódica**: es el plan alternativo cuando los avisos fallan.

Se elige WebSocket porque la hoja de ruta lo incluye como tema de estudio, y porque permite que ambos lados comprueben que el otro sigue vivo. A cambio, hay que escribir la reconexión: espera creciente y aleatoria, de 1 a 30 s.

El servidor envía una señal cada 15 s. Dos que falten significan que la conexión está rota, aunque no se haya cerrado. El mensaje de la señal incluye si RabbitMQ está conectado: un WebSocket sano sin RabbitMQ no entrega nada, y la consola debe saberlo.

### 6. Protección de la sesión

| Amenaza | Medida |
| --- | --- |
| Otra página envía peticiones con la cookie | `SameSite=Strict`, `Origin` propio y una cabecera que solo puede añadir la consola |
| Otra página abre el WebSocket | Comprobación de `Origin`: el navegador no la aplica por sí mismo |
| Código insertado en un mensaje fallido | Angular lo muestra como texto; la política de contenido impide ejecutarlo |
| Respuesta de inicio de sesión ajena | `state`, `nonce` y PKCE guardados en una cookie propia, de un solo uso |
| Reenvío a rutas no previstas | Lista cerrada de rutas y métodos; `/internal` no figura |

`SameSite` no distingue puertos: otra aplicación en `localhost` se considera el mismo sitio. Por eso no basta con esa medida.

### 7. Una sola renovación a la vez

Keycloak se configura para que cada token de renovación valga una vez. Si dos peticiones simultáneas usan el mismo, Keycloak entiende que lo han robado y termina la sesión. Por eso la renovación es única por sesión: las demás peticiones esperan su resultado.

Un rechazo de Keycloak termina la sesión. Una falta de respuesta no: se responde 503 y se conserva. Si la conexión se corta después de que Keycloak renueve, el token antiguo ya no sirve y habrá que iniciar sesión de nuevo, normalmente sin escribir la contraseña.

### 8. Sesiones en memoria

Un reinicio las pierde, pero la persona vuelve a entrar sin escribir la contraseña mientras dure su sesión en Keycloak. Se admite una sola instancia; la etapa 9 decidirá cómo compartirlas.

- **Redis**: otro contenedor para guardar unas pocas sesiones.
- **Tokens cifrados en la cookie**: no necesita memoria, pero complica la renovación única y el cierre inmediato.

### 9. La terminal pide permiso al navegador

`eirp-cli` se conserva, pero pierde el acceso con contraseña y pasa a la autorización de dispositivo: la terminal muestra un enlace, la persona inicia sesión en su navegador y aprueba. Sustituye al plan de la etapa 2, que era eliminarlo, porque la demostración y los ejercicios necesitan tokens.

Las pruebas de fallo completan ese mismo recorrido de forma automática.

### 10. Angular sin bibliotecas de componentes

Señales, componentes independientes, carga de cada sección al abrirla y formularios nativos. Un único servicio decide cuándo refrescar (aviso, reconexión, periodo o reintento), y cada pantalla solo declara qué datos necesita.

- **Angular Material**: ahorra trabajo en tablas y cuadros de diálogo, pero son pocas pantallas y `<dialog>` ya resuelve el foco. Se puede añadir si crecen.
- **NgRx**: el estado está en el servidor. Un almacén global sería otra copia que mantener al día.

### 11. Node.js con pocas dependencias

Fastify, `openid-client`, `ws` y `amqplib`. El inicio de sesión usa una biblioteca certificada, porque escribirlo a mano es una fuente conocida de errores de seguridad. TypeScript se ejecuta directamente en Node.js 24, sin compilar, y se comprueba con `tsc` en las pruebas.

### 12. Un componente más en el catálogo

`web-console` depende de `api-gateway` (imprescindible) y de Keycloak, RabbitMQ y observabilidad (degradan). Un puerto interno, que no se publica, ofrece su salud y su versión, y `operations-service` lo comprueba como a los demás.

Publica por OpenTelemetry cuántas consolas hay conectadas y los avisos entregados y descartados. No crea trazas: el gateway empieza una nueva con cada petición externa, y la consola es un cliente más. Sí asigna el `X-Correlation-Id` con el que se encuentran.

## Qué ocurre si algo cae

| Cae | Efecto en la consola |
| --- | --- |
| `web-console` | Las API, la terminal y la recuperación en curso siguen igual. Al volver hay que iniciar sesión, normalmente sin contraseña |
| `api-gateway` u `operations-service` | Se conservan los últimos datos, marcados como no actualizados |
| RabbitMQ | Sin avisos: consulta cada 10 s |
| Keycloak | Funciona hasta que caduca el acceso, 5 minutos como máximo; después, error temporal hasta que vuelve |
| `operations-service` entre guardar y avisar | El cambio aparece en la siguiente consulta |
| La conexión del navegador tras enviar una decisión | Resultado desconocido: se consulta el estado y no se repite. Oracle impide que dos envíos se apliquen dos veces |

## Risks / Trade-offs

- [El servidor de la consola guarda los tokens de todos los operadores] → Solo en memoria, nunca en los logs, y con una prueba que lo comprueba.
- [Una pestaña abierta mantiene viva la sesión aunque nadie la use] → Límite absoluto de 10 horas. Detectar inactividad queda fuera.
- [Sin HTTPS en local] → `localhost` se considera seguro y las cookies ya se marcan `Secure`. Safari no lo admite; en la etapa 10 habrá HTTPS.
- [Las bibliotecas de Node.js cambian con frecuencia y son un camino de ataque habitual] → Versiones exactas, `npm ci` sin ejecutar scripts de instalación y revisión con `npm audit`.
- [Playwright depende de tener Edge instalado] → En Windows ya viene. La etapa 9 usará su propio navegador en el pipeline.

## Migration Plan

1. Añadir `CONSOLE_CLIENT_SECRET` a `.env`.
2. `docker compose up -d --build --wait`. `EIRP_REALM_VERSION` pasa a 6, para importar los clientes nuevos.
3. Usar http://localhost:4200, o la función nueva de la guía de demostración para la terminal. La anterior deja de funcionar.

Volver atrás consiste en desplegar la versión anterior: no hay cambios en los datos.
