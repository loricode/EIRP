# service-catalog Specification

## Purpose
Describe los componentes de la plataforma, su estado y a quién afecta la caída de cada uno.
## Requirements
### Requirement: Catálogo de componentes
El sistema SHALL ofrecer un catálogo con los servicios de la plataforma y las piezas de infraestructura que usan. Cada componente SHALL indicar su responsable, su guía de actuación y sus dependencias, y si cada dependencia es imprescindible o solo degrada el servicio. El catálogo SHALL estar versionado con el código.

#### Scenario: Consulta del catálogo
- **WHEN** un usuario autorizado consulta el catálogo
- **THEN** recibe todos los componentes con su salud actual

#### Scenario: Catálogo incoherente
- **WHEN** un componente declara una dependencia que no existe en el catálogo
- **THEN** la comprobación automática falla antes de desplegarlo e indica el nombre erróneo

### Requirement: Salud observada
El sistema SHALL comprobar periódicamente cada componente y mostrar si responde, desde cuándo y cuándo se comprobó. La salud de un servicio SHALL indicar solo si él responde, no el estado de sus dependencias. Un componente lento o colgado MUST NOT retrasar la comprobación de los demás.

#### Scenario: Componente caído
- **WHEN** un componente deja de responder
- **THEN** el catálogo lo muestra caído en menos de 30 segundos, con la hora desde la que no responde

#### Scenario: Componente colgado
- **WHEN** un componente acepta conexiones pero no contesta
- **THEN** se muestra caído, y la salud de los demás se sigue actualizando

#### Scenario: Aún sin comprobar
- **WHEN** se consulta el catálogo antes de la primera comprobación de un componente
- **THEN** su salud es desconocida, no correcta

### Requirement: Versión desplegada
El catálogo SHALL mostrar la versión en ejecución de cada servicio de la plataforma, obtenida del propio servicio.

#### Scenario: Servicio caído
- **WHEN** un servicio que ya informó de su versión deja de responder
- **THEN** el catálogo conserva la última versión conocida

#### Scenario: Versión desconocida
- **WHEN** la versión de un componente no se conoce
- **THEN** se muestra vacía, sin sustituirla por un valor supuesto

### Requirement: Análisis de impacto
El sistema SHALL indicar a qué componentes afecta la caída de otro, directa o indirectamente, y distinguir los que dejan de funcionar de los que siguen con limitaciones.

#### Scenario: Dependencia imprescindible
- **WHEN** se consulta el impacto de Oracle
- **THEN** `order-service` figura entre los que dejan de funcionar

#### Scenario: Dependencia que solo degrada
- **WHEN** se consulta el impacto de RabbitMQ
- **THEN** `order-service` figura entre los que siguen con limitaciones, porque acepta órdenes y las publica después

#### Scenario: Dependencias circulares
- **WHEN** dos componentes dependen el uno del otro
- **THEN** la consulta termina y cada componente aparece una sola vez

