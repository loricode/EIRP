# event-processing Specification

## Purpose
Procesa los eventos de órdenes reservando inventario una sola vez por evento, contiene los fallos sin bloquear al resto y permite consultar qué ocurrió con cada evento.
## Requirements
### Requirement: Reserva de inventario
El sistema SHALL reservar el inventario de todas las líneas de una orden o de ninguna.

#### Scenario: Inventario suficiente
- **WHEN** se procesa una orden cuyos SKU tienen existencias suficientes
- **THEN** las existencias disponibles disminuyen en las cantidades pedidas y el evento queda en estado `PROCESSED`

#### Scenario: Inventario insuficiente
- **WHEN** a algún SKU de la orden le faltan existencias o no existe
- **THEN** no se reserva ninguna línea y el evento queda en estado `REJECTED` con el motivo
- **AND** el evento no se reintenta ni pasa a la DLQ

#### Scenario: Órdenes simultáneas sobre el mismo SKU
- **WHEN** varias órdenes simultáneas piden en total más unidades de las disponibles
- **THEN** las existencias nunca son negativas y lo reservado coincide con lo descontado

### Requirement: Efecto único por evento
El sistema SHALL aplicar el efecto de cada `eventId` como máximo una vez, aunque lo reciba varias veces o en paralelo.

#### Scenario: Evento duplicado
- **WHEN** el mismo evento se recibe dos veces
- **THEN** el inventario se descuenta una sola vez y la segunda recepción se descarta sin error

#### Scenario: Caída antes de confirmar el mensaje
- **WHEN** el procesador se detiene después de reservar el inventario y antes de confirmar el mensaje
- **THEN** el mensaje se entrega de nuevo, el inventario no cambia y el evento queda en estado `PROCESSED`

### Requirement: Reintentos ante fallos transitorios
El sistema SHALL reintentar un evento que falla por una causa transitoria hasta 3 veces después del primer intento, con esperas crecientes. Durante la espera SHALL seguir procesando otros eventos.

#### Scenario: Recuperación en un reintento
- **WHEN** un evento falla por una causa transitoria y esta desaparece antes de agotar los reintentos
- **THEN** el evento queda en estado `PROCESSED` y su historial muestra cada intento

#### Scenario: Otros eventos durante la espera
- **WHEN** un evento espera su siguiente reintento
- **THEN** los demás eventos se procesan sin esperar por él

### Requirement: Aislamiento de eventos fallidos
El sistema SHALL enviar a la DLQ, conservando el mensaje original, los eventos que agotan sus reintentos, los que no cumplen el contrato y los que se entregan repetidamente sin que el procesador llegue a terminarlos. La DLQ MUST conservar cada mensaje hasta que un consumidor confirme que lo recibió, sin límite de entregas.

#### Scenario: Reintentos agotados
- **WHEN** un evento falla en el primer intento y en los 3 reintentos
- **THEN** pasa a la DLQ con el motivo y el número de intentos, y queda en estado `DEAD_LETTERED`

#### Scenario: Mensaje que incumple el contrato
- **WHEN** llega un mensaje ilegible o de una versión no soportada
- **THEN** pasa a la DLQ sin reintentos y el procesador continúa con los siguientes

#### Scenario: Evento que tumba al procesador
- **WHEN** el procesador cae varias veces seguidas mientras trata el mismo evento
- **THEN** el evento pasa a la DLQ con ese motivo y queda en estado `DEAD_LETTERED`
- **AND** el procesador continúa con los demás

#### Scenario: Consumidor de la DLQ con problemas
- **WHEN** un mensaje de la DLQ se entrega y se devuelve 30 veces sin confirmarse
- **THEN** el mensaje sigue en la DLQ

### Requirement: Consulta del estado de un evento
El sistema SHALL permitir consultar por `eventId` el estado actual, el identificador de correlación, el número de intentos, el de reprocesos y el historial con fecha y motivo de cada cambio de estado.

#### Scenario: Evento conocido
- **WHEN** se consulta un evento cuyo primer intento ya terminó
- **THEN** el sistema responde 200 con su estado e historial en orden cronológico

#### Scenario: Evento desconocido
- **WHEN** se consulta un `eventId` sin ningún intento terminado
- **THEN** el sistema responde 404

#### Scenario: Almacén de estados no disponible
- **WHEN** el almacén de estados falla después de reservar el inventario
- **THEN** la reserva se conserva y el estado se completa al recuperarse el almacén, sin descontar otra vez

#### Scenario: Evento reprocesado
- **WHEN** un evento en `DEAD_LETTERED` se reprocesa y termina
- **THEN** su estado refleja el último reproceso y el historial conserva los intentos de todos

