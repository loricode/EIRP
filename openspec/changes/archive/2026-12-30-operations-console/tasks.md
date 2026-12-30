## 1. Identidad

- [x] 1.1 Añadir al realm el cliente `web-console`, exigir PKCE y limitar cada token de renovación a un uso
- [x] 1.2 Sustituir en `eirp-cli` el acceso con contraseña por la aprobación desde el navegador, y adaptar las pruebas de fallo

## 2. Servidor de la consola

- [x] 2.1 Crear `console/server` con sus comprobaciones de tipos y pruebas, y ejecutarlas desde el mismo comando que las demás
- [x] 2.2 Iniciar y cerrar la sesión, con pruebas de respuestas ajenas, repetidas y destinos externos
- [x] 2.3 Renovar el acceso una sola vez por sesión, distinguiendo rechazo y falta de respuesta
- [x] 2.4 Reenviar al gateway solo las rutas previstas, comprobando el origen y sin filtrar cookies ni tokens
- [x] 2.5 Entregar la aplicación con su política de contenido
- [x] 2.6 Publicar la salud y la versión en un puerto interno, y sus métricas

## 3. Avisos

- [x] 3.1 Publicar en `operations-service` los cambios confirmados, sin retrasar las operaciones, con pruebas de transacción deshecha y RabbitMQ caído
- [x] 3.2 Repartirlos por WebSocket según los permisos, agrupados, con señal periódica y cierre de las conexiones lentas

## 4. Aplicación

- [x] 4.1 Crear `console/app` con la navegación, los permisos y los estados de carga, error y dato no actualizado
- [x] 4.2 Decidir en un solo servicio cuándo refrescar, con pruebas de reconexión, alternativa periódica y 429
- [x] 4.3 Resumen y catálogo con su impacto
- [x] 4.4 Incidentes: lista, detalle, hacerse cargo y cerrar
- [x] 4.5 Fallos: lista, detalle, reproceso de varios y descarte
- [x] 4.6 Auditoría

## 5. Entorno

- [x] 5.1 Construir la imagen y añadir `web-console` a Compose, limitada a 192 MB
- [x] 5.2 Añadirla al catálogo, a las guías de actuación y a la comprobación de salud
- [x] 5.3 Mostrar en el panel las consolas conectadas y los avisos

## 6. Pruebas de fallo de extremo a extremo

- [x] 6.1 Recorrer en un navegador real la recuperación completa, de un evento agotado al incidente cerrado
- [x] 6.2 Comprobar qué ve y qué puede hacer cada persona, y que un token nunca llega al navegador
- [x] 6.3 Enviar peticiones y abrir avisos desde otra página, y mostrar un mensaje fallido con código insertado
- [x] 6.4 Detener RabbitMQ y comprobar la consulta periódica, y pausar la consola para comprobar la reconexión
- [x] 6.5 Detener `operations-service` con la consola abierta y comprobar los datos no actualizados y su recuperación
- [x] 6.6 Detener Keycloak más tiempo del que dura un acceso y comprobar que la sesión se conserva
- [x] 6.7 Registrar 200 fallos seguidos y comprobar el ritmo de actualización
- [x] 6.8 Completar un reproceso solo con el teclado y revisar cada página con las reglas de accesibilidad
- [x] 6.9 Comprobar que los 30 escenarios anteriores siguen pasando

## 7. Cierre de la etapa

- [x] 7.1 Medir la memoria total y el tiempo desde cada cambio hasta que se ve en pantalla
- [x] 7.2 Escribir `docs/etapas/06-consola-de-operaciones.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [x] 7.3 Actualizar `README.md`, `docs/arquitectura.md`, `docs/demostracion.md` y `.env.example`
- [x] 7.4 Anotar la prueba que cubre cada escenario de `specs/`
- [x] 7.5 Ejecutar todas las pruebas y `openspec validate operations-console --strict`
