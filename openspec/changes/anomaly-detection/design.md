## Context

La motivación está en `proposal.md` y el comportamiento, en `specs/`. Punto de partida:

- Los servicios envían sus métricas cada 10 s, con histogramas de latencia. Prometheus las conserva 24 h.
- Grafana evalúa reglas cada 10 s y entrega las alertas a `operations-service`, que las agrupa en un incidente por componente.
- El colector ya lee cada 5 s las métricas de RabbitMQ.

Antes de escribir este diseño se midió en el entorno de pruebas, con 5 órdenes por segundo (30-12-2026):

| Comprobación | Resultado |
| --- | --- |
| Oracle tarda 200 ms más por orden, con un disparador temporal | El P95 sube de 28 a 243 ms, visible en Prometheus a los 20 s |
| P95 normal con el entorno recién usado | Entre 105 y 425 ms, sin ningún problema |
| P95 normal más tarde, con el mismo tráfico | Unos 28 ms: lo habitual cambia solo |
| Disyuntor abierto | La latencia del gateway **baja** a 7 ms, porque rechaza al instante |
| Limitar la CPU del contenedor | No sirve como prueba: unas veces lo bloquea y otras no se nota |
| Consultar Prometheus desde otro contenedor | Funciona, sin credenciales, en la red interna |

Después se compararon métodos con series simuladas:

| Método | Falsas alarmas | Aumento de 28 a 228 ms |
| --- | --- | --- |
| Límite fijo de 1 s | 0 | Nunca se detecta |
| Una medida fuera de lo habitual | 168 en 72 h | 10 s |
| 3 de las últimas 5 fuera de lo habitual | 0 en 72 h | 30 s |

En una operación inestable, de 190 ms y con mucha variación, el método elegido dio 2 falsas alarmas en 72 h. Detectó 27 de 30 aumentos de 500 ms, pero solo 1 de 30 de 200 ms. Es una limitación real y el informe la mostrará.

## Goals / Non-Goals

**Goals:**

- Detectar una degradación que ninguna alerta actual ve.
- Poder explicar cada aviso con tres números: medido, habitual y límite.
- Pocas falsas alarmas: una alarma que se ignora no sirve.

**Non-Goals:**

- Encontrar la causa. El incidente señala al servicio lento, y el catálogo, sus dependencias.
- Detectar un empeoramiento muy gradual. El nivel habitual lo sigue poco a poco; para eso están los límites fijos y las pruebas de la etapa 8.

## Decisions

### 1. Mediana y MAD, no aprendizaje automático

Para cada operación se toma el logaritmo del P95 de los últimos 30 minutos y se calcula su mediana y su desviación absoluta mediana (MAD). Una medida se sale de lo habitual si supera **a la vez**:

- la mediana más 3 desviaciones, que se adapta a cuánto varía cada operación;
- 1,5 veces la mediana, para no avisar de variaciones mínimas en operaciones muy estables;
- la mediana más 100 ms, porque pasar de 10 a 30 ms no le importa a nadie.

Hay anomalía si 3 de las 5 últimas medidas se salen, y termina cuando las 5 últimas son normales.

- **Media y desviación típica**: un solo pico sube ambas y oculta la siguiente anomalía. En la simulación detectó menos.
- **Isolation Forest o redes neuronales**: necesitan muchos datos, y no podrían explicar el aviso a quien lo recibe a las tres de la mañana. Aquí hay una variable por operación.
- **Funciones de Prometheus**: `quantile_over_time` calcula la mediana, pero no puede excluir las medidas anómalas ni probarse con series de ejemplo.

El logaritmo se usa porque la latencia es asimétrica: varía en proporción a su valor.

### 2. Publica una métrica; no abre incidentes

`anomaly-service` solo mide. Una regla de Grafana convierte su resultado en una alerta, que recorre el camino existente: repetición, vigilancia, agrupación y recuperación. Así no hay otra credencial, otra cola ni otra forma de crear incidentes.

- **Llamar a `operations-service`**: ahorraría unos segundos, pero obligaría a resolver de nuevo entregas perdidas y repetidas.

La arquitectura preveía esa llamada directa; se corrige. La alerta usa el mayor valor por componente: si dos operaciones del mismo servicio van lentas, es una sola alerta.

### 3. Sin estado propio

Lo aprendido vive en memoria. Al arrancar, el servicio pide a Prometheus los últimos 90 minutos y los procesa en orden con el mismo código que usa en directo. Si cae en cualquier punto no pierde nada, y no hay dos escrituras que coordinar.

Si Prometheus también perdió el historial, empieza de nuevo: 10 minutos en estado desconocido.

### 4. Las medidas anómalas no enseñan

Si se incorporaran, en 15 minutos la lentitud parecería normal y la alerta se apagaría sola. Se apartan. Pero un cambio legítimo, como una versión que hace más trabajo, no puede avisar para siempre: a los 60 minutos se acepta el nivel nuevo.

El riesgo es que un problema real de más de una hora deje de avisar. Se acepta porque el incidente ya existe, con su historial. Al recuperarse sin que nadie lo atendiera se cerraría a los 30 minutos, y queda constancia del cambio de nivel en el panel.

Las bajadas se aprenden sin esperar.

### 5. Python sin bibliotecas

Consulta a Prometheus, estadística y servidor de métricas caben en la biblioteca estándar. Las operaciones vigiladas se declaran en un archivo TOML. El colector recoge las métricas igual que las de RabbitMQ.

- **NumPy y pandas**: son 180 números por operación. Añadirían unos 100 MB a la imagen.
- **SDK de OpenTelemetry**: permitiría enviar los logs a Loki. Sin él, los logs de este servicio solo se ven con `docker compose logs`. Es una pérdida pequeña, porque sus decisiones se ven en el panel.

Estructura: `detector.py` (cálculo puro, sin red ni reloj), `prometheus.py`, `service.py` y `evaluate.py`. La separación permite que la evaluación, las pruebas y el servicio ejecuten el mismo código.

### 6. Qué se vigila

| Operación | Componente |
| --- | --- |
| Registrar una orden | `order-service` |
| Consultar una orden | `order-service` |
| Procesar un evento | `event-processor` |
| Consultar fallos e incidentes | `operations-service` |

Se mide en cada servicio y no en el gateway, para señalar a quien va lento. Cada operación se compara consigo misma: mezclarlas haría que un cambio en la proporción de consultas pareciera lentitud.

Cada medida abarca 30 s y se toma con 15 s de retraso, para que todos los servicios hayan enviado la suya.

### 7. Salud

El servicio ofrece las mismas direcciones de salud y versión que los demás, en la red interna. Su salud es correcta solo si completó una comprobación en los últimos 60 s: responder por HTTP no demuestra que siga vigilando. Que Prometheus no conteste no lo pone en mal estado, porque la caída de la observabilidad ya abre su propio incidente.

## Qué ocurre si algo cae

| Cae | Efecto |
| --- | --- |
| `anomaly-service` | Incidente propio. Las alertas de anomalía en curso conservan su estado, y las demás no lo notan |
| Observabilidad | Estado desconocido. Ya existe la alerta por falta de señal |
| Un servicio vigilado | Sin peticiones con éxito, estado desconocido. Avisa la alerta de componente caído |
| El equipo se suspende | El hueco no cuenta como medida |

## Cómo se prueba

- **Sin red**: cada regla, las series de ejemplo y los límites de calidad, en segundos.
- **De extremo a extremo**: el disparador de Oracle que añade 200 ms por orden, sobre tráfico constante. Es una causa realista y controlable, y se crea solo en el entorno de pruebas. El aprendizaje se acorta de 10 a 2 minutos con una variable, como ya se hace con los reintentos.

## Risks / Trade-offs

- [La simulación puede parecerse poco a la realidad] → El informe incluye también series grabadas del entorno.
- [El tráfico del proyecto es artificial, sin horarios] → No se promete detectar patrones diarios. En un sistema real, 30 minutos de historia darían avisos cada mañana al subir el tráfico; habría que comparar con la misma hora de otros días.
- [En una operación inestable solo se ven los aumentos grandes] → Se muestra el límite en el panel. Bajarlo cambia detecciones por falsas alarmas.
- [Los intervalos del histograma redondean el P95] → El mínimo de 100 ms queda por encima de ese error en las latencias habituales; se comprobará.

## Migration Plan

`docker compose up -d --build --wait`. No hay variables obligatorias nuevas ni cambios en los datos. Volver atrás consiste en desplegar la versión anterior.
