## Context

El repositorio está vacío; la motivación está en `proposal.md` y el comportamiento exigido, en `specs/`. El diseño está condicionado por dos hechos:

- Docker dispone de unos 7,6 GB. En reposo, Oracle ocupa 1,9 GB; RabbitMQ y DynamoDB Local, unos 0,1 GB cada uno (medido el 29-12-2026).
- Oracle, RabbitMQ y DynamoDB no comparten transacciones. Entre dos escrituras a sistemas distintos el proceso puede caer, y el diseño debe dar un resultado correcto en cada caso.

## Goals / Non-Goals

**Goals:**

- Entrega al menos una vez y efecto único sobre el inventario, sin transacciones distribuidas.
- Que cada garantía pueda comprobarse provocando el fallo correspondiente.

**Non-Goals:**

- Orden global entre eventos: cada orden genera un solo evento, así que no se necesita.
- Alta disponibilidad de la infraestructura local: hay un nodo de cada componente.

## Flujo

```
Cliente ──POST──> order-service ──1 transacción──> Oracle (esquema ORDERS)
                       │                            orders + outbox_event
                       └─ publicador lee outbox ──> RabbitMQ  orders.events
                                                        │
                  retry.5s / retry.30s / retry.120s <──┐│
                       (al vencer, vuelven a la cola)  ││
                                                       │▼
                                               event-processor ──> orders.dlq
                                                  │         │
                         1 transacción            ▼         ▼
                    Oracle (esquema FULFILLMENT)      DynamoDB
                    inventory + processed_event       estado e historial
```

## Decisions

### 1. Dos servicios con esquemas separados en un mismo Oracle

`order-service` y `event-processor` usan usuarios distintos y ninguno accede a las tablas del otro. Así se mantiene la separación con una sola instancia de Oracle. Dos instancias gastarían casi 4 GB sin aportar nada a lo que se quiere demostrar.

### 2. Transactional outbox para publicar

La orden y su evento se guardan en la misma transacción. Un proceso periódico publica los pendientes y los marca cuando RabbitMQ los confirma.

- **Publicar directamente tras guardar la orden**: descartado, porque una caída entre ambos pasos pierde el evento.
- **Captura de cambios (Debezium)**: evita consultar la tabla, pero añade Kafka Connect o un servidor propio y más memoria.

Detalles que condicionan la implementación:

- La selección usa `FOR UPDATE SKIP LOCKED`, de modo que varias instancias se reparten los pendientes. Si una cae, Oracle libera sus bloqueos.
- Oracle no admite `FETCH FIRST` junto a `FOR UPDATE`, y `ROWNUM` se evalúa antes de saltar las filas bloqueadas. El tamaño del lote (50) se limita con `setMaxRows` en JDBC.
- Un evento se considera entregado solo con *publisher confirm* positivo y sin devolución por `mandatory`. RabbitMQ confirma también los mensajes que no puede encaminar, así que el *confirm* por sí solo no basta.

### 3. Idempotencia de la petición con restricción única

`orders.idempotency_key` es única y se guarda junto a un hash SHA-256 del contenido normalizado. Si la inserción choca, el servicio lee la orden existente en una transacción nueva y compara el hash: si coincide, repite la respuesta; si no, devuelve 422. Consultar primero e insertar después dejaría una ventana entre peticiones simultáneas.

Mientras no haya autenticación, la clave es global. Cuando exista, pasará a ser única por cliente.

### 4. El efecto único se decide en Oracle, no en DynamoDB

La transacción inserta primero `processed_event(event_id)` y después descuenta el inventario. Ambas cosas se confirman juntas. Si el evento llega otra vez, la clave primaria lo rechaza; si llega en paralelo, Oracle hace esperar a la segunda inserción hasta que termine la primera.

Registrar los duplicados en DynamoDB parece natural por su rapidez, pero no es correcto: una caída entre DynamoDB y Oracle dejaría un evento marcado como procesado sin reserva, o una reserva sin marca. DynamoDB guarda solo el estado consultable, que puede reconstruirse.

Antes de decidir, la transacción bloquea las existencias con `SELECT ... FOR UPDATE`, SKU por SKU y siempre en el mismo orden, lo que evita interbloqueos. Con esos datos el dominio decide si la orden cabe completa. Un `UPDATE` condicionado a tener existencias sería más corto, pero dejaría la regla dentro del SQL y obligaría a deshacer las líneas ya descontadas al rechazar.

### 5. Reintentos con colas de espera

Cada nivel de espera (5 s, 30 s y 120 s) tiene su cola con TTL, que al vencer devuelve el mensaje a la cola principal. El número de intento viaja en una cabecera.

- **Esperar dentro del consumidor**: bloquea un hilo y retrasa a los demás eventos.
- **Una sola cola con TTL por mensaje**: RabbitMQ solo hace vencer el mensaje que está al frente, así que uno de 120 s retrasaría a uno de 5 s.
- **Plugin de mensajes diferidos**: añade una dependencia que no todos los servicios gestionados ofrecen.

La cola principal es de tipo *quorum* con `x-delivery-limit` de 5. Protege del mensaje que tumba al proceso antes de que este pueda contar el intento.

Todas las colas que apartan mensajes son *quorum* con `x-dead-letter-strategy: at-least-once`. Con la estrategia por defecto, un mensaje podría perderse al pasar de una cola a otra.

### 6. Tres clases de fallo

| Clase | Ejemplo | Tratamiento |
| --- | --- | --- |
| Rechazo de negocio | Sin existencias | `REJECTED`, sin reintento |
| Transitorio | Oracle no responde | Hasta 3 reintentos y después DLQ |
| Contrato | JSON ilegible, versión desconocida | DLQ directa |

Una causa desconocida se trata como transitoria. Un fallo de DynamoDB no consume intentos: el mensaje pasa a `retry.30s` con el mismo contador, porque la reserva ya puede estar hecha y solo falta registrar el estado.

### 7. Qué ocurre si el procesador cae

El orden es siempre: transacción en Oracle, estado en DynamoDB, publicación en reintento o DLQ si corresponde, y confirmación del mensaje.

| Caída después de… | Resultado al reentregar |
| --- | --- |
| Recibir el mensaje | Se procesa con normalidad |
| Confirmar en Oracle | Se detecta el duplicado y se completa el estado |
| Escribir en DynamoDB | Se detecta el duplicado y se repite la misma escritura |
| Publicar en reintento o DLQ | Queda una copia adicional; no produce un segundo efecto |

Los cambios de estado en DynamoDB usan una clave determinista (evento, intento, estado) y escritura condicional. `PROCESSED` y `REJECTED` son definitivos: ningún estado posterior los reemplaza.

### 8. Contrato explícito entre servicios

`contracts/order-accepted.v1.schema.json` define el evento: `eventId`, `eventType`, `schemaVersion`, `occurredAt`, `correlationId` y `data`. Cada servicio tiene sus propias clases y ambos prueban contra el mismo esquema. Una librería Java compartida obligaría a desplegarlos a la vez.

### 9. Arquitectura hexagonal verificada

Cada servicio se organiza en `domain`, `application` y `adapter`. Una prueba con ArchUnit falla si el dominio importa Spring, JDBC o RabbitMQ.

### 10. Versiones

Java 21, Spring Boot 4.2.1, Gradle 9.9.4 y Testcontainers 2.0.5. Spring Cloud no interviene hasta la etapa del gateway. Gradle no está instalado en el equipo: el wrapper se generó una vez con la distribución oficial, comprobando su suma SHA-256.

## Risks / Trade-offs

- [La consulta periódica del outbox añade latencia y carga] → Intervalo de 500 ms configurable; se medirá en la etapa de rendimiento.
- [`outbox_event` y `processed_event` crecen sin límite] → Aceptado en esta etapa. Purgar `processed_event` exige conservarlo más tiempo del que un mensaje pueda tardar en reaparecer, incluida la DLQ, y eso se define con el reprocesamiento.
- [Si actúa `x-delivery-limit`, RabbitMQ mueve el mensaje a la DLQ sin que el estado pase a `DEAD_LETTERED`] → El mensaje no se pierde. La etapa 2 consumirá la DLQ y completará el estado.
- [Las pruebas con Oracle son lentas; arrancó en 44 s] → Un contenedor compartido por módulo; el dominio se prueba sin contenedores.
- [Las API no tienen autenticación] → Puertos publicados solo en `127.0.0.1` hasta la etapa 2.

## Migration Plan

No hay sistema previo. Los esquemas se crean con Flyway al arrancar cada servicio, y `docker compose down -v` devuelve el entorno a cero.
