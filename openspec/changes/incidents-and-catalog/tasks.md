## 1. Catálogo

- [x] 1.1 Escribir `catalog/components.yaml` y validarlo al arrancar y en las pruebas
- [x] 1.2 Comprobar la salud de cada componente en paralelo y con plazo, y publicarla como métrica
- [x] 1.3 Obtener la versión de cada servicio y conservar la última conocida
- [x] 1.4 Calcular el impacto, con dependencias imprescindibles, degradadas y circulares
- [x] 1.5 Exponer el catálogo y el impacto con el permiso `catalog:read`

## 2. Incidentes

- [x] 2.1 Modelar los estados y sus transiciones en el dominio, con pruebas de cada cambio permitido y rechazado
- [x] 2.2 Crear la migración: incidentes, alertas, historial y auditoría ampliada, con datos anteriores conservados
- [x] 2.3 Registrar alertas de forma repetible y agruparlas por componente, con pruebas de entregas simultáneas
- [x] 2.4 Guardar el contexto al abrir y mostrar el posible origen
- [x] 2.5 Detectar el final sin aviso, la falta de alertas y el cierre automático
- [x] 2.6 Exponer consulta, asignación y cierre, con su auditoría en la misma transacción

## 3. Alertas

- [x] 3.1 Recibir alertas de Grafana con credencial propia, fuera del gateway
- [x] 3.2 Versionar en `infra/observability` las seis reglas, la señal de vigilancia y la entrega
- [x] 3.3 Comprobar que cada regla nombra componentes del catálogo y que en reposo no hay alertas

## 4. Entorno y panel

- [x] 4.1 Añadir los permisos al realm y subir su versión, y las rutas al gateway
- [x] 4.2 Añadir al panel la salud de los componentes y los incidentes sin cerrar

## 5. Pruebas de fallo de extremo a extremo

- [x] 5.1 Agotar un evento y comprobar el recorrido completo: incidente, contexto, reproceso, recuperación, cierre y auditoría
- [x] 5.2 Detener y pausar `order-service`, y comprobar un solo incidente y su impacto
- [x] 5.3 Detener DynamoDB y comprobar que figura como posible origen
- [x] 5.4 Pausar Oracle, receptor de la alerta incluido, y comprobar que el incidente se registra al volver
- [x] 5.5 Detener `operations-service` durante el final de un problema y comprobar que el incidente se recupera
- [x] 5.6 Detener Keycloak más tiempo del que dura un token y comprobar que su alerta llega
- [x] 5.7 Detener la observabilidad y comprobar el incidente sobre ella, y que los demás no se dan por terminados
- [x] 5.8 Comprobar que los 22 escenarios anteriores siguen pasando

## 6. Cierre de la etapa

- [x] 6.1 Medir la memoria total y el tiempo desde cada fallo hasta su incidente
- [x] 6.2 Escribir `docs/etapas/05-incidentes-y-catalogo.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [x] 6.3 Actualizar `README.md`, `docs/arquitectura.md`, `docs/demostracion.md` y `.env.example`
- [x] 6.4 Anotar la prueba que cubre cada escenario de `specs/`
- [x] 6.5 Ejecutar todas las pruebas y `openspec validate incidents-and-catalog --strict`
