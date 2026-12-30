# access-control Specification

## Purpose
Garantiza que solo sistemas y personas identificados usan las API, y que cada uno puede hacer únicamente lo que le corresponde.
## Requirements
### Requirement: Autenticación obligatoria
Todas las API SHALL exigir un token vigente, firmado por el servidor de identidad y emitido para EIRP. Solo la comprobación de salud SHALL ser pública.

#### Scenario: Sin token o con uno inválido
- **WHEN** llega una petición sin token, con uno caducado, con una firma incorrecta o emitido para otro sistema
- **THEN** el sistema responde 401 y no ejecuta la operación

#### Scenario: Comprobación de salud
- **WHEN** se consulta la salud de un servicio sin token
- **THEN** el servicio responde si está disponible, sin detalles internos

### Requirement: Permisos por función
El sistema SHALL aplicar estos permisos y responder 403 cuando falte el necesario:

| Permiso | Permite |
| --- | --- |
| `orders:write` | Registrar órdenes y consultar las propias |
| `events:read` | Consultar el estado de los eventos |
| `failures:read` | Listar fallos y ver su detalle, sin el mensaje original |
| `failures:operate` | Ver el mensaje original, reprocesar y descartar |
| `audit:read` | Consultar la auditoría |
| `metrics:read` | Consultar las métricas |
| `config:refresh` | Aplicar cambios de configuración en el gateway |

#### Scenario: Permiso insuficiente
- **WHEN** un usuario con solo `failures:read` intenta reprocesar un fallo
- **THEN** el sistema responde 403 y el fallo no cambia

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
Los servicios SHALL ser accesibles desde fuera solo a través del gateway.

#### Scenario: Acceso directo
- **WHEN** un cliente externo intenta conectarse a `order-service`, `event-processor`, `operations-service` o al servidor de configuración
- **THEN** no encuentra ningún puerto publicado

