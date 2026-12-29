# event-delivery Specification

## Purpose
Garantiza que toda orden aceptada llega a la mensajería como evento, sin depender de que esta se encuentre disponible cuando se registra la orden.
## Requirements
### Requirement: Atomicidad entre orden y evento
El sistema SHALL guardar la orden y su evento pendiente como una sola operación: o se guardan ambos o ninguno.

#### Scenario: Fallo al guardar el evento
- **WHEN** falla el guardado del evento pendiente durante el registro de una orden
- **THEN** la orden tampoco queda guardada y el cliente recibe un error

### Requirement: Entrega al menos una vez
El sistema SHALL reintentar la publicación de cada evento pendiente hasta que la mensajería confirme que lo recibió y lo encaminó a una cola. Un evento puede publicarse más de una vez, siempre con el mismo `eventId`.

#### Scenario: Mensajería no disponible
- **WHEN** se registra una orden mientras la mensajería está caída
- **THEN** el sistema responde 202
- **AND** publica el evento cuando la mensajería se recupera, sin intervención manual

#### Scenario: Caída antes de registrar la confirmación
- **WHEN** el servicio se detiene después de publicar un evento y antes de marcarlo como publicado
- **THEN** el evento se publica de nuevo al reiniciar, con el mismo `eventId`

#### Scenario: Evento sin cola de destino
- **WHEN** la mensajería recibe un evento pero no puede encaminarlo a ninguna cola
- **THEN** el evento sigue pendiente y el sistema registra el error

### Requirement: Publicación con varias instancias
El sistema SHALL permitir varias instancias publicadoras sin que un evento pendiente quede reservado indefinidamente por una instancia caída.

#### Scenario: Una instancia cae mientras publica
- **WHEN** una instancia se detiene con eventos en curso
- **THEN** otra instancia los publica

### Requirement: Visibilidad de los eventos pendientes
El sistema SHALL exponer como métricas el número de eventos pendientes de publicar y la antigüedad del más antiguo.

#### Scenario: Acumulación de pendientes
- **WHEN** la mensajería está caída y se registran órdenes
- **THEN** ambas métricas aumentan, y vuelven a cero cuando se publican los eventos

