# flow-tracing Specification

## Purpose
Permite seguir una operación entre servicios, desde la petición hasta su efecto, sin exponer datos sensibles ni depender de que la observabilidad funcione.
## Requirements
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

### Requirement: Traza de un reproceso
El sistema SHALL registrar cada reproceso en la traza de la petición del operador y enlazarla con la traza en la que falló el evento.

#### Scenario: Reproceso de un fallo
- **WHEN** un operador reprocesa un fallo y el evento se procesa
- **THEN** la traza de su petición incluye la publicación y el procesamiento
- **AND** contiene un enlace a la traza original

### Requirement: Búsqueda por identificador de correlación
El sistema SHALL permitir encontrar las trazas de una operación por su identificador de correlación y, desde ellas, sus logs.

#### Scenario: Cliente que informa de un problema
- **WHEN** se busca el `X-Correlation-Id` que recibió el cliente
- **THEN** se obtienen la traza de esa orden y las de sus reprocesos, con acceso a sus logs

### Requirement: Logs vinculados a su traza
Todo log escrito al atender una petición o un mensaje SHALL incluir el identificador de la traza y el del servicio, y SHALL poder consultarse en un único lugar.

#### Scenario: De la traza a los logs
- **WHEN** se consultan los logs de la traza de un evento que falló
- **THEN** aparece el motivo del fallo registrado por `event-processor`

### Requirement: Telemetría sin datos sensibles
Las trazas, métricas y logs MUST NOT contener tokens, contraseñas, claves de idempotencia, el identificador del comprador, valores de los parámetros SQL ni el contenido de los eventos.

#### Scenario: Revisión de lo exportado
- **WHEN** se registra, falla y se reprocesa una orden con valores reconocibles en esos campos
- **THEN** ninguno de esos valores aparece en las trazas, las métricas ni los logs exportados

### Requirement: Independencia de la observabilidad
El sistema SHALL seguir atendiendo peticiones y eventos cuando el sistema de observabilidad no esté disponible. La telemetría pendiente SHALL ocupar una cantidad limitada de memoria y descartarse si se supera.

#### Scenario: Observabilidad caída
- **WHEN** el sistema de observabilidad está caído y se registran 100 órdenes
- **THEN** todas se aceptan y se procesan una sola vez
- **AND** los servicios siguen disponibles

#### Scenario: Observabilidad recuperada
- **WHEN** el sistema de observabilidad vuelve a funcionar
- **THEN** la telemetría nueva se recibe sin reiniciar los servicios

### Requirement: Trazas sin ruido interno
El sistema SHALL NOT generar trazas por los sondeos periódicos sin trabajo ni por las comprobaciones de salud.

#### Scenario: Sistema en reposo
- **WHEN** el sistema pasa un minuto sin peticiones, eventos ni reprocesos pendientes
- **THEN** no aparece ninguna traza nueva

### Requirement: Inicio de la traza en la entrada
El gateway SHALL iniciar una traza nueva por cada petición externa, sin continuar ni obedecer el contexto de traza que envíe el cliente.

#### Scenario: Cliente que pide no registrar su petición
- **WHEN** llega una petición con un contexto de traza que indica no registrarla
- **THEN** la petición queda registrada en una traza nueva

#### Scenario: Peticiones rechazadas
- **WHEN** el gateway rechaza una petición por límite, plazo o disyuntor
- **THEN** su traza indica el motivo

