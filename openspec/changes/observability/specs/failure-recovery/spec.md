## MODIFIED Requirements

### Requirement: Consulta de fallos
El sistema SHALL permitir listar los fallos del más reciente al más antiguo, filtrarlos por estado y recorrerlos por páginas de hasta 100. El mensaje original SHALL mostrarse solo en el detalle y solo a los operadores. El detalle SHALL incluir el identificador de la traza en la que se produjo el último fallo, si se conoce.

#### Scenario: Listado filtrado
- **WHEN** un usuario autorizado lista los fallos en estado `OPEN`
- **THEN** recibe solo esos fallos, sin el mensaje original, y la referencia de la página siguiente si existe

#### Scenario: Llegan fallos mientras se recorre la lista
- **WHEN** se registran fallos nuevos entre una página y la siguiente
- **THEN** la segunda página no repite ni omite los fallos que ya existían

#### Scenario: Detalle
- **WHEN** un operador consulta un fallo
- **THEN** recibe sus datos, el mensaje original y cada reproceso con su autor, su motivo y su resultado

#### Scenario: Del fallo a su traza
- **WHEN** un operador consulta un fallo cuyo mensaje llevaba contexto de traza
- **THEN** recibe el identificador con el que puede abrir esa traza

#### Scenario: Fallo sin traza conocida
- **WHEN** el mensaje no llevaba contexto de traza o es anterior a este cambio
- **THEN** el detalle se muestra igual, sin ese identificador
