# Etapa 3: encontrar dónde se pierde el tiempo

Al terminar esta guía deberías poder explicar cómo se sigue una orden entre servicios que no se llaman entre sí, por qué el promedio engaña y qué ocurre cuando falla la propia observabilidad.

## El problema

Una orden tarda 40 segundos y todos los servicios responden en milisegundos. Es posible: el tiempo se fue esperando en el outbox, en una cola o entre dos reintentos. Los logs de cada servicio, por separado, no lo muestran.

## Tres señales, tres preguntas

| Señal | Pregunta | Herramienta |
| --- | --- | --- |
| Métricas | ¿Hay un problema y desde cuándo? | Prometheus |
| Trazas | ¿Dónde está? | Tempo |
| Logs | ¿Por qué ocurre? | Loki |

El valor está en pasar de una a otra. En el panel, un punto de la gráfica de latencia abre su traza, y la traza abre sus logs.

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Contexto persistente | El `traceparent` se guarda con el evento, en su misma transacción | [JdbcEventOutbox](../../services/order-service/src/main/java/com/eirp/orders/adapter/persistence/JdbcEventOutbox.java) |
| Continuar una traza | La publicación, segundos después, es hija de la petición | [RabbitEventPublisher](../../services/order-service/src/main/java/com/eirp/orders/adapter/messaging/RabbitEventPublisher.java) |
| Enlace entre trazas | Un reproceso es otra operación, relacionada con la que falló | [RabbitReplayPublisher](../../services/operations-service/src/main/java/com/eirp/operations/adapter/messaging/RabbitReplayPublisher.java) |
| Error de negocio en la traza | Si el código captura la excepción, la biblioteca cree que todo fue bien | [OrderEventListener](../../services/event-processor/src/main/java/com/eirp/processing/adapter/messaging/OrderEventListener.java) |
| Ruido | Sondeos y comprobaciones de salud taparían lo importante | [TelemetryConfiguration](../../services/order-service/src/main/java/com/eirp/orders/adapter/telemetry/TelemetryConfiguration.java) |
| Medir lo que nota el cliente | La orden completa, esperas incluidas, y una sola vez | [JdbcReservationLedger](../../services/event-processor/src/main/java/com/eirp/processing/adapter/persistence/JdbcReservationLedger.java) |
| Métricas que no bloquean | Una base de datos colgada no debe dejar sin métricas al servicio | [DatabaseGauge](../../services/order-service/src/main/java/com/eirp/orders/adapter/telemetry/DatabaseGauge.java) |

## Percentiles

Un P99 de 2 s significa que 99 de cada 100 operaciones tardan 2 s o menos. En el escenario `latency` se bloquea una fila del inventario y tres eventos de unos 150 tienen que esperar: el P99 pasa de 0,2 a 3,5 segundos y el P50 no sube.

**Los percentiles no se promedian.** Si una instancia atiende 1000 peticiones con un P99 de 10 ms y otra atiende 10 con un P99 de 5 s, el promedio, 2,5 s, no describe a nadie. Cada servicio publica cuántas medidas caen en cada intervalo (un histograma); Prometheus suma los de todas las instancias y calcula el percentil al final.

## Lo que enseñaron las pruebas

1. **Una prueba de privacidad pasaba sin revisar nada.** Buscaba datos sensibles en unos logs vacíos. Ahora exige encontrar antes un log conocido. Al corregirla se vio que el procesador no dejaba rastro de los eventos que incumplen el contrato.
2. **Una caída pierde los últimos segundos de telemetría.** Al matar `order-service` justo después de responder, la traza continuó sin su operación inicial. La orden no se perdió. Una traza incompleta no prueba que algo no ocurriera.
3. **Las métricas también pueden bloquearse.** El indicador de eventos pendientes consulta Oracle mientras se publican las métricas. Con Oracle colgado, el servicio habría dejado de enviarlas todas.

## Coste

Registrar una orden, con cuatro clientes a la vez y dos rondas alternas de 1500 peticiones:

| | P50 | P95 |
| --- | --- | --- |
| Con telemetría | 41 y 34 ms | 98 y 78 ms |
| Sin telemetría | 39 y 28 ms | 100 y 87 ms |

Añade entre 2 y 6 ms a la mediana. En el P95, la diferencia es menor que la variación entre rondas.

## Recorrido recomendado

1. Sigue la [demostración](../demostracion.md) y localiza en la traza los huecos entre operaciones: son las esperas.
2. Sigue el contexto en el código: `OrderController`, `JdbcEventOutbox.append`, `RabbitEventPublisher` y `OrderEventListener`.
3. Ejecuta `python tests/failure/run.py --keep latency` y mira el panel en http://localhost:13001 (usuario `admin`, contraseña `failure11`). Al acabar, bórralo con `python tests/failure/run.py isolation`, que limpia el entorno.
4. Busca una orden por su `X-Correlation-Id` en *Explore*, *Tempo*: `{ span.eirp.correlation_id = "..." }`.

## Ejercicios

Haz cada cambio, ejecuta la prueba indicada, explica el resultado y revierte.

1. En `JdbcEventOutbox.append`, guarda `null` en lugar del contexto. Prueba: `publishesInTheTraceOfTheRequest`.
2. En `TelemetryConfiguration` de `order-service`, acepta también las consultas SQL sueltas (`return true` al final). Prueba: `doesNotTraceIdlePollingNorHealthChecks`.
3. En `OrderController`, añade el identificador del comprador al de correlación de la traza. Prueba: `keepsSensitiveDataOutOfTheTraces`.
4. En `JdbcReservationLedger`, mide también los eventos repetidos: `return decided(event, findOutcome(eventId))`. Prueba: `measuresACompletedOrderOnce`.

## Preguntas de entrevista

<details><summary>¿Cómo mantienes una traza a través de un outbox?</summary>

Guardo el contexto W3C junto al evento, en la misma transacción. El publicador lo recupera y crea la operación como hija de la petición original. La instrumentación automática no llega a eso, porque publica otro hilo, quizá tras un reinicio.
</details>

<details><summary>¿Por qué los reintentos continúan la traza y los reprocesos no?</summary>

Los reintentos son la misma operación y ocurren en minutos. Un reproceso es una decisión posterior de otra persona, y puede ser de días después. Tiene su propia traza y un enlace a la original.
</details>

<details><summary>¿Por qué no pones el identificador de la orden como etiqueta de una métrica?</summary>

Cada valor distinto crea una serie nueva, y la memoria de Prometheus crece con el número de órdenes. Los identificadores van en las trazas y los logs.
</details>

<details><summary>¿Qué pasa si se cae la observabilidad?</summary>

El negocio no lo nota. La telemetría se envía en segundo plano desde colas limitadas, y se descarta lo que no cabe. Se comprueba procesando 100 órdenes con la pila detenida.
</details>

<details><summary>Los servicios envían sus métricas en lugar de que Prometheus las lea. ¿Qué pierdes?</summary>

La señal directa de que un servicio no responde. Se detecta porque deja de enviar datos. A cambio, las métricas no dependen de un token de Keycloak ni de que Prometheus conozca cada instancia.
</details>

<details><summary>¿Guardarías todas las trazas en producción?</summary>

No. Decidiría en el colector, con la traza terminada, y conservaría las lentas, las fallidas y una muestra del resto. Si se decide al principio, se pierden casi todos los fallos, porque son pocos.
</details>

<details><summary>¿Cómo evitas que se filtren datos personales?</summary>

Las consultas SQL se registran sin valores, no se añaden cabeceras ni cuerpos, y los motivos de error nombran campos, no contenidos. Una prueba envía valores reconocibles y los busca en todo lo exportado.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- Quien llama puede enviar una cabecera `traceparent` que pida no registrar su petición. Lo resolvió el gateway de la etapa 4, que inicia una traza propia.
- La duración de la orden completa compara los relojes de dos servicios.
- Los percentiles son estimaciones: su precisión depende de los intervalos.
- Toda la pila está en un contenedor, sin alta disponibilidad, y sus datos se pierden al recrearlo.
- La consulta periódica del resultado de cada reproceso genera sus propias trazas mientras está pendiente.
</details>

## Qué prueba cubre cada escenario

Los escenarios de fallo están en `tests/failure/run.py`.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Trazas** | |
| Orden procesada | Escenario `tracing` y `publishesInTheTraceOfTheRequest` |
| Mensajería caída durante el registro; reinicio antes de publicar | Escenario `tracing` |
| Reintentos | `keepsEveryAttemptInTheTraceOfTheMessage` y escenario `oracle` |
| Evento sin contexto de traza | `publishesWithoutAUsableContext`, `processesEventsWithoutAUsableTrace` |
| Reproceso de un fallo | `linksAReplayToTheTraceOfTheFailure` y escenario `tracing` |
| Cliente que informa de un problema | Escenario `tracing` |
| De la traza a los logs | Escenario `oracle` |
| Revisión de lo exportado | Escenario `privacy` y `keepsSensitiveDataOutOfTheTraces` |
| Observabilidad caída; recuperada | Escenario `telemetry` |
| Sistema en reposo | Escenario `idle` y `doesNotTraceIdlePollingNorHealthChecks` |
| **Métricas** | |
| Pocas operaciones lentas | Escenario `latency` |
| Peticiones a recursos distintos; entorno nuevo; de la latencia a la causa | Escenario `dashboard` |
| Mensajería caída | Escenario `rabbitmq` |
| Evento repetido | `measuresACompletedOrderOnce` |
| Procesador detenido; conexiones agotadas | Escenario `saturation` |
| **Fallos y acceso** | |
| Del fallo a su traza | `linksAReplayToTheTraceOfTheFailure` y escenario `tracing` |
| Fallo sin traza conocida | `showsAndReplaysFailuresWithoutAKnownTrace` |
| Consulta anónima; envío desde fuera | Escenario `telemetry` |

El cálculo conjunto de percentiles de varias instancias no tiene una prueba con dos instancias reales. Se apoya en que las consultas del panel suman los histogramas.
