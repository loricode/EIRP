## 1. Infraestructura

- [x] 1.1 Añadir `grafana/otel-lgtm` a `compose.yaml` con límite de memoria, retención de 24 horas y acceso con contraseña
- [x] 1.2 Leer las métricas de cada cola de RabbitMQ desde el colector
- [x] 1.3 Añadir las dependencias y la configuración de exportación a los tres servicios, sin que esperen al colector para arrancar

## 2. Traza de la orden

- [x] 2.1 Guardar el contexto en `outbox_event` y continuarlo al publicar, con pruebas de reinicio, contexto ausente e ilegible
- [x] 2.2 Continuar la traza en `event-processor`, también en los reintentos, y marcar como fallidos los intentos que lo sean
- [x] 2.3 Añadir `correlationId` y `eventId` a las trazas
- [x] 2.4 Filtrar el ruido y probar que un sistema en reposo no genera trazas

## 3. Fallos y reprocesos

- [x] 3.1 Guardar el contexto del fallo y mostrar su traza en el detalle
- [x] 3.2 Registrar el reproceso en la traza del operador, con un enlace a la del fallo

## 4. Logs y datos sensibles

- [x] 4.1 Enviar los logs con su traza y conservar la salida por consola
- [x] 4.2 Probar que ningún valor sensible aparece en trazas, métricas ni logs

## 5. Métricas y panel

- [x] 5.1 Publicar histogramas de HTTP y del procesamiento de eventos
- [x] 5.2 Medir la duración de la orden completa, sin contar eventos repetidos
- [x] 5.3 Crear el panel con tráfico, errores, percentiles y saturación, y los saltos de métrica a traza y a logs
- [x] 5.4 Comprobar de forma automática que todas las consultas del panel devuelven datos

## 6. Pruebas de fallo de extremo a extremo

- [x] 6.1 Seguir una orden y un reproceso por los tres servicios consultando la traza real, con RabbitMQ caído durante el registro
- [x] 6.2 Bloquear una fila del inventario y comprobar que el P99 sube mientras el P50 se mantiene
- [x] 6.3 Detener el procesador y comprobar que la métrica de la cola sube y vuelve a cero
- [x] 6.4 Detener la observabilidad, procesar 100 órdenes y comprobar que la telemetría vuelve sin reiniciar los servicios
- [x] 6.5 Comprobar que Grafana exige credenciales y que la recepción de telemetría no está publicada
- [x] 6.6 Comprobar que los nueve escenarios anteriores siguen pasando

## 7. Cierre de la etapa

- [x] 7.1 Medir la memoria total y el coste de la telemetría sobre la latencia
- [x] 7.2 Escribir `docs/etapas/03-observabilidad.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [x] 7.3 Escribir `docs/demostracion.md`: provocar un fallo, seguirlo en las trazas y recuperarlo, en unos cinco minutos
- [x] 7.4 Actualizar `README.md`, `docs/arquitectura.md` y `.env.example`
- [x] 7.5 Anotar la prueba que cubre cada escenario de `specs/`
- [x] 7.6 Ejecutar todas las pruebas y `openspec validate observability --strict`
