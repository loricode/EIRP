## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Situación de partida:

- Grafana 13.4 ya tiene las métricas y un motor de alertas sin usar.
- `operations-service` guarda los fallos y la auditoría, y la arquitectura le asigna también los incidentes y el catálogo.
- Las métricas llegan cada 10 s. Un servicio detenido deja de enviarlas, pero nada distingue eso de otros silencios.

Se probó la entrega de alertas con un Grafana temporal y un receptor simulado (29-12-2026), evaluando cada 10 s:

| Comprobación | Resultado |
| --- | --- |
| Reglas y destino definidos en un archivo | Funciona, con usuario y contraseña o con OAuth2 |
| Receptor que responde 503 | Grafana repite cada 10 s, también el aviso de final |
| Caída del receptor durante **todo** el problema | **La alerta se pierde**, sin ningún aviso posterior |
| Lo mismo, manteniendo la alerta activa 1 min más | Llega al volver el receptor, con su hora de inicio original |
| Reinicio de Grafana | Conserva la hora de inicio |
| Contenedor de Grafana recreado | Misma huella (`fingerprint`), **otra hora de inicio**, y 70 s sin enviar nada |
| Repetición configurada cada 30 s | Llega cada 40 s: se redondea al ciclo de agrupación |

## Goals / Non-Goals

**Goals:**

- Que un incidente refleje el problema real aunque se pierdan, repitan o retrasen avisos.
- Que ninguna pieza vigilada sea necesaria para avisar de su propia caída, salvo las que se indican en los límites.

**Non-Goals:**

- Sustituir una herramienta de guardias: no hay turnos ni avisos a personas.
- Determinar la causa. El sistema señala un posible origen; la causa la escribe quien cierra.

## Recorrido de una alerta

```
operations-service ─ comprueba la salud ─> métrica ─┐
servicios ─ errores, disyuntores, outbox ─> métricas ┴─> Prometheus ─> reglas de Grafana
                                                                            │ cada 10 s
        incidente <─ una transacción en Oracle <─ POST /internal/alerts <───┘
```

En el peor caso, una caída tarda unos 55 s en ser un incidente: 10 de comprobación, 10 de métrica, 10 de evaluación, 20 de espera para descartar un reinicio y unos segundos de entrega. En la prueba fueron 36 s.

## Decisions

### 1. Grafana evalúa y `operations-service` recuerda

Grafana decide si algo va mal; `operations-service` decide qué incidente es. Así las reglas se cambian sin tocar código y la lógica de estados se prueba sin Grafana.

- **Alertmanager independiente**: es lo habitual con Prometheus, pero Grafana ya incluye uno y sería otro contenedor.
- **Evaluar en `operations-service`**: evitaría un componente, a cambio de escribir un motor de reglas peor que el existente.

### 2. La salud la mide `operations-service`

Cada 10 s comprueba todos los componentes, cada uno en su hilo virtual y con 3 s de plazo. Una respuesta correcta a tiempo es salud; una conexión aceptada no basta, porque un contenedor pausado también las acepta.

| Componente | Comprobación |
| --- | --- |
| Servicios de la plataforma | `/actuator/health/liveness` |
| Oracle | Una consulta mínima, con una conexión propia fuera del grupo |
| RabbitMQ | Abrir y cerrar una conexión AMQP |
| DynamoDB, Keycloak, observabilidad | Una petición HTTP que deben contestar |

Se usa `liveness` porque la salud completa incluye las dependencias: al caer Oracle, tres servicios aparecerían caídos y el origen quedaría oculto. Esa relación la aporta el catálogo.

Al arrancar todo a la vez, unos componentes tardan más que otros. Hasta que uno responde por primera vez, y durante 45 s, su salud es desconocida y no genera alertas.

El resultado se publica como `eirp_component_up`. Así hay una sola vía de alertas y queda el historial de cada caída.

`operations-service` no puede informar de su propia caída: se detecta porque deja de publicar esa métrica, con una regla aparte.

- **Alertar cuando falten métricas de cada servicio**: no cubre la infraestructura y confunde un problema de telemetría con una caída.

### 3. Un archivo como catálogo

`catalog/components.yaml` se versiona con el código y se incluye en la imagen. Cambiar una dependencia es un cambio de código, y así se revisa.

- **Eureka o Consul**: resuelven dónde está cada instancia, que ya resuelven Compose y Kubernetes. No saben quién es el responsable ni qué dependencia es imprescindible.
- **Tabla editable**: permitiría que el catálogo y lo desplegado no coincidan.
- **Deducir las dependencias de las trazas**: solo muestra las que han tenido tráfico. Podría servir más adelante para comprobar las declaradas.

Cada dependencia es `hard` (sin ella no funciona) o `soft` (sigue con limitaciones). Un componente deja de funcionar si todo el camino hasta el caído es `hard`; basta un tramo `soft` para que solo se degrade.

La versión se lee de `/actuator/info` con la identidad que el servicio ya tiene en Keycloak, a la que se añade `metrics:read`.

### 4. Un incidente por componente

Diez alertas de la misma caída son un solo problema. Un índice único de Oracle sobre los incidentes sin cerrar de cada componente impide que dos entregas simultáneas abran dos: la segunda falla al insertar, y se une al existente.

- **Un incidente por alerta**: más sencillo, pero una caída de Oracle abriría varios por servicio.
- **Agrupar toda la cadena de dependencias en uno**: parece mejor, pero si la relación es casual se ocultan dos problemas en un incidente. Se muestran separados y enlazados como posible origen.

### 5. El estado depende de las repeticiones, no de los avisos

Un aviso de final puede perderse. Por eso Grafana repite cada alerta activa aproximadamente cada minuto, y una alerta que lleva 3 minutos sin repetirse se da por terminada.

Esto solo es cierto si las alertas funcionan. Una regla siempre activa, la **señal de vigilancia**, llega con la misma frecuencia:

| Señal de vigilancia | La alerta no se repite | Conclusión |
| --- | --- | --- |
| Llega sin interrupción desde hace 3 min | 3 min | El problema terminó |
| Falta, o acaba de volver | Cualquier tiempo | No se sabe: el incidente no cambia |
| Falta desde hace 3 min | — | Se abre un incidente sobre `observability` |

El plazo se cuenta también desde el arranque de `operations-service`, para no confundir su propia caída con la de Grafana.

Una alerta se identifica por su `fingerprint`, no por su hora de inicio, que cambia si se recrea Grafana. Se conserva la primera hora conocida.

### 6. Las alertas se mantienen un minuto más

Las reglas usan `keepFiringFor: 1m`. Cubre el caso medido: Oracle cae, no puede guardarse su propio incidente y, al volver, la alerta ya habría desaparecido. También evita que un problema intermitente cause una recaída cada pocos segundos.

El coste es que la recuperación se anota alrededor de un minuto tarde. La duración es una aproximación, y la guía lo explica.

Si no hay datos, las reglas conservan su estado (`KeepLast`): la falta de datos no significa que todo vaya bien.

### 7. Credencial propia para las alertas

`POST /internal/alerts` usa autenticación básica, con una contraseña en `.env` que solo sirve para esa ruta. La ruta no está en el gateway.

- **Token de Keycloak**: se probó y funciona, pero los tokens duran 5 minutos. Con Keycloak caído más tiempo, dejarían de llegar todas las alertas, incluida la suya.

### 8. Recuperado no es cerrado

`RECOVERED` significa que ya no hay síntomas; `CLOSED`, que alguien anotó la causa. Separarlos hace que una recaída continúe el mismo incidente y que quede algo escrito para la próxima vez.

Para que los problemas breves no se acumulen, los que nadie atendió se cierran solos a los 30 minutos. Los atendidos esperan a su responsable.

La causa se escribe una vez y no se edita: el cierre es definitivo.

### 9. Contexto guardado y contexto actual

Lo que cambia con el tiempo se guarda al abrir: salud, impacto, versión y fallos pendientes. Se lee de memoria y de una consulta corta; si algo falta, el incidente se abre sin ello. El posible origen se calcula al consultar, porque el incidente de la dependencia puede abrirse después.

### 10. La auditoría se amplía

`audit_entry` gana `incident_id`, y `failure_id` pasa a ser opcional, con una restricción que exige exactamente uno de los dos. Sigue sin permiso de modificación ni borrado. El historial del incidente es otra tabla, porque incluye lo que hace el sistema.

## Qué ocurre si algo cae

| Cae | Efecto |
| --- | --- |
| `operations-service` antes de confirmar una alerta | La transacción se deshace y Grafana la repite |
| `operations-service` después de confirmar en Oracle y antes de responder | Grafana la repite, y ya consta: no cambia nada |
| Oracle | Se responde 503 y Grafana repite cada 10 s |
| Keycloak | Las alertas siguen llegando; las consultas valen mientras lo hagan los tokens vigentes |
| Observabilidad | Se abre un incidente sobre ella y los demás no cambian |
| El gateway | Se abre su incidente, pero no puede consultarse por la API hasta que vuelva |

Un cambio de estado, su historial y su auditoría son una transacción en Oracle. No hay escrituras en dos sistemas.

## Risks / Trade-offs

- [`operations-service` y observabilidad caen a la vez, o el receptor falta más que el problema y su minuto adicional] → No queda incidente. Las métricas guardadas en Prometheus sí permiten verlo, si no cayó también. Eliminarlo exige un vigilante externo, fuera del alcance local.
- [La señal de vigilancia se recuerda en memoria] → Basta con una instancia. Con varias, cada señal llega solo a una y habría que compartirla; se decidirá en la etapa 9.
- [Un umbral mal elegido genera ruido] → Seis reglas, con tiempo mínimo y volumen mínimo. Una prueba comprueba que en reposo no hay alertas.
- [El catálogo declara dependencias que ya no existen] → Una prueba valida su coherencia, no su veracidad. Se revisa en cada etapa.
- [`operations-service` acumula módulos] → Paquetes separados para fallos, incidentes y catálogo, con una prueba de arquitectura que impide dependencias cruzadas no previstas.
- [La comprobación de Oracle añade una conexión cada 10 s] → Se mantiene abierta y se renueva solo si falla.

## Migration Plan

1. Añadir a `.env` la contraseña de las alertas.
2. `docker compose up -d --build --wait`. La migración se aplica al arrancar y conserva los datos. `EIRP_REALM_VERSION` pasa a 5 para importar los permisos nuevos.
3. Pedir un token nuevo: los anteriores no incluyen los permisos de incidentes.

Volver atrás exige cuidado: la versión anterior no sabe leer registros de auditoría sin fallo. Si ya se atendieron incidentes, es preferible corregir hacia delante.
