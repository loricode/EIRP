# console-session Specification

## Purpose
Permite que una persona use la consola con sus permisos sin que su navegador reciba nunca un token.
## Requirements
### Requirement: Inicio de sesión
La consola SHALL iniciar la sesión en el servidor de identidad y volver a la página que se pidió. SHALL rechazar respuestas de inicio de sesión que ese mismo navegador no haya solicitado.

#### Scenario: Acceso a una página concreta
- **WHEN** una persona sin sesión abre el enlace de un incidente e inicia sesión
- **THEN** llega a ese incidente

#### Scenario: Respuesta ajena
- **WHEN** llega una respuesta de inicio de sesión que el navegador no solicitó, o repetida
- **THEN** la consola la rechaza y no crea ninguna sesión

#### Scenario: Destino externo
- **WHEN** el enlace de inicio de sesión pide volver a otro sitio web
- **THEN** la persona llega a la página inicial de la consola

### Requirement: Tokens fuera del navegador
La consola MUST NOT entregar al navegador ningún token. La sesión SHALL identificarse con una cookie que el código de la página no puede leer. La consola SHALL retirar esa cookie de lo que reenvía al gateway.

#### Scenario: Código malicioso en la página
- **WHEN** un código ejecutado en la página inspecciona cookies, almacenamiento y respuestas
- **THEN** no encuentra ningún token ni el identificador de la sesión

### Requirement: Peticiones solo desde la consola
La consola SHALL rechazar con 403 cualquier petición a las API y cualquier conexión de avisos que no proceda de su propia página. SHALL impedir que otra página la muestre incrustada y que se ejecute código ajeno.

#### Scenario: Página ajena
- **WHEN** otra página, con la sesión del operador abierta en el mismo navegador, envía un reproceso o abre una conexión de avisos
- **THEN** la consola responde 403 y no reenvía nada

#### Scenario: Código insertado
- **WHEN** el contenido de un fallo incluye código HTML o JavaScript
- **THEN** se muestra como texto y no se ejecuta

### Requirement: Renovación y fin de la sesión
La consola SHALL renovar el acceso sin que la persona lo note, aunque lleguen peticiones simultáneas. La sesión SHALL durar 10 horas como máximo. Al cerrarla SHALL terminar también en el servidor de identidad y dejar de recibir avisos.

#### Scenario: Peticiones simultáneas con el acceso caducado
- **WHEN** varias peticiones llegan a la vez cuando el acceso acaba de caducar
- **THEN** todas se atienden y el acceso se renueva una sola vez

#### Scenario: Cambio de permisos
- **WHEN** se retira un permiso a una persona con la sesión abierta
- **THEN** deja de tener efecto en 5 minutos como máximo, también para los avisos

#### Scenario: Cierre de sesión
- **WHEN** la persona cierra la sesión
- **THEN** sus avisos se detienen, su cookie deja de servir y volver a entrar exige identificarse

#### Scenario: Reinicio de la consola
- **WHEN** el servidor de la consola se reinicia
- **THEN** la siguiente acción lleva a iniciar sesión, sin pedir la contraseña si la sesión del servidor de identidad sigue vigente

#### Scenario: Servidor de identidad caído
- **WHEN** el servidor de identidad no responde al renovar el acceso
- **THEN** la consola lo indica con un error temporal y conserva la sesión, que vuelve a funcionar cuando se recupera

