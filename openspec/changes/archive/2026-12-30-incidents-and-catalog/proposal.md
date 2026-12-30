## Why

Hoy un problema solo se descubre si alguien está mirando el panel. Y cuando se descubre, nadie sabe a qué más afecta, quién lo está atendiendo ni qué pasó la última vez. Este cambio hace que el sistema avise solo, abra un incidente con su contexto y conserve quién lo atendió y cuál fue la causa.

## What Changes

- Reglas de alerta en Grafana, versionadas en el repositorio: componente caído, errores, disyuntor abierto, eventos sin publicar, fallos pendientes de decisión y cola atrasada.
- Las alertas llegan a `operations-service`, que las agrupa en **un incidente por componente afectado**.
- Ciclo de vida del incidente: abierto, atendido, recuperado y cerrado con su causa. Si el problema vuelve antes del cierre, continúa el mismo incidente.
- Cada incidente guarda el contexto del momento en que se abrió: salud de las dependencias, componentes afectados, versión y fallos pendientes.
- Catálogo de componentes con responsable, dependencias, salud y versión, y consulta de a quién afecta la caída de cada uno.
- Vigilancia de las propias alertas: si dejan de llegar, también se abre un incidente.
- La auditoría incluye las decisiones sobre incidentes.
- Dos puntos que cambian para quien ya usa la API: en la auditoría, `failureId` puede venir vacío; y la entrada de alertas usa una credencial propia en lugar de un token.

Fuera de alcance: avisos por correo, chat o teléfono, turnos de guardia, notificaciones en tiempo real y pantallas (etapa 6), detección de anomalías (etapa 7), registro dinámico de servicios, comentarios en los incidentes y acciones correctivas automáticas.

## Capabilities

### New Capabilities

- `failure-alerting`: qué situaciones generan una alerta, y qué ocurre si no puede entregarse.
- `incident-management`: apertura, agrupación, contexto y ciclo de vida de los incidentes.
- `service-catalog`: componentes, dependencias, salud y análisis de impacto.

### Modified Capabilities

- `access-control`: permisos de incidentes y catálogo, y credencial propia para recibir alertas.
- `operations-audit`: registra también las decisiones sobre incidentes.
- `service-metrics`: la salud de cada componente como métrica, y los incidentes en el panel.

## Impact

- **Código**: dos módulos nuevos en `operations-service`, directorio `catalog/`, reglas de Grafana en `infra/observability`, rutas del gateway, el realm de Keycloak, `compose.yaml`, el panel y `tests/failure`.
- **Datos**: una migración en el esquema de operaciones, que añade tablas y amplía la auditoría. Conserva los datos existentes.
- **Dependencias**: ninguna nueva. No se añade ningún contenedor.
- **Memoria**: sin cambios apreciables; el total sigue en torno a 5,1 GB de los 7,6 disponibles.
