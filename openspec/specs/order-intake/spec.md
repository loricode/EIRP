# order-intake Specification

## Purpose
Permite que los sistemas cliente registren órdenes de forma segura y consulten lo registrado, incluso cuando reintentan una petición cuya respuesta no recibieron.
## Requirements
### Requirement: Registro de órdenes
El sistema SHALL aceptar una orden con un identificador de cliente y entre 1 y 100 líneas, cada una con un SKU y una cantidad entera entre 1 y 10 000. Una orden no puede repetir SKU. Al aceptarla, el sistema SHALL responder 202 con el identificador de la orden y el del evento generado.

#### Scenario: Orden válida
- **WHEN** un cliente envía una orden válida con una clave de idempotencia nueva
- **THEN** el sistema guarda la orden y responde 202 con `orderId` y `eventId`

#### Scenario: Orden inválida
- **WHEN** un cliente envía una orden sin líneas, con un SKU repetido o con una cantidad fuera de rango
- **THEN** el sistema responde 400 indicando cada campo incorrecto
- **AND** no guarda la orden ni genera un evento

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

### Requirement: Correlación de la operación
El sistema SHALL asociar a cada orden un identificador de correlación que acompaña a la operación hasta el final de su procesamiento.

#### Scenario: El cliente aporta el identificador
- **WHEN** la petición incluye `X-Correlation-Id` con un valor de hasta 64 letras, dígitos o guiones
- **THEN** la respuesta y el evento conservan ese valor

#### Scenario: Identificador ausente o inválido
- **WHEN** la petición no incluye `X-Correlation-Id` o su valor no cumple el formato
- **THEN** el sistema genera uno nuevo y lo devuelve en la respuesta

