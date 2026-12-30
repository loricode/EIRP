## 1. Detector

- [ ] 1.1 Crear `anomaly/` con sus pruebas, y ejecutarlas desde el mismo comando que las demás
- [ ] 1.2 Calcular lo habitual y el límite, con pruebas de picos, diferencias pequeñas y bajadas
- [ ] 1.3 Señalar y terminar una anomalía, sin aprender de ella y aceptando el nivel nuevo a los 60 minutos
- [ ] 1.4 Distinguir el estado desconocido: aprendizaje, poco tráfico y huecos

## 2. Calidad

- [ ] 2.1 Grabar series reales del entorno, estables, inestables y con lentitud provocada
- [ ] 2.2 Generar el informe que compara los métodos, y hacer que las pruebas fallen si la calidad empeora

## 3. Servicio

- [ ] 3.1 Consultar Prometheus con un plazo, y reconstruir lo aprendido al arrancar
- [ ] 3.2 Publicar las métricas, la salud y la versión en la red interna
- [ ] 3.3 Comprobar que un Prometheus caído, lento o con respuestas inesperadas no detiene el servicio

## 4. Entorno

- [ ] 4.1 Construir la imagen y añadir `anomaly-service` a Compose, limitado a 96 MB
- [ ] 4.2 Añadirlo al catálogo, a las guías de actuación, a la comprobación de salud y al colector
- [ ] 4.3 Añadir la regla de alerta y mostrar en el panel la latencia medida, la habitual y el límite

## 5. Pruebas de fallo de extremo a extremo

- [ ] 5.1 Hacer que Oracle tarde 200 ms más y comprobar el incidente, su recuperación y que ningún límite fijo avisó
- [ ] 5.2 Reiniciar `anomaly-service` durante la anomalía, y detenerlo
- [ ] 5.3 Provocar rechazos rápidos y poco tráfico, y comprobar que no hay anomalía
- [ ] 5.4 Detener la observabilidad y comprobar que vuelve a vigilar solo
- [ ] 5.5 Comprobar que un entorno en reposo no genera avisos, y que los 39 escenarios anteriores siguen pasando

## 6. Cierre de la etapa

- [ ] 6.1 Medir la memoria y el tiempo desde la lentitud hasta el incidente
- [ ] 6.2 Escribir `docs/etapas/07-deteccion-de-anomalias.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [ ] 6.3 Actualizar `README.md`, `docs/arquitectura.md` y `docs/demostracion.md`
- [ ] 6.4 Anotar la prueba que cubre cada escenario de `specs/`
- [ ] 6.5 Ejecutar todas las pruebas y `openspec validate anomaly-detection --strict`
