## ADDED Requirements

### Requirement: Salud e incidentes como métricas
El sistema SHALL exponer si cada componente del catálogo responde y cuántos incidentes sin cerrar hay por gravedad.

#### Scenario: Caída visible en el tiempo
- **WHEN** un componente cae y se recupera
- **THEN** la métrica permite ver cuándo empezó y cuánto duró

## MODIFIED Requirements

### Requirement: Panel de operación
El sistema SHALL incluir un panel, disponible sin configuración manual, con la salud de los componentes, los incidentes sin cerrar, el tráfico, los errores, los percentiles y la saturación de los servicios y de las colas.

#### Scenario: Entorno nuevo
- **WHEN** se arranca el entorno por primera vez y se registran órdenes
- **THEN** el panel ya existe y todas sus consultas devuelven datos

#### Scenario: De la latencia a la causa
- **WHEN** el panel muestra una petición lenta
- **THEN** se puede abrir desde él la traza de esa petición, y desde la traza sus logs
