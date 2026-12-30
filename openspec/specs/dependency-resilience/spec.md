# dependency-resilience Specification

## Purpose
Garantiza que un servicio lento o caído falle pronto, no arrastre a los demás y se recupere sin intervención.
## Requirements
### Requirement: Esperas con plazo
Toda petición recibida por el gateway SHALL terminar en un máximo de 10 segundos, con la respuesta del servicio o con un error. Ninguna espera de los servicios a Oracle, RabbitMQ, DynamoDB u otro servicio SHALL carecer de plazo.

#### Scenario: Servicio que no responde
- **WHEN** un servicio acepta la conexión pero no contesta
- **THEN** el gateway responde 504 dentro del plazo

#### Scenario: Oracle colgado
- **WHEN** Oracle deja de responder sin cerrar sus conexiones
- **THEN** las peticiones de órdenes fallan dentro del plazo
- **AND** el servicio vuelve a atender por sí solo cuando Oracle responde

#### Scenario: Procesador con Oracle colgado
- **WHEN** Oracle deja de responder mientras se procesan eventos
- **THEN** esos intentos fallan y se reintentan, y ningún evento se pierde ni se aplica dos veces

### Requirement: Fallo rápido
El gateway SHALL dejar de llamar a un servicio cuando la mayoría de sus llamadas recientes fallen o sean lentas, y responder 503 de inmediato con `Retry-After`. Pasado un tiempo SHALL probar con pocas peticiones y reanudar el tráfico si funcionan. Los errores del cliente (4xx) MUST NOT contar como fallos.

#### Scenario: Servicio caído
- **WHEN** un servicio falla de forma repetida
- **THEN** las peticiones siguientes reciben 503 en menos de 100 ms, sin esperar su plazo

#### Scenario: Recuperación
- **WHEN** el servicio vuelve a funcionar
- **THEN** el tráfico se reanuda sin intervención manual

#### Scenario: Cliente que envía datos incorrectos
- **WHEN** un cliente envía muchas órdenes inválidas
- **THEN** recibe 400 en todas y el servicio sigue disponible para los demás

### Requirement: Aislamiento entre dependencias
Un servicio lento o caído MUST NOT impedir ni retrasar las peticiones dirigidas a los demás. El gateway SHALL limitar las llamadas simultáneas a cada servicio y responder 503 a las que excedan.

#### Scenario: Una dependencia lenta
- **WHEN** `order-service` no responde y recibe muchas peticiones a la vez
- **THEN** las consultas de fallos y de eventos se siguen atendiendo con su latencia habitual

### Requirement: Resultado incierto
El gateway MUST NOT repetir por su cuenta una petición. Cuando venza el plazo, la respuesta SHALL advertir que la operación pudo completarse.

#### Scenario: Orden registrada fuera de plazo
- **WHEN** el gateway responde 504 a una orden que el servicio termina de registrar después
- **THEN** el reintento del cliente con la misma clave de idempotencia recibe la orden original, sin crear otra

### Requirement: Visibilidad de la protección
El sistema SHALL mostrar en el panel de operación el estado de cada disyuntor y las peticiones rechazadas por cada motivo.

#### Scenario: Disyuntor abierto
- **WHEN** el gateway deja de llamar a un servicio
- **THEN** el panel muestra cuál es y cuántas peticiones se rechazan por ello

