## MODIFIED Requirements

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
| Latencia fuera de lo habitual | El que responde más lento | Aviso |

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

#### Scenario: Lentitud y errores a la vez
- **WHEN** un servicio responde más lento de lo habitual y además empieza a fallar
- **THEN** ambas alertas forman parte del mismo incidente
