# Hoja de ruta

Cada etapa es un cambio de OpenSpec y termina con algo que funciona, pruebas que provocan sus fallos y una guía de estudio en `docs/etapas/`. No se empieza una etapa hasta archivar la anterior.

| Etapa | Cambio | Qué se construye | Qué se aprende | Demostración |
| --- | --- | --- | --- | --- |
| 1 | `order-event-backbone` | Órdenes, outbox, procesador, reintentos y DLQ | SOLID, hexagonal, concurrencia, transacciones, RabbitMQ, Oracle, DynamoDB | RabbitMQ cae y no se pierde ninguna orden |
| 2 | `recovery-and-replay` | Consulta de la DLQ, reproceso autorizado, auditoría y OAuth2/JWT | Seguridad, auditoría, reproceso seguro | Un evento fallido se recupera sin duplicar la reserva |
| 3 | `observability` | Trazas, métricas P50/P95/P99 y logs correlacionados | OpenTelemetry, percentiles, saturación | Se sigue una orden por HTTP, RabbitMQ y Oracle |
| 4 | `edge-and-resilience` | Gateway, Config Server, circuit breaker y límites de tráfico | Spring Cloud, Resilience4j | Una dependencia lenta no arrastra al resto |
| 5 | `incidents-and-catalog` | Alertas, incidentes, catálogo y dependencias | Modelado de estados, análisis de impacto | Un fallo abre un incidente con su contexto |
| 6 | `operations-console` | Consola Angular y notificaciones con Node.js | Angular, WebSocket, tiempo real | El operador ve el fallo y autoriza el reproceso |
| 7 | `anomaly-detection` | Detección estadística en Python | Series temporales, falsos positivos | Se detecta un aumento de latencia antes que con un umbral fijo |
| 8 | `performance-engineering` | Carga, estrés y resistencia con k6 | Planes de ejecución, índices, memoria de la JVM | Informe con un cuello de botella, su corrección y el antes y después |
| 9 | `kubernetes-and-delivery` | Despliegue en kind, CI/CD y Artifactory | Kubernetes, pipelines, versiones | Un despliegue defectuoso se revierte sin cortar el servicio |
| 10 | `aws-deployment` | Infraestructura en AWS como código | Redes, IAM, costes | El flujo principal funciona en AWS |
| Opcional | `mobile-monitoring` | Aplicación iOS en Swift | Consumo de API, notificaciones | Requiere un Mac |

La etapa 10 genera costes. Antes de crear recursos se prepara una estimación y se pide autorización.

## Cuándo enseñar el proyecto

Al cerrar la etapa 3 ya hay una demostración completa: provocar un fallo, seguirlo en las trazas y recuperarse sin duplicar operaciones. Es un buen punto para publicarlo y empezar a usarlo en entrevistas, sin esperar a la etapa 10.

## Escenarios de fallo y etapa que los cubre

| Escenario | Etapa |
| --- | --- |
| Un microservicio deja de responder | 1 y 4 |
| RabbitMQ acumula mensajes | 1 y 3 |
| Un consumidor recibe dos veces el mismo evento | 1 |
| Se recupera un proceso fallido sin duplicar operaciones | 2 |
| Aumenta la latencia de un servicio | 3 y 7 |
| Oracle ejecuta consultas lentas | 8 |

## Cómo se trabaja cada etapa

1. `/opsx:propose` crea la propuesta, los requisitos, el diseño y las tareas.
2. Se revisan y se aprueban antes de escribir código.
3. `/opsx:apply` implementa las tareas con sus pruebas.
4. Se repasa la guía de la etapa y se responden sus preguntas sin mirar el código.
5. `/opsx:archive` incorpora los requisitos a la especificación principal.
