## ADDED Requirements

### Requirement: Latencia fuera de lo habitual
El sistema SHALL comparar la latencia P95 reciente de cada operación vigilada con la habitual de esa misma operación, y SHALL señalar una anomalía cuando la supere de forma clara y sostenida. Solo SHALL contar las peticiones atendidas con éxito. Una latencia menor que la habitual MUST NOT ser una anomalía.

#### Scenario: Oracle más lento
- **WHEN** cada orden empieza a tardar 200 ms más, con una latencia habitual de unos 30 ms y sin que falle ninguna
- **THEN** existe un incidente sobre `order-service` en menos de 2 minutos
- **AND** ninguna alerta de límite fijo se ha activado por esa causa

#### Scenario: Pico aislado
- **WHEN** una sola medida es mucho más alta que las demás
- **THEN** no se señala ninguna anomalía

#### Scenario: Diferencia sin importancia
- **WHEN** la latencia pasa de 10 a 30 ms
- **THEN** no se señala ninguna anomalía, aunque se haya triplicado

#### Scenario: Rechazos rápidos
- **WHEN** un servicio empieza a rechazar peticiones en pocos milisegundos
- **THEN** esos rechazos no alteran la latencia habitual

### Requirement: Aprendizaje de lo habitual
La latencia habitual SHALL calcularse con los últimos 30 minutos de cada operación, de forma que unas pocas medidas extremas no la alteren. Las medidas anómalas MUST NOT incorporarse mientras dure la anomalía. Si la latencia nueva se mantiene 60 minutos, SHALL aceptarse como habitual e indicarse en los logs y en el panel.

#### Scenario: Anomalía prolongada
- **WHEN** la lentitud dura 20 minutos
- **THEN** la anomalía sigue señalada todo ese tiempo

#### Scenario: Cambio permanente
- **WHEN** la latencia sube y se mantiene durante 60 minutos
- **THEN** el nivel nuevo pasa a ser el habitual, la anomalía termina y queda constancia de ello

#### Scenario: Reinicio del servicio
- **WHEN** `anomaly-service` se reinicia y el historial está disponible
- **THEN** recupera lo aprendido sin volver a esperar, y una anomalía en curso sigue señalada

### Requirement: Datos insuficientes
El sistema SHALL distinguir tres estados: habitual, anómalo y desconocido. SHALL ser desconocido mientras no haya 10 minutos de medidas, cuando la operación tenga menos de 20 peticiones en la ventana medida, y cuando no pueda consultar las métricas.

#### Scenario: Entorno nuevo
- **WHEN** el entorno acaba de arrancar
- **THEN** todas las operaciones están en estado desconocido y no hay ninguna alerta

#### Scenario: Poco tráfico
- **WHEN** llegan unas pocas peticiones lentas
- **THEN** no se señala una anomalía

#### Scenario: Se detiene el tráfico
- **WHEN** cesan las peticiones durante una anomalía
- **THEN** su estado pasa a desconocido y la alerta termina

#### Scenario: Métricas inaccesibles
- **WHEN** Prometheus no responde
- **THEN** el estado es desconocido, el servicio sigue funcionando y vuelve a consultar solo

### Requirement: Explicación de cada aviso
El sistema SHALL publicar como métricas, por operación, el estado, la latencia medida, la habitual y el límite. El panel SHALL mostrarlas juntas. La alerta SHALL indicar la latencia medida y la habitual.

#### Scenario: Consulta de una anomalía pasada
- **WHEN** un operador abre el panel en el intervalo de un incidente ya cerrado
- **THEN** ve la latencia medida, la habitual y el límite de ese momento

### Requirement: Calidad medida
El repositorio SHALL incluir un informe reproducible que compare la detección con un límite fijo y con la media y la desviación típica, sobre las mismas series. SHALL indicar falsas alarmas, proporción de anomalías detectadas y retraso, e incluir una operación estable y otra inestable. Las pruebas SHALL fallar si la calidad empeora respecto a los límites acordados.

#### Scenario: Operación estable
- **WHEN** se evalúan 72 horas simuladas de una operación estable
- **THEN** no hay más de una falsa alarma, y se detectan todos los aumentos de 200 ms en 60 segundos o menos

#### Scenario: Operación inestable
- **WHEN** se evalúa una operación cuya latencia varía mucho por sí sola
- **THEN** el informe muestra qué aumentos no se detectan, sin ocultarlos

### Requirement: Vigilancia prescindible
Un fallo de `anomaly-service` MUST NOT afectar a las órdenes, a la recuperación ni a las demás alertas. El propio servicio SHALL ser un componente del catálogo, y SHALL considerarse caído si deja de completar sus comprobaciones aunque siga respondiendo.

#### Scenario: Servicio caído
- **WHEN** `anomaly-service` se detiene
- **THEN** se abre un incidente sobre él y las demás alertas siguen funcionando

#### Scenario: Caída durante una anomalía
- **WHEN** `anomaly-service` se detiene con una anomalía en curso
- **THEN** el incidente de esa anomalía no se da por recuperado por falta de datos

#### Scenario: Comprobación atascada
- **WHEN** pasan 60 segundos sin que complete ninguna comprobación
- **THEN** su salud deja de ser correcta
