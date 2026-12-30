## Why

Cada servicio publica su propio puerto y nada limita cuánto puede pedir un cliente. Además, si Oracle se queda colgado, una petición a `order-service` espera sin plazo. Este cambio pone una entrada única delante de los servicios y garantiza que una dependencia lenta falle pronto y no arrastre al resto.

## What Changes

- Nuevo `api-gateway`: una sola dirección para todas las API, con validación previa del token.
- Límite de peticiones por sistema cliente, con aviso de cuándo reintentar.
- Disyuntor (*circuit breaker*) y número máximo de llamadas simultáneas por cada servicio de destino.
- Plazos máximos en todas las esperas: gateway, conexiones y consultas a Oracle.
- Nuevo `config-server`, con los valores de operación en archivos versionados. Los límites de tráfico se cambian sin reiniciar.
- El gateway inicia la traza de cada petición. Quien llama ya no puede desactivar su registro.
- Estado de los disyuntores y peticiones rechazadas en el panel de Grafana.
- **BREAKING**: los puertos 8081, 8082 y 8083 dejan de publicarse. Las API pasan a `http://localhost:8080`, con las mismas rutas.

Fuera de alcance: varias instancias del gateway, límites compartidos con Redis, HTTPS, registro de servicios, versiones de API y alertas (etapa 5).

## Capabilities

### New Capabilities

- `api-gateway`: entrada única, rutas y límites de tráfico por cliente.
- `dependency-resilience`: plazos, disyuntores y aislamiento entre dependencias.
- `central-configuration`: valores de operación centralizados y aplicados sin reinicio.

### Modified Capabilities

- `access-control`: permiso para aplicar cambios de configuración, y acceso a los servicios solo a través del gateway.
- `flow-tracing`: la traza empieza en el gateway y no depende de lo que envíe el cliente.

## Impact

- **Código**: `services/api-gateway` y `services/config-server` nuevos, directorio `config/`, cambios en los tres servicios, `compose.yaml`, el realm de Keycloak, el panel y `tests/failure`.
- **Dependencias**: Spring Cloud 2026.0.1 (Gateway, Config y Circuit Breaker con Resilience4j) y Bucket4j.
- **Memoria**: unos 0,6 GB más; el total estimado pasa de 4,8 a 5,4 GB de los 7,6 disponibles.
- **Datos**: ningún cambio. No hay que borrar el entorno local.
