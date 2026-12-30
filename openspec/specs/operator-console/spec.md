# operator-console Specification

## Purpose
Permite atender incidentes y recuperar fallos desde el navegador, también cuando algo no responde.
## Requirements
### Requirement: Pantallas según la función
La consola SHALL mostrar a cada persona solo las secciones y acciones que permiten sus permisos. Ocultar una acción MUST NOT sustituir la comprobación de cada servicio.

| Sección | Permiso | Acciones con `operate` |
| --- | --- | --- |
| Incidentes | `incidents:read` | Hacerse cargo y cerrar |
| Fallos | `failures:read` | Ver el mensaje original, reprocesar y descartar |
| Catálogo | `catalog:read` | — |
| Auditoría | `audit:read` | — |

El resumen SHALL reunir los incidentes sin cerrar, los fallos pendientes y la salud de los componentes que la persona pueda consultar.

#### Scenario: Persona de solo lectura
- **WHEN** una persona sin `failures:operate` abre un fallo
- **THEN** ve sus datos, sin el mensaje original ni los botones de reprocesar y descartar

#### Scenario: Auditor
- **WHEN** entra una persona que solo tiene `audit:read`
- **THEN** llega a la auditoría y no ve las demás secciones

#### Scenario: Enlace sin permiso
- **WHEN** alguien abre el enlace de una sección que no puede consultar
- **THEN** la consola explica que no tiene acceso, sin mostrar datos

### Requirement: Recorrido de recuperación
La consola SHALL permitir ir del incidente a su posible origen, a los componentes afectados, a los fallos pendientes y al panel de Grafana en el intervalo del problema; y de un fallo, a su traza y a los incidentes del componente.

#### Scenario: Recuperación completa
- **WHEN** un evento agota sus reintentos con un operador en la consola
- **THEN** ve el incidente, llega al fallo, lo reprocesa con un motivo, ve el resultado y cierra el incidente con su causa, sin salir de la consola

#### Scenario: Fallo sin traza
- **WHEN** un fallo no tiene traza conocida
- **THEN** la consola lo indica y no ofrece el enlace

### Requirement: Decisiones confirmadas
La consola SHALL pedir confirmación y un motivo de entre 1 y 500 caracteres antes de reprocesar, descartar o cerrar, e indicar a cuántos elementos afecta. SHALL mostrar el resultado que devuelve el servidor, nunca uno supuesto, y evitar el envío doble.

#### Scenario: Varios fallos con resultado distinto
- **WHEN** se reprocesan tres fallos y uno ya no está en `OPEN`
- **THEN** la consola muestra el resultado de cada uno, con el motivo del rechazado

#### Scenario: Otro operador se adelantó
- **WHEN** el servidor responde 409 a una decisión
- **THEN** la consola explica que el elemento cambió, muestra su estado actual y conserva el texto escrito

#### Scenario: Resultado desconocido
- **WHEN** la conexión se corta después de enviar una decisión y antes de recibir la respuesta
- **THEN** la consola indica que no sabe si se aplicó y consulta el estado actual, sin repetir el envío

#### Scenario: Cambios mientras se escribe
- **WHEN** llega un aviso mientras el operador escribe un motivo o tiene fallos seleccionados
- **THEN** no pierde ni el texto ni la selección

### Requirement: Comportamiento ante fallos
Si una consulta falla, la consola SHALL conservar los últimos datos, indicar de cuándo son y seguir intentándolo. El fallo de una sección MUST NOT impedir usar las demás. Cada error SHALL mostrar el identificador con el que buscar la petición en los logs.

#### Scenario: Servicio de operaciones caído
- **WHEN** `operations-service` deja de responder con la consola abierta
- **THEN** los datos siguen visibles, marcados como no actualizados, y se refrescan solos cuando vuelve

#### Scenario: Primera carga sin servicio
- **WHEN** se abre una sección cuyo servicio no responde
- **THEN** se muestra el error y cuándo se reintentará, no una lista vacía

#### Scenario: Demasiadas peticiones
- **WHEN** el gateway responde 429
- **THEN** la consola espera el tiempo que indica antes de repetir la consulta

### Requirement: Uso con teclado y lector de pantalla
Todas las acciones SHALL poder hacerse con el teclado. El estado y la gravedad MUST NOT distinguirse solo por el color. Las páginas SHALL cumplir las reglas automáticas de WCAG 2.2 nivel AA.

#### Scenario: Reproceso con teclado
- **WHEN** un operador recorre la consola solo con el teclado
- **THEN** puede reprocesar un fallo, y al cerrar el cuadro de confirmación el foco vuelve a donde estaba

#### Scenario: Aviso para lectores de pantalla
- **WHEN** se abre un incidente grave con la consola abierta
- **THEN** se anuncia sin mover el foco

