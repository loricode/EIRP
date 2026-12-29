## Why

Los eventos que llegan a la Dead Letter Queue (DLQ) se quedan ahí: nadie puede analizarlos ni recuperarlos sin entrar en RabbitMQ. Además, las API no tienen autenticación, y permitir que cualquiera reprocese operaciones de negocio no es aceptable. Este cambio da al operador una forma segura y auditada de recuperar eventos fallidos sin duplicar la reserva.

## What Changes

- Nuevo `operations-service`, que recoge los eventos de la DLQ y los convierte en fallos consultables, con su motivo, sus intentos y su mensaje original.
- Reproceso autorizado de uno o varios fallos, y descarte justificado de los que no deben recuperarse.
- Seguimiento de cada reproceso hasta saber si el evento terminó o volvió a fallar.
- Registro de auditoría que la aplicación puede ampliar, pero no modificar ni borrar.
- **BREAKING**: todas las API exigen un token OAuth2 con el permiso correspondiente.
- **BREAKING**: la clave de idempotencia pasa a ser única por sistema cliente, y cada cliente ve solo sus órdenes.
- El historial de un evento distingue cada reproceso.
- Corrección de dos defectos de la etapa 1: la DLQ puede perder un mensaje tras 21 entregas sin confirmar, y el healthcheck de RabbitMQ puede impedir su arranque.

Fuera de alcance: consola web, alertas e incidentes, modificar el contenido de un evento antes de reprocesarlo, aprobación por una segunda persona y API Gateway.

## Capabilities

### New Capabilities

- `failure-recovery`: consulta, reproceso y descarte de eventos fallidos, con seguimiento hasta su resultado.
- `operations-audit`: registro inalterable de quién hizo qué, cuándo y por qué.
- `access-control`: autenticación y permisos de las API.

### Modified Capabilities

- `order-intake`: la idempotencia y la consulta de órdenes pasan a depender del sistema cliente.
- `event-processing`: los eventos que tumban al procesador también quedan registrados, la DLQ conserva los mensajes sin límite de entregas y el historial incluye los reprocesos.

## Impact

- **Código**: nuevo `services/operations-service`; cambios en `order-service`, `event-processor`, `compose.yaml` y `tests/failure`.
- **APIs nuevas**: `GET /api/v1/failures`, `GET /api/v1/failures/{id}`, `POST /api/v1/failures/replays`, `POST /api/v1/failures/{id}/discard`, `GET /api/v1/audit`.
- **Infraestructura**: Keycloak como servidor de identidad, unos 0,75 GB más de memoria.
- **Datos**: la DLQ cambia de argumentos, y RabbitMQ no permite hacerlo sobre una cola existente. El entorno local debe recrearse con `docker compose down -v`.
