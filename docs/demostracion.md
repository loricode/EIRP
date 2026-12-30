# Demostración

Provoca un fallo, síguelo en las trazas y recupérate sin duplicar la operación. Los comandos son para PowerShell, desde la raíz del repositorio.

## Antes de empezar

Arranca el entorno con antelación, porque la primera vez construye las imágenes:

```powershell
docker compose up -d --build --wait
```

Abre http://localhost:3000, entra como `admin` con la contraseña `GRAFANA_ADMIN_PASSWORD` de tu `.env` y busca el panel **EIRP: flujo de órdenes**. Prepara también estas funciones en la terminal:

```powershell
$cfg = Get-Content .env | Where-Object { $_ -match '^\w+=' } | ConvertFrom-StringData
function Get-Token($user) {
  $form = if ($user -eq 'demo-store') { @{ grant_type = 'client_credentials'; client_id = $user; client_secret = $cfg.DEMO_CLIENT_SECRET } }
    else { @{ grant_type = 'password'; client_id = 'eirp-cli'; username = $user; password = $cfg.DEMO_USER_PASSWORD } }
  @{ Authorization = 'Bearer ' + (Invoke-RestMethod http://localhost:8180/realms/eirp/protocol/openid-connect/token -Method Post -Body $form).access_token }
}
function New-Order {
  $headers = (Get-Token demo-store) + @{ 'Idempotency-Key' = [guid]::NewGuid(); 'X-Correlation-Id' = "demo-$(Get-Random)" }
  $body = '{"customerId":"CUST-001","lines":[{"sku":"KEYBOARD-01","quantity":2}]}'
  $order = Invoke-RestMethod http://localhost:8080/api/v1/orders -Method Post -Body $body -ContentType application/json -Headers $headers
  [pscustomobject]@{ eventId = $order.eventId; correlation = $headers['X-Correlation-Id'] }
}
```

## 1. El camino normal

```powershell
$ok = New-Order; $ok
```

En Grafana, abre *Explore*, elige *Tempo* y busca `{ span.eirp.correlation_id = "demo-..." }` con el valor mostrado.

**Qué contar:** una sola traza empieza en el gateway y cruza dos servicios que no se llaman entre sí. El hueco antes de `outbox publish` es la espera en el outbox. El contexto viajó guardado en Oracle.

## 2. El fallo

Se detiene Oracle con un evento ya en la cola:

```powershell
docker compose pause event-processor
$bad = New-Order; $bad
Start-Sleep 3
docker compose stop oracle
docker compose unpause event-processor
```

**Qué contar:** los reintentos esperan 5, 30 y 120 segundos en colas distintas, sin bloquear a los demás eventos. Mientras tanto, busca la traza de `$bad`: cada intento aparece como error, y sus logs dicen por qué. En el panel sube *Decisiones del procesador* (`Retry`).

## 3. La recuperación

Vuelve a arrancar Oracle cuando la traza muestre su cuarto intento fallido, unos tres minutos después del primero:

```powershell
docker compose start oracle
docker compose up -d --wait
$failure = (Invoke-RestMethod "http://localhost:8080/api/v1/failures?state=OPEN" -Headers (Get-Token operator)).items |
  Where-Object eventId -eq $bad.eventId
(Invoke-RestMethod "http://localhost:8080/api/v1/failures/$($failure.id)" -Headers (Get-Token operator)).traceId

$request = @{ failureIds = @($failure.id); reason = 'Oracle recuperado' } | ConvertTo-Json
Invoke-RestMethod http://localhost:8080/api/v1/failures/replays -Method Post -Body $request -ContentType application/json -Headers (Get-Token operator)
```

Repite la búsqueda por `$bad.correlation`: ahora hay dos trazas, y la del reproceso enlaza con la original.

**Qué contar:** el operador no necesita saber si el evento llegó a aplicarse. La clave primaria de `processed_event` impide el segundo efecto.

## 4. La prueba

```powershell
(Invoke-RestMethod "http://localhost:8080/api/v1/failures/$($failure.id)" -Headers (Get-Token operator)).failure | Select-Object state, outcome
(Invoke-RestMethod "http://localhost:8080/api/v1/audit?failureId=$($failure.id)" -Headers (Get-Token auditor)).items | Select-Object operatorName, action, reason
```

El fallo queda en `RESOLVED` con resultado `PROCESSED`, y la auditoría dice quién lo decidió y por qué.

## 5. El incidente

Nadie tuvo que darse cuenta: la caída de Oracle y el evento fallido abrieron cada uno su incidente.

```powershell
$incidents = (Invoke-RestMethod http://localhost:8080/api/v1/incidents -Headers (Get-Token operator)).items
$incidents | Select-Object component, state, severity, startedAt, relapses
$one = $incidents | Where-Object component -eq 'oracle' | Select-Object -First 1
Invoke-RestMethod "http://localhost:8080/api/v1/incidents/$($one.id)" -Headers (Get-Token operator) | ConvertTo-Json -Depth 6
```

Unos dos minutos después de la recuperación están en `RECOVERED`. Ciérralo con la causa:

```powershell
$cause = @{ cause = 'Oracle detenido a mano' } | ConvertTo-Json
Invoke-RestMethod "http://localhost:8080/api/v1/incidents/$($one.id)/close" -Method Post -Body $cause -ContentType application/json -Headers (Get-Token operator) | Select-Object state, cause
```

**Qué contar:** los incidentes se guardan en Oracle, que era justo lo que estaba caído. La alerta esperó y se registró al volver, con la hora en que empezó el problema.

## Si hay poco tiempo

Haz el paso 2 antes de la entrevista y empieza enseñando la traza fallida.
