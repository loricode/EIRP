## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Condicionan el diseño:

- `processed_event` ya impide aplicar dos veces un evento, así que publicar una copia de más es inofensivo. Todo el diseño se apoya en ello.
- El entorno ocupa 3,1 GB. Keycloak añade 0,75 GB en modo desarrollo (medido el 29-12-2026) y `operations-service`, unos 0,3 GB. Total estimado: 4,2 de los 7,6 GB disponibles.
- Una cola *quorum* de RabbitMQ 4.4 sin `x-delivery-limit` borra un mensaje tras 21 entregas sin confirmar. Con `-1` lo conserva; comprobado con 30 entregas.

## Goals / Non-Goals

**Goals:**

- Que ningún fallo intermedio pierda un mensaje, un reproceso aceptado ni un registro de auditoría.
- Que cada servicio valide los tokens por sí mismo, sin depender de un gateway.

**Non-Goals:**

- Proteger la auditoría frente a un administrador de la base de datos.
- Configurar Keycloak para producción.

## Ciclo de vida de un fallo

```
          DLQ                 operador               publicador
 (nuevo) ─────> OPEN ───────────────> REPLAY_REQUESTED ─────> REPLAYING
                 │ ▲                                              │ │
        descarte │ └───────────── vuelve a la DLQ ────────────────┘ │
                 ▼                                                  ▼
             DISCARDED                         PROCESSED o REJECTED: RESOLVED
```

## Decisions

### 1. Un fallo por evento y un número de reproceso

El fallo se identifica por su `eventId`; si no puede leerse, por el SHA-256 del mensaje. Cada reproceso aumenta un contador que viaja en la cabecera `x-eirp-replay` y vuelve con el mensaje si este falla otra vez. Al recibir un mensaje de la DLQ con el número *n*:

| Situación | Acción |
| --- | --- |
| El fallo no existe | Se crea en `OPEN` |
| *n* es el reproceso actual y está en curso | Vuelve a `OPEN` con el motivo nuevo |
| Cualquier otro caso | Es una copia: se confirma y se ignora |

Sin ese número, una copia tardía del primer fallo reabriría un evento ya resuelto.

### 2. La DLQ se vacía hacia Oracle

`operations-service` confirma cada mensaje después de guardarlo. Consultar directamente la cola no permite buscar, paginar ni registrar decisiones.

La DLQ usa `x-delivery-limit: -1`. Si Oracle no responde, el consumidor espera antes de devolver el mensaje, para no entrar en un bucle rápido.

### 3. El reproceso se guarda antes de publicarse

La petición cambia el estado a `REPLAY_REQUESTED` y escribe la auditoría en una transacción. Un publicador lee esas filas con `SKIP LOCKED`, publica con confirmación y las pasa a `REPLAYING`. Es el mismo principio del outbox de la etapa 1, con la propia tabla de fallos como cola.

Si el proceso cae entre publicar y guardar, publica otra copia con el mismo número, y el procesador descarta el efecto repetido.

Antes de decidir, la transacción bloquea cada fallo con `SELECT ... FOR UPDATE`, siempre en el mismo orden, y el dominio comprueba si el cambio es válido. De dos operadores simultáneos, el segundo espera y encuentra el fallo ya en `REPLAY_REQUESTED`.

### 4. El mensaje vuelve a la cola del procesador, no al exchange

Publicar en `orders.events` haría que todos los consumidores futuros recibieran otra vez un evento que solo falló en uno. El mensaje se envía a `order-events.process` con el contador de intentos a cero.

### 5. El resultado se consulta al procesador

Un proceso periódico pregunta a `GET /api/v1/events/{eventId}` por los fallos en `REPLAYING`. Con `PROCESSED` o `REJECTED`, el fallo pasa a `RESOLVED`; si vuelve a fallar, lo avisa la DLQ.

- **Que el procesador publique un evento de resultado**: evita la consulta, pero exige un outbox también en el procesador. Se reconsiderará cuando haya otro interesado en ese evento.
- **Leer DynamoDB directamente**: rompe la regla de que cada servicio es dueño de sus datos.

`operations-service` se identifica con sus propias credenciales (*client credentials*), no con el token del operador, que puede haber caducado cuando termine el reproceso.

### 6. Eventos que tumban al procesador

En la etapa 1, si un evento agotaba las 5 entregas, RabbitMQ lo movía a la DLQ y su estado no se actualizaba. Ahora el procesador lee `x-delivery-count` antes de trabajar: en la última entrega permitida no procesa el evento, sino que registra `DEAD_LETTERED` y lo aparta él mismo. El límite de RabbitMQ queda como última protección.

El contador de RabbitMQ aumenta en todos los mensajes que el procesador tenía reservados al caer, no solo en el culpable. Tras cinco caídas seguidas pueden apartarse también eventos sanos; el operador puede reprocesarlos sin riesgo.

### 7. Historial con reprocesos

El número de reproceso forma parte de la clave de cada entrada del historial, y el orden entre estados pasa a ser (reproceso, intento). Sin este cambio, el primer intento de un reproceso parecería más antiguo que el cuarto del original y se ignoraría.

### 8. Auditoría con dos usuarios de Oracle

`OPERATIONS_OWNER` es dueño de las tablas y ejecuta las migraciones. `OPERATIONS_APP`, con el que funciona el servicio, tiene solo `INSERT` y `SELECT` sobre `audit_entry`.

- **Trigger que impida cambios**: el dueño de la tabla podría desactivarlo, y la aplicación sería la dueña.
- **Tablas inmutables de Oracle**: más fuertes, pero su retención mínima impide limpiar los datos de prueba. Son la opción para producción.

### 9. Keycloak y validación local de tokens

Cada servicio valida firma, emisor, caducidad y audiencia (`eirp-api`) con las claves públicas de Keycloak. Las guarda en memoria y, si Keycloak no responde, sigue usándolas hasta una hora. Una clave retirada durante una caída seguiría aceptándose ese tiempo como máximo. A cambio, un permiso retirado sigue vigente hasta que caduque el token: 5 minutos.

Keycloak se publica en `localhost:8180`, pero los contenedores lo alcanzan como `keycloak:8080`. El emisor se fija con `KC_HOSTNAME` y las claves se leen por la dirección interna.

Los usuarios de ejemplo (operador, lector y auditor) y los clientes se importan desde un archivo del repositorio, con las contraseñas tomadas de `.env`. Para obtener tokens desde la terminal, un cliente exclusivo del entorno local admite usuario y contraseña. Es una práctica desaconsejada que se eliminará en la etapa 6, cuando la consola use *Authorization Code* con PKCE.

### 10. Idempotencia por cliente

La restricción única pasa a ser (`client_id`, `idempotency_key`), con el cliente tomado del token. Las órdenes de otro cliente responden 404, para no revelar que existen.

### 11. Configuración de seguridad en cada servicio

Los tres servicios repiten una configuración pequeña de seguridad. Una librería común ahorraría unas líneas, pero acoplaría sus despliegues. Se revisará si esa parte crece.

## Qué ocurre si `operations-service` cae

| Caída después de… | Resultado al volver |
| --- | --- |
| Recibir de la DLQ | El mensaje se entrega de nuevo |
| Guardar el fallo | La copia se reconoce y se confirma |
| Aceptar el reproceso | El publicador lo encuentra pendiente |
| Publicarlo | Se publica otra copia, sin segundo efecto |
| Resolverse el evento | La siguiente consulta lo detecta |

## Risks / Trade-offs

- [Un reproceso masivo sobre una causa sin corregir devuelve todo a la DLQ] → Límite de 100 por petición; el motivo nuevo queda visible en cada fallo.
- [Un evento que incumple el contrato volverá a fallar si se reprocesa] → Se permite, porque es lo correcto después de desplegar una versión que lo admita.
- [`processed_event` no puede purgarse mientras un evento sea reprocesable] → Sin purga en esta etapa. Cuando exista, deberá respetar los fallos sin cerrar.
- [Un fallo podría quedar en `REPLAYING` si alguien borra la cola a mano] → Métrica con la antigüedad del reproceso más antiguo.
- [Keycloak tarda unos 25 s en arrancar] → Las pruebas de cada servicio firman sus propios tokens; solo las de extremo a extremo usan Keycloak.

## Migration Plan

1. `docker compose down -v`, porque RabbitMQ no permite cambiar los argumentos de una cola existente y Oracle crea los usuarios solo en su primer arranque.
2. Añadir a `.env` las variables nuevas de `.env.example`.
3. `docker compose up -d --build --wait`.

En un entorno con datos reales, la DLQ nueva se crearía con otro nombre y la anterior se vaciaría hacia ella. Para volver atrás se recrea el entorno desde `main`.
