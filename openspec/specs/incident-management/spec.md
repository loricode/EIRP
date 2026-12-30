# incident-management Specification

## Purpose
Convierte las alertas en incidentes con su contexto, y conserva quién los atendió y cuál fue la causa.
## Requirements
### Requirement: Un incidente por componente
El sistema SHALL agrupar en un solo incidente todas las alertas activas de un mismo componente. La gravedad del incidente SHALL ser la mayor que haya alcanzado.

#### Scenario: Varias alertas del mismo componente
- **WHEN** `order-service` tiene a la vez errores y el disyuntor abierto
- **THEN** existe un solo incidente sin cerrar para `order-service`, con las dos alertas

#### Scenario: Alertas simultáneas
- **WHEN** llegan a la vez dos alertas distintas de un componente sin incidente
- **THEN** se abre un solo incidente y ninguna de las dos se pierde

### Requirement: Contexto del incidente
Al abrirse, el incidente SHALL guardar la salud conocida de las dependencias del componente, los componentes a los que afecta, su versión y el número de fallos pendientes. El detalle SHALL mostrar además los incidentes sin cerrar de sus dependencias, como posible origen, y un enlace al panel en el intervalo del problema.

#### Scenario: Un evento fallido abre un incidente
- **WHEN** un evento agota sus reintentos
- **THEN** se abre un incidente en `event-processor` que indica cuántos fallos están pendientes y cómo consultarlos

#### Scenario: Posible origen
- **WHEN** hay incidentes sin cerrar en `event-processor` y en DynamoDB
- **THEN** el detalle del primero señala el de DynamoDB como posible origen

#### Scenario: El contexto no cambia
- **WHEN** se consulta un incidente después de que sus dependencias se hayan recuperado
- **THEN** su contexto muestra el estado que tenían al abrirse

#### Scenario: Contexto no disponible
- **WHEN** no puede obtenerse una parte del contexto
- **THEN** el incidente se abre igualmente, sin ella

### Requirement: Ciclo de vida
Un incidente SHALL pasar por estos estados. Cualquier otro cambio SHALL rechazarse con 409 e indicar el estado actual.

| De | A | Cuándo |
| --- | --- | --- |
| — | `OPEN` | Llega la primera alerta de un componente sin incidente |
| `OPEN` | `ACKNOWLEDGED` | Un operador se hace cargo |
| `OPEN`, `ACKNOWLEDGED` | `RECOVERED` | Terminan todas sus alertas |
| `RECOVERED` | `OPEN`, `ACKNOWLEDGED` | Vuelve una alerta; recupera el estado anterior |
| `RECOVERED` | `CLOSED` | Un operador indica la causa, o nadie se hizo cargo y pasan 30 min sin alertas |

#### Scenario: Recorrido completo
- **WHEN** un operador se hace cargo, el problema termina y el operador cierra el incidente con su causa
- **THEN** el incidente queda en `CLOSED` y conserva quién lo atendió, la causa y la duración del problema

#### Scenario: El problema vuelve antes del cierre
- **WHEN** un incidente en `RECOVERED` recibe otra alerta
- **THEN** continúa el mismo incidente, con una recaída más y el mismo responsable

#### Scenario: El problema vuelve después del cierre
- **WHEN** llega una alerta de un componente cuyo último incidente está en `CLOSED`
- **THEN** se abre otro incidente

#### Scenario: Cierre con el problema activo
- **WHEN** un operador intenta cerrar un incidente con alguna alerta activa
- **THEN** el sistema responde 409 y no cambia nada

#### Scenario: Dos operadores a la vez
- **WHEN** dos operadores se hacen cargo del mismo incidente al mismo tiempo
- **THEN** uno queda como responsable y el otro recibe 409 con el estado actual

#### Scenario: Nadie se hizo cargo
- **WHEN** un incidente que nadie atendió lleva 30 minutos recuperado
- **THEN** se cierra solo e indica que no se registró la causa

#### Scenario: Causa ausente
- **WHEN** se cierra un incidente sin una causa de entre 1 y 500 caracteres
- **THEN** el sistema responde 400 y no cambia nada

### Requirement: Consulta de incidentes
El sistema SHALL permitir listar los incidentes del más reciente al más antiguo, filtrarlos por estado y componente, y recorrerlos por páginas de hasta 100. El detalle SHALL incluir su historial ordenado: alertas, cambios de estado y quién los hizo.

#### Scenario: Incidentes de un componente
- **WHEN** un usuario autorizado filtra por `order-service`
- **THEN** recibe solo sus incidentes, incluidos los cerrados, con la causa de cada uno

#### Scenario: Historial
- **WHEN** se consulta un incidente que se recuperó y recayó
- **THEN** su historial muestra cada paso con su hora, en orden

