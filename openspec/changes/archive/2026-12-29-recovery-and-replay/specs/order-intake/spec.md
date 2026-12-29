## MODIFIED Requirements

### Requirement: Idempotencia de la petición
El sistema SHALL exigir la cabecera `Idempotency-Key` en el registro de órdenes y SHALL crear como máximo una orden por clave y sistema cliente. El sistema cliente se obtiene del token, no del contenido de la petición.

#### Scenario: Reintento idéntico
- **WHEN** un cliente repite una petición aceptada con la misma clave y el mismo contenido
- **THEN** el sistema responde 202 con los mismos `orderId` y `eventId`
- **AND** no crea otra orden ni otro evento

#### Scenario: Clave reutilizada con otro contenido
- **WHEN** un cliente usa una clave ya registrada con un contenido distinto
- **THEN** el sistema responde 422 y no modifica la orden original

#### Scenario: Peticiones simultáneas con la misma clave
- **WHEN** llegan a la vez varias peticiones idénticas con la misma clave nueva
- **THEN** existe una sola orden y todas las respuestas 202 contienen el mismo `orderId`

#### Scenario: Clave ausente
- **WHEN** un cliente registra una orden sin `Idempotency-Key`
- **THEN** el sistema responde 400 y no guarda la orden

#### Scenario: Dos clientes con la misma clave
- **WHEN** dos sistemas cliente registran órdenes con la misma clave
- **THEN** se crean dos órdenes y ninguno recibe datos del otro

### Requirement: Consulta de órdenes
El sistema SHALL permitir consultar una orden por su identificador al sistema cliente que la registró.

#### Scenario: Orden existente
- **WHEN** un sistema cliente consulta una orden que registró
- **THEN** el sistema responde 200 con el cliente, las líneas, la fecha de registro, el `eventId` y el identificador de correlación

#### Scenario: Orden inexistente
- **WHEN** se consulta un identificador que no existe
- **THEN** el sistema responde 404

#### Scenario: Orden de otro cliente
- **WHEN** un sistema cliente consulta una orden que registró otro
- **THEN** el sistema responde 404, igual que si no existiera
