## 1. Correcciones de la etapa 1

- [x] 1.1 Declarar la DLQ con `x-delivery-limit: -1` y probar que un mensaje sobrevive a 30 entregas sin confirmar
- [x] 1.2 Ejecutar el healthcheck de RabbitMQ con el usuario `rabbitmq` y comprobar que no impide el arranque
- [x] 1.3 Apartar en la última entrega permitida los eventos que tumban al procesador, registrando su estado
- [x] 1.4 Incluir el número de reproceso en la cabecera, la clave del historial y el orden de los estados

## 2. Identidad y permisos

- [x] 2.1 Añadir Keycloak a `compose.yaml` con el realm importado, usuarios de ejemplo y límite de memoria
- [x] 2.2 Proteger `order-service` y `event-processor`, con pruebas de 401 y 403 y de firma, caducidad y audiencia
- [x] 2.3 Hacer la idempotencia y la consulta de órdenes dependientes del cliente del token
- [x] 2.4 Añadir a las pruebas de fallo la obtención de tokens y comprobar que los escenarios anteriores siguen pasando

## 3. Registro de fallos

- [x] 3.1 Crear `operations-service` con su límite hexagonal y sus dos usuarios de Oracle
- [x] 3.2 Implementar el ciclo de vida del fallo en el dominio, con pruebas unitarias de cada transición
- [x] 3.3 Crear las migraciones de `failed_event`, `replay` y `audit_entry` con sus permisos
- [x] 3.4 Consumir la DLQ sin perder mensajes si Oracle falla, y probar copias y mensajes ilegibles
- [x] 3.5 Exponer el listado por páginas y el detalle

## 4. Reproceso y descarte

- [x] 4.1 Implementar la petición de reproceso con auditoría en la misma transacción y prueba de dos operadores simultáneos
- [x] 4.2 Implementar el publicador de reprocesos y probar la mensajería caída y la publicación repetida
- [x] 4.3 Implementar la consulta de resultados con credenciales de servicio
- [x] 4.4 Implementar el descarte
- [x] 4.5 Exponer la consulta de auditoría y probar que la aplicación no puede alterarla
- [x] 4.6 Exponer métricas de fallos abiertos y del reproceso más antiguo

## 5. Pruebas de fallo de extremo a extremo

- [x] 5.1 Oracle caído hasta llenar la DLQ, reproceso de todos los fallos y comprobación de que el inventario cuadra
- [x] 5.2 `operations-service` detenido a la fuerza durante un reproceso de 100 fallos
- [x] 5.3 Reproceso de un evento que ya se había aplicado, sin cambio en el inventario
- [x] 5.4 Keycloak caído: los tokens vigentes siguen funcionando
- [x] 5.5 Medir la memoria total y actualizar el README

## 6. Cierre de la etapa

- [x] 6.1 Escribir `docs/etapas/02-recuperacion.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [x] 6.2 Actualizar `README.md`, `docs/arquitectura.md` y la guía de la etapa 1, que cita límites ya resueltos
- [x] 6.3 Anotar la prueba que cubre cada escenario de `specs/`
- [x] 6.4 Ejecutar todas las pruebas y `openspec validate recovery-and-replay --strict`
