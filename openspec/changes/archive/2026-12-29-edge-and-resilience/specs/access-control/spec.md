## MODIFIED Requirements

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

## ADDED Requirements

### Requirement: Servicios no expuestos
Los servicios SHALL ser accesibles desde fuera solo a través del gateway.

#### Scenario: Acceso directo
- **WHEN** un cliente externo intenta conectarse a `order-service`, `event-processor`, `operations-service` o al servidor de configuración
- **THEN** no encuentra ningún puerto publicado
