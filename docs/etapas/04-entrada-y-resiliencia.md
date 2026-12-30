# Etapa 4: que un fallo no arrastre a los demás

Al terminar esta guía deberías poder explicar por qué un servicio lento es más peligroso que uno caído, qué hace cada protección que un plazo no hace, y qué significa de verdad un 504.

## El problema

Un servicio caído falla al instante. Uno que no responde retiene a quien lo llama: un hilo, una conexión y un cliente esperando. Con bastante tráfico se agotan, y quien lo llamaba también deja de responder. Así se propaga una caída entre servicios sanos.

## Recorrido de una petición

```mermaid
flowchart LR
  C[Cliente] --> T{¿Token válido?}
  T -- no --> R1[401]
  T --> L{¿Dentro de su límite?}
  L -- no --> R2[429 y cuánto esperar]
  L --> S{¿Menos de 50 en curso?}
  S -- no --> R3[503]
  S --> D{¿Disyuntor cerrado?}
  D -- no --> R4[503]
  D --> V[Servicio, 8 s como máximo]
  V -- sin respuesta --> R5[504]
```

Cada protección cubre lo que no cubre la anterior:

| Protección | Evita | Sin ella |
| --- | --- | --- |
| Límite por cliente | Que un cliente consuma la capacidad de todos | Un error en un sistema se convierte en un problema de los demás |
| Plazo | Esperar para siempre | Una petición retenida no se libera nunca |
| Llamadas simultáneas | Acumular esperas mientras vence el plazo | Miles de peticiones llegan de golpe cuando el servicio vuelve |
| Disyuntor | Insistir a un servicio que falla | Cada cliente espera 8 s para recibir un error previsible |

## Conceptos y dónde verlos

| Concepto | Idea | Código |
| --- | --- | --- |
| Disyuntor y llamadas simultáneas | Un par por destino, en ese orden | [DestinationProtection](../../services/api-gateway/src/main/java/com/eirp/gateway/routing/DestinationProtection.java) |
| No se procesó o no se sabe | 503 y 504 piden cosas distintas al cliente | [Rejection](../../services/api-gateway/src/main/java/com/eirp/gateway/routing/Rejection.java) |
| *Token bucket* | Ritmo sostenido más una ráfaga | [ClientLimits](../../services/api-gateway/src/main/java/com/eirp/gateway/limits/ClientLimits.java) |
| Validar antes de sustituir | Un límite inválido no toca el vigente | [LimitsSource](../../services/api-gateway/src/main/java/com/eirp/gateway/limits/LimitsSource.java) |
| Cliente lento | Su lentitud no debe contar como un fallo del servicio | [IncomingRequest](../../services/api-gateway/src/main/java/com/eirp/gateway/routing/IncomingRequest.java) |
| Proxy transparente | Sin reintentos, redirecciones ni cookies compartidas | [HttpClientConfiguration](../../services/api-gateway/src/main/java/com/eirp/gateway/routing/HttpClientConfiguration.java) |
| Plazos encadenados | Cada nivel espera menos que el que lo llama | [application.yaml](../../services/order-service/src/main/resources/application.yaml) de `order-service` |
| Configuración central opcional | Un servicio debe poder reiniciarse durante una caída | [config/](../../config/) |

## Lo que enseñaron las pruebas

1. **El cliente HTTP reintentaba sin que nadie se lo pidiera.** Apache HttpClient, que llega con Spring Cloud, repite algunas peticiones. El del JDK también repite las consultas interrumpidas, y no permite evitarlo. Se usa el de Apache con los reintentos desactivados.
2. **Quitar los reintentos destapó otro fallo.** Tras reiniciar un servicio, las conexiones guardadas ya no servían y la primera petición de cada una fallaba. Ahora se comprueban antes de reutilizarlas.
3. **El plazo de una consulta no siempre la detiene.** Oracle atiende la cancelación mientras ejecuta, pero, tal como viene configurada esta imagen, no mientras espera un bloqueo. Se midió con el controlador solo: una consulta de 3 s de plazo seguía esperando a los 14. Por eso hay un segundo plazo, el del socket, y los `SELECT ... FOR UPDATE` llevan `WAIT 3`.
4. **Los logs de una caída pueden impedir diagnosticarla.** Con Oracle colgado, cada error enviaba 22 KB de pila de llamadas y Loki rechazaba la consulta del panel por tamaño. Ahora lo exportado se recorta a 2 KB; la consola conserva la pila entera.
5. **Una prueba pasaba sin demostrar el aislamiento.** El disyuntor venía abierto del escenario anterior y apenas había llamadas bloqueadas. Ahora parte cerrado y exige 50 llamadas atrapadas a la vez.

## Medidas

Con `order-service` congelado y 80 clientes insistiendo:

| | Normal | Con el bloqueo |
| --- | --- | --- |
| Consulta de fallos, P95 | 36 ms | 38 ms |
| Consulta de eventos, P95 | 35 ms | 41 ms |
| Rechazo con el disyuntor abierto, máximo | | 32 ms |
| Vuelve a aceptar órdenes tras recuperarse | | 9 s |

Lo que añade el gateway, con cuatro clientes a la vez y tres rondas alternas:

| Mediana | Directo | Por el gateway |
| --- | --- | --- |
| Consultar una orden | 4 a 9 ms | 9 a 14 ms |
| Registrar una orden | 12 a 35 ms | 17 a 27 ms |

Son unos 4 a 6 ms por consulta. Al registrar, la diferencia es menor que la variación entre rondas. El gateway ocupa 0,3 GB y `config-server`, 0,2 GB.

## Recorrido recomendado

1. Lee [DestinationProtection](../../services/api-gateway/src/main/java/com/eirp/gateway/routing/DestinationProtection.java) de arriba abajo: es toda la protección en una clase.
2. Congela un servicio en tu entorno y mira el panel, en la fila *Entrada y protección*:

   ```powershell
   docker compose pause order-service     # registra una docena de órdenes y observa 504 y después 503
   docker compose unpause order-service   # espera unos 10 segundos
   ```

3. Cambia un límite en `config/api-gateway.yaml` y aplícalo sin reiniciar (la función `Get-Token` está en la [demostración](../demostracion.md)):

   ```powershell
   Invoke-RestMethod http://localhost:8080/api/v1/config/refresh -Method Post -Headers (Get-Token maintainer) | ConvertTo-Json
   ```

   Prueba después con un valor negativo.
4. Ejecuta `python tests/failure/run.py uncertain` y explica por qué no se crea una segunda orden.

## Ejercicios

Haz cada cambio, ejecuta la prueba indicada con `.\gradlew :services:api-gateway:test --tests "*nombre*"`, explica el resultado y revierte. No necesitan Docker.

1. En `DestinationProtection`, quita `calls.onComplete()`. Prueba: `aBlockedServiceDoesNotDelayTheOthers`.
2. En `DestinationProtection`, cuenta también los 4xx como fallos: `response.statusCode().value() >= 400`. Prueba: `doesNotCountClientErrorsAsFailures`.
3. En `HttpClientConfiguration`, quita `disableAutomaticRetries()`. Prueba: `reportsAnInterruptedAnswerAsUncertain`.
4. En `IncomingRequest`, devuelve siempre `false` en `isTraceHeader`. Prueba: `startsItsOwnTraceForEachRequest`.

## Preguntas de entrevista

<details><summary>¿Por qué hace falta un disyuntor si ya hay un plazo?</summary>

El plazo limita cuánto espera cada petición, pero todas esperan. Con 8 s de plazo, cada cliente tarda 8 s en recibir un error que ya se sabía. El disyuntor responde en milisegundos y además deja de cargar a un servicio que intenta recuperarse.
</details>

<details><summary>¿Y por qué limitar también las llamadas simultáneas?</summary>

El disyuntor necesita que venzan varias llamadas antes de abrirse. Durante esos segundos, el límite de 50 evita acumular esperas. Con hilos virtuales importa más, porque el gateway ya no tiene un grupo de hilos que las frene.
</details>

<details><summary>El cliente recibe un 504. ¿Se registró la orden?</summary>

No se sabe. El servicio pudo registrarla después de que el gateway dejara de esperar. La respuesta lo advierte y el cliente repite con la misma clave de idempotencia: si existía, recibe la original. Un 503 del gateway, en cambio, garantiza que la petición no se procesó.
</details>

<details><summary>¿Por qué el gateway no reintenta?</summary>

Si tres capas reintentan tres veces, una petición se convierte en 27 justo cuando el servicio está saturado. Reintenta solo quien conoce el resultado que busca y la clave de idempotencia: el cliente.
</details>

<details><summary>¿Cómo elegiste los plazos?</summary>

De dentro hacia fuera. En el peor caso, un servicio tarda 8 s: 2 esperando una conexión, 1 comprobándola y 5 leyendo de Oracle. El gateway espera esos 8 s y promete contestar en 10. Son valores iniciales; la etapa 8 los revisará con carga.
</details>

<details><summary>¿Qué pasa con el límite por cliente si hay tres instancias del gateway?</summary>

Cada una cuenta por su lado, así que el límite real se triplica. Se puede dividir entre las instancias, que es impreciso, o compartir el contador en Redis, que añade una dependencia en cada petición y obliga a decidir qué hacer si falla.
</details>

<details><summary>Si el gateway valida el token, ¿por qué lo vuelve a validar cada servicio?</summary>

Porque quien alcance la red interna podría saltarse el gateway. Además, el gateway solo comprueba que el token es válido; qué permiso necesita cada operación lo sabe su servicio.
</details>

<details><summary>¿No es el servidor de configuración un punto único de fallo?</summary>

No para funcionar ni para arrancar: cada servicio incluye valores por defecto. El riesgo pasa a ser usar valores antiguos sin saberlo, y por eso el panel muestra el origen de cada uno.
</details>

<details><summary>¿Qué limitaciones tiene esta solución?</summary>

- Hay una sola instancia del gateway. Si cae, no entran peticiones, aunque los eventos aceptados se siguen procesando.
- El plazo de 8 s cuenta el tiempo sin recibir datos. Una respuesta enviada a goteo podría superarlo.
- Al cortar una conexión que espera un bloqueo, la sesión sigue en Oracle hasta que este se libera. Un bloqueo largo acumularía sesiones.
- Un disyuntor para todo `order-service` corta también las consultas cuando fallan los registros.
- Un ataque con tokens inválidos no tiene cliente al que limitar: debe pararse antes, en la red.
</details>

## Qué prueba cubre cada escenario

Las pruebas sin otra indicación están en `GatewayTest`. Los escenarios de fallo están en `tests/failure/run.py`.

| Escenario de la especificación | Prueba |
| --- | --- |
| **Entrada** | |
| Petición encaminada | `forwardsRequestsAndResponsesUnchanged`, `sendsEachPathToItsService` |
| Ruta desconocida o interna | `doesNotExposeAnythingElse` y escenario `exposure` |
| Token inválido | `rejectsInvalidTokensWithoutCallingTheService` |
| Cliente que supera su límite; los demás no se ven afectados; reintento después de esperar | `limitsEachClientSeparately` y escenario `limits` |
| Acceso directo | Escenario `exposure` |
| Configuración protegida | Escenario `limits` |
| **Resiliencia** | |
| Servicio que no responde | `answersInTimeWhenTheServiceDoesNot` y escenario `uncertain` |
| Oracle colgado | `DeadlinesTest` de `order-service` y escenario `hung` |
| Procesador con Oracle colgado | Escenario `hung` y `doesNotWaitForeverForALockedRow` de `event-processor` |
| Servicio caído; recuperación | `stopsCallingAFailingServiceAndRecoversByItself` y escenario `frozen` |
| Cliente que envía datos incorrectos | `doesNotCountClientErrorsAsFailures` |
| Una dependencia lenta | `aBlockedServiceDoesNotDelayTheOthers` y escenario `frozen` |
| Orden registrada fuera de plazo | Escenario `uncertain` |
| Disyuntor abierto en el panel | Escenario `frozen` |
| **Configuración** | |
| Valor cambiado | Escenario `configuration` |
| Consulta sin credenciales | `requiresItsCredentials` de `config-server` y escenario `configuration` |
| Límite ampliado; valor inválido | `appliesValidLimitsAndKeepsThemWhenTheNextOnesCannotBeUsed`, `doesNotInterruptRequestsInProgress` y escenario `limits` |
| Servidor caído en marcha; reinicio durante la caída | Escenario `configuration` |
| **Trazas** | |
| Orden procesada; mensajería caída; reinicio antes de publicar | Escenario `tracing` |
| Cliente que pide no registrar su petición | `startsItsOwnTraceForEachRequest` |
| Peticiones rechazadas | `explainsRejectionsInTracesAndMetrics` |
