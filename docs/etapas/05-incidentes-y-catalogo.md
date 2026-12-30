# Etapa 5: que el sistema avise y recuerde

Al terminar esta guía deberías poder explicar la diferencia entre una alerta y un incidente, por qué no basta con esperar el aviso de que un problema terminó, y quién vigila a quien vigila.

## El problema

Un panel solo sirve si alguien lo mira. Y cuando alguien ve un problema, le faltan respuestas: a qué más afecta, si otra persona ya lo atiende y qué pasó la última vez.

Una **alerta** es un hecho que se mide: «order-service no responde». Un **incidente** es una historia: empezó a tal hora, lo atendió Olga, volvió a ocurrir una vez y la causa fue un disco lleno. Varias alertas pueden contar la misma historia.

## Recorrido de una alerta

```mermaid
flowchart LR
  M[operations-service comprueba<br/>la salud cada 10 s] --> P[(Prometheus)]
  S[Errores, disyuntores,<br/>outbox y colas] --> P
  P --> R[Reglas de Grafana]
  R -- cada minuto mientras dure --> I[Recepción de alertas]
  I --> O[(Un incidente<br/>por componente)]
```

Grafana decide **si** algo va mal. `operations-service` decide **qué incidente es**.

## Estados

```mermaid
stateDiagram-v2
  [*] --> OPEN: primera alerta
  OPEN --> ACKNOWLEDGED: alguien se hace cargo
  OPEN --> RECOVERED: terminan sus alertas
  ACKNOWLEDGED --> RECOVERED: terminan sus alertas
  RECOVERED --> OPEN: recaída sin responsable
  RECOVERED --> ACKNOWLEDGED: recaída con responsable
  RECOVERED --> CLOSED: se anota la causa, o nadie lo atendió en 30 min
```

`RECOVERED` y `CLOSED` parecen lo mismo y no lo son: que no haya síntomas no significa que se sepa la causa.

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Máquina de estados | Cada cambio devuelve un incidente nuevo o se rechaza | [Incident](../../services/operations-service/src/main/java/com/eirp/operations/incident/domain/Incident.java) |
| Recepción repetible | El mismo aviso dos veces no cambia nada | [AlertIntake](../../services/operations-service/src/main/java/com/eirp/operations/incident/application/AlertIntake.java) |
| Unicidad en la base de datos | Un índice sobre una expresión, que ignora los cerrados | [V3__incidents.sql](../../services/operations-service/src/main/resources/db/migration/V3__incidents.sql) |
| Señal de vigilancia | Sin ella, el silencio no significa nada | [AlertChannel](../../services/operations-service/src/main/java/com/eirp/operations/incident/domain/AlertChannel.java) |
| Análisis de impacto | Recorrer un grafo distinguiendo lo imprescindible | [Catalog](../../services/operations-service/src/main/java/com/eirp/operations/catalog/domain/Catalog.java) |
| Comprobaciones independientes | Uno colgado no retrasa a los demás | [HealthMonitor](../../services/operations-service/src/main/java/com/eirp/operations/catalog/application/HealthMonitor.java) |
| Alertas como código | Reglas revisadas y probadas como lo demás | [alerts.yaml](../../infra/observability/alerts.yaml) |

## Las tres decisiones que más se discuten

**El estado depende de las repeticiones, no de los avisos.** Un «ya terminó» puede perderse. Por eso Grafana repite cada alerta activa y, si una lleva 3 minutos sin repetirse, se da por terminada. Pero eso solo vale si las alertas funcionan. Una regla que está siempre activa, `Watchdog`, lo demuestra: si ella tampoco llega, no se toca ningún incidente y se abre uno sobre `observability`.

**Las alertas duran un minuto más que el problema.** Los incidentes se guardan en Oracle. Si Oracle cae, su propia alerta no puede guardarse, y al volver ya habría desaparecido. Se midió: se perdía sin rastro. Con ese minuto extra, Grafana aún la está enviando cuando Oracle vuelve. A cambio, la recuperación se anota alrededor de un minuto tarde.

**Las alertas no usan un token.** Con Keycloak caído, a los pocos minutos no se podría entregar ninguna, incluida la que avisa de que Keycloak está caído. Un sistema de alarma no debe depender de lo que vigila.

## Medidas

Una ejecución de `tests/failure/run.py` en un equipo de 16 GB:

| Desde | Hasta | Tiempo |
| --- | --- | --- |
| Evento en la DLQ | Incidente abierto | 9 s |
| `order-service` deja de responder | Caído en el catálogo | 3 s |
| `order-service` deja de responder | Incidente abierto | 36 s |
| Se resuelve el fallo pendiente | Incidente recuperado | 74 s |
| Oracle vuelve tras 2 minutos colgado | Su incidente queda registrado | 6 s |
| Cae la observabilidad | Incidente sobre ella | 2 min 15 s |
| `operations-service` vuelve y el aviso de final se había perdido | Incidente recuperado | 4 min |

El primero es más rápido porque su regla no espera: un fallo pendiente ya es un hecho, mientras que un componente que no responde podría estar reiniciándose.

## Lo que enseñaron las pruebas

1. **Una alerta podía perderse sin rastro.** Se descubrió con un Grafana temporal antes de escribir el diseño, y de ahí sale el minuto adicional.
2. **«Sin datos» no es «todo va bien».** Una regla que filtra (`tráfico > 20`) deja de devolver datos cuando cesa el tráfico, y su alerta quedaría activa para siempre. La regla de errores devuelve 0 en ese caso.
3. **Arrancar no es estar caído.** Al levantar todo a la vez, unos componentes responden antes que otros. Hasta que uno contesta por primera vez, y durante 45 s, su salud es desconocida.
4. **Si el portátil se suspende, se abre un incidente.** Al despertar, la señal de vigilancia lleva minutos sin llegar. Es correcto, se recupera solo y se cierra a los 30 minutos. Durante un par de minutos Grafana se pone al día y descarta evaluaciones, así que una caída breve en ese momento puede no registrarse.

## Recorrido recomendado

1. Lee [catalog/components.yaml](../../catalog/components.yaml) y decide si estás de acuerdo con cada `hard` y cada `soft`.
2. Consulta a quién afecta Oracle y a quién RabbitMQ, y explica por qué `order-service` sale distinto (la función `Get-Token` está en la [demostración](../demostracion.md)):

   ```powershell
   (Invoke-RestMethod http://localhost:8080/api/v1/catalog/components/oracle/impact -Headers (Get-Token viewer)).affected
   (Invoke-RestMethod http://localhost:8080/api/v1/catalog/components/rabbitmq/impact -Headers (Get-Token viewer)).affected
   ```

3. Provoca una caída y sigue su incidente:

   ```powershell
   docker compose stop dynamodb      # espera un minuto
   (Invoke-RestMethod http://localhost:8080/api/v1/incidents -Headers (Get-Token operator)).items | Select-Object component, state, startedAt
   docker compose start dynamodb     # en unos dos minutos pasa a RECOVERED
   ```

4. Ejecuta `python tests/failure/run.py blind`, con el entorno local detenido, y explica cómo se registró un incidente cuya base de datos estaba caída.

## Ejercicios

Haz cada cambio, ejecuta la prueba indicada, explica el resultado y revierte.

Con `.\gradlew :services:operations-service:unitTest --tests "*nombre*"`, sin Docker:

1. En `AlertChannel`, haz que `silenceMeansRecovery` devuelva solo `isWorking(now)`. Prueba: `anInterruptionStartsTheCountAgain`.
2. En `Catalog.impactOf`, usa `d -> true` también para `unavailable`. Prueba: `impactIsUnavailableOnlyThroughHardDependencies`.
3. En `catalog/components.yaml`, escribe mal el nombre de una dependencia. Prueba: `CatalogFilesTest`.

Con `.\gradlew :services:operations-service:test --tests "*nombre*"`, que necesita Docker:

4. En `V3__incidents.sql`, quita `UNIQUE` del índice `uq_incident_unclosed`. Prueba: `repeatedAndSimultaneousAlertsOpenOneIncident`.

## Preguntas de entrevista

<details><summary>¿Por qué una tabla de incidentes si Grafana ya tiene las alertas?</summary>

Grafana sabe qué ocurre ahora. No sabe quién lo atiende, cuál fue la causa ni que tres alertas son el mismo problema. Además, su estado vive en un contenedor que puede recrearse.
</details>

<details><summary>Llegan a la vez dos alertas del mismo componente. ¿Cómo evitas dos incidentes?</summary>

Con un índice único en Oracle, no con una comprobación previa: entre mirar e insertar cabe la otra alerta. El índice se define sobre una expresión que vale nulo para los cerrados, y Oracle no indexa los nulos. La segunda inserción falla y esa alerta se une al incidente que ya existe.
</details>

<details><summary>¿Quién vigila al sistema de alertas?</summary>

Una regla siempre activa. Su alerta no dice nada malo; que deje de llegar, sí. Es la técnica del *dead man's switch*. Recorre todo el camino, desde la métrica hasta la recepción, así que detecta una rotura en cualquier punto.
</details>

<details><summary>¿Y si caen a la vez el que vigila y el vigilado?</summary>

No queda incidente. Eliminar ese hueco exige un vigilante fuera de la plataforma, en otra máquina y con otra red. Es una limitación conocida, no resuelta.
</details>

<details><summary>¿Por qué la salud no incluye las dependencias?</summary>

Porque al caer Oracle aparecerían caídos tres servicios más y el origen quedaría oculto. Cada componente dice solo si él responde. Las relaciones están en el catálogo, y con ellas el incidente señala su posible origen.
</details>

<details><summary>¿El sistema encuentra la causa raíz?</summary>

No, y no lo promete. Dice que algo de lo que depende el componente también tiene un incidente. Puede ser casualidad. La causa la escribe una persona al cerrar.
</details>

<details><summary>¿Por qué no usar Eureka como registro de servicios?</summary>

Resuelve otra cosa: dónde está cada instancia. De eso ya se ocupa Docker Compose, y después Kubernetes. Lo que faltaba es quién es el responsable, qué necesita cada servicio y qué pasa si falta.
</details>

<details><summary>¿Cómo elegiste los umbrales?</summary>

Con un tiempo mínimo, para no avisar de un reinicio, y un volumen mínimo, para que un fallo entre dos peticiones no sea «el 50 % de errores». Son seis situaciones, y cada una pide hacer algo. Una alerta que nadie atiende enseña a ignorar las demás. La etapa 8 los revisará con carga.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- La señal de vigilancia se recuerda en memoria: con varias instancias de `operations-service` habría que compartirla.
- La hora de inicio es la de la alerta, hasta un minuto posterior al problema real, y la de recuperación también llega alrededor de un minuto tarde.
- El catálogo se escribe a mano. Las pruebas comprueban que es coherente, no que sea verdad.
- No avisa a nadie: hay que consultar la API. Las pantallas y los avisos son la etapa 6.
</details>

## Qué prueba cubre cada escenario

Las pruebas sin otra indicación están en `IncidentsIntegrationTest`. Los escenarios de fallo están en `tests/failure/run.py`.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Catálogo** | |
| Consulta del catálogo; versión desconocida | `showsTheCatalogWithTheHealthOfRealComponents` y escenario `quiet` |
| Catálogo incoherente | `rejectsAnIncoherentCatalog` de `CatalogTest` y `CatalogFilesTest` |
| Componente caído | `remembersSinceWhenAComponentIsDown` de `HealthMonitorTest` y escenario `alerts` |
| Componente colgado | `aHungComponentDoesNotDelayTheOthers` de `HealthMonitorTest` y escenario `alerts` |
| Aún sin comprobar | `remembersSinceWhenAComponentIsDown` y `aComponentThatHasNotStartedYetIsUnknownForAWhile` de `HealthMonitorTest` |
| Servicio caído (versión) | `keepsTheLastKnownVersion` de `HealthMonitorTest` |
| Dependencia imprescindible; dependencia que solo degrada | `impactOfTheRealCatalog` de `CatalogFilesTest` |
| Dependencias circulares | `circularDependenciesFinish` de `CatalogTest` |
| **Alertas** | |
| Componente caído; pausa breve | Escenario `alerts` |
| Pocas peticiones | Escenario `late` |
| Entorno en reposo | Escenario `quiet` |
| Receptor caído al empezar | Escenario `late` |
| Base de datos caída | `asksForTheAlertAgainWhenItCannotBeStored` |
| Caída de la propia base de datos | Escenario `blind` |
| Entrega repetida | `repeatedAndSimultaneousAlertsOpenOneIncident` |
| Componente que no está en el catálogo | `registersAlertsWithoutContext` |
| Aviso de final perdido | `aSilentAlertEndsOnlyWhileTheAlertingSystemWorks` y escenario `silence` |
| Silencio del sistema de alertas; observabilidad caída | La misma prueba y escenario `watchdog` |
| Arranque del receptor | `isNotLostRightAfterStarting` de `AlertChannelTest` y escenario `silence` |
| **Incidentes** | |
| Varias alertas del mismo componente | `opensOneIncidentPerComponentWithItsContext` y escenario `alerts` |
| Alertas simultáneas | `repeatedAndSimultaneousAlertsOpenOneIncident` |
| Un evento fallido abre un incidente | Escenario `incident` |
| Posible origen | `pointsToUnclosedIncidentsOfItsDependencies` y escenario `incident` |
| El contexto no cambia; contexto no disponible | `opensOneIncidentPerComponentWithItsContext` |
| Recorrido completo; el problema vuelve antes y después del cierre; cierre con el problema activo; causa ausente; historial; incidentes de un componente | `goesThroughItsWholeLifeWithARelapse` y `IncidentTest` |
| Dos operadores a la vez | `oneOfTwoOperatorsTakesCharge` |
| Nadie se hizo cargo; cierre automático | `closesWhatNobodyAttended` |
| **Acceso y auditoría** | |
| Alerta con el servidor de identidad caído | Escenario `identity` |
| Credencial de alertas en otra API; alerta falsa; incidente sin permiso | `eachCredentialOpensOnlyItsDoor` |
| Alerta enviada desde fuera; acceso directo | Escenario `exposure` |
| Incidente cerrado; consulta por incidente | `goesThroughItsWholeLifeWithARelapse` y escenario `incident` |
| Fallo al guardar el registro | `appliesNoDecisionWithoutItsAuditEntry` |
| Registros anteriores | `keepsTheAuditEntriesOfPreviousVersions` |
| **Métricas y panel** | |
| Caída visible en el tiempo | `exposesHealthAndIncidentsAsMetrics` y escenario `alerts` |
| Entorno nuevo | Escenario `dashboard` |
