## ADDED Requirements

### Requirement: Acceso a la telemetría
La consulta de trazas, métricas y logs centralizados SHALL exigir credenciales. La recepción de telemetría MUST NOT ser accesible desde fuera de la red interna.

#### Scenario: Consulta anónima
- **WHEN** alguien consulta el sistema de observabilidad sin credenciales
- **THEN** recibe 401 y ningún dato

#### Scenario: Envío desde fuera
- **WHEN** un programa ajeno al entorno intenta enviar telemetría
- **THEN** no encuentra ningún puerto publicado para hacerlo
