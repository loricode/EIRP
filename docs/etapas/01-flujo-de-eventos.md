# Etapa 1: flujo de eventos fiable

Al terminar esta guía deberías poder explicar por qué el sistema no pierde órdenes ni descuenta inventario dos veces, y demostrarlo.

## El problema

Una orden toca tres sistemas que no comparten transacciones: Oracle, RabbitMQ y DynamoDB. El proceso puede caer entre dos escrituras cualesquiera. No existe la entrega «exactamente una vez» entre sistemas así; lo que sí se puede construir es **entrega al menos una vez** con un **efecto único**.

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Idempotencia de la petición | El cliente repite con la misma clave y recibe la misma orden | [OrderRegistration](../../services/order-service/src/main/java/com/eirp/orders/application/OrderRegistration.java) |
| Transactional outbox | La orden y su evento se guardan juntos; publicar viene después | [OutboxRelay](../../services/order-service/src/main/java/com/eirp/orders/application/OutboxRelay.java) |
| `SKIP LOCKED` | Varias instancias se reparten el trabajo sin esperarse | [JdbcEventOutbox](../../services/order-service/src/main/java/com/eirp/orders/adapter/persistence/JdbcEventOutbox.java) |
| Confirmación y devolución | RabbitMQ confirma también lo que no pudo encaminar | [RabbitEventPublisher](../../services/order-service/src/main/java/com/eirp/orders/adapter/messaging/RabbitEventPublisher.java) |
| Efecto único | La marca de «procesado» y el descuento van en la misma transacción | [JdbcReservationLedger](../../services/event-processor/src/main/java/com/eirp/processing/adapter/persistence/JdbcReservationLedger.java) |
| Reintentos y DLQ | Una cola por cada espera, para que nadie bloquee a nadie | [RabbitTopology](../../services/event-processor/src/main/java/com/eirp/processing/adapter/messaging/RabbitTopology.java) |
| Arquitectura hexagonal | El dominio no conoce Spring, Oracle ni RabbitMQ | [ArchitectureTest](../../services/event-processor/src/test/java/com/eirp/processing/ArchitectureTest.java) |

## SOLID en este código

- **Responsabilidad única**: `StockReservation` decide si una orden cabe; `JdbcReservationLedger` lo guarda.
- **Abierto/cerrado**: añadir un nivel de espera es cambiar la configuración, no el código.
- **Sustitución**: `EventProcessingTest` usa un almacén en memoria en lugar de DynamoDB, y el servicio no nota la diferencia.
- **Segregación de interfaces**: `ReservationLedger` tiene un solo método, el que necesita quien lo usa.
- **Inversión de dependencias**: `EventProcessing` depende de interfaces de su propia capa; Oracle y DynamoDB las implementan.

## Recorrido recomendado

1. Lee `EventProcessing` completo: es el centro del procesador y ocupa una pantalla.
2. Sigue una orden desde `OrderController` hasta la tabla `outbox_event`.
3. Sigue el evento desde `OrderEventListener` hasta la confirmación del mensaje.
4. Ejecuta `python tests/failure/run.py processor` y mira cómo cuadra el inventario.

## Ejercicios

Haz cada cambio, ejecuta las pruebas, explica qué falla y revierte.

1. En `JdbcReservationLedger`, quita `@Transactional`. ¿Qué prueba lo detecta y por qué? Ejecuta solo `neverOversellsUnderConcurrency` con `--tests`: falla, pero Gradle puede quedarse esperando mucho tiempo. Si ocurre, interrúmpelo con Ctrl+C.
2. En `RabbitEventPublisher`, ignora `getReturned()`. ¿Qué ocurriría con las órdenes si nadie hubiera creado la cola?
3. En `StockReservation.requestedBySku`, cambia `TreeMap` por `LinkedHashMap`. Busca el error `ORA-00060`.
4. En `OrderEventListener`, confirma el mensaje antes de procesarlo. ¿Qué escenario de fallo pierde eventos?

## Preguntas de entrevista

Respóndelas en voz alta antes de abrir cada solución.

<details><summary>¿Por qué no publicar en RabbitMQ justo después de guardar la orden?</summary>

Si el proceso cae entre ambos pasos, la orden existe y su evento no. Si se publica antes de confirmar la transacción, puede existir el evento de una orden que nunca se guardó.
</details>

<details><summary>¿Por qué los duplicados se controlan en Oracle y no en DynamoDB, que es más rápido?</summary>

Porque la marca debe confirmarse junto con el descuento. En dos sistemas distintos, una caída intermedia deja un evento marcado sin descuento, o un descuento sin marca.
</details>

<details><summary>¿Qué pasa si llegan a la vez dos copias del mismo evento?</summary>

Ambas intentan insertar la misma clave primaria. Oracle hace esperar a la segunda hasta que termina la primera. Si esta se confirma, la segunda recibe un error de clave duplicada y devuelve el resultado guardado. Si se deshace, la segunda continúa.
</details>

<details><summary>¿Por qué no usar una sola cola de espera con un TTL por mensaje?</summary>

RabbitMQ solo hace vencer el mensaje que está al frente. Uno que espera 120 s retrasaría a otro de 5 s que llegó después.
</details>

<details><summary>¿Por qué la falta de existencias no se reintenta?</summary>

Es una respuesta de negocio, no un fallo. Reintentarla consume recursos y retrasa el aviso al cliente.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- El outbox se consulta cada 500 ms, lo que añade latencia.
- `processed_event` y `outbox_event` crecen sin límite hasta que se defina su purga.

La [etapa 2](02-recuperacion.md) resolvió otras tres: los eventos que tumbaban al procesador no actualizaban su estado, la DLQ podía perder mensajes y no había forma de reprocesar.
</details>

## Qué prueba cubre cada escenario

Las pruebas `OrderIntakeTest` y `EventDeliveryTest` están en `order-service`; `EventProcessorIntegrationTest`, en `event-processor`; los escenarios de fallo, en `tests/failure/run.py`.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Recepción** | `OrderIntakeTest` |
| Orden válida; orden existente; correlación aportada | `registersAndReturnsAnOrder` |
| Orden inválida; clave ausente | `rejectsInvalidOrdersWithoutStoringThem` |
| Reintento idéntico | `repeatsTheResponseForAnIdenticalRetry` |
| Clave reutilizada con otro contenido | `rejectsAKeyReusedWithOtherContent` |
| Peticiones simultáneas con la misma clave | `createsOneOrderForSimultaneousRequestsWithTheSameKey` |
| Orden inexistente | `returnsNotFoundForUnknownOrders` |
| Correlación ausente o inválida | `generatesACorrelationIdWhenMissingOrInvalid` |
| **Entrega** | `EventDeliveryTest` |
| Fallo al guardar el evento | `OrderIntakeTest.storesNothingWhenTheEventCannotBeStored` |
| Mensajería no disponible; acumulación de pendientes | Escenario `rabbitmq` y `exposesPendingEventsAsMetrics` |
| Caída antes de registrar la confirmación | `publishesAgainWithTheSameIdWhenTheInstanceDiesBeforeCommitting` |
| Evento sin cola de destino | `keepsUnroutableEventsPending` |
| Una instancia cae mientras publica | Parcial: `twoInstancesShareThePendingEventsWithoutOverlapping` prueba el reparto y la prueba anterior, que lo no confirmado vuelve a publicarse |
| **Procesamiento** | `EventProcessorIntegrationTest` |
| Inventario suficiente | `reservesTheStockOfEveryLine` |
| Inventario insuficiente | `rejectsWithoutPartialReservationNorRetry` |
| Órdenes simultáneas sobre el mismo SKU | `neverOversellsUnderConcurrency` |
| Evento duplicado | `appliesParallelCopiesOfTheSameEventOnce` |
| Caída antes de confirmar el mensaje | `completesTheStatusWhenTheProcessDiedAfterReserving` y escenario `processor` |
| Recuperación en un reintento | `recoversOnARetryAndKeepsTheHistory` |
| Otros eventos durante la espera | `processesOtherEventsWhileOneWaits` |
| Reintentos agotados | `deadLettersTheOriginalMessageAfterThreeRetries` y escenario `oracle` |
| Mensaje que incumple el contrato | `deadLettersContractViolationsAndContinues` |
| Evento conocido; evento desconocido | `exposesTheEventStatusOverHttp` |
| Almacén de estados no disponible | `completesTheStatusWhenTheStoreRecovers` y escenario `dynamodb` |
