# Etapa 6: que una persona pueda actuar

Al terminar esta guía deberías poder explicar por qué el navegador no debe tener tokens, por qué un aviso no lleva datos, y qué debe mostrar una pantalla cuando no sabe si algo se hizo.

## El problema

Hasta ahora, recuperar un fallo exigía conocer cuatro API y copiar identificadores en una terminal. Una pantalla lo resuelve, pero trae tres problemas nuevos:

- **El navegador es un lugar hostil.** Ejecuta código de muchas procedencias, y ahí es donde se piden los accesos.
- **Lo que se ve envejece.** Otra persona pudo atender el incidente hace un segundo.
- **Las respuestas se pierden.** Si la conexión se corta después de pulsar *Reprocesar*, la pantalla no sabe qué ocurrió.

## Recorrido

```mermaid
flowchart LR
  B[Navegador] -- cookie --> W[web-console]
  W -- token --> G[api-gateway] --> S[operations-service]
  S --> O[(Oracle)]
  S -. después de confirmar .-> R[[RabbitMQ]]
  R -. «cambió el fallo 7b6…» .-> W
  W -. WebSocket .-> B
```

Los datos siempre siguen el camino de arriba. El de abajo solo dice cuándo volver a preguntar.

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Backend para el frontend (BFF) | El servidor guarda los tokens; el navegador, una cookie | [sessions.ts](../../console/server/src/sessions.ts) |
| Código con PKCE | Un código robado no sirve sin el secreto de quien empezó | [identity.ts](../../console/server/src/identity.ts) |
| Defensa contra peticiones ajenas | Comprobar de qué página viene cada petición | [origin.ts](../../console/server/src/origin.ts) |
| Lista cerrada | Se reenvía solo lo previsto | [gateway.ts](../../console/server/src/gateway.ts) |
| Aviso después de confirmar | Lo que se deshace no se anuncia | [ChangeNotifier](../../services/operations-service/src/main/java/com/eirp/operations/adapter/changes/ChangeNotifier.java) |
| Reparto por WebSocket | Permisos, señal periódica y consolas lentas | [live.ts](../../console/server/src/live.ts) |
| Señales de Angular | La pantalla depende de valores que cambian solos | [query.ts](../../console/app/src/app/core/query.ts) |
| Resultado desconocido | Preguntar en lugar de repetir | [decision.ts](../../console/app/src/app/ui/decision.ts) |

## Las cuatro decisiones que más se discuten

**Los tokens no llegan al navegador.** Lo habitual en Angular es guardarlos allí. Pero un código malicioso podría llevárselos y usarlos desde otro equipo. Con una cookie `HttpOnly` no puede leer nada. No es una solución completa: ese código aún podría actuar mientras la página esté abierta, y por eso hay además una política de contenido que impide ejecutarlo.

**`SameSite=Strict` no basta.** Esa marca evita que la cookie viaje desde otro *sitio*, y para el navegador `localhost:4200` y `localhost:9999` son el mismo. La consola comprueba además el origen exacto. También al abrir el WebSocket, porque el navegador no aplica ahí la protección que sí aplica a `fetch`.

**El aviso no lleva los datos.** Dice «cambió el fallo 7b6…» y la pantalla lo pide a la API. Cuesta una petición más. A cambio, los permisos se comprueban en un solo lugar, da igual el orden de llegada y perder un aviso no deja nada incorrecto.

**Los avisos no usan el outbox.** En la etapa 1 perder un mensaje era perder una reserva. Aquí la siguiente consulta lo corrige. Garantizar la entrega de algo que caduca en segundos es pagar por nada.

## Medidas

De ejecuciones de `tests/failure/run.py` en un equipo de 16 GB:

| Desde | Hasta | Tiempo |
| --- | --- | --- |
| Evento en la DLQ | Visible en la pantalla de dos personas | 0,2 a 0,7 s |
| Una persona se hace cargo | Lo ve otra | 0,9 s |
| Se confirma el reproceso | Resultado en pantalla | 1,9 s |
| Se congela el servidor de la consola | Aparece «Sin avisos» | 35 s |
| Cae `operations-service` | Los datos se marcan como no actualizados | 59 s |

El último es lento a propósito: mientras no llega ningún aviso, la consola solo pregunta una vez por minuto. 200 fallos registrados en menos de un segundo produjeron 3 consultas, no 200.

`web-console` ocupa unos 60 MB.

## Lo que enseñaron las pruebas

1. **Escape no cerraba el cuadro de confirmación.** En Angular, un manejador que devuelve `false` cancela el evento, y `sending() && …` devolvía justo eso. Con el ratón nadie lo habría notado.
2. **El foco se perdía dos veces.** Al abrir el cuadro, porque se mostraba antes de pintar su contenido. Y al terminar, porque el botón que lo abrió desaparecía. Lo encontró la prueba que reprocesa solo con el teclado; las reglas automáticas de accesibilidad no.
3. **Keycloak guarda las sesiones con retraso.** Si se corta de golpe, pierde las creadas en los últimos segundos, y esas personas deben identificarse de nuevo. Con una parada ordenada no ocurre.
4. **Usar dos veces un token de renovación termina la sesión entera**, también para el token nuevo. Se comprobó con un Keycloak temporal antes de escribir el diseño, y de ahí sale la renovación única.
5. **Una comprobación puede acertar por casualidad.** Una prueba buscaba «operator» en la lista y encontraba un incidente antiguo. Medía 0 segundos: un tiempo demasiado bueno también merece una revisión.

## Recorrido recomendado

1. Sigue la [demostración](../demostracion.md) con la consola abierta en dos navegadores: uno como `operator` y otro como `viewer`.
2. En el navegador, abre las herramientas de desarrollo (F12). Busca un token en *Aplicación* y en las respuestas de *Red*. Después abre la conexión `live` y mira sus mensajes.
3. Con la consola abierta, ejecuta `docker compose stop rabbitmq`. Espera a que diga «Sin avisos» y comprueba que se sigue actualizando. Termina con `docker compose start rabbitmq`.
4. Ejecuta `docker compose restart web-console` y observa que vuelves a entrar sin escribir la contraseña. Explica por qué.

## Ejercicios

Haz cada cambio, ejecuta la prueba indicada, explica el resultado y revierte. Ninguno necesita Docker.

En `console/server`, con `npm run check`:

1. En `sessions.ts`, haz que cada petición renueve por su cuenta en lugar de esperar a la que ya está en marcha. Prueba: `peticiones simultáneas con el acceso caducado: una sola renovación`.
2. En `origin.ts`, acepta cualquier `Origin`. Prueba: `rechaza lo que no hizo la propia página`.
3. En `live.ts`, no cierres las conexiones que acumulan datos sin leer. Prueba: `una consola que no lee se desconecta sin retrasar a las demás`.

En `console/app`, con `npm run check`:

4. En `query.ts`, ignora los avisos que lleguen durante una consulta. Prueba: `un aviso durante una consulta provoca otra`.

## Preguntas de entrevista

<details><summary>¿Qué es un BFF y cuándo no lo usarías?</summary>

Un servidor dedicado a una interfaz concreta. Aquí guarda los tokens, reenvía las peticiones y reparte los avisos. No lo usaría para una aplicación sin datos sensibles o para clientes móviles, que disponen de un almacén seguro propio. Añade un componente que mantener y que puede caer.
</details>

<details><summary>¿Por qué PKCE si el cliente ya tiene un secreto?</summary>

El secreto demuestra qué aplicación canjea el código. PKCE demuestra que lo canjea quien inició ese acceso concreto. Sin él, alguien podría colar en la sesión de otra persona un código que obtuvo por su cuenta.
</details>

<details><summary>Diez peticiones llegan a la vez con el token caducado. ¿Qué ocurre?</summary>

La primera renueva y las demás esperan el mismo resultado. No es solo por ahorrar: cada token de renovación vale una vez, y si Keycloak ve dos usos entiende que lo han robado y termina la sesión.
</details>

<details><summary>¿Por qué WebSocket y no SSE?</summary>

SSE habría bastado, porque los avisos van en un solo sentido, y se reconecta solo. WebSocket permite que los dos lados comprueben que el otro sigue vivo, a cambio de escribir la reconexión. En un proyecto con prisa elegiría SSE.
</details>

<details><summary>¿Cómo sabes que una conexión abierta sigue funcionando?</summary>

No se sabe hasta que llega algo. Por eso el servidor da una señal cada 15 segundos, y a la segunda que falta la consola se reconecta. La señal dice además si RabbitMQ responde: una conexión sana sin nada detrás tampoco entregaría avisos.
</details>

<details><summary>El servidor de la consola se reinicia con cien personas conectadas. ¿Qué pasa?</summary>

Si todas volvieran a la vez, lo derribarían de nuevo. Cada una espera un tiempo aleatorio que crece con cada intento, hasta 30 segundos.
</details>

<details><summary>Pulsas «Reprocesar» y se corta la conexión. ¿Qué muestra la pantalla?</summary>

Que no se sabe. Decir «error» invitaría a repetirlo, y decir «hecho» podría ser falso. Se bloquea el botón y se consulta el estado hasta conocerlo. Si aun así alguien repitiera, Oracle impide aplicarlo dos veces.
</details>

<details><summary>¿Por qué no actualizar la pantalla antes de que conteste el servidor?</summary>

Es útil para un «me gusta». Aquí, mostrar como recuperado un evento que no lo está llevaría a cerrar un incidente vivo.
</details>

<details><summary>¿Por qué no usar NgRx?</summary>

El estado está en el servidor. Un almacén global sería otra copia que mantener al día. Con las señales, cada pantalla declara qué datos necesita y un único servicio decide cuándo pedirlos. Lo reconsideraría si varias pantallas editaran juntas un mismo borrador.
</details>

<details><summary>¿Cómo pide un token una terminal sin conocer la contraseña?</summary>

Con la autorización de dispositivo: muestra un enlace, la persona se identifica en su navegador y aprueba, y la terminal recibe el token. Es lo que hacen las televisiones y muchas herramientas de línea de comandos. El acceso con contraseña está desactivado en Keycloak.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- Las sesiones están en la memoria de un solo servidor. Con varios habría que compartirlas; lo decidirá la etapa 9.
- Una pestaña abierta mantiene la sesión hasta 10 horas, aunque nadie la use.
- Quien controle el servidor de la consola controla los accesos de todos los operadores conectados.
- Las reglas automáticas de accesibilidad detectan solo parte de los problemas. Falta probarla con personas que usan lector de pantalla.
- No avisa a quien no tiene la consola abierta.
</details>

## Qué prueba cubre cada escenario

Las pruebas entre comillas están en `console/server/test` (servidor) o junto al código en `console/app/src` (aplicación). Los escenarios `console_*` están en [console/e2e/run.ts](../../console/e2e/run.ts), usan un navegador real y se lanzan con `python tests/failure/run.py console_recovery`, por ejemplo.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Sesión** | |
| Acceso a una página concreta | «vuelve a la página pedida y ningún token llega al navegador» y `console_roles` |
| Respuesta ajena | «rechaza una respuesta ajena, repetida o de otro navegador» |
| Destino externo | «nunca vuelve a otro sitio» |
| Código malicioso en la página | `console_roles` |
| Página ajena | «rechaza lo que no hizo la propia página» y `console_attacks` |
| Código insertado | «un motivo con código se muestra como texto» y `console_attacks` |
| Peticiones simultáneas con el acceso caducado | «peticiones simultáneas con el acceso caducado: una sola renovación» |
| Cambio de permisos | «un permiso retirado deja de dar avisos al renovarse» |
| Cierre de sesión | «cerrar la sesión la termina también en el servidor de identidad», «la sesión terminada cierra la conexión» y `console_roles` |
| Reinicio de la consola | `console_broker` |
| Servidor de identidad caído | «servidor de identidad caído: error temporal, y la sesión se conserva» y `console_identity` |
| **Avisos** | |
| Incidente nuevo | `console_recovery` |
| Cambio que no se guarda | `notifiesOnlyConfirmedChangesAndWithoutTheirData` de `OperationsIntegrationTest` |
| Muchos cambios seguidos | «190 avisos en 3,8 s…» y `console_burst` |
| Persona sin permiso; conexión sin sesión | «cada persona recibe solo avisos de lo que puede consultar» y «sin sesión, o desde otra página, no hay conexión» |
| Mensajería caída | `ChangeNotifierTest`, «dice si los avisos pueden llegar» y `console_broker` |
| Conexión congelada | «una conexión que calla está rota aunque no se cierre» y `console_broker` |
| Aviso perdido | «consulta cada minuto con avisos y cada 10 s sin ellos» |
| Consola lenta | «una consola que no lee se desconecta sin retrasar a las demás» |
| Reconexión masiva | «cada consola espera un tiempo distinto, cada vez mayor y con un máximo» |
| **Pantallas** | |
| Persona de solo lectura; auditor; enlace sin permiso | «quien solo consulta no ve acciones» y `console_roles` |
| Recuperación completa | `console_recovery` |
| Fallo sin traza | `console_attacks` |
| Varios fallos con resultado distinto | `console_partial` |
| Otro operador se adelantó | «si otro se adelantó conserva el texto y muestra el estado actual» y `console_partial` |
| Resultado desconocido | «si no se sabe si se aplicó, no repite: espera a conocer el estado» y `console_operations` |
| Cambios mientras se escribe | «un aviso actualiza la lista sin perder la selección» y `console_partial` |
| Servicio de operaciones caído; primera carga sin servicio | «un fallo de la consulta no parece una lista vacía» y `console_operations` |
| Demasiadas peticiones | «respeta Retry-After aunque lleguen avisos» |
| Reproceso con teclado | `console_recovery` |
| Aviso para lectores de pantalla | `console_broker` |
| Reglas automáticas de WCAG 2.2 AA | `console_accessibility`, en 22 páginas |
| **Acceso** | |
| Acceso directo; alerta enviada desde fuera; datos internos de la consola | Escenario `exposure` |
| Token con contraseña; petición sin aprobar | Escenario `exposure` |
| Acceso desde la terminal | Todos los escenarios de `run.py`: sus usuarios se identifican así |
