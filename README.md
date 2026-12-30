# EIRP: Enterprise Integration & Resilience Platform

Plataforma para observar, diagnosticar y recuperar flujos entre servicios distribuidos. Incluye un flujo de negocio simulado, la reserva de inventario para órdenes, sobre el que se provocan fallos reales.

Es un proyecto de aprendizaje y portafolio en construcción. Están terminadas las etapas 1, el flujo de eventos; 2, la recuperación de fallos; 3, la observabilidad; 4, la entrada única y la resiliencia; y 5, los incidentes y el catálogo. El resto está en la [hoja de ruta](docs/hoja-de-ruta.md).

## Qué garantiza hoy

- Una orden aceptada nunca se pierde, aunque RabbitMQ esté caído.
- El inventario se descuenta una sola vez por orden, aunque el evento llegue repetido o el procesador caiga a mitad del trabajo.
- Los fallos transitorios se reintentan sin bloquear a los demás eventos. Los que persisten pasan a una Dead Letter Queue con su motivo.
- Un operador puede reprocesar un evento fallido sin repetir su efecto. Cada decisión queda registrada con su autor y su motivo.
- Cada orden se sigue en una sola traza, desde la petición hasta la reserva, y cada reproceso enlaza con el fallo original.
- Si cae la observabilidad, las órdenes se siguen procesando.
- Un servicio lento o caído no retrasa a los demás: el gateway corta la espera, deja de llamarlo mientras falle y vuelve solo.
- Un problema abre un incidente sin que nadie esté mirando, con su contexto y a qué más afecta. También si lo que falla son las alertas.
- Un cliente que envía demasiadas peticiones no afecta al resto.
- Todas las API exigen un token, y cada función tiene solo los permisos que necesita.

Cada garantía tiene una prueba que provoca el fallo correspondiente.

Para verlo en marcha, sigue la [demostración](docs/demostracion.md): un fallo provocado, seguido en las trazas y recuperado.

## Requisitos

- Docker Desktop con al menos 7 GB de memoria.
- Java 21 para ejecutar las pruebas. Gradle se descarga solo.
- Python 3.12 para las pruebas de fallo.

## Arranque

Copia `.env.example` a `.env`, cambia las contraseñas y ejecuta:

```powershell
docker compose up -d --build --wait
```

Si vienes de las etapas 2, 3 o 4, añade antes a `.env` las variables que falten de `.env.example`; tus datos se conservan. Si vienes de la etapa 1, añade todas las variables nuevas de `.env.example` y ejecuta `docker compose down -v`, que borra los datos locales: RabbitMQ y Oracle necesitan crearse de nuevo.

Registra una orden como `demo-store` y consulta su evento como `operator`:

```powershell
$cfg = Get-Content .env | Where-Object { $_ -match '^\w+=' } | ConvertFrom-StringData
$tokens = 'http://localhost:8180/realms/eirp/protocol/openid-connect/token'
$store = (Invoke-RestMethod $tokens -Method Post -Body @{ grant_type = 'client_credentials'
  client_id = 'demo-store'; client_secret = $cfg.DEMO_CLIENT_SECRET }).access_token
$operator = (Invoke-RestMethod $tokens -Method Post -Body @{ grant_type = 'password'
  client_id = 'eirp-cli'; username = 'operator'; password = $cfg.DEMO_USER_PASSWORD }).access_token

$body = '{"customerId":"CUST-001","lines":[{"sku":"KEYBOARD-01","quantity":2}]}'
$order = Invoke-RestMethod http://localhost:8080/api/v1/orders -Method Post -Body $body `
  -ContentType application/json -Headers @{ Authorization = "Bearer $store"; 'Idempotency-Key' = [guid]::NewGuid() }
Start-Sleep 2
Invoke-RestMethod "http://localhost:8080/api/v1/events/$($order.eventId)" `
  -Headers @{ Authorization = "Bearer $operator" } | ConvertTo-Json -Depth 5
```

Los tokens duran 5 minutos. Los usuarios de ejemplo son `operator`, `viewer`, `auditor` y `maintainer`.

| Servicio | Dirección |
| --- | --- |
| Órdenes | http://localhost:8080/api/v1/orders |
| Eventos | http://localhost:8080/api/v1/events/{eventId} |
| Fallos y reprocesos | http://localhost:8080/api/v1/failures |
| Incidentes | http://localhost:8080/api/v1/incidents |
| Catálogo e impacto | http://localhost:8080/api/v1/catalog/components |
| Auditoría | http://localhost:8080/api/v1/audit |
| Keycloak | http://localhost:8180 |
| Consola de RabbitMQ | http://localhost:15672 |
| Grafana (usuario `admin`) | http://localhost:3000 |

Todas las API entran por el gateway, en el puerto 8080. Para llegar a un servicio directamente, añade el archivo de depuración: `docker compose -f compose.yaml -f compose.debug.yaml up -d`.

Los plazos, límites y tamaños de lote están en [config/](config/). Un servicio los lee al arrancar; los límites por cliente pueden aplicarse sin reiniciar, con `POST /api/v1/config/refresh` y el usuario `maintainer`.

Los puertos solo escuchan en `127.0.0.1`. Keycloak funciona en modo desarrollo, que no es apto para producción.

`docker compose down` detiene el entorno; añade `-v` para borrar también los datos.

## Pruebas

```powershell
.\gradlew unitTest                    # sin Docker
.\gradlew test                        # todas, con Oracle, RabbitMQ y DynamoDB reales
python tests/failure/run.py           # detiene componentes y comprueba el resultado
```

Detén el entorno antes de lanzar las pruebas, con `docker compose stop`: cada grupo levanta su propio Oracle y juntos no caben en la memoria de Docker.

## Memoria

Medido el 30-12-2026. La suma de las filas difiere del total por el redondeo:

| Contenedor | Memoria |
| --- | --- |
| Oracle | 2,2 GB |
| Observabilidad | 0,9 GB |
| Keycloak | 0,6 GB |
| api-gateway | 0,2 GB |
| order-service | 0,3 GB |
| event-processor | 0,3 GB |
| operations-service | 0,3 GB |
| config-server | 0,2 GB |
| DynamoDB Local | 0,1 GB |
| RabbitMQ | 0,1 GB |
| **Total** | **5,2 GB** |

## Documentación

- [Arquitectura](docs/arquitectura.md)
- [Hoja de ruta](docs/hoja-de-ruta.md)
- [Guía de la etapa 1](docs/etapas/01-flujo-de-eventos.md)
- [Guía de la etapa 2](docs/etapas/02-recuperacion.md)
- [Guía de la etapa 3](docs/etapas/03-observabilidad.md)
- [Guía de la etapa 4](docs/etapas/04-entrada-y-resiliencia.md)
- [Guía de la etapa 5](docs/etapas/05-incidentes-y-catalogo.md)
- [Guías de actuación](docs/guias-de-actuacion.md)
- [Demostración](docs/demostracion.md)
- [Especificación de la etapa 1](openspec/changes/archive/2026-12-29-order-event-backbone/)
