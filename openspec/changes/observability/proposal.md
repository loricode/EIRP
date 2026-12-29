## Why

Cuando una orden tarda o falla, hoy hay que buscar en los logs de tres servicios y relacionarlos a mano. Tampoco se sabe cuánto tarda de verdad una orden ni qué recurso se está agotando. Este cambio permite seguir una operación de principio a fin y localizar dónde pierde el tiempo.

## What Changes

- Una sola traza por orden, desde la petición HTTP hasta la reserva en Oracle, que no se corta en el outbox, en RabbitMQ ni en los reintentos.
- El reproceso de un fallo tiene su propia traza, enlazada con la original. El detalle del fallo indica la traza en la que falló.
- Logs centralizados y vinculados a su traza.
- Percentiles P50, P95 y P99 por servicio y de la orden completa, desde que se acepta hasta que se reserva.
- Métricas de saturación: conexiones a Oracle, colas de RabbitMQ, outbox y memoria.
- Un panel de Grafana que se carga solo y permite pasar de una métrica a una traza y de ahí a sus logs.
- **BREAKING**: `.env` necesita una variable nueva, `GRAFANA_ADMIN_PASSWORD`.

Fuera de alcance: alertas e incidentes (etapa 5), detección de anomalías (etapa 7), pruebas de carga y optimización (etapa 8), perfiles de CPU, y trazas de Keycloak.

## Capabilities

### New Capabilities

- `flow-tracing`: seguimiento de una operación entre servicios, con sus logs, sin exponer datos sensibles ni depender de que la observabilidad funcione.
- `service-metrics`: latencia por percentiles, saturación y panel de consulta.

### Modified Capabilities

- `failure-recovery`: el detalle de un fallo incluye la traza en la que se produjo.
- `access-control`: la consulta de la telemetría exige credenciales.

## Impact

- **Código**: los tres servicios, `compose.yaml`, `tests/failure` y un directorio nuevo, `infra/observability`.
- **Dependencias**: `spring-boot-starter-opentelemetry`, `datasource-micrometer` para las consultas SQL y el *appender* de OpenTelemetry para Logback, que todavía se publica como versión alfa.
- **Infraestructura**: un contenedor `grafana/otel-lgtm`. El total estimado pasa de 4,1 a unos 4,9 GB de los 7,6 disponibles.
- **Datos**: columnas nuevas y opcionales en `outbox_event`, `failed_event` y `replay`. No hay que borrar el entorno local.
