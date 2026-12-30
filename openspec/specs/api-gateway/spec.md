# api-gateway Specification

## Purpose
Ofrece una sola dirección para todas las API y evita que un cliente consuma la capacidad de los demás.
## Requirements
### Requirement: Entrada única
El sistema SHALL ofrecer todas las API en una sola dirección, con las mismas rutas y respuestas que da cada servicio. Las rutas internas, como las métricas de los servicios, MUST NOT ser accesibles desde ella.

#### Scenario: Petición encaminada
- **WHEN** un cliente autorizado registra una orden a través del gateway
- **THEN** recibe la misma respuesta que daría `order-service`, incluidos sus errores de validación y su `X-Correlation-Id`

#### Scenario: Ruta desconocida o interna
- **WHEN** se pide una ruta que no pertenece a ninguna API pública
- **THEN** el gateway responde 404 sin consultar a ningún servicio

### Requirement: Rechazo temprano
El gateway SHALL rechazar con 401 las peticiones sin un token válido, sin enviarlas a los servicios. Cada servicio SHALL seguir validando el token y sus permisos.

#### Scenario: Token inválido
- **WHEN** llega una petición sin token o con uno caducado
- **THEN** el gateway responde 401 y el servicio de destino no la recibe

### Requirement: Límite por cliente
El gateway SHALL limitar las peticiones de cada sistema cliente, permitiendo ráfagas cortas. Al superar el límite SHALL responder 429 e indicar en `Retry-After` cuántos segundos esperar.

#### Scenario: Cliente que supera su límite
- **WHEN** un sistema envía más peticiones de las permitidas
- **THEN** las sobrantes reciben 429 con `Retry-After` y no llegan al servicio

#### Scenario: Los demás clientes no se ven afectados
- **WHEN** un sistema está siendo limitado
- **THEN** las peticiones de otro sistema se atienden con normalidad

#### Scenario: Reintento después de esperar
- **WHEN** el cliente reintenta pasado el tiempo indicado
- **THEN** su petición se atiende

