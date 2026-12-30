# failure-alerting Specification

## Purpose
Avisa de los fallos sin que nadie esté mirando el panel, y detecta cuándo los propios avisos dejan de funcionar.
## Requirements
### Requirement: Situaciones que generan una alerta
El sistema SHALL generar una alerta, sin configuración manual, en estas situaciones. Cada alerta SHALL indicar el componente afectado, su gravedad y el valor medido.

| Situación | Componente | Gravedad |
| --- | --- | --- |
| No responde durante 20 s | El que no responde | Crítica |
| Más del 5 % de las peticiones fallan durante 1 min | El que responde con errores | Crítica |
| Disyuntor abierto | El servicio de destino | Crítica |
| Evento sin publicar desde hace más de 1 min | `order-service` | Aviso |
| Fallos pendientes de decisión | `event-processor` | Aviso |
| Más de 100 mensajes en espera durante 1 min | `event-processor` | Aviso |

#### Scenario: Componente caído
- **WHEN** `order-service` deja de responder
- **THEN** existe un incidente abierto antes de 90 segundos

#### Scenario: Pausa breve
- **WHEN** un servicio se reinicia y vuelve a responder en menos de 20 segundos
- **THEN** no se genera ninguna alerta por no responder

#### Scenario: Pocas peticiones
- **WHEN** falla una petición y apenas hay tráfico
- **THEN** no se genera una alerta por porcentaje de errores

#### Scenario: Entorno en reposo
- **WHEN** el entorno acaba de arrancar o lleva un rato sin tráfico, y todo responde
- **THEN** no hay ninguna alerta activa

### Requirement: Entrega de alertas
Una alerta SHALL acabar registrada aunque el receptor o su base de datos estuvieran caídos cuando empezó, siempre que vuelvan mientras sigue activa o en los 30 segundos siguientes a su fin. Recibir varias veces la misma alerta MUST NOT crear más de un incidente.

#### Scenario: Receptor caído al empezar
- **WHEN** `operations-service` está detenido al activarse una alerta y vuelve mientras sigue activa
- **THEN** el incidente se abre con la hora en que empezó el problema, no con la de recepción

#### Scenario: Base de datos caída
- **WHEN** llega una alerta y no puede guardarse
- **THEN** el receptor responde con un error, no confirma la recepción, y la alerta se vuelve a entregar

#### Scenario: Caída de la propia base de datos
- **WHEN** Oracle deja de responder durante 2 minutos y se recupera
- **THEN** existe un incidente sobre Oracle, aunque no pudiera guardarse mientras duró la caída

#### Scenario: Entrega repetida
- **WHEN** se recibe dos veces la misma alerta, incluso al mismo tiempo
- **THEN** existe un solo incidente y su historial la muestra una vez

#### Scenario: Componente que no está en el catálogo
- **WHEN** una alerta nombra un componente desconocido
- **THEN** se abre el incidente igualmente, y se indica que no hay contexto

### Requirement: Fin del problema sin aviso
El sistema SHALL detectar que un problema ha terminado aunque se pierda el aviso de su final. Mientras no se reciba nada del sistema de alertas, MUST NOT darse por terminado ningún problema.

#### Scenario: Aviso de final perdido
- **WHEN** el problema termina mientras el receptor está caído
- **THEN** al volver el receptor, el incidente pasa a recuperado en menos de 5 minutos

#### Scenario: Silencio del sistema de alertas
- **WHEN** el sistema de alertas se cae mientras hay un incidente abierto
- **THEN** ese incidente sigue abierto

### Requirement: Vigilancia de las alertas
El sistema SHALL abrir un incidente cuando dejen de llegar alertas por un fallo del propio sistema de alertas.

#### Scenario: Observabilidad caída
- **WHEN** el contenedor de observabilidad se detiene
- **THEN** en menos de 5 minutos se abre un incidente sobre `observability`
- **AND** pasa a recuperado cuando las alertas vuelven a llegar

#### Scenario: Arranque del receptor
- **WHEN** `operations-service` se reinicia y el sistema de alertas funciona
- **THEN** no se abre ningún incidente sobre `observability`

