# Demostración

Provoca un fallo, atiéndelo desde la consola y recupérate sin duplicar la operación. Los comandos son para PowerShell, desde la raíz del repositorio.

## Antes de empezar

Arranca el entorno con antelación, porque la primera vez construye las imágenes:

```powershell
docker compose up -d --build --wait
```

Abre dos páginas:

- **La consola**, en http://localhost:4200. Entra como `operator` con la contraseña `DEMO_USER_PASSWORD` de tu `.env`.
- **Grafana**, en http://localhost:3000. Entra como `admin` con `GRAFANA_ADMIN_PASSWORD`. Los enlaces de la consola llevan aquí.

Y prepara en la terminal al cliente que envía órdenes:

```powershell
$cfg = Get-Content .env | Where-Object { $_ -match '^\w+=' } | ConvertFrom-StringData
$tokens = 'http://localhost:8180/realms/eirp/protocol/openid-connect'
function New-Order {
  $store = Invoke-RestMethod "$tokens/token" -Method Post -Body @{ grant_type = 'client_credentials'; client_id = 'demo-store'; client_secret = $cfg.DEMO_CLIENT_SECRET }
  $headers = @{ Authorization = "Bearer $($store.access_token)"; 'Idempotency-Key' = [guid]::NewGuid(); 'X-Correlation-Id' = "demo-$(Get-Random)" }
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

Deja la consola en **Resumen** y detén Oracle con un evento ya en la cola:

```powershell
docker compose pause event-processor
$bad = New-Order; $bad
Start-Sleep 3
docker compose stop oracle
docker compose unpause event-processor
```

**Qué contar:** la consola no se queda en blanco ni enseña una lista vacía. Conserva los últimos datos, dice de cuándo son y sigue intentándolo. Mientras, el evento se reintenta a los 5, 30 y 120 segundos en colas distintas, sin bloquear a los demás. Busca la traza de `$bad`: cada intento aparece como error.

## 3. El incidente

Vuelve a arrancar Oracle cuando la traza muestre su cuarto intento fallido, unos tres minutos después del primero:

```powershell
docker compose start oracle
docker compose up -d --wait
```

No toques la consola. Los datos se actualizan solos y aparecen dos incidentes: el de Oracle y el del evento fallido. Abre el segundo, el de `event-processor`, y pulsa **Hacerme cargo**.

**Qué contar:** nadie tuvo que darse cuenta. Y los incidentes se guardan en Oracle, que era justo lo que estaba caído: la alerta esperó y se registró al volver, con la hora en que empezó el problema.

## 4. La recuperación

Desde el incidente, sigue el enlace a los **fallos pendientes** y abre el fallo. Enseña el motivo y el enlace a su traza. Después pulsa **Reprocesar**, escribe `Oracle recuperado` y confirma.

En unos segundos pasa a **Resuelto** sin recargar. En Grafana, la búsqueda por la correlación de `$bad` encuentra ahora dos trazas, y la del reproceso enlaza con la original.

**Qué contar:** el operador no necesita saber si el evento llegó a aplicarse. La clave primaria de `processed_event` impide el segundo efecto.

## 5. El cierre

Unos dos minutos después, los incidentes pasan a **Recuperado**. Ciérralos con su causa.

Para ver quién decidió qué, abre una ventana privada y entra como `auditor`, con la misma contraseña: solo ve la auditoría.

**Qué contar:** la consola oculta lo que cada persona no puede hacer, pero quien lo impide es cada servicio.

## Si hay poco tiempo

Haz los pasos 2 y 3 antes de la entrevista y empieza con el incidente abierto.

## Desde la terminal

Todo lo anterior se puede hacer también con las API. Esta función pide un token en nombre de una persona sin conocer su contraseña: abre el navegador, y allí te identificas y apruebas el acceso.

```powershell
$cache = @{}
function Get-Token($user) {
  if ($cache[$user] -and (Get-Date) -lt $cache[$user].until) { return @{ Authorization = "Bearer $($cache[$user].token)" } }
  if ($user -like 'demo-*') {
    $answer = Invoke-RestMethod "$tokens/token" -Method Post -Body @{ grant_type = 'client_credentials'; client_id = $user; client_secret = $cfg.DEMO_CLIENT_SECRET }
  } else {
    $device = Invoke-RestMethod "$tokens/auth/device" -Method Post -Body @{ client_id = 'eirp-cli' }
    Write-Host "Entra como '$user' y aprueba el acceso: $($device.verification_uri_complete)"
    Start-Process $device.verification_uri_complete
    $answer = $null; $limit = (Get-Date).AddSeconds($device.expires_in)
    while (-not $answer) {
      if ((Get-Date) -gt $limit) { throw 'Nadie aprobó el acceso a tiempo.' }
      Start-Sleep $device.interval
      try {
        $answer = Invoke-RestMethod "$tokens/token" -Method Post -Body @{ grant_type = 'urn:ietf:params:oauth:grant-type:device_code'; client_id = 'eirp-cli'; device_code = $device.device_code }
      } catch { if ("$($_.ErrorDetails.Message)" -notmatch 'authorization_pending|slow_down') { throw } }
    }
    $part = $answer.access_token.Split('.')[1].Replace('-', '+').Replace('_', '/')
    $who = ([Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($part.PadRight([Math]::Ceiling($part.Length / 4) * 4, '='))) | ConvertFrom-Json).preferred_username
    if ($who -ne $user) { throw "El navegador tenía abierta la sesión de '$who'. Ciérrala, o abre el enlace en una ventana privada." }
  }
  $cache[$user] = @{ token = $answer.access_token; until = (Get-Date).AddSeconds($answer.expires_in - 30) }
  Get-Token $user
}
```

Por ejemplo, para reprocesar todos los fallos pendientes y ver sus decisiones:

```powershell
$open = (Invoke-RestMethod 'http://localhost:8080/api/v1/failures?state=OPEN' -Headers (Get-Token operator)).items
$request = @{ failureIds = @($open.id); reason = 'Oracle recuperado' } | ConvertTo-Json
(Invoke-RestMethod http://localhost:8080/api/v1/failures/replays -Method Post -Body $request -ContentType application/json -Headers (Get-Token operator)).results
(Invoke-RestMethod http://localhost:8080/api/v1/audit -Headers (Get-Token auditor)).items | Select-Object operatorName, action, reason
```

El token dura 5 minutos y la función lo reutiliza mientras sirva. Si la consola está abierta como `operator` en el mismo navegador, Keycloak ya te reconoce y solo pide la aprobación. Para identificarte como otra persona, copia el enlace en una ventana privada.
