# Guías de actuación

Qué hacer cuando un incidente señala a cada componente. El catálogo enlaza cada guía, y los nombres de las secciones deben coincidir con los suyos.

Antes de nada, en cualquier incidente, desde la consola (http://localhost:4200):

1. **Hazte cargo**: los demás sabrán que alguien lo atiende.
2. **Mira si señala un posible origen.** Si otro componente del que depende tiene un incidente, empieza por ese.
3. **Abre el enlace al panel**, que muestra el intervalo del problema.
4. Cuando se recupere, **ciérralo con la causa**, no con el síntoma: «disco lleno por los logs», no «Oracle no respondía».

Los comandos se ejecutan en la carpeta del proyecto.

## api-gateway

Sin él no entra ninguna petición. Los eventos ya aceptados se siguen procesando.

- `docker compose logs --tail 50 api-gateway` y `docker compose restart api-gateway`.
- Si la alerta es `HighErrorRate`, casi siempre falla el servicio de destino: mira los disyuntores del panel.

## web-console

Los operadores no ven los incidentes ni pueden atenderlos desde el navegador. Nada más se detiene: las API siguen disponibles a través del gateway.

- `docker compose logs --tail 50 web-console` y `docker compose restart web-console`. Al volver hay que iniciar sesión, normalmente sin escribir la contraseña.
- Mientras tanto, usa la terminal: la [demostración](demostracion.md#desde-la-terminal) explica cómo obtener un token.
- Si funciona pero indica «Sin avisos», no es suyo el problema: comprueba RabbitMQ.

## config-server

Nadie lo necesita para seguir funcionando. Un servicio que arranque sin él usa los valores de su versión, y el panel lo indica.

- `docker compose restart config-server`.
- Después, reinicia los servicios que aparezcan con «Su versión» en el panel.

## order-service

No se registran órdenes. Los clientes pueden repetirlas sin riesgo con la misma clave de idempotencia.

- Si la alerta es `OutboxDelayed`, las órdenes se aceptan pero no se publican: comprueba RabbitMQ. No hay que reenviar nada.
- `docker compose logs --tail 50 order-service` y `docker compose restart order-service`.

## event-processor

Las órdenes se aceptan, pero el inventario no se reserva. Los eventos esperan en su cola.

- `FailuresPending`: hay eventos que agotaron sus reintentos. Míralos en **Fallos**, corrige la causa y reprocésalos o descártalos. El incidente se recupera cuando no queda ninguno.
- `QueueBacklog`: llegan más eventos de los que procesa, o está parado. Compara en el panel los mensajes en cola con los que están en proceso.

## operations-service

No se pueden consultar fallos ni incidentes, y las alertas esperan. Los mensajes de la DLQ se conservan.

- `docker compose logs --tail 50 operations-service` y `docker compose restart operations-service`.
- Mientras no responda, consulta las alertas activas en Grafana (**Alerting**).

## oracle

Es lo que más se nota: no se aceptan órdenes ni se reserva inventario. Cada petición termina con un 503 en pocos segundos.

- `docker compose ps oracle` y `docker compose logs --tail 50 oracle`.
- Si no responde, `docker compose restart oracle`. Tarda alrededor de un minuto.
- Al volver, revisa los fallos pendientes: los eventos que agotaron sus reintentos hay que reprocesarlos.

## rabbitmq

Las órdenes se siguen aceptando y sus eventos esperan en Oracle. Al volver se publican solos.

- `docker compose logs --tail 50 rabbitmq` y `docker compose restart rabbitmq`.
- Comprueba en el panel que «Eventos sin publicar» vuelve a cero.

## dynamodb

El inventario se reserva igualmente. No se puede consultar el estado de los eventos, que se completa solo cuando vuelve.

- `docker compose restart dynamodb`.

## keycloak

Los tokens vigentes siguen valiendo, pero nadie obtiene uno nuevo. Duran 5 minutos: después, la consola muestra un error temporal y conserva las sesiones.

- `docker compose logs --tail 50 keycloak` y `docker compose restart keycloak`.

## observability

No afecta a las órdenes, pero **no llegan alertas**: otros problemas pueden pasar inadvertidos.

- `docker compose ps observability` y `docker compose restart observability`.
- Mientras no vuelva, la salud del catálogo (`GET /api/v1/catalog/components`) sigue siendo fiable: no depende de Grafana.
