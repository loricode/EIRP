# failure-recovery Specification

## Purpose
Permite a un operador entender por qué falló un evento y recuperarlo de forma controlada, sin perder mensajes ni repetir efectos ya aplicados.
## Requirements
### Requirement: Registro de fallos
El sistema SHALL convertir cada evento de la DLQ en un fallo consultable con su mensaje original, motivo, número de intentos, identificador de correlación y fecha. Un mensaje MUST permanecer en la DLQ hasta que su fallo esté guardado.

#### Scenario: Evento agotado
- **WHEN** un evento pasa a la DLQ
- **THEN** aparece un fallo en estado `OPEN` con su motivo y su número de intentos

#### Scenario: Copia repetida
- **WHEN** la DLQ entrega dos veces el mismo fallo
- **THEN** existe un solo fallo y su estado no cambia

#### Scenario: Mensaje ilegible
- **WHEN** llega un mensaje sin un `eventId` legible
- **THEN** se registra como fallo y conserva el contenido original byte a byte

#### Scenario: Base de datos no disponible
- **WHEN** la base de datos está caída mientras llegan eventos a la DLQ
- **THEN** los mensajes permanecen en la DLQ, por mucho que dure la caída
- **AND** se registran cuando la base de datos se recupera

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

### Requirement: Reproceso autorizado
El sistema SHALL permitir a un operador reprocesar entre 1 y 100 fallos en estado `OPEN` indicando un motivo. SHALL informar del resultado de cada uno por separado y publicar el mensaje original sin modificar.

#### Scenario: Fallo recuperado
- **WHEN** un operador reprocesa un fallo cuya causa ya se corrigió
- **THEN** el evento se procesa, su efecto se aplica una sola vez y el fallo pasa a `RESOLVED` con el resultado

#### Scenario: El evento ya se había aplicado
- **WHEN** se reprocesa un evento cuyo efecto ya se aplicó antes
- **THEN** el inventario no cambia y el fallo pasa a `RESOLVED`

#### Scenario: Vuelve a fallar
- **WHEN** un evento reprocesado agota de nuevo sus reintentos
- **THEN** el mismo fallo vuelve a `OPEN` con el motivo nuevo y conserva el reproceso anterior

#### Scenario: Dos operadores a la vez
- **WHEN** dos operadores reprocesan el mismo fallo al mismo tiempo
- **THEN** solo una petición lo acepta, la otra recibe el estado actual y el evento se reprocesa una vez

#### Scenario: Petición con fallos no reprocesables
- **WHEN** la petición mezcla fallos en `OPEN` con otros inexistentes o en otro estado
- **THEN** se reprocesan los primeros y se indica el motivo de rechazo de los demás

#### Scenario: Motivo ausente
- **WHEN** la petición no incluye un motivo de entre 1 y 500 caracteres
- **THEN** el sistema responde 400 y no reprocesa ningún fallo

### Requirement: Reproceso fiable
El sistema SHALL completar todo reproceso aceptado, aunque la mensajería o el propio servicio fallen justo después de aceptarlo.

#### Scenario: Mensajería caída
- **WHEN** se acepta un reproceso mientras la mensajería está caída
- **THEN** el evento se publica cuando esta se recupera

#### Scenario: Procesador caído
- **WHEN** el procesador está caído al consultar el resultado de un reproceso
- **THEN** el fallo sigue en `REPLAYING` y se resuelve cuando el procesador vuelve

### Requirement: Descarte justificado
El sistema SHALL permitir a un operador descartar un fallo en estado `OPEN` indicando un motivo. El descarte es definitivo.

#### Scenario: Descarte
- **WHEN** un operador descarta un fallo con un motivo
- **THEN** el fallo pasa a `DISCARDED` y no puede reprocesarse

#### Scenario: Estado incompatible
- **WHEN** se descarta un fallo que no está en `OPEN`
- **THEN** el sistema responde 409 y no cambia nada

