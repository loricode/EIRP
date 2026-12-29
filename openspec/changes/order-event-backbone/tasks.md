## 1. Base del proyecto

- [ ] 1.1 Generar el wrapper de Gradle 9.9.4 con su imagen de Docker y verificar `gradlew --version`
- [ ] 1.2 Crear el build multiproyecto con catálogo de versiones, `order-service` y `event-processor`
- [ ] 1.3 Crear `.gitignore`, `.env.example` y `README.md` con los requisitos y el arranque
- [ ] 1.4 Crear `compose.yaml` con Oracle, RabbitMQ y DynamoDB Local: límites de memoria, healthchecks y puertos en `127.0.0.1`
- [ ] 1.5 Crear los usuarios `ORDERS` y `FULFILLMENT` y comprobar que ninguno lee las tablas del otro
- [ ] 1.6 Definir `contracts/order-accepted.v1.schema.json` con un ejemplo válido y varios inválidos

## 2. Recepción de órdenes

- [ ] 2.1 Implementar el dominio de la orden con sus validaciones y pruebas unitarias
- [ ] 2.2 Crear la migración de `orders`, `order_line` y `outbox_event`
- [ ] 2.3 Implementar el registro de orden y evento en una transacción, y probar que se revierten juntos
- [ ] 2.4 Implementar la idempotencia, con prueba de peticiones simultáneas con la misma clave
- [ ] 2.5 Exponer `POST` y `GET` de órdenes con errores en formato Problem Details y correlación
- [ ] 2.6 Añadir la prueba de ArchUnit para los límites hexagonales

## 3. Publicación fiable

- [ ] 3.1 Declarar exchanges, colas, colas de espera y DLQ
- [ ] 3.2 Implementar la lectura del outbox con `SKIP LOCKED` y probarla con dos publicadores en paralelo
- [ ] 3.3 Publicar con confirmación y `mandatory`, y probar el caso sin cola de destino
- [ ] 3.4 Exponer las métricas de pendientes y de antigüedad
- [ ] 3.5 Verificar que el evento publicado cumple el contrato

## 4. Procesamiento

- [ ] 4.1 Implementar el dominio de la reserva y la clasificación de fallos, con pruebas unitarias
- [ ] 4.2 Crear la migración de `inventory` y `processed_event`, con datos de ejemplo
- [ ] 4.3 Implementar la reserva con efecto único y probarla con duplicados en paralelo
- [ ] 4.4 Implementar el consumidor con confirmación manual y validación del contrato
- [ ] 4.5 Implementar los reintentos y la DLQ, con esperas cortas configuradas en las pruebas
- [ ] 4.6 Guardar el estado y el historial en DynamoDB con escrituras condicionales
- [ ] 4.7 Exponer `GET /api/v1/events/{eventId}`
- [ ] 4.8 Añadir la prueba de ArchUnit para los límites hexagonales

## 5. Pruebas de fallo de extremo a extremo

- [ ] 5.1 Crear las imágenes Docker de ambos servicios y añadirlas a `compose.yaml`
- [ ] 5.2 RabbitMQ caído: aceptar 100 órdenes, recuperarlo y comprobar que se procesan las 100
- [ ] 5.3 Procesador detenido a la fuerza bajo carga: comprobar que el inventario cuadra con las órdenes procesadas
- [ ] 5.4 Oracle caído más tiempo que los reintentos: comprobar que los eventos llegan a la DLQ con su motivo
- [ ] 5.5 DynamoDB caído: comprobar que los estados se completan al volver, sin descuentos adicionales
- [ ] 5.6 Medir la memoria total del entorno y registrarla en el README

## 6. Cierre de la etapa

- [ ] 6.1 Escribir `docs/etapas/01-flujo-de-eventos.md`: conceptos, decisiones, ejercicios y preguntas de entrevista
- [ ] 6.2 Recorrer cada escenario de `specs/` y anotar la prueba que lo cubre
- [ ] 6.3 Ejecutar todas las pruebas y `openspec validate order-event-backbone --strict`
