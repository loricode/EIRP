# service-metrics Specification

## Purpose
Permite saber cuánto tardan las operaciones, incluidas sus esperas, y qué recurso se está agotando.
## Requirements
### Requirement: Latencia por percentiles
El sistema SHALL ofrecer los percentiles P50, P95 y P99 de las peticiones HTTP y del procesamiento de eventos. Los percentiles de varias instancias SHALL calcularse sobre el conjunto de sus medidas, no promediando el percentil de cada una.

#### Scenario: Pocas operaciones lentas
- **WHEN** una pequeña parte de los eventos tarda mucho más que el resto
- **THEN** el P99 aumenta claramente y el P50 se mantiene

#### Scenario: Peticiones a recursos distintos
- **WHEN** se consultan muchas órdenes diferentes
- **THEN** sus medidas se agrupan en una sola ruta, sin crear una serie por orden

### Requirement: Duración de la orden completa
El sistema SHALL medir el tiempo desde que se acepta una orden hasta que se decide su reserva, incluidas las esperas y los reintentos. Un evento repetido MUST NOT contarse dos veces.

#### Scenario: Mensajería caída
- **WHEN** la mensajería está caída 10 segundos y luego se procesan las órdenes pendientes
- **THEN** la duración de la orden completa refleja la espera, aunque la latencia HTTP siga siendo baja

#### Scenario: Evento repetido
- **WHEN** un evento ya aplicado se recibe otra vez
- **THEN** no se añade ninguna medida

### Requirement: Saturación de los recursos
El sistema SHALL exponer, por servicio, las conexiones a Oracle en uso y las peticiones que esperan una, y el uso de memoria. También SHALL exponer los mensajes en espera y en proceso de cada cola.

#### Scenario: Procesador detenido
- **WHEN** `event-processor` está detenido y se registran 100 órdenes
- **THEN** la métrica de su cola llega a 100, y vuelve a cero cuando se recupera

#### Scenario: Conexiones agotadas
- **WHEN** todas las conexiones a Oracle de un servicio están ocupadas y llegan más peticiones
- **THEN** la métrica muestra cuántas están esperando

### Requirement: Panel de operación
El sistema SHALL incluir un panel, disponible sin configuración manual, con la salud de los componentes, los incidentes sin cerrar, el tráfico, los errores, los percentiles y la saturación de los servicios y de las colas.

#### Scenario: Entorno nuevo
- **WHEN** se arranca el entorno por primera vez y se registran órdenes
- **THEN** el panel ya existe y todas sus consultas devuelven datos

#### Scenario: De la latencia a la causa
- **WHEN** el panel muestra una petición lenta
- **THEN** se puede abrir desde él la traza de esa petición, y desde la traza sus logs

### Requirement: Salud e incidentes como métricas
El sistema SHALL exponer si cada componente del catálogo responde y cuántos incidentes sin cerrar hay por gravedad.

#### Scenario: Caída visible en el tiempo
- **WHEN** un componente cae y se recupera
- **THEN** la métrica permite ver cuándo empezó y cuánto duró

