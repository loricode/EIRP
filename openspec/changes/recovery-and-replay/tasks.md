## 1. Correcciones de la etapa 1

- [ ] 1.1 Declarar la DLQ con `x-delivery-limit: -1` y probar que un mensaje sobrevive a 30 entregas sin confirmar
- [ ] 1.2 Ejecutar el healthcheck de RabbitMQ con el usuario `rabbitmq` y comprobar que no impide el arranque
- [ ] 1.3 Apartar en la última entrega permitida los eventos que tumban al procesador, registrando su estado
- [ ] 1.4 Incluir el número de reproceso en la cabecera, la clave del historial y el orden de los estados

## 2. Identidad y permisos

- [ ] 2.1 Añadir Keycloak a `compose.yaml` con el realm importado, usuarios de ejemplo y límite de memoria
- [ ] 2.2 Proteger `order-service` y `event-processor`, con pruebas de 401 y 403 y de firma, caducidad y audiencia
- [ ] 2.3 Hacer la idempotencia y la consulta de órdenes dependientes del cliente del token
- [ ] 2.4 Añadir a las pruebas de fallo la obtención de tokens y comprobar que los escenarios anteriores siguen pasando

## 3. Registro de fallos

- [ ] 3.1 Crear `operations-service` con su límite hexagonal y sus dos usuarios de Oracle
- [ ] 3.2 Implementar el ciclo de vida del fallo en el dominio, con pruebas unitarias de cada transición
- [ ] 3.3 Crear las migraciones de `failed_event`, `replay` y `audit_entry` con sus permisos
- [ ] 3.4 Consumir la DLQ sin perder mensajes si Oracle falla, y probar copias y mensajes ilegibles
- [ ] 3.5 Exponer el listado por páginas y el detalle

## 4. Reproceso y descarte

- [ ] 4.1 Implementar la petición de reproceso con auditoría en la misma transacción y prueba de dos operadores simultáneos
- [ ] 4.2 Implementar el publicador de reprocesos y probar la mensajería caída y la publicación repetida
- [ ] 4.3 Implementar la consulta de resultados con credenciales de servicio
- [ ] 4.4 Implementar el descarte
- [ ] 4.5 Exponer la consulta de auditoría y probar que la aplicación no puede alterarla
- [ ] 4.6 Exponer métricas de fallos abiertos y del reproceso más antiguo

## 5. Pruebas de fallo de extremo a extremo

- [ ] 5.1 Oracle caído hasta llenar la DLQ, reproceso de todos los fallos y comprobación de que el inventario cuadra
- [ ] 5.2 `operations-service` detenido a la fuerza durante un reproceso de 100 fallos
- [ ] 5.3 Reproceso de un evento que ya se había aplicado, sin cambio en el inventario
- [ ] 5.4 Keycloak caído: los tokens vigentes siguen funcionando
- [ ] 5.5 Medir la memoria total y actualizar el README

## 6. Cierre de la etapa

- [ ] 6.1 Escribir `docs/etapas/02-recuperacion.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [ ] 6.2 Actualizar `README.md`, `docs/arquitectura.md` y la guía de la etapa 1, que cita límites ya resueltos
- [ ] 6.3 Anotar la prueba que cubre cada escenario de `specs/`
- [ ] 6.4 Ejecutar todas las pruebas y `openspec validate recovery-and-replay --strict`
