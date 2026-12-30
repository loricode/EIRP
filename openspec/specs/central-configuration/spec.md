# central-configuration Specification

## Purpose
Permite ajustar plazos, límites y tamaños de lote en un único lugar, sin convertirlo en un punto único de fallo.
## Requirements
### Requirement: Valores de operación centralizados
Los plazos, límites y tamaños de lote SHALL poder ajustarse en un único lugar versionado, sin reconstruir los servicios. Ese lugar MUST NOT contener contraseñas ni otros secretos, y su consulta SHALL exigir credenciales.

#### Scenario: Valor cambiado
- **WHEN** se cambia un valor y se reinicia el servicio al que afecta
- **THEN** el servicio usa el valor nuevo

#### Scenario: Consulta sin credenciales
- **WHEN** alguien consulta la configuración sin credenciales
- **THEN** recibe 401

### Requirement: Cambio de límites sin reinicio
Un usuario autorizado SHALL poder aplicar cambios en los límites de tráfico sin reiniciar el gateway. Un valor inválido MUST NOT sustituir al vigente.

#### Scenario: Límite ampliado
- **WHEN** se aumenta el límite de un cliente y se aplica el cambio
- **THEN** el límite nuevo rige sin cortar las peticiones en curso

#### Scenario: Valor inválido
- **WHEN** se aplica un límite negativo o que no es un número
- **THEN** el sistema informa del error y mantiene el límite anterior

### Requirement: Arranque sin servidor de configuración
Los servicios SHALL poder arrancar y seguir funcionando con los valores incluidos en su versión cuando el servidor de configuración no responda. El sistema SHALL mostrar qué servicios están en esa situación.

#### Scenario: Servidor de configuración caído en marcha
- **WHEN** el servidor de configuración cae
- **THEN** los servicios siguen funcionando con los valores que ya tenían

#### Scenario: Reinicio durante la caída
- **WHEN** un servicio se reinicia con el servidor de configuración caído
- **THEN** arranca con los valores de su versión
- **AND** el panel de operación indica que no usa la configuración central

