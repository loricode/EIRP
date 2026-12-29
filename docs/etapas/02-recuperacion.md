# Etapa 2: recuperar un fallo sin causar otro

Al terminar esta guía deberías poder explicar cómo se reprocesa un evento fallido sin duplicar su efecto, quién puede hacerlo y cómo se demuestra después.

## El problema

La etapa 1 aparta en la DLQ los eventos que no puede procesar. Sacarlos de ahí a mano plantea tres preguntas:

- **¿Es seguro repetirlo?** Quizá el evento ya se aplicó antes de fallar.
- **¿Quién lo decidió?** Reprocesar mueve inventario real.
- **¿Funcionó?** Publicar un mensaje no significa que se haya procesado.

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Ciclo de vida explícito | El dominio decide qué cambios de estado son válidos | [Failure](../../services/operations-service/src/main/java/com/eirp/operations/domain/Failure.java) |
| Número de reproceso | Distingue un fallo nuevo de una copia tardía del anterior | [FailureIntake](../../services/operations-service/src/main/java/com/eirp/operations/application/FailureIntake.java) |
| Bloqueo en orden | Dos operadores con los mismos fallos no se bloquean entre sí | [FailureDecisions](../../services/operations-service/src/main/java/com/eirp/operations/application/FailureDecisions.java) |
| La tabla como outbox | Un reproceso aceptado se publica aunque el servicio caiga | [ReplayRelay](../../services/operations-service/src/main/java/com/eirp/operations/application/ReplayRelay.java) |
| Consulta entre servicios | Credenciales propias, sin transacción abierta durante la llamada | [ReplayTracking](../../services/operations-service/src/main/java/com/eirp/operations/application/ReplayTracking.java) |
| Paginación por cursor | Los fallos nuevos no desplazan las páginas | [Pages](../../services/operations-service/src/main/java/com/eirp/operations/adapter/persistence/Pages.java) |
| Mínimo privilegio | El servicio no puede alterar su propia auditoría | [Migración](../../services/operations-service/src/main/resources/db/migration/V1__failures_and_audit.sql) |
| Validación local de tokens | Firma, emisor, caducidad y audiencia, sin llamar a Keycloak en cada petición | [SecurityConfiguration](../../services/operations-service/src/main/java/com/eirp/operations/adapter/web/SecurityConfiguration.java) |

## Lo que enseñaron las pruebas

Tres supuestos razonables sobre RabbitMQ 4.4 resultaron falsos al medirlos:

1. **«Una cola duradera no pierde mensajes.»** Una cola *quorum* borra un mensaje tras 21 entregas sin confirmar, salvo que se indique `x-delivery-limit: -1`. La DLQ de la etapa 1 tenía ese defecto.
2. **«Devolver un mensaje cuenta como entrega fallida.»** Cuenta con `basic.reject` y cuando muere el consumidor, pero no con `basic.nack`. El procesador usaba `nack`, y un mensaje intratable habría girado sin fin.
3. **«El healthcheck solo observa.»** Ejecutado como root demasiado pronto, crea la cookie de Erlang con otro dueño e impide arrancar al servidor.

El segundo apareció porque falló una prueba nueva. La prueba de la DLQ, en cambio, pasaba sin demostrar nada, porque también usaba `nack`.

## Recorrido recomendado

1. Lee `Failure` y dibuja su diagrama de estados sin mirar el del [diseño](../../openspec/changes/archive/2026-12-29-recovery-and-replay/design.md).
2. Sigue un reproceso: `FailureController`, `FailureDecisions`, `ReplayRelay`, `ReplayTracking`.
3. Ejecuta `python tests/failure/run.py operations` y observa cuántos reprocesos quedan sin cerrar tras cada caída.
4. Pide un token de `viewer` y otro de `operator`, y compara sus permisos.

## Ejercicios

Haz cada cambio, ejecuta la prueba indicada, explica el resultado y revierte.

1. En `Failure.isReopenedBy`, elimina la comparación del número de reproceso. Prueba: `FailureTest`.
2. En `FailureDecisions.requestReplays`, quita `@Transactional`. Prueba: `appliesNoDecisionWithoutItsAuditEntry`.
3. En la migración, concede también `DELETE` sobre `audit_entry`. Prueba: `theApplicationCannotAlterTheAudit`.
4. En `SecurityConfiguration`, elimina la validación de la audiencia. Prueba: `appliesThePermissionsOfEachRole`.

## Preguntas de entrevista

<details><summary>¿Cómo sabes que reprocesar es seguro?</summary>

El procesador guarda cada evento aplicado en la misma transacción que su efecto. Si el evento ya se aplicó, la clave primaria lo detecta y se devuelve el resultado original. Por eso el operador no necesita averiguarlo antes.
</details>

<details><summary>¿Para qué sirve el número de reproceso si el efecto ya es único?</summary>

Para el estado del fallo, no para el inventario. Sin él, una copia tardía del primer fallo reabriría un evento que ya se resolvió.
</details>

<details><summary>¿Por qué el mensaje no se publica otra vez en el exchange?</summary>

El exchange lo entregaría a todos los consumidores, también a los que lo procesaron bien. Solo debe repetirlo el que falló.
</details>

<details><summary>¿Por qué el servicio no usa el token del operador para consultar al procesador?</summary>

La consulta ocurre después, cuando ese token puede haber caducado. Además, es el servicio quien pregunta, y así queda claro quién hizo cada llamada.
</details>

<details><summary>¿Qué pasa si Keycloak se cae?</summary>

Los tokens vigentes siguen valiendo, porque cada servicio tiene las claves públicas en memoria. No se pueden emitir tokens nuevos. A cambio, un permiso retirado sigue activo hasta que caduque el token, como máximo 5 minutos.
</details>

<details><summary>¿Es realmente inalterable la auditoría?</summary>

Frente a la aplicación, sí: sus credenciales no tienen permiso para modificarla. Frente a un administrador de la base de datos, no. Para eso existen las tablas inmutables de Oracle o el envío de los registros a un sistema externo.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- Tras cinco caídas seguidas del procesador pueden apartarse también eventos sanos que tenía reservados.
- El resultado se averigua preguntando al procesador cada segundo, no por un aviso.
- Un solo operador puede reprocesar 100 fallos sin una segunda aprobación.
- Las tablas de eventos procesados y de fallos aún no se purgan.
</details>

## Qué prueba cubre cada escenario

Las pruebas sin otra indicación están en `OperationsIntegrationTest`. Los escenarios de fallo están en `tests/failure/run.py`.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Registro y consulta de fallos** | |
| Evento agotado; detalle | `turnsADeadLetterIntoAFailure`, `replaysTheOriginalMessageUntilItIsResolved` |
| Copia repetida | `ignoresCopiesOfAKnownFailure` |
| Mensaje ilegible | `keepsUnreadableMessagesByteByByte` |
| Base de datos no disponible | `keepsTheMessageUntilTheDatabaseRecovers` y escenario `oracle` |
| Listado filtrado; llegan fallos mientras se recorre la lista | `pagesAreStableWhileNewFailuresArrive` |
| **Reproceso y descarte** | |
| Fallo recuperado | `replaysTheOriginalMessageUntilItIsResolved` y escenario `oracle` |
| El evento ya se había aplicado | Escenario `applied` |
| Vuelve a fallar | `reopensTheSameFailureWhenTheReplayFails` |
| Dos operadores a la vez | `acceptsOneOfTwoSimultaneousReplays` |
| Petición con fallos no reprocesables | `replaysWhatItCanAndExplainsTheRest` |
| Motivo ausente | `rejectsReplaysWithoutReasonOrOutsideTheLimits` |
| Mensajería caída | `keepsAcceptedReplaysPendingWhenTheyCannotBePublished` |
| Procesador caído | `waitsForTheProcessorToComeBack` y escenario `operations` |
| Descarte; estado incompatible | `discardsForGood` |
| **Auditoría** | |
| Reproceso aceptado; consulta por fallo | `auditsEveryDecision` |
| Fallo al guardar el registro | `appliesNoDecisionWithoutItsAuditEntry` |
| Intento de alteración | `theApplicationCannotAlterTheAudit` |
| **Acceso** | |
| Sin token o con uno inválido; permiso insuficiente; funciones separadas; salud | `appliesThePermissionsOfEachRole`, `requiresAValidTokenWithPermission` en los otros dos servicios y escenario `access` |
| Servidor de identidad caído | Escenario `keycloak` |
| **Órdenes** (`OrderIntakeTest`) | |
| Dos clientes con la misma clave; orden de otro cliente | `separatesTheKeysAndOrdersOfEachClient` y escenario `access` |
| **Procesamiento** (`EventProcessorIntegrationTest`) | |
| Evento que tumba al procesador | `quarantinesAnEventThatNeverFinishes` |
| Consumidor de la DLQ con problemas | `keepsDeadLettersHoweverManyTimesTheyAreReturned` |
| Evento reprocesado | `keepsTheHistoryOfEveryReplay` |
