## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Condicionan el diseño:

- La orden no viaja de un servicio a otro en una llamada. Pasa por el outbox en Oracle y por RabbitMQ, y la publica un proceso periódico ajeno a la petición. Una instrumentación automática cortaría la traza en ese punto.
- El entorno ocupa 4,1 GB de los 7,6 disponibles.
- Las métricas de los servicios ya existen en `/actuator/prometheus`, protegidas con el permiso `metrics:read`.

Antes de decidir se probó una aplicación mínima con Spring Boot 4.2.1, H2 y RabbitMQ (29-12-2026):

| Comprobación | Resultado |
| --- | --- |
| Traza guardada en una tabla y recuperada al publicar | HTTP, SQL, envío y recepción quedan en una sola traza |
| Logs enviados por OTLP | Llegan con el `trace_id` correcto |
| Métricas de cada cola de RabbitMQ, leídas por el colector | Disponibles |
| Colector detenido | Las peticiones siguen respondiendo 200 en unos 11 ms |
| Memoria de `grafana/otel-lgtm` | 0,41 GB en reposo y 0,55 GB con poca carga |
| Sondeo periódico cada 500 ms | Genera una traza por ejecución: hay que filtrarlo |

## Goals / Non-Goals

**Goals:**

- Que una traza explique dónde esperó una orden, no solo dónde trabajó.
- Que un fallo de la observabilidad no afecte al negocio.

**Non-Goals:**

- Conservar todas las trazas. La fuente de verdad de una orden es Oracle, y la de una decisión, la auditoría.
- Preparar la pila de observabilidad para producción.

## Recorrido

```
order-service    [POST /orders [INSERT orders, outbox]]
                                 └ contexto guardado en outbox_event
                    ... espera en el outbox ...   [publicar]
                                                      └ cabecera traceparent
event-processor         ... espera en la cola ...         [procesar [reserva en Oracle]]
```

Los huecos entre operaciones son las esperas, que ninguna métrica HTTP muestra.

## Decisions

### 1. Micrometer y el starter de Spring Boot, no el agente de Java

`spring-boot-starter-opentelemetry` exporta trazas, métricas y logs por OTLP. `datasource-micrometer` añade las consultas SQL y el *appender* de OpenTelemetry envía los logs.

- **Agente de OpenTelemetry**: instrumenta más bibliotecas sin tocar código, pero no resuelve el outbox, aumenta la memoria y el tiempo de arranque, y oculta lo que el curso quiere enseñar.

### 2. El contexto se guarda con el evento

`outbox_event` gana una columna opcional con el `traceparent` de la petición. Al publicar, el adaptador crea la operación como hija de ese contexto, y RabbitMQ lo transporta en la cabecera estándar de W3C. El contexto se captura y se recupera en los adaptadores: el dominio y los casos de uso no conocen las trazas.

Un contexto ausente o ilegible nunca impide publicar ni procesar. Al ser texto recibido de fuera, se valida su formato y su longitud antes de guardarlo.

### 3. Los reintentos siguen la traza; los reprocesos la enlazan

Los reintentos ocurren en minutos y forman parte de la misma operación. Un reproceso puede llegar días después y responde a otra petición, la del operador. Por eso tiene su propia traza, con un enlace (*span link*) a la del fallo.

`failed_event` guarda el contexto del último fallo y `replay`, el de la petición del operador. Ese primer dato es el que muestra el detalle.

`EventProcessing` captura los errores para decidir si reintenta, así que la operación terminaría como correcta. El adaptador debe marcarla como fallida según la decisión tomada.

### 4. Correlación en las trazas, no en las métricas

`correlationId` y `eventId` se añaden como atributos de las trazas. En las métricas crearían una serie nueva por orden y agotarían la memoria de Prometheus. Las etiquetas de las métricas se limitan a valores de un conjunto pequeño: servicio, ruta, estado, cola y resultado.

### 5. Filtro de ruido

Se descartan las observaciones de tareas programadas, comprobaciones de salud, cadena de seguridad y consultas SQL sin una operación superior. La saturación de Oracle se mide con el grupo de conexiones, que no pasa por ese filtro.

### 6. Histogramas, no percentiles calculados en cada instancia

Cada servicio publica cuántas medidas caen en cada intervalo, y Prometheus calcula el percentil sobre la suma. Un percentil calculado en cada instancia no puede combinarse: el promedio de dos P99 no es el P99 del conjunto.

El resultado es una estimación cuya precisión depende de los intervalos. Se limitan a los valores esperables: de 5 ms a 10 s en HTTP y hasta 10 minutos en la orden completa. Cada intervalo es una serie más.

La duración de la orden completa se mide en `event-processor`, desde `occurredAt` hasta la decisión, y solo cuando la reserva se aplica por primera vez. Compara relojes de dos servicios: en máquinas distintas, un desfase falsearía el resultado.

### 7. Los servicios envían; las colas se leen

Los servicios envían sus métricas al colector cada 10 s. Si Prometheus tuviera que leerlas, necesitaría un token de Keycloak, y una caída de la identidad dejaría sin métricas justo cuando hacen falta. A cambio, un servicio caído no aparece como tal: se detecta porque deja de enviar datos, algo que el panel muestra.

El colector lee las métricas de RabbitMQ por la red interna, con el detalle de cada cola. `/actuator/prometheus` se mantiene sin cambios.

### 8. Un contenedor con toda la pila

`grafana/otel-lgtm` reúne el colector de OpenTelemetry, Prometheus, Tempo, Loki y Grafana.

- **Un contenedor por componente**: más parecido a producción, pero son cinco configuraciones y más memoria para el mismo aprendizaje. Los servicios solo conocen una dirección OTLP, así que cambiarlo no les afecta.

La imagen permite entrar como administrador sin contraseña: se desactiva y se usa `GRAFANA_ADMIN_PASSWORD`. Solo se publica el puerto de Grafana, en `127.0.0.1`. Si agota su memoria, se reinicia solo sin afectar a los servicios. Los datos no tienen volumen propio: se conservan al detener el contenedor y se pierden al recrearlo.

### 9. La telemetría se descarta antes que el negocio

Las trazas y los logs esperan en colas limitadas y se envían en segundo plano. Si el colector no responde, se descarta lo que no cabe. Ningún servicio espera al colector para arrancar ni lo incluye en su comprobación de salud. Los logs siguen saliendo por consola.

### 10. Datos sensibles

Las consultas SQL se registran con sus `?`, sin valores. No se añaden cabeceras HTTP ni cuerpos a las trazas. Una prueba registra valores reconocibles y los busca en todo lo exportado, porque una biblioteca podría incluirlos en una versión futura.

### 11. Muestreo completo

En local se guardan todas las trazas. En producción sería caro: lo adecuado es decidir en el colector, cuando la traza ha terminado, y conservar las lentas y las fallidas. Elegir al principio perdería casi todos los fallos, que son pocos.

### 12. Indicadores que consultan la base de datos

Los eventos pendientes y los fallos abiertos se cuentan en Oracle al publicar las métricas. Con Oracle colgado, esa consulta retendría la publicación de todas las demás. Se espera 2 segundos como máximo; después, el valor se da por desconocido y no se lanza otra consulta hasta que termine la anterior.

## Qué ocurre si un proceso cae

| Caída después de… | Resultado |
| --- | --- |
| Guardar la orden y su evento | El contexto está en la misma transacción: la traza continúa al publicar |
| Publicar y antes de marcarlo | La traza muestra dos publicaciones, que es lo que ocurrió |
| Reservar y antes de medir la duración | Se pierde esa medida; la reserva no |
| Terminar una operación y antes de enviarla | Faltan los últimos segundos de telemetría |

Una traza incompleta no demuestra que una operación no ocurriera.

## Risks / Trade-offs

- [El *appender* de logs se publica como versión alfa] → Versión fijada y uso limitado a un archivo de configuración. Si falla, los logs siguen en consola.
- [Una biblioteca podría empezar a incluir datos sensibles] → Prueba que revisa lo exportado (decisión 10).
- [El texto de un error puede contener datos de negocio] → Los mensajes de error propios no incluyen el identificador del comprador; se revisan los de las bibliotecas en la misma prueba.
- [Medir tiene un coste] → Se compara la latencia con la telemetría activada y desactivada, y se anota en la guía.
- [Las trazas acaban ocupando disco] → Retención limitada a 24 horas.

## Migration Plan

1. Añadir `GRAFANA_ADMIN_PASSWORD` a `.env`.
2. `docker compose up -d --build --wait`. Flyway añade las columnas; no hay que borrar datos.

Las columnas son opcionales, así que la versión anterior de cada servicio funciona con el esquema nuevo. Para volver atrás basta con desplegarla.
