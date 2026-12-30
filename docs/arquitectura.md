# Arquitectura de EIRP

EIRP observa, diagnostica y recupera flujos entre servicios distribuidos. Para demostrarlo incluye un flujo de negocio simulado (recepción de órdenes y reserva de inventario) sobre el que se provocan fallos reales.

El sistema tiene dos partes:

- **Flujo observado**: los servicios de órdenes. Representan los sistemas de una empresa.
- **Plataforma**: lo que detecta los fallos, los convierte en incidentes y permite recuperarse.

## Vista general

```mermaid
flowchart LR
  C[Cliente] --> G[API Gateway]
  U[Operador] --> W[web-console]
  W --> G

  subgraph Flujo observado
    O[order-service]
    Q[[RabbitMQ]]
    P[event-processor]
  end

  subgraph Plataforma
    S[operations-service]
    A[anomaly-service]
    T[(Métricas, trazas y logs)]
  end

  G --> O
  G --> S
  G --> P
  K[config-server] -. valores al arrancar .-> G
  O --> Q --> P
  Q -- DLQ --> S
  S -- reproceso autorizado --> Q
  O -. OpenTelemetry .-> T
  P -. OpenTelemetry .-> T
  T --> A --> S
  S -. avisos .-> Q
  Q -. avisos .-> W
  O --> DB[(Oracle)]
  P --> DB
  S --> DB
  P --> D[(DynamoDB)]
```

## Componentes

| Componente | Tecnología | Responsabilidad | Etapa |
| --- | --- | --- | --- |
| `order-service` | Java, Spring Boot | Recibir órdenes y publicar sus eventos | 1 |
| `event-processor` | Java, Spring Boot | Procesar eventos, reintentar y apartar fallos | 1 |
| `operations-service` | Java, Spring Boot | DLQ, reproceso, auditoría, incidentes y catálogo de servicios | 2 |
| `keycloak` | Keycloak | Identidad de personas y sistemas, y emisión de tokens | 2 |
| Observabilidad | OpenTelemetry, Grafana | Métricas, trazas y logs | 3 |
| `api-gateway` | Spring Cloud Gateway | Entrada única, seguridad y límites de tráfico | 4 |
| `config-server` | Spring Cloud Config | Configuración centralizada | 4 |
| `web-console` | Angular y Node.js | Consola del operador, sus sesiones y los avisos en directo | 6 |
| `anomaly-service` | Python | Detección estadística de anomalías | 7 |

## Dónde vive cada dato

| Dato | Almacén | Motivo |
| --- | --- | --- |
| Órdenes, inventario, fallos, incidentes y auditoría | Oracle | Requieren transacciones y consultas relacionales |
| Eventos ya procesados | Oracle | Deben confirmarse junto con su efecto sobre el inventario |
| Estado e historial de eventos | DynamoDB | Acceso por clave y muchas escrituras; puede reconstruirse |
| Sesiones de la consola | Memoria de `web-console` | Si se pierden, basta con volver a entrar |

## Seguridad

El gateway es la única entrada a las API y rechaza pronto los tokens inválidos, pero no sustituye a nadie: cada servicio valida el token por sí mismo y aplica sus permisos. Las personas y los sistemas tienen identidades distintas, y `operations-service` usa la suya para consultar al procesador.

La consola guarda los tokens en su servidor y el navegador solo recibe una cookie que el código de la página no puede leer. Ningún programa de EIRP recibe la contraseña de una persona: siempre se escribe en la página de Keycloak, también al pedir un token desde la terminal.

En Oracle, cada servicio tiene su propio usuario. El de `operations-service` no es dueño de sus tablas: puede añadir registros de auditoría, pero no modificarlos ni borrarlos.

## Cambios respecto a la propuesta inicial

1. **Un `operations-service` en lugar de Monitoring, Incident y Recovery por separado.** Comparten datos y usuarios, y separarlos añadiría llamadas de red y memoria sin una razón de negocio. Internamente se divide en módulos, de modo que se pueda extraer uno si hiciera falta.
2. **Sin Eureka.** Docker Compose y Kubernetes ya resuelven los servicios por nombre. El módulo de registro se mantiene como catálogo: servicios, versiones, dependencias y salud.
3. **Sin LocalStack.** Desde marzo de 2026 exige cuenta y token. DynamoDB Local cubre lo necesario.
4. **Artifactory no se ejecuta de forma permanente.** Se practica en la etapa 9, sin el resto del entorno en marcha.
5. **Sin `notification-service` aparte.** Los avisos necesitan la misma sesión que la consola, así que el mismo servidor de Node.js entrega ambos.
6. **Swift es opcional.** Compilar una aplicación iOS requiere macOS con Xcode, y el equipo de desarrollo usa Windows.

## Observabilidad

Los servicios envían trazas, métricas y logs por OTLP al contenedor `observability`, que reúne el colector de OpenTelemetry, Prometheus, Tempo, Loki y Grafana. Ningún servicio depende de él: si cae, la telemetría se descarta y las órdenes siguen procesándose.

El contexto de cada traza se guarda en Oracle junto al evento o al reproceso, y viaja por RabbitMQ en la cabecera `traceparent`.

## Protección ante fallos

El gateway limita las peticiones de cada cliente y, para cada servicio de destino, las llamadas simultáneas y el tiempo de espera. Un disyuntor por destino deja de llamar al que falla. Ningún otro componente reintenta por el cliente: solo él conoce su clave de idempotencia.

Los plazos están encadenados: dentro de los servicios, cada espera termina antes de que el gateway abandone, a los 8 segundos.

`config-server` entrega los valores de `config/`. Es opcional: si no responde, cada servicio arranca con los que incluye su versión, y el panel lo indica.

## Alertas, incidentes y catálogo

`operations-service` comprueba cada 10 segundos si responde cada componente y lo publica como métrica. Grafana evalúa las reglas de `infra/observability/alerts.yaml` y entrega las alertas activas, que `operations-service` agrupa en un incidente por componente.

Una alerta termina cuando deja de repetirse, siempre que siga llegando una señal que está siempre activa. Si falta esa señal, no se sabe nada, y eso también abre un incidente. Las alertas se entregan con una contraseña propia, no con un token, para que lleguen aunque Keycloak esté caído.

El catálogo es el archivo `catalog/components.yaml`: responsable, guía de actuación y dependencias de cada componente. Con él se calcula a quién afecta una caída.

Dentro de `operations-service`, los incidentes usan el catálogo y los fallos, y nunca al revés. Una prueba lo comprueba.

## Consola y avisos

`web-console` entrega la aplicación Angular, inicia la sesión en Keycloak y reenvía al gateway una lista cerrada de operaciones con el token de cada persona.

Cuando cambia un incidente, un fallo o la salud de un componente, `operations-service` publica un aviso por RabbitMQ después de confirmar el cambio. La consola lo entrega por WebSocket a quien puede consultarlo. El aviso dice qué ha cambiado, no sus datos: cada pantalla los pide a la API.

Los avisos pueden perderse sin consecuencias. Las pantallas consultan de todos modos cada 60 segundos, o cada 10 si los avisos no funcionan.

## Límite de memoria

Docker dispone de unos 7,6 GB y el entorno completo ocupa unos 5,2 GB; el desglose está en el [README](../README.md#memoria). El entorno se divide en perfiles de Compose cuando una etapa no necesite todos los componentes. Los contenedores de otros proyectos deben estar detenidos.

## Decisiones detalladas

Las decisiones de cada etapa, con sus alternativas, están en el `design.md` de su cambio dentro de `openspec/changes/`. Las archivadas son [operations-console](../openspec/changes/archive/2026-12-30-operations-console/design.md), [incidents-and-catalog](../openspec/changes/archive/2026-12-30-incidents-and-catalog/design.md), [edge-and-resilience](../openspec/changes/archive/2026-12-29-edge-and-resilience/design.md), [observability](../openspec/changes/archive/2026-12-29-observability/design.md), [recovery-and-replay](../openspec/changes/archive/2026-12-29-recovery-and-replay/design.md) y [order-event-backbone](../openspec/changes/archive/2026-12-29-order-event-backbone/design.md).
