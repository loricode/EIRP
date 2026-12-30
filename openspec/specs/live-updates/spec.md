# live-updates Specification

## Purpose
Muestra los cambios en pantalla poco después de ocurrir, sin que la consola dependa de que los avisos lleguen.
## Requirements
### Requirement: Avisos de cambios
El sistema SHALL avisar a las consolas conectadas cuando cambie un incidente, un fallo o la salud de un componente. En condiciones normales, el cambio SHALL verse en pantalla en menos de 3 segundos desde que se guarda, sin recargar.

#### Scenario: Incidente nuevo
- **WHEN** se abre un incidente mientras un operador mira la lista
- **THEN** aparece en la lista en menos de 3 segundos

#### Scenario: Cambio que no se guarda
- **WHEN** una decisión se deshace porque no puede guardarse
- **THEN** no se envía ningún aviso

#### Scenario: Muchos cambios seguidos
- **WHEN** se registran 200 fallos en pocos segundos
- **THEN** cada consola hace como máximo una actualización por segundo y muestra el resultado final

### Requirement: Avisos sin datos
Un aviso SHALL indicar solo qué ha cambiado y su identificador. Los datos SHALL pedirse a las API, con los permisos de cada persona. Cada conexión SHALL recibir solo avisos de lo que su dueño puede consultar.

#### Scenario: Persona sin permiso
- **WHEN** un auditor, que solo puede consultar la auditoría, está conectado y se registra un fallo
- **THEN** no recibe ningún aviso de ese fallo

#### Scenario: Conexión sin sesión
- **WHEN** alguien abre una conexión de avisos sin una sesión válida
- **THEN** se rechaza y no recibe ningún aviso

### Requirement: Avisos prescindibles
Perder avisos MUST NOT impedir que la consola muestre el estado real: SHALL consultarlo de nuevo al reconectar y cada 60 segundos, o cada 10 si no hay avisos. La consola SHALL indicar si los avisos funcionan. Enviarlos MUST NOT retrasar ni impedir ninguna operación.

#### Scenario: Mensajería caída
- **WHEN** la mensajería cae y un operador atiende un incidente
- **THEN** la operación se completa con normalidad
- **AND** las demás consolas indican que no hay avisos y muestran el cambio en 15 segundos como máximo

#### Scenario: Conexión congelada
- **WHEN** la conexión deja de transmitir sin cerrarse
- **THEN** la consola lo detecta en 45 segundos como máximo, lo indica y vuelve a conectarse

#### Scenario: Aviso perdido
- **WHEN** `operations-service` cae justo después de guardar un cambio y antes de avisar
- **THEN** el cambio aparece en la siguiente consulta periódica

#### Scenario: Consola lenta
- **WHEN** un navegador deja de leer sus avisos
- **THEN** se cierra su conexión, y los avisos de los demás no se retrasan

#### Scenario: Reconexión masiva
- **WHEN** el servidor de la consola se reinicia con muchas consolas abiertas
- **THEN** cada una espera un tiempo distinto antes de volver a conectarse

