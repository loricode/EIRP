## Why

Las alertas actuales usan límites fijos. Si registrar una orden pasa de 28 a 240 ms, algo ha cambiado de verdad, pero no falla ninguna petición, ninguna cola crece y nadie se entera. Un límite fijo que lo detecte daría falsas alarmas en un servicio que normalmente tarda más. Este cambio aprende lo que es normal en cada operación y avisa cuando deja de serlo.

## What Changes

- Un servicio nuevo en Python, `anomaly-service`, que compara cada 10 segundos la latencia reciente de cada operación con la suya habitual.
- Una regla de alerta más. La anomalía sigue el camino que ya existe: Grafana, `operations-service` y un incidente por componente, visible en la consola.
- El panel muestra la latencia medida junto a la esperada y el límite, para que se entienda por qué avisó.
- Un informe reproducible que compara el método con límites fijos y con la media y la desviación típica: falsas alarmas, anomalías detectadas y retraso.
- El servicio dice «no lo sé» cuando le faltan datos. Nunca lo presenta como «todo va bien».

Fuera de alcance: aprendizaje automático, patrones por hora o por día de la semana, predicción, anomalías en el volumen de tráfico (el del proyecto es simulado), análisis de logs y acciones correctivas automáticas. Las alertas de límite fijo se conservan.

## Capabilities

### New Capabilities

- `anomaly-detection`: qué se considera normal, cuándo se avisa, qué ocurre sin datos suficientes y cómo se mide la calidad de la detección.

### Modified Capabilities

- `failure-alerting`: una situación más genera una alerta.

## Impact

- **Código**: directorio nuevo `anomaly/`, su imagen, el catálogo, las guías de actuación, el colector, las reglas y el panel de Grafana, `compose.yaml` y `tests/failure`.
- **Datos**: ninguna migración. El servicio no guarda nada: al arrancar reconstruye lo aprendido con el historial de Prometheus.
- **Dependencias**: ninguna biblioteca de Python.
- **Memoria**: un contenedor más, limitado a 96 MB. El total sigue en torno a 5,3 GB de los 7,6 disponibles.
