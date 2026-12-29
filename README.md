# EIRP: Enterprise Integration & Resilience Platform

Plataforma para observar, diagnosticar y recuperar flujos entre servicios distribuidos. Incluye un flujo de negocio simulado, la reserva de inventario para órdenes, sobre el que se provocan fallos reales.

Es un proyecto de aprendizaje y portafolio en construcción. La etapa 1 cubre el flujo de eventos; el resto está en la [hoja de ruta](docs/hoja-de-ruta.md).

## Qué garantiza hoy

- Una orden aceptada nunca se pierde, aunque RabbitMQ esté caído.
- El inventario se descuenta una sola vez por orden, aunque el evento llegue repetido o el procesador caiga a mitad del trabajo.
- Los fallos transitorios se reintentan sin bloquear a los demás eventos. Los que persisten pasan a una Dead Letter Queue con su motivo.

Cada garantía tiene una prueba que provoca el fallo correspondiente.

## Requisitos

- Docker Desktop con al menos 6 GB de memoria.
- Java 21 para ejecutar las pruebas. Gradle se descarga solo.
- Python 3.12 para las pruebas de fallo.

## Arranque

Copia `.env.example` a `.env`, cambia las contraseñas y ejecuta:

```powershell
docker compose up -d --build --wait
```

Registra una orden y consulta su evento:

```powershell
$body = '{"customerId":"CUST-001","lines":[{"sku":"KEYBOARD-01","quantity":2}]}'
$order = Invoke-RestMethod http://localhost:8081/api/v1/orders -Method Post -Body $body `
  -ContentType application/json -Headers @{ 'Idempotency-Key' = [guid]::NewGuid() }
Start-Sleep 2
Invoke-RestMethod "http://localhost:8082/api/v1/events/$($order.eventId)" | ConvertTo-Json -Depth 5
```

| Servicio | Dirección |
| --- | --- |
| Órdenes | http://localhost:8081/api/v1/orders |
| Eventos | http://localhost:8082/api/v1/events/{eventId} |
| Consola de RabbitMQ | http://localhost:15672 |

Las API aún no tienen autenticación: los puertos solo escuchan en `127.0.0.1`.

`docker compose down` detiene el entorno; añade `-v` para borrar también los datos.

## Pruebas

```powershell
.\gradlew unitTest                    # sin Docker
.\gradlew test                        # todas, con Oracle, RabbitMQ y DynamoDB reales
python tests/failure/run.py           # detiene componentes y comprueba el resultado
```

Detén el entorno antes de lanzar las pruebas: cada grupo levanta su propio Oracle.

## Memoria

Medido el 29-12-2026 al terminar las pruebas de fallo:

| Contenedor | Memoria |
| --- | --- |
| Oracle | 2,2 GB |
| order-service | 0,3 GB |
| event-processor | 0,3 GB |
| RabbitMQ | 0,2 GB |
| DynamoDB Local | 0,2 GB |
| **Total** | **3,1 GB** |

## Documentación

- [Arquitectura](docs/arquitectura.md)
- [Hoja de ruta](docs/hoja-de-ruta.md)
- [Guía de la etapa 1](docs/etapas/01-flujo-de-eventos.md)
- [Especificación de la etapa 1](openspec/changes/archive/2026-12-29-order-event-backbone/)
