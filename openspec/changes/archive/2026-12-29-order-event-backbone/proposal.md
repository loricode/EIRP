## Why

EIRP necesita un flujo distribuido real que pueda fallar, porque sin él no hay nada que observar, diagnosticar ni recuperar. Este cambio construye ese flujo: una orden entra por HTTP, se convierte en evento y se procesa de forma asíncrona sin perderse ni aplicarse dos veces, aunque caiga cualquiera de sus componentes.

## What Changes

- API para recibir órdenes, con reintentos seguros del cliente mediante clave de idempotencia.
- Publicación fiable: una orden aceptada siempre genera su evento, aunque RabbitMQ esté caído en ese momento.
- Procesador de eventos que reserva inventario, reintenta los fallos transitorios con espera creciente y aparta en una Dead Letter Queue (DLQ) los eventos que no puede procesar.
- Consulta del estado y del historial de cada evento.
- Entorno local en Docker con Oracle, RabbitMQ y DynamoDB Local.
- Pruebas automatizadas que provocan los fallos y comprueban el resultado.

Fuera de alcance: reprocesar desde la DLQ, autenticación, gateway, trazas con OpenTelemetry, consola web, Kubernetes y AWS. Cada uno tiene su etapa en `docs/hoja-de-ruta.md`.

## Capabilities

### New Capabilities

- `order-intake`: recepción, validación y consulta de órdenes, con idempotencia frente a reintentos del cliente.
- `event-delivery`: garantía de que cada orden aceptada llega a la mensajería como evento.
- `event-processing`: procesamiento sin efectos duplicados, reintentos, DLQ y consulta del estado de cada evento.

### Modified Capabilities

Ninguna.

## Impact

- **Código nuevo**: `services/order-service`, `services/event-processor`, `contracts/`, `compose.yaml` y la construcción con Gradle.
- **APIs nuevas**: `POST /api/v1/orders`, `GET /api/v1/orders/{orderId}`, `GET /api/v1/events/{eventId}`.
- **Infraestructura**: Oracle Free, RabbitMQ y DynamoDB Local, solo en contenedores locales.
- **Seguridad**: las API no tienen autenticación en esta etapa, así que los puertos se publican solo en `127.0.0.1`.
