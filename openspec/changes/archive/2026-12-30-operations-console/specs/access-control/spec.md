## MODIFIED Requirements

### Requirement: Servicios no expuestos
Los servicios SHALL ser accesibles desde fuera solo a través del gateway o de la consola, que a su vez usa el gateway. La recepción de alertas MUST NOT ser accesible desde ninguno de los dos.

#### Scenario: Acceso directo
- **WHEN** un cliente externo intenta conectarse a `order-service`, `event-processor`, `operations-service` o al servidor de configuración
- **THEN** no encuentra ningún puerto publicado

#### Scenario: Alerta enviada desde fuera
- **WHEN** un cliente externo envía una alerta a través del gateway o de la consola
- **THEN** recibe 404 aunque presente la credencial correcta

#### Scenario: Datos internos de la consola
- **WHEN** se piden desde fuera la versión o el estado interno de la consola
- **THEN** no hay ningún puerto publicado que los ofrezca

## ADDED Requirements

### Requirement: Contraseñas solo ante el servidor de identidad
Ningún programa de EIRP SHALL recibir la contraseña de una persona. El servidor de identidad SHALL rechazar las peticiones de token con usuario y contraseña. Desde la terminal, la persona SHALL aprobar el acceso en su navegador.

#### Scenario: Token con contraseña
- **WHEN** un programa pide un token enviando el usuario y la contraseña de un operador
- **THEN** el servidor de identidad lo rechaza aunque sean correctos

#### Scenario: Acceso desde la terminal
- **WHEN** un operador aprueba en su navegador la petición iniciada en la terminal
- **THEN** la terminal recibe un token con los permisos de ese operador

#### Scenario: Petición sin aprobar
- **WHEN** nadie aprueba la petición antes de que caduque
- **THEN** la terminal no recibe ningún token
