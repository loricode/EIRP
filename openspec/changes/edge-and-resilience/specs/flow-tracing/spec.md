## MODIFIED Requirements

### Requirement: Traza única por orden
El sistema SHALL registrar en una sola traza todo el recorrido de una orden: su entrada por el gateway, la petición HTTP, sus escrituras, la publicación del evento, cada intento de procesarlo y la reserva de inventario.

#### Scenario: Orden procesada
- **WHEN** se registra una orden y su evento se procesa
- **THEN** una única traza contiene las operaciones HTTP, RabbitMQ y Oracle de `api-gateway`, `order-service` y `event-processor`

#### Scenario: Mensajería caída durante el registro
- **WHEN** una orden se registra con la mensajería caída y su evento se publica al recuperarse
- **THEN** la publicación y el procesamiento aparecen en la traza de la petición original

#### Scenario: Reinicio antes de publicar
- **WHEN** `order-service` se reinicia con un evento pendiente
- **THEN** el evento conserva la traza de la petición que lo creó

#### Scenario: Reintentos
- **WHEN** un evento necesita varios intentos
- **THEN** la traza muestra cada intento, y los fallidos aparecen marcados como error

#### Scenario: Evento sin contexto de traza
- **WHEN** llega un evento sin contexto de traza o con uno ilegible
- **THEN** se procesa igual, en una traza nueva

## ADDED Requirements

### Requirement: Inicio de la traza en la entrada
El gateway SHALL iniciar una traza nueva por cada petición externa, sin continuar ni obedecer el contexto de traza que envíe el cliente.

#### Scenario: Cliente que pide no registrar su petición
- **WHEN** llega una petición con un contexto de traza que indica no registrarla
- **THEN** la petición queda registrada en una traza nueva

#### Scenario: Peticiones rechazadas
- **WHEN** el gateway rechaza una petición por límite, plazo o disyuntor
- **THEN** su traza indica el motivo
