## 1. Plazos en los servicios

- [x] 1.1 Poner plazo a conexiones, consultas, transacciones y lectura del socket de Oracle en los tres servicios
- [x] 1.2 Revisar y completar los plazos hacia RabbitMQ y DynamoDB
- [x] 1.3 Probar que un bloqueo largo en Oracle termina en un error dentro del plazo

## 2. Gateway

- [x] 2.1 Crear `api-gateway` con sus rutas, telemetría y validación de tokens
- [x] 2.2 Iniciar una traza propia y conservar `X-Correlation-Id`
- [x] 2.3 Limitar las peticiones por cliente, con `Retry-After`
- [x] 2.4 Añadir plazo, llamadas simultáneas y disyuntor por destino, con un cuerpo de error común para 503 y 504
- [x] 2.5 Probar rutas, límites, apertura y cierre del disyuntor, y que los 4xx no cuentan como fallo

## 3. Configuración central

- [x] 3.1 Crear `config-server` con credenciales y los valores de `config/`
- [x] 3.2 Conectar los servicios de forma opcional y mostrar cuáles usan sus valores por defecto
- [x] 3.3 Aplicar los límites sin reinicio, con el permiso `config:refresh` y validación previa

## 4. Entorno y panel

- [x] 4.1 Añadir ambos servicios a `compose.yaml`, dejar de publicar los puertos internos y crear el archivo de depuración
- [x] 4.2 Añadir al panel el estado de los disyuntores, los rechazos por motivo y el origen de la configuración

## 5. Pruebas de fallo de extremo a extremo

- [x] 5.1 Pausar `order-service` bajo carga y comprobar que fallos y eventos mantienen su latencia, y que se recupera solo
- [x] 5.2 Pausar Oracle durante el registro y el procesamiento, y comprobar plazos, recuperación e inventario
- [x] 5.3 Provocar un 504 en una orden que sí se registra y repetirla con la misma clave
- [x] 5.4 Superar el límite con un cliente mientras otro trabaja con normalidad
- [x] 5.5 Detener `config-server`, reiniciar un servicio y comprobar que arranca y que el panel lo indica
- [x] 5.6 Comprobar que los puertos internos no están publicados
- [x] 5.7 Comprobar que los 16 escenarios anteriores siguen pasando

## 6. Cierre de la etapa

- [x] 6.1 Medir la memoria total y la latencia que añade el gateway
- [x] 6.2 Escribir `docs/etapas/04-entrada-y-resiliencia.md` con conceptos, ejercicios comprobados y preguntas de entrevista
- [x] 6.3 Actualizar `README.md`, `docs/arquitectura.md`, `docs/demostracion.md`, `.env.example` y las guías que citan los puertos anteriores
- [x] 6.4 Anotar la prueba que cubre cada escenario de `specs/`
- [x] 6.5 Ejecutar todas las pruebas y `openspec validate edge-and-resilience --strict`
