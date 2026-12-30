# access-control Specification

## Purpose
Garantiza que solo sistemas y personas identificados usan las API, y que cada uno puede hacer únicamente lo que le corresponde.
## Requirements
### Requirement: Autenticación obligatoria
Todas las API SHALL exigir un token vigente, firmado por el servidor de identidad y emitido para EIRP. Solo la comprobación de salud SHALL ser pública. La recepción de alertas SHALL exigir una credencial propia, que no dependa del servidor de identidad ni sirva para ninguna otra operación.

#### Scenario: Sin token o con uno inválido
- **WHEN** llega una petición sin token, con uno caducado, con una firma incorrecta o emitido para otro sistema
- **THEN** el sistema responde 401 y no ejecuta la operación

#### Scenario: Comprobación de salud
- **WHEN** se consulta la salud de un servicio sin token
- **THEN** el servicio responde si está disponible, sin detalles internos

#### Scenario: Alerta con el servidor de identidad caído
- **WHEN** el servidor de identidad lleva caído más de lo que dura un token
- **THEN** las alertas se siguen recibiendo, incluida la de su propia caída

#### Scenario: Credencial de alertas en otra API
- **WHEN** se usa la credencial de alertas para consultar o cambiar incidentes
- **THEN** el sistema responde 401

#### Scenario: Alerta falsa
- **WHEN** alguien envía una alerta sin esa credencial
- **THEN** recibe 401 y no se abre ningún incidente

### Requirement: Permisos por función
El sistema SHALL aplicar estos permisos y responder 403 cuando falte el necesario:

| Permiso | Permite |
| --- | --- |
| `orders:write` | Registrar órdenes y consultar las propias |
| `events:read` | Consultar el estado de los eventos |
| `failures:read` | Listar fallos y ver su detalle, sin el mensaje original |
| `failures:operate` | Ver el mensaje original, reprocesar y descartar |
| `incidents:read` | Listar incidentes y ver su detalle |
| `incidents:operate` | Hacerse cargo de incidentes y cerrarlos |
| `catalog:read` | Consultar el catálogo y el análisis de impacto |
| `audit:read` | Consultar la auditoría |
| `metrics:read` | Consultar las métricas y la versión de un servicio |
| `config:refresh` | Aplicar cambios de configuración en el gateway |

#### Scenario: Permiso insuficiente
- **WHEN** un usuario con solo `failures:read` intenta reprocesar un fallo
- **THEN** el sistema responde 403 y el fallo no cambia

#### Scenario: Incidente sin permiso para atenderlo
- **WHEN** un usuario con solo `incidents:read` intenta hacerse cargo de un incidente
- **THEN** el sistema responde 403 y el incidente no cambia

#### Scenario: Funciones separadas
- **WHEN** un operador sin `audit:read` consulta la auditoría
- **THEN** el sistema responde 403

#### Scenario: Configuración protegida
- **WHEN** un operador sin `config:refresh` intenta aplicar un cambio de configuración
- **THEN** el sistema responde 403 y los límites no cambian

### Requirement: Continuidad sin servidor de identidad
Los servicios SHALL seguir aceptando tokens vigentes durante una caída del servidor de identidad, siempre que ya conozcan sus claves de firma.

#### Scenario: Servidor de identidad caído
- **WHEN** el servidor de identidad cae después de que un servicio haya validado algún token
- **THEN** las peticiones con tokens vigentes se siguen atendiendo

### Requirement: Acceso a la telemetría
La consulta de trazas, métricas y logs centralizados SHALL exigir credenciales. La recepción de telemetría MUST NOT ser accesible desde fuera de la red interna.

#### Scenario: Consulta anónima
- **WHEN** alguien consulta el sistema de observabilidad sin credenciales
- **THEN** recibe 401 y ningún dato

#### Scenario: Envío desde fuera
- **WHEN** un programa ajeno al entorno intenta enviar telemetría
- **THEN** no encuentra ningún puerto publicado para hacerlo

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

