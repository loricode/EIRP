# operations-audit Specification

## Purpose
Permite demostrar quién tomó cada decisión sobre un evento fallido, cuándo y por qué, con un registro que la aplicación no puede alterar.
## Requirements
### Requirement: Registro de decisiones
El sistema SHALL registrar cada reproceso y cada descarte aceptados con el usuario, la acción, el fallo, el evento, el motivo y la fecha. La decisión y su registro SHALL guardarse juntos o no guardarse.

#### Scenario: Reproceso aceptado
- **WHEN** un operador reprocesa tres fallos en una petición
- **THEN** existen tres registros con su usuario y el motivo indicado

#### Scenario: Fallo al guardar el registro
- **WHEN** no puede guardarse el registro de auditoría
- **THEN** la decisión tampoco se aplica y el operador recibe un error

### Requirement: Registro inalterable
Las credenciales con las que funciona la aplicación MUST NOT permitir modificar ni borrar registros de auditoría.

#### Scenario: Intento de alteración
- **WHEN** se intenta modificar o borrar un registro con las credenciales de la aplicación
- **THEN** la base de datos rechaza la operación

### Requirement: Consulta de auditoría
El sistema SHALL permitir a los auditores consultar los registros del más reciente al más antiguo, por páginas de hasta 100, y filtrarlos por fallo.

#### Scenario: Consulta por fallo
- **WHEN** un auditor consulta los registros de un fallo
- **THEN** recibe todas las decisiones tomadas sobre él

