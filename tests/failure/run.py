"""Pruebas de fallo de extremo a extremo.

Levantan un entorno propio (proyecto de Compose "eirp-failure", con sus puertos y volúmenes), detienen
componentes reales y comprueban que ninguna orden se pierde ni se aplica dos veces. Solo usan la
biblioteca estándar de Python, salvo los escenarios de la consola (console_*), que la recorren con un
navegador real y necesitan Node 24 y Microsoft Edge (u otro: BROWSER_CHANNEL=chrome).

    python tests/failure/run.py            # todos los escenarios y limpieza final
    python tests/failure/run.py oracle     # solo uno
    python tests/failure/run.py --keep     # conserva el entorno al terminar
"""
import argparse
import base64
import calendar
import ctypes
import html
import http.cookiejar
import json
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = "eirp-failure"
# Las API se usan a través del gateway. Los puertos directos sirven para ver el estado de cada servicio.
GATEWAY = "http://127.0.0.1:18080"
ORDERS, EVENTS, OPERATIONS = "http://127.0.0.1:18081", "http://127.0.0.1:18082", "http://127.0.0.1:18083"
RABBIT = "http://127.0.0.1:25672"
GRAFANA = "http://127.0.0.1:13001"
CONSOLE = "http://localhost:14200"
TOKENS = "http://localhost:18180/realms/eirp/protocol/openid-connect/token"
# Copia de la configuración central: los escenarios la modifican.
CONFIG = pathlib.Path(tempfile.gettempdir()) / "eirp-failure-config"
# Contraseñas de un entorno efímero que solo escucha en 127.0.0.1.
ENV = {
    "ORACLE_ADMIN_PASSWORD": "failure1", "ORDERS_DB_PASSWORD": "failure2", "FULFILLMENT_DB_PASSWORD": "failure3",
    "RABBITMQ_USER": "eirp", "RABBITMQ_PASSWORD": "failure4", "RETRY_DELAYS": "1s,2s,3s",
    "ORACLE_PORT": "11521", "RABBITMQ_PORT": "15673", "RABBITMQ_UI_PORT": "25672", "DYNAMODB_PORT": "18000",
    "ORDER_SERVICE_PORT": "18081", "EVENT_PROCESSOR_PORT": "18082", "OPERATIONS_SERVICE_PORT": "18083",
    "OPERATIONS_OWNER_DB_PASSWORD": "failure5", "OPERATIONS_DB_PASSWORD": "failure6", "KEYCLOAK_PORT": "18180",
    "KEYCLOAK_ADMIN_PASSWORD": "failure7", "DEMO_USER_PASSWORD": "failure8", "DEMO_CLIENT_SECRET": "failure9",
    "OPERATIONS_CLIENT_SECRET": "failure10", "GRAFANA_ADMIN_PASSWORD": "failure11", "GRAFANA_PORT": "13001",
    "CONFIG_SERVER_PASSWORD": "failure12", "CONFIG_SERVER_PORT": "18888", "GATEWAY_PORT": "18080",
    "ALERTS_PASSWORD": "failure13", "CONFIG_DIR": CONFIG.as_posix(),
    "CONSOLE_CLIENT_SECRET": "failure14", "CONSOLE_PORT": "14200",
}

# "localhost" se prueba antes por IPv6, donde nadie escucha, y Windows tarda 2 s en descartarlo.
_resolve = socket.getaddrinfo
socket.getaddrinfo = lambda host, *args, **options: _resolve("127.0.0.1" if host == "localhost" else host, *args, **options)


def compose(*args, stdin=None):
    # Las variables del proceso tienen prioridad sobre las del archivo .env.
    result = subprocess.run(["docker", "compose", "-p", PROJECT, "-f", "compose.yaml", "-f", "compose.debug.yaml", *args], cwd=ROOT, env={**os.environ, **ENV}, input=stdin,
                            capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        raise RuntimeError(f"docker compose {' '.join(args)}\n{result.stdout}{result.stderr}")
    return result.stdout


def request(url, body=None, headers=None, token=None):
    return exchange(url, body, headers, token)[:2]


def exchange(url, body=None, headers=None, token=None, timeout=15):
    """Estado, cuerpo y cabeceras de la respuesta, y segundos que tardó."""
    started = time.perf_counter()  # El otro reloj avanza de 16 en 16 ms en Windows.
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json", **(headers or {})}
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers), timeout=timeout) as response:
            return response.status, response.read().decode(), response.headers, time.perf_counter() - started
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode(), error.headers, time.perf_counter() - started


def form(url, **fields):
    with urllib.request.urlopen(url, urllib.parse.urlencode(fields).encode(), timeout=10) as response:
        return json.load(response)


def device_request():
    return form(TOKENS.replace("/token", "/auth/device"), client_id="eirp-cli")


def device_token(device):
    return form(TOKENS, grant_type="urn:ietf:params:oauth:grant-type:device_code", client_id="eirp-cli", device_code=device["device_code"])


def person(name):
    """Autoriza a la terminal como lo haría una persona: identificándose en la página de Keycloak."""
    device = device_request()
    # La cookie es Secure. Los navegadores la aceptan en localhost; Python, solo si se le indica.
    policy = http.cookiejar.DefaultCookiePolicy(secure_protocols=("http", "https"))
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy)))
    page = browser.open(device["verification_uri_complete"], timeout=10).read().decode()
    for extra in ({"username": name, "password": ENV["DEMO_USER_PASSWORD"]}, {"accept": "Yes"}):
        action = html.unescape(re.search(r'<form[^>]*action="([^"]+)"', page)[1])
        hidden = {re.search(r'name="([^"]*)"', field)[1]: html.unescape(re.search(r'value="([^"]*)"', field)[1])
                  for field in re.findall(r'<input[^>]*type="hidden"[^>]*>', page) if 'value="' in field}
        page = browser.open(urllib.parse.urljoin(TOKENS, action), urllib.parse.urlencode({**hidden, **extra}).encode(), timeout=10).read().decode()
    return device_token(device)


_tokens, _tokens_lock = {}, threading.Lock()


def token(name):
    """Token de Keycloak para un usuario o un sistema, reutilizado mientras le queden 60 s."""
    with _tokens_lock:
        value, expires = _tokens.get(name, (None, 0))
        if time.monotonic() < expires - 60:
            return value
        if name in ("operator", "viewer", "auditor", "maintainer"):
            answer = person(name)
        else:
            answer = form(TOKENS, grant_type="client_credentials", client_id=name, client_secret=ENV["DEMO_CLIENT_SECRET"])
        _tokens[name] = (answer["access_token"], time.monotonic() + answer["expires_in"])
        return answer["access_token"]


def wait_until(description, condition, timeout=90):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            last = condition()
            if last:
                return last
        except (OSError, RuntimeError, ValueError) as error:
            last = error
        time.sleep(0.5)
    raise AssertionError(f"No se cumplió en {timeout} s: {description}. Último valor: {last}")


def healthy(url):
    return request(url + "/actuator/health")[0] == 200


def place_order(quantity=1, sku="KEYBOARD-01", customer="FAILURE-TEST", key=None, correlation=None):
    """Registra una orden reintentando con la misma clave, como haría un cliente real."""
    headers = {"Idempotency-Key": key or str(uuid.uuid4()), "X-Correlation-Id": correlation or str(uuid.uuid4())}
    body = {"customerId": customer, "lines": [{"sku": sku, "quantity": quantity}]}

    def attempt():
        status, text = request(GATEWAY + "/api/v1/orders", body, headers, token("demo-store"))
        return json.loads(text)["eventId"] if status == 202 else None

    return wait_until("orden aceptada", attempt, 60)


def place_orders(count):
    with ThreadPoolExecutor(8) as pool:
        return list(pool.map(lambda _: place_order(), range(count)))


def event(event_id):
    status, text = request(f"{GATEWAY}/api/v1/events/{event_id}", token=token("operator"))
    return json.loads(text) if status == 200 else None


def wait_status(event_ids, status, timeout=90):
    pending = set(event_ids)

    def check():
        with ThreadPoolExecutor(8) as pool:
            for event_id, view in list(zip(list(pending), pool.map(event, list(pending)))):
                if view and view["status"] == status:
                    pending.discard(event_id)
        return not pending

    wait_until(f"{len(event_ids)} eventos en {status}", check, timeout)


def metric(name):
    text = request(ORDERS + "/actuator/prometheus", token=token("metrics-reader"))[1]
    return float(next(line for line in text.splitlines() if line.startswith(name)).split()[-1])


def sql(user, password, query):
    out = compose("exec", "-T", "oracle", "sqlplus", "-s", "-L", f"{user}/{password}@//localhost/FREEPDB1",
                  stdin=f"SET HEADING OFF FEEDBACK OFF PAGESIZE 0\n{query};\nEXIT\n")
    return out.strip()


def stock(sku="KEYBOARD-01"):
    return int(sql("FULFILLMENT", ENV["FULFILLMENT_DB_PASSWORD"], f"SELECT available FROM inventory WHERE sku = '{sku}'"))


def rabbit_api(path, body=None):
    credentials = base64.b64encode(f"{ENV['RABBITMQ_USER']}:{ENV['RABBITMQ_PASSWORD']}".encode()).decode()
    status, text = request(RABBIT + "/api" + path, body, {"Authorization": "Basic " + credentials})
    if status >= 300:
        raise RuntimeError(f"RabbitMQ {path}: {status} {text}")
    return json.loads(text)


def send_dead_letter(event_id, quantity=1, correlation="failure-test", trace=None, customer="FAILURE-TEST"):
    """Simula un evento que agotó sus reintentos, sin esperar a que lo haga."""
    payload = json.dumps({
        "eventId": event_id, "eventType": "OrderAccepted", "schemaVersion": 1, "occurredAt": "2026-12-29T10:00:00Z",
        "correlationId": correlation, "data": {"orderId": str(uuid.uuid4()), "customerId": customer,
                                                  "lines": [{"sku": "KEYBOARD-01", "quantity": quantity}]}})
    headers = {"x-eirp-attempts": 4, "x-eirp-reason": "simulated"}
    if trace:
        headers["traceparent"] = f"00-{trace}-00f067aa0ba902b7-01"
    answer = rabbit_api("/exchanges/%2F/amq.default/publish", {
        "routing_key": "order-events.dlq", "payload": payload, "payload_encoding": "string",
        "properties": {"delivery_mode": 2, "message_id": event_id, "content_type": "application/json",
                       "headers": headers}})
    if not answer["routed"]:
        raise RuntimeError("La DLQ no recibió el mensaje")


def failures():
    """Todos los fallos por eventId."""
    found, before = {}, ""
    while True:
        status, text = request(f"{GATEWAY}/api/v1/failures?limit=100{before}", token=token("viewer"))
        if status != 200:
            raise RuntimeError(f"Fallos: {status} {text}")
        page = json.loads(text)
        found.update({f["eventId"]: f for f in page["items"]})
        if page["next"] is None:
            return found
        before = f"&before={page['next']}"


def wait_failures(event_ids, state, timeout=90):
    def check():
        known = failures()
        return all(e in known and known[e]["state"] == state for e in event_ids) and known
    return wait_until(f"{len(event_ids)} fallos en {state}", check, timeout)


def replay(event_ids, reason):
    known = failures()
    status, text = request(GATEWAY + "/api/v1/failures/replays",
                           {"failureIds": [known[e]["id"] for e in event_ids], "reason": reason}, token=token("operator"))
    expect(status, 202, "respuesta al reproceso")
    expect(sum(r["accepted"] for r in json.loads(text)["results"]), len(event_ids), "reprocesos aceptados")


def grafana(path, body=None, **params):
    """Consulta con las credenciales de administrador."""
    credentials = base64.b64encode(f"admin:{ENV['GRAFANA_ADMIN_PASSWORD']}".encode()).decode()
    query = "?" + urllib.parse.urlencode(params) if params else ""
    status, text = request(GRAFANA + path + query, body, {"Authorization": "Basic " + credentials})
    if status >= 300:
        raise RuntimeError(f"Grafana {path}: {status} {text[:300]}")
    return json.loads(text)


def prometheus(query):
    """Valores de una consulta, sin los desconocidos."""
    result = grafana("/api/datasources/proxy/uid/prometheus/api/v1/query", query=query)["data"]["result"]
    return [float(r["value"][1]) for r in result if r["value"][1] != "NaN"]


def logs(selector, since, limit=5000):
    result = grafana("/api/datasources/proxy/uid/loki/loki/api/v1/query_range",
                     query=selector, start=int(since * 1e9), end=int((time.time() + 5) * 1e9), limit=limit)
    return [(stream["stream"], line) for stream in result["data"]["result"] for _, line in stream["values"]]


def search_traces(query, since):
    found = grafana("/api/datasources/proxy/uid/tempo/api/search",
                    q=query, start=int(since), end=int(time.time()) + 5, limit=1000)
    return [t["traceID"].rjust(32, "0") for t in found.get("traces") or []]


def spans(trace_id):
    """Operaciones de una traza: servicio, nombre, si falló, atributos y trazas enlazadas."""
    document = grafana(f"/api/datasources/proxy/uid/tempo/api/traces/{trace_id}")
    found = []
    for resource in document.get("batches") or document.get("resourceSpans"):
        service = next(a["value"]["stringValue"] for a in resource["resource"]["attributes"] if a["key"] == "service.name")
        for span in (s for scope in resource["scopeSpans"] for s in scope["spans"]):
            found.append({
                "service": service, "name": span["name"],
                "error": span.get("status", {}).get("code") in (2, "STATUS_CODE_ERROR"),
                "text": json.dumps(span, ensure_ascii=False),
                "links": [base64.b64decode(link["traceId"]).hex() for link in span.get("links", [])]})
    return found


def wait_trace(correlation, since, count=1):
    """Las trazas de una operación, cuando ya llegaron todas."""
    query = f'{{ span.eirp.correlation_id = "{correlation}" }}'
    return wait_until(f"{count} trazas de {correlation}",
                      lambda: (lambda t: t if len(t) == count else None)(search_traces(query, since)), 60)


def firing():
    """Nombres de las alertas activas en Grafana."""
    groups = grafana("/api/prometheus/grafana/api/v1/rules")["data"]["groups"]
    return sorted(r["name"] for g in groups for r in g["rules"] if r["state"] == "firing")


def incidents(**filters):
    query = urllib.parse.urlencode({"limit": 100, **filters})
    status, text = request(f"{OPERATIONS}/api/v1/incidents?{query}", token=token("viewer"))
    if status != 200:
        raise RuntimeError(f"Incidentes: {status} {text}")
    return json.loads(text)["items"]


def incident_detail(incident):
    return json.loads(request(f"{OPERATIONS}/api/v1/incidents/{incident['id']}", token=token("viewer"))[1])


def wait_incident(component, states=("OPEN",), timeout=90):
    """El último incidente del componente, cuando esté en uno de esos estados."""
    return wait_until(f"incidente de {component} en {states}", lambda: next(
        (i for i in incidents(component=component)[:1] if i["state"] in states), None), timeout)


def operate(path, body=None):
    status, text = request(GATEWAY + path, body or {}, token=token("operator"))
    if status != 200:
        raise AssertionError(f"{path}: {status} {text}")
    return json.loads(text)


def settle():
    """Deja el entorno sin fallos pendientes, sin alertas y con todos los incidentes cerrados."""
    for failure in failures().values():
        if failure["state"] == "OPEN":
            operate(f"/api/v1/failures/{failure['id']}/discard", {"reason": "Limpieza"})
    wait_until("no queda ninguna alerta activa", lambda: firing() == ["Watchdog"]
               and not [i for i in incidents() if i["state"] in ("OPEN", "ACKNOWLEDGED")], 330)
    for incident in incidents(state="RECOVERED"):
        operate(f"/api/v1/incidents/{incident['id']}/close", {"cause": "Limpieza"})


def expect(actual, expected, what):
    if actual != expected:
        raise AssertionError(f"{what}: se esperaba {expected} y se obtuvo {actual}")
    print(f"    {what}: {actual}")


def scenario_quiet():
    """Recién arrancado y sin trabajo, no hay alertas ni incidentes, y todas las reglas se evalúan bien."""
    wait_until("llegan las métricas de salud", lambda: len(prometheus("eirp_component_up")) == 11)
    wait_until("la señal de vigilancia está activa", lambda: firing() == ["Watchdog"], 60)
    time.sleep(45)
    expect(firing(), ["Watchdog"], "alertas activas")
    rules = [r for g in grafana("/api/prometheus/grafana/api/v1/rules")["data"]["groups"] for r in g["rules"]]
    expect({r["name"]: r["health"] for r in rules if r["health"] != "ok"}, {}, f"reglas con errores, de {len(rules)}")
    expect(incidents(), [], "incidentes")
    components = json.loads(request(GATEWAY + "/api/v1/catalog/components", token=token("viewer"))[1])["items"]
    expect({c["health"]["status"] for c in components}, {"UP"}, f"salud de los {len(components)} componentes")
    expect({c["version"] for c in components if c["component"]["kind"] == "SERVICE"}, {"0.6.0"}, "versión de los servicios")


def scenario_isolation():
    """Cada servicio usa su esquema y no puede leer el del otro."""
    passwords = {"OPERATIONS_APP": ENV["OPERATIONS_DB_PASSWORD"]}
    for user, table in (("ORDERS", "FULFILLMENT.inventory"), ("FULFILLMENT", "ORDERS.orders"),
                        ("OPERATIONS_APP", "FULFILLMENT.inventory")):
        password = passwords.get(user) or ENV[f"{user}_DB_PASSWORD"]
        output = sql(user, password, f"SELECT COUNT(*) FROM {table}")
        expect("ORA-00942" in output or "ORA-01031" in output, True, f"{user} no puede leer {table}")


def scenario_rabbitmq():
    """RabbitMQ caído: se aceptan 100 órdenes y se procesan todas cuando vuelve."""
    # "increase" no ve la primera medida de una serie: debe existir antes de la caída.
    wait_status([place_order()], "PROCESSED")
    wait_until("hay medidas anteriores", lambda: prometheus('eirp_order_completion_seconds_count{outcome="PROCESSED"}'), 30)
    before = stock()
    compose("kill", "rabbitmq")
    events = place_orders(100)
    expect(int(metric("eirp_outbox_pending")), 100, "eventos pendientes con RabbitMQ caído")
    expect(metric("eirp_outbox_oldest_age_seconds") > 0, True, "la antigüedad del pendiente aumenta")
    compose("start", "rabbitmq")
    wait_status(events, "PROCESSED", 120)
    expect(int(metric("eirp_outbox_pending")), 0, "eventos pendientes tras recuperarlo")
    expect(before - stock(), 100, "unidades descontadas")
    waited = wait_until("la duración de la orden refleja la espera", lambda: (lambda m: m if m and m[0] > 5 else None)(
        prometheus("histogram_quantile(0.5, sum by (le) (increase(eirp_order_completion_seconds_bucket[1m])))")), 40)[0]
    # Sobre el total acumulado: "increase" no ve las peticiones anteriores a la primera medida de una serie nueva.
    answered = wait_until("hay medidas de la petición", lambda: prometheus(
        'histogram_quantile(0.5, sum by (le) (http_server_requests_seconds_bucket{service_name="order-service",method="POST"}))'))[0]
    print(f"    mediana: {waited:.1f} s la orden completa, {answered * 1000:.0f} ms la petición")
    expect(0 < answered < 1, True, "la petición siguió siendo rápida")


def scenario_processor():
    """Procesador detenido a la fuerza tres veces, siempre con trabajo a medias."""
    total, before = 600, stock()
    compose("kill", "event-processor")
    events = place_orders(total)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    done = 0
    for crash in range(1, 4):
        compose("start", "event-processor")
        wait_until("el procesador avanza", lambda: before - stock() > done)
        compose("kill", "event-processor")
        done = before - stock()
        # Sin esto la prueba podría pasar sin haber interrumpido nada.
        expect(done < total, True, f"caída {crash} con {done} de {total} eventos aplicados, quedan pendientes")
    compose("start", "event-processor")
    wait_status(events, "PROCESSED", 120)
    expect(before - stock(), total, "unidades descontadas")


def scenario_oracle():
    """Oracle caído más tiempo que los reintentos: los eventos se apartan, se registran y se recuperan."""
    before, started = stock(), time.time()
    compose("pause", "event-processor")
    events = place_orders(12)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    compose("kill", "oracle")
    compose("unpause", "event-processor")
    wait_status(events, "DEAD_LETTERED", 120)
    expect([h["status"] for h in event(events[0])["history"]], ["RETRYING"] * 3 + ["DEAD_LETTERED"], "historial")
    compose("start", "oracle")
    wait_until("servicios disponibles", lambda: all(map(healthy, (GATEWAY, ORDERS, EVENTS, OPERATIONS))), 120)
    known = wait_failures(events, "OPEN")
    print("    motivo:", known[events[0]]["reason"][:100])
    detail = json.loads(request(f"{OPERATIONS}/api/v1/failures/{known[events[0]]['id']}", token=token("viewer"))[1])
    trace = detail["traceId"]
    failed = lambda: [s for s in spans(trace) if s["error"] and "eirp.attempt" in s["text"]]
    wait_until("traza con sus cuatro intentos", lambda: len(failed()) == 4)
    expect(len(failed()), 4, "intentos fallidos en la traza del fallo")
    written = wait_until("logs de la traza", lambda: logs(f'{{service_name="event-processor"}} | trace_id="{trace}"', started))
    expect(any("dead letter" in line and events[0] in line for _, line in written), True, "el motivo está en sus logs")
    expect({known[e]["attempts"] for e in events}, {4}, "intentos registrados")
    expect(before - stock(), 0, "unidades descontadas antes del reproceso")
    replay(events, "Oracle recuperado")
    known = wait_failures(events, "RESOLVED")
    expect({known[e]["outcome"] for e in events}, {"PROCESSED"}, "resultado")
    expect(before - stock(), 12, "unidades descontadas después")


def scenario_operations():
    """operations-service detenido a la fuerza tres veces durante el reproceso de 100 fallos."""
    before = stock()
    events = [str(uuid.uuid4()) for _ in range(100)]
    with ThreadPoolExecutor(8) as pool:
        list(pool.map(send_dead_letter, events))
    wait_failures(events, "OPEN")
    # Con el procesador parado, ningún reproceso puede haber terminado al llegar la primera caída.
    compose("pause", "event-processor")
    replay(events, "Prueba de caída")
    compose("kill", "operations-service")
    compose("unpause", "event-processor")
    for crash in range(1, 3):
        compose("start", "operations-service")
        wait_until("operations-service disponible", lambda: healthy(OPERATIONS))
        compose("kill", "operations-service")
        pending = int(sql("OPERATIONS_OWNER", ENV["OPERATIONS_OWNER_DB_PASSWORD"],
                          "SELECT COUNT(*) FROM failed_event WHERE state IN ('REPLAY_REQUESTED', 'REPLAYING')"))
        print(f"    reprocesos sin cerrar tras la caída {crash + 1}: {pending}")
    compose("start", "operations-service")
    wait_until("operations-service disponible", lambda: healthy(OPERATIONS))
    wait_failures(events, "RESOLVED")
    expect(before - stock(), 100, "unidades descontadas")
    status, text = request(OPERATIONS + "/api/v1/audit?limit=100", token=token("auditor"))
    entries = [e for e in json.loads(text)["items"] if e["reason"] == "Prueba de caída"]
    expect(len({e["failureId"] for e in entries}), 100, "decisiones auditadas")
    expect({e["operatorName"] for e in entries}, {"operator"}, "autor de las decisiones")


def scenario_applied():
    """Reproceso de un evento que ya se había aplicado."""
    applied = place_order(3)
    wait_status([applied], "PROCESSED")
    before = stock()
    send_dead_letter(applied, 3)
    wait_failures([applied], "OPEN")
    replay([applied], "El operador no sabe que ya se aplicó")
    wait_failures([applied], "RESOLVED")
    expect(before - stock(), 0, "unidades descontadas")


def scenario_access():
    """Cada función puede hacer solo lo suyo, con tokens reales de Keycloak."""
    body = {"customerId": "FAILURE-TEST", "lines": [{"sku": "MOUSE-01", "quantity": 1}]}
    order = lambda **how: request(GATEWAY + "/api/v1/orders", body, {"Idempotency-Key": "same-key"}, **how)
    expect(order()[0], 401, "orden sin token")
    expect(order(token=token("viewer"))[0], 403, "orden con un usuario lector")
    status, text = order(token=token("demo-store"))
    expect(status, 202, "orden de demo-store")
    first = json.loads(text)["orderId"]
    expect(json.loads(order(token=token("demo-marketplace"))[1])["orderId"] != first, True,
           "misma clave, otro sistema: otra orden")
    expect(request(f"{GATEWAY}/api/v1/orders/{first}", token=token("demo-marketplace"))[0], 404, "orden ajena")
    replays = {"failureIds": [str(uuid.uuid4())], "reason": "x"}
    expect(request(GATEWAY + "/api/v1/failures/replays", replays, token=token("viewer"))[0], 403, "reproceso por un lector")
    expect(request(GATEWAY + "/api/v1/audit", token=token("operator"))[0], 403, "auditoría para un operador")
    expect(request(GATEWAY + "/api/v1/audit", token=token("auditor"))[0], 200, "auditoría para un auditor")


def scenario_keycloak():
    """Keycloak caído: los tokens vigentes siguen funcionando."""
    names = ("demo-store", "operator", "viewer", "metrics-reader")
    for name in names:
        token(name)
    wait_status([place_order()], "PROCESSED")
    failures()
    compose("kill", "keycloak")
    wait_status(place_orders(10), "PROCESSED")
    failures()
    print("    10 órdenes procesadas y fallos consultados sin Keycloak")
    compose("start", "keycloak")
    wait_until("Keycloak disponible", lambda: request("http://localhost:18180/realms/eirp")[0] == 200, 120)


def scenario_dynamodb():
    """DynamoDB caído: la reserva se hace una vez y el estado se completa cuando vuelve."""
    before = stock()
    compose("kill", "dynamodb")
    events = place_orders(20)
    wait_until("reservas hechas sin DynamoDB", lambda: before - stock() == 20)
    # Más tiempo que todos los reintentos juntos: posponer no debe agotar los intentos.
    time.sleep(10)
    compose("start", "dynamodb")
    wait_status(events, "PROCESSED", 90)
    expect(before - stock(), 20, "unidades descontadas")
    time.sleep(1)
    expect(any(e in failures() for e in events), False, "algún evento apartado")


def scenario_tracing():
    """Una orden se sigue de principio a fin, aunque RabbitMQ caiga y order-service se reinicie."""
    since, correlation = time.time() - 5, f"trace-{uuid.uuid4()}"
    compose("kill", "rabbitmq")
    placed = place_order(correlation=correlation)
    # Una caída pierde los últimos segundos de telemetría: se espera a que la petición haya llegado.
    wait_trace(correlation, since)
    compose("kill", "order-service")
    compose("start", "rabbitmq", "order-service")
    wait_status([placed], "PROCESSED", 120)
    order_trace, = wait_trace(correlation, since)

    def complete():
        found = spans(order_trace)
        return found if any(s["service"] == "event-processor" and "inventory" in s["text"] for s in found) else None

    found = wait_until("traza completa", complete)
    print("    recorrido:", ", ".join(sorted({f"{s['service']}: {s['name']}" for s in found}))[:600])
    expect({s["service"] for s in found}, {"api-gateway", "order-service", "event-processor"}, "servicios en la traza")
    expect(any("/api/v1/orders" in s["name"] for s in found), True, "contiene la petición HTTP")
    expect(any("outbox_event" in s["text"] for s in found), True, "contiene la escritura en Oracle del evento")
    expect(any(s["name"] == "outbox publish" for s in found), True, "contiene la publicación")

    send_dead_letter(placed, correlation=correlation, trace=order_trace)
    known = wait_failures([placed], "OPEN")
    detail = json.loads(request(f"{OPERATIONS}/api/v1/failures/{known[placed]['id']}", token=token("viewer"))[1])
    expect(detail["traceId"] == order_trace, True, "el fallo indica la traza de la orden")
    replay([placed], "Prueba de trazas")
    wait_failures([placed], "RESOLVED")
    replay_trace, = set(wait_trace(correlation, since, 2)) - {order_trace}
    found = wait_until("traza del reproceso", lambda: (lambda f: f if any(
        s["service"] == "event-processor" for s in f) else None)(spans(replay_trace)))
    expect({s["service"] for s in found}, {"api-gateway", "operations-service", "event-processor"}, "servicios en el reproceso")
    expect([s["links"] for s in found if s["name"] == "replay publish"], [[order_trace]], "enlace a la traza original")


def scenario_latency():
    """Una fila bloqueada retrasa unos pocos eventos: lo muestra el P99, no el P50."""
    quantile = lambda q: prometheus(f'histogram_quantile({q}, sum by (le) (increase('
                                    'spring_rabbit_listener_seconds_bucket{service_name="event-processor"}[30s])))')
    both = lambda: (lambda p50, p99: (p50[0], p99[0]) if p50 and p99 else None)(quantile(0.5), quantile(0.99))
    wait_status(place_orders(150), "PROCESSED")
    # Un envío completo de métricas. Más tarde, las medidas saldrían del intervalo consultado.
    time.sleep(11)
    normal = wait_until("hay medidas del procesador", both, 15)
    lock = threading.Thread(target=sql, args=("FULFILLMENT", ENV["FULFILLMENT_DB_PASSWORD"],
        "SELECT available FROM inventory WHERE sku = 'MOUSE-01' FOR UPDATE;\n"
        "EXEC DBMS_SESSION.SLEEP(5);\nROLLBACK"))
    lock.start()
    time.sleep(1.5)
    slow = [place_order(sku="MOUSE-01") for _ in range(3)]
    events = place_orders(150)
    lock.join()
    wait_status(slow + events, "PROCESSED")
    time.sleep(12)
    after = wait_until("hay medidas tras el bloqueo", both, 15)
    print(f"    P50: {normal[0] * 1000:.0f} -> {after[0] * 1000:.0f} ms; P99: {normal[1] * 1000:.0f} -> {after[1] * 1000:.0f} ms")
    expect(after[1] > 1 and after[1] > 5 * normal[1], True, "el P99 sube")
    expect(after[0] < 1.5 * normal[0], True, "el P50 se mantiene")


def scenario_saturation():
    """La cola crece con el procesador detenido, y se ve quién espera cuando se agotan las conexiones."""
    queue = lambda: prometheus('sum(rabbitmq_detailed_queue_messages_ready{queue="order-events.process"})')
    compose("kill", "event-processor")
    events = place_orders(100)
    wait_until("la métrica de la cola llega a 100", lambda: queue() == [100])
    print("    cola con el procesador detenido: 100")
    compose("start", "event-processor")
    wait_status(events, "PROCESSED", 120)
    wait_until("la cola vuelve a cero", lambda: queue() == [0])
    print("    cola al recuperarlo: 0")

    # Otra sesión retiene la misma clave de idempotencia: cada petición ocupa una conexión mientras espera.
    key = str(uuid.uuid4())
    lock = threading.Thread(target=sql, args=("ORDERS", ENV["ORDERS_DB_PASSWORD"],
        "INSERT INTO orders (order_id, event_id, customer_id, correlation_id, idempotency_key, request_fingerprint,"
        f" accepted_at, client_id) VALUES ('{key}', '{key}', 'x', 'x', '{key}', 'x', SYSTIMESTAMP, 'demo-store');\n"
        "EXEC DBMS_SESSION.SLEEP(25);\nROLLBACK"))
    lock.start()
    time.sleep(1.5)
    until = time.monotonic() + 18
    bearer = token("demo-store")

    def insist(_):
        while time.monotonic() < until:
            try:
                request(ORDERS + "/api/v1/orders", {"customerId": "x", "lines": [{"sku": "MOUSE-01", "quantity": 1}]},
                        {"Idempotency-Key": key}, bearer)
            except OSError:
                pass  # Es lo esperado: la petición no termina mientras dure el bloqueo.

    with ThreadPoolExecutor(16) as pool:
        list(pool.map(insist, range(16)))
    lock.join()
    peak = lambda name: max(prometheus(f'max_over_time({name}{{service_name="order-service"}}[1m])') or [0])
    wait_until("se ven peticiones esperando conexión", lambda: peak("hikaricp_connections_pending") > 0, 30)
    # De 10. Las que esperan más de 5 s se cortan y se renuevan, y la medida puede coincidir con un relevo.
    expect(peak("hikaricp_connections_active") >= 8, True, f"conexiones en uso: {peak('hikaricp_connections_active'):.0f}")
    print(f"    peticiones esperando una conexión: {peak('hikaricp_connections_pending'):.0f}")
    wait_until("order-service se recupera", lambda: healthy(ORDERS))


def scenario_telemetry():
    """Observabilidad caída: el negocio no lo nota. Además, exige credenciales y no recibe datos de fuera."""
    expect(request(GRAFANA + "/api/datasources/proxy/uid/loki/loki/api/v1/labels")[0], 401, "consulta sin credenciales")
    published = [p for p in json.loads(compose("ps", "observability", "--format", "json").splitlines()[0])["Publishers"]
                 if p["PublishedPort"]]
    expect({p["TargetPort"] for p in published}, {3000}, "puertos publicados")
    before = stock()
    compose("kill", "observability")
    wait_status(place_orders(100), "PROCESSED")
    expect(before - stock(), 100, "unidades descontadas sin observabilidad")
    expect(all(map(healthy, (GATEWAY, ORDERS, EVENTS, OPERATIONS))), True, "los servicios disponibles")
    compose("start", "observability")
    wait_until("Grafana disponible", lambda: request(GRAFANA + "/api/health")[0] == 200)
    since, correlation = time.time() - 5, f"after-{uuid.uuid4()}"

    def traced():
        place_order(correlation=correlation)
        return search_traces(f'{{ span.eirp.correlation_id = "{correlation}" }}', since)

    wait_until("llegan trazas nuevas sin reiniciar nada", traced)
    print("    llegan trazas nuevas sin reiniciar nada")


def scenario_privacy():
    """Valores sensibles reconocibles en una orden, un fallo y un reproceso: ninguno llega a la telemetría."""
    since, correlation, invalid = time.time() - 5, f"private-{uuid.uuid4()}", str(uuid.uuid4())
    placed = place_order(sku="SECRET-SKU", customer="SECRET-CUSTOMER", key=f"SECRET-KEY-{uuid.uuid4()}", correlation=correlation)
    wait_status([placed], "REJECTED")
    # Cantidad cero y comprador demasiado largo: incumple el contrato, y el error describe el contenido.
    send_dead_letter(invalid, quantity=0, correlation=correlation, customer="SECRET-CUSTOMER" * 8)
    wait_failures([invalid], "OPEN")
    replay([invalid], "Prueba de datos sensibles")
    wait_until("vuelve a fallar", lambda: failures()[invalid]["replay"] == 1 and failures()[invalid]["state"] == "OPEN")
    wait_trace(correlation, since, 2 + 1)
    time.sleep(12)  # Un envío completo de métricas y logs.

    traces = search_traces("{}", since)
    exported = {
        "trazas": "".join(s["text"] for t in traces for s in spans(t)),
        "logs": json.dumps(logs('{service_name=~".+"}', since), ensure_ascii=False),
        "métricas": json.dumps(grafana("/api/datasources/proxy/uid/prometheus/api/v1/series",
                                       **{"match[]": '{service_name=~".+"}', "start": int(since)}))}
    expect(correlation in exported["trazas"], True, "la revisión incluye la orden")
    expect(invalid in exported["logs"], True, "la revisión incluye el log del fallo")
    expect("eirp_order_completion_seconds_count" in exported["métricas"], True, "la revisión incluye las métricas")
    # "eyJ" es el principio de cualquier token.
    secrets = ["SECRET-", "eyJ", *(v for k, v in ENV.items() if "PASSWORD" in k or "SECRET" in k)]
    for signal, text in exported.items():
        expect([s for s in secrets if s in text], [], f"valores sensibles en {signal} ({len(text)} caracteres)")


def scenario_dashboard():
    """El panel existe en un entorno nuevo y todas sus consultas devuelven datos."""
    since = time.time() - 900
    wait_status(place_orders(40), "PROCESSED")
    for _ in range(5):  # Órdenes distintas (aquí, inexistentes): deben compartir una sola ruta.
        request(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=token("demo-store"))
    time.sleep(22)
    empty, checked = [], 0
    for panel in grafana("/api/dashboards/uid/eirp")["dashboard"]["panels"]:
        for target in panel.get("targets", []):
            kind = target["datasource"]["type"]
            if kind == "prometheus":
                found = prometheus(target["expr"])
            elif kind == "tempo":
                found = search_traces(target["query"], since)
            else:
                found = logs(target["expr"], since, target["maxLines"])
            checked += 1
            if not found:
                empty.append(f"{panel['title']}: {target.get('expr') or target.get('query')}")
    expect(empty, [], f"consultas sin datos, de {checked}")
    series = grafana("/api/datasources/proxy/uid/prometheus/api/v1/series", **{
        "match[]": 'http_server_requests_seconds_count{service_name="order-service",method="GET"}', "start": int(since)})
    expect({s["uri"] for s in series["data"]}, {"/api/v1/orders/{orderId}"}, "rutas para órdenes distintas")
    examples = grafana("/api/datasources/proxy/uid/prometheus/api/v1/query_exemplars", start=int(since), end=int(time.time()),
                       query='http_server_requests_seconds_bucket{service_name="order-service",method="POST"}')["data"]
    example = examples[0]["exemplars"][-1]["labels"]["trace_id"]
    expect(any("/api/v1/orders" in s["name"] for s in spans(example)), True, "un punto de la gráfica abre su traza")


def scenario_idle():
    """Un minuto sin trabajo no genera ninguna traza."""
    wait_status([place_order()], "PROCESSED")
    time.sleep(10)
    since = time.time()
    time.sleep(60)
    expect(search_traces("{}", since), [], "trazas nuevas")


def order_body(sku="KEYBOARD-01"):
    return {"customerId": "FAILURE-TEST", "lines": [{"sku": sku, "quantity": 1}]}


def percentile(values, q):
    return sorted(values)[min(len(values) - 1, int(len(values) * q))]


def breaker_open(service):
    """1 si el panel lo muestra abierto."""
    return prometheus(f'resilience4j_circuitbreaker_state{{name="{service}",state="open"}}')


def stored_orders(key):
    return int(sql("ORDERS", ENV["ORDERS_DB_PASSWORD"], f"SELECT COUNT(*) FROM orders WHERE idempotency_key = '{key}'"))


def scenario_frozen():
    """order-service no responde bajo carga: los demás no lo notan, se rechaza rápido y vuelve solo."""
    known = place_order()
    wait_status([known], "PROCESSED")
    # Con el disyuntor abierto de antes no habría llamadas bloqueadas y la prueba no demostraría nada.
    wait_until("el disyuntor está cerrado", lambda: place_order(sku="FROZEN") and prometheus(
        'resilience4j_circuitbreaker_state{name="order-service",state="closed"}') == [1], 60)
    queries = (("fallos", "/api/v1/failures", "viewer"), ("eventos", f"/api/v1/events/{known}", "operator"))

    def latencies():
        times = {name: [] for name, _, _ in queries}
        for _ in range(60):
            for name, path, user in queries:
                status, _, _, seconds = exchange(GATEWAY + path, token=token(user))
                if status != 200:
                    raise AssertionError(f"{name}: {status}")
                times[name].append(seconds)
            time.sleep(0.03)
        return times

    normal = latencies()
    answers, stop = [], threading.Event()
    bearers = [token("demo-store"), token("demo-marketplace")]

    def insist(number):
        while not stop.is_set():
            # Un SKU desconocido: las que se registren al final no cambian el inventario.
            status, _, _, seconds = exchange(GATEWAY + "/api/v1/orders", order_body("FROZEN"),
                                             {"Idempotency-Key": str(uuid.uuid4())}, bearers[number % 2])
            answers.append((status, seconds))
            time.sleep(1)

    compose("pause", "order-service")
    with ThreadPoolExecutor(80) as pool:
        for number in range(80):
            pool.submit(insist, number)
        try:
            time.sleep(1)
            under_load = latencies()
            wait_until("el gateway deja de llamar", lambda: exchange(
                GATEWAY + f"/api/v1/orders/{uuid.uuid4()}", token=bearers[0])[1].find("circuit_open") > 0, 30)
        finally:
            stop.set()
    for name in normal:
        before, after = percentile(normal[name], 0.95), percentile(under_load[name], 0.95)
        print(f"    P95 de {name}: {before * 1000:.0f} ms normal, {after * 1000:.0f} ms con order-service bloqueado")
        expect(after < max(0.1, 3 * before), True, f"{name} no se retrasa")
    print("    respuestas:", {s: sum(1 for status, _ in answers if status == s) for s in sorted({s for s, _ in answers})})
    expect(sum(1 for status, _ in answers if status == 504) >= 50, True, "hubo 50 llamadas bloqueadas a la vez")
    expect(max(seconds for _, seconds in answers) < 10, True, "ninguna petición supera los 10 s")

    def rejected_quickly():
        found = []
        while len(found) < 10:
            status, text, headers, seconds = exchange(GATEWAY + "/api/v1/orders", order_body("FROZEN"),
                                                      {"Idempotency-Key": str(uuid.uuid4())}, bearers[0])
            if status == 503 and "circuit_open" in text:
                found.append((seconds, headers["Retry-After"]))
        return found

    found = rejected_quickly()
    print(f"    rechazo con el disyuntor abierto: {max(s for s, _ in found) * 1000:.0f} ms como máximo")
    expect(max(s for s, _ in found) < 0.1, True, "responde en menos de 100 ms")
    expect(all(int(wait) >= 1 for _, wait in found), True, "indica cuánto esperar")
    wait_until("el panel muestra el disyuntor abierto", lambda: prometheus(
        'max_over_time(resilience4j_circuitbreaker_state{name="order-service",state="open"}[1m])') == [1], 30)
    rejected = wait_until("el panel muestra los rechazos", lambda: sum(prometheus(
        'eirp_gateway_rejections_total{destination="order-service",reason="circuit_open"}')), 30)
    print(f"    en el panel: disyuntor abierto y {rejected:.0f} rechazos por ello")
    compose("unpause", "order-service")
    started = time.monotonic()
    wait_status([place_order()], "PROCESSED")
    print(f"    vuelve a aceptar órdenes en {time.monotonic() - started:.0f} s, sin intervención")
    wait_until("el disyuntor se cierra", lambda: place_order(sku="FROZEN") and breaker_open("order-service") == [0], 60)


def scenario_hung():
    """Oracle deja de responder sin cerrar las conexiones: todo espera con plazo y se recupera solo."""
    before, key = stock(), str(uuid.uuid4())
    compose("pause", "event-processor")
    events = place_orders(30)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    compose("pause", "oracle")
    compose("unpause", "event-processor")
    started, answers = time.monotonic(), []
    while time.monotonic() - started < 12:
        answers.append(exchange(ORDERS + "/api/v1/orders", order_body(), {"Idempotency-Key": key}, token("demo-store")))
    compose("unpause", "oracle")
    print("    respuestas:", [f"{status} en {seconds:.1f} s" for status, _, _, seconds in answers][:6])
    expect({status for status, *_ in answers}, {503}, "respuesta de order-service")
    expect(max(seconds for *_, seconds in answers) < 8, True, "antes de que venza el plazo del gateway")
    events.append(place_order(key=key))
    wait_status(events, "PROCESSED", 120)
    retried = sum(1 for e in events if len(event(e)["history"]) > 1)
    expect(retried > 0, True, f"eventos que fallaron y se reintentaron ({retried})")
    expect(stored_orders(key), 1, "órdenes con la clave repetida")
    expect(before - stock(), 31, "unidades descontadas")


def scenario_uncertain():
    """El gateway responde 504 a una orden que sí se registra: repetirla con la misma clave no crea otra."""
    before, key, bearer = stock(), str(uuid.uuid4()), token("demo-store")
    compose("pause", "order-service")
    status, text, _, seconds = exchange(GATEWAY + "/api/v1/orders", order_body(), {"Idempotency-Key": key}, bearer)
    compose("unpause", "order-service")
    expect(status, 504, f"respuesta tras {seconds:.1f} s")
    expect("may have completed" in text, True, "advierte que pudo completarse")
    wait_until("la orden se registra después", lambda: stored_orders(key) == 1, 20)
    wait_status([place_order(key=key)], "PROCESSED")
    expect(stored_orders(key), 1, "órdenes tras el reintento")
    expect(before - stock(), 1, "unidades descontadas")


def refresh_limits(per_second, burst, user="maintainer"):
    """Cambia el límite de demo-marketplace en la configuración central y lo aplica."""
    path = CONFIG / "api-gateway.yaml"
    text = path.read_text(encoding="utf-8")
    line = next(l for l in text.splitlines() if "demo-marketplace:" in l)
    path.write_text(text.replace(line, f"      demo-marketplace: {{ per-second: {per_second}, burst: {burst} }}"), encoding="utf-8")
    return exchange(GATEWAY + "/api/v1/config/refresh", {}, token=token(user))


def scenario_limits():
    """Un cliente supera su límite y otro no lo nota. El límite cambia sin reiniciar."""
    expect(refresh_limits(2, 5, "operator")[0], 403, "cambio sin permiso")
    expect(refresh_limits(2, 5)[0], 200, "cambio aplicado")
    bearer, answers, until = token("demo-marketplace"), [], time.monotonic() + 5

    def flood(_):
        while time.monotonic() < until:
            answers.append(exchange(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=bearer))

    with ThreadPoolExecutor(5) as pool:
        flooding = [pool.submit(flood, n) for n in range(4)]
        others = []
        for _ in range(40):
            others.append(exchange(GATEWAY + "/api/v1/orders", order_body("LIMITS"), {"Idempotency-Key": str(uuid.uuid4())},
                                   token("demo-store")))
            time.sleep(0.05)
        for task in flooding:
            task.result()
    allowed = [a for a in answers if a[0] == 404]
    limited = [a for a in answers if a[0] == 429]
    expect(len(allowed) + len(limited), len(answers), "todas atendidas o limitadas")
    expect(5 <= len(allowed) <= 5 + 2 * 5 + 2, True, f"atendidas {len(allowed)} de {len(answers)} con 2 por segundo y ráfaga de 5")
    expect({a[0] for a in others}, {202}, "respuestas al otro cliente")
    time.sleep(int(limited[-1][2]["Retry-After"]))
    expect(exchange(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=bearer)[0], 404, "tras esperar lo indicado")
    for invalid in ("-1", "many"):
        expect(refresh_limits(invalid, 5)[0], 422, f"límite '{invalid}'")
    status = [exchange(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=bearer)[0] for _ in range(12)]
    expect(429 in status, True, "se mantiene el límite anterior")
    expect(refresh_limits(20, 200)[0], 200, "límite restaurado")
    expect({exchange(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=bearer)[0] for _ in range(30)}, {404}, "con el límite ampliado")


def scenario_configuration():
    """config-server caído: nadie se detiene, un servicio que se reinicia arranca y el panel lo muestra."""
    central = lambda: {r["metric"]["service_name"]: int(r["value"][1]) for r in grafana(
        "/api/datasources/proxy/uid/prometheus/api/v1/query", query="min by (service_name) (eirp_config_central)")["data"]["result"]}
    names = ("api-gateway", "order-service", "event-processor", "operations-service")
    server = "http://127.0.0.1:18888/order-service/default"
    expect(request(server)[0], 401, "consulta sin credenciales")
    wait_until("todos con la configuración central", lambda: central() == dict.fromkeys(names, 1), 40)
    compose("kill", "config-server")
    wait_status([place_order()], "PROCESSED")
    expect(exchange(GATEWAY + "/api/v1/config/refresh", {}, token=token("maintainer"))[0], 503, "aplicar cambios sin config-server")
    subprocess.run(["docker", "restart", f"{PROJECT}-order-service-1"], check=True, capture_output=True)
    wait_until("order-service arranca sin config-server", lambda: healthy(ORDERS))
    wait_status([place_order()], "PROCESSED")
    wait_until("el panel lo muestra", lambda: central()["order-service"] == 0, 40)
    print("    panel:", central())

    path = CONFIG / "order-service.yaml"
    path.write_text(path.read_text(encoding="utf-8").replace("maximum-pool-size: 10", "maximum-pool-size: 7"), encoding="utf-8")
    compose("start", "config-server")
    wait_until("config-server disponible", lambda: request("http://127.0.0.1:18888/actuator/health")[0] == 200)
    for size in (7, 10):
        path.write_text((ROOT / "config" / path.name).read_text(encoding="utf-8")
                        .replace("maximum-pool-size: 10", f"maximum-pool-size: {size}"), encoding="utf-8")
        subprocess.run(["docker", "restart", f"{PROJECT}-order-service-1"], check=True, capture_output=True)
        wait_until("order-service disponible", lambda: healthy(ORDERS))
        expect(int(metric("hikaricp_connections_max")), size, "conexiones máximas tras cambiarlas y reiniciar")


def scenario_incident():
    """De un evento fallido al cierre: incidente con su contexto y posible origen, reproceso, recuperación y auditoría."""
    settle()
    started, failed = time.monotonic(), str(uuid.uuid4())
    compose("kill", "dynamodb")
    send_dead_letter(failed)
    incident = wait_incident("event-processor")
    print(f"    incidente abierto en {time.monotonic() - started:.0f} s")
    wait_incident("dynamodb")
    detail = incident_detail(incident)
    expect(detail["context"]["openFailures"], 1, "fallos pendientes en su contexto")
    expect(detail["links"]["openFailures"], "/api/v1/failures?state=OPEN", "cómo consultarlos")
    expect([o["component"] for o in detail["possibleOrigins"]], ["dynamodb"], "posible origen")
    expect(request(f"{GATEWAY}/api/v1/incidents/{incident['id']}/acknowledge", {}, token=token("viewer"))[0], 403, "asignación por un lector")
    operate(f"/api/v1/incidents/{incident['id']}/acknowledge")
    expect(request(f"{GATEWAY}/api/v1/incidents/{incident['id']}/close", {"cause": "x"}, token=token("operator"))[0], 409, "cierre con el problema activo")
    compose("start", "dynamodb")
    replay([failed], "DynamoDB recuperado")
    wait_failures([failed], "RESOLVED")
    recovered = time.monotonic()
    wait_incident("event-processor", ("RECOVERED",), 150)
    print(f"    recuperado {time.monotonic() - recovered:.0f} s después de resolver el fallo")
    operate(f"/api/v1/incidents/{incident['id']}/close", {"cause": "DynamoDB detenido"})
    entries = json.loads(request(f"{GATEWAY}/api/v1/audit?incidentId={incident['id']}", token=token("auditor"))[1])["items"]
    expect([(e["action"], e["operatorName"], e["reason"]) for e in entries],
           [("INCIDENT_CLOSED", "operator", "DynamoDB detenido"), ("INCIDENT_ACKNOWLEDGED", "operator", None)], "auditoría")


def scenario_alerts():
    """Cada regla se activa con su problema, y las alertas de un mismo componente forman un solo incidente."""
    settle()
    known = {i["id"] for i in incidents()}
    compose("pause", "config-server")
    time.sleep(8)
    compose("unpause", "config-server")

    compose("kill", "event-processor")
    events = place_orders(120)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    stop, bearer = threading.Event(), token("demo-store")

    def insist(_):
        while not stop.is_set():
            exchange(f"{GATEWAY}/api/v1/orders/{uuid.uuid4()}", token=bearer)
            time.sleep(0.5)

    started = time.monotonic()
    compose("pause", "order-service")
    names = lambda component: {a["name"] for i in incidents(component=component)[:1]
                               if i["id"] not in known for a in incident_detail(i)["alerts"]}
    with ThreadPoolExecutor(4) as pool:
        for number in range(4):
            pool.submit(insist, number)
        try:
            wait_until("order-service figura caído en el catálogo", lambda: json.loads(request(
                OPERATIONS + "/api/v1/catalog/components/order-service", token=token("viewer"))[1])["health"]["status"] == "DOWN", 30)
            print(f"    caído en el catálogo a los {time.monotonic() - started:.0f} s")
            wait_until("alerta de componente caído", lambda: "ComponentDown" in names("order-service"), 90)
            print(f"    incidente de order-service a los {time.monotonic() - started:.0f} s")
            wait_until("dos alertas de order-service", lambda: names("order-service") >= {"ComponentDown", "CircuitOpen"}, 60)
            wait_until("dos alertas de event-processor", lambda: names("event-processor") >= {"ComponentDown", "QueueBacklog"}, 120)
            wait_until("errores del gateway", lambda: "HighErrorRate" in names("api-gateway"), 120)
        finally:
            stop.set()
            compose("unpause", "order-service")
    for component in ("order-service", "event-processor", "api-gateway"):
        print(f"    {component}: {sorted(names(component))}")
    compose("start", "event-processor")
    wait_status(events, "PROCESSED", 120)

    compose("kill", "rabbitmq")
    placed = place_order()
    wait_until("evento sin publicar", lambda: "OutboxDelayed" in names("order-service"), 150)
    origins = {o["component"] for o in incident_detail(incidents(component="order-service")[0])["possibleOrigins"]}
    expect("rabbitmq" in origins, True, "RabbitMQ figura como posible origen")
    compose("start", "rabbitmq")
    wait_status([placed], "PROCESSED", 120)
    new = [i["component"] for i in incidents() if i["id"] not in known]
    expect(len(new), len(set(new)), f"un incidente por componente ({', '.join(sorted(new))})")
    expect("config-server" in new, False, "incidente por una pausa de 8 s")


def scenario_late():
    """operations-service, que recibe las alertas, cae: al volver registra su propia caída con la hora en que empezó."""
    settle()
    known = {i["id"] for i in incidents()}
    started = time.time()
    compose("kill", "operations-service")
    answers = {request(GATEWAY + "/api/v1/failures", token=token("viewer"))[0] for _ in range(4)}
    expect(all(status >= 500 for status in answers), True, f"unas pocas peticiones fallidas {sorted(answers)}")
    wait_until("alerta activa sin nadie que la reciba", lambda: "OperationsServiceDown" in firing(), 90)
    time.sleep(20)
    compose("start", "operations-service")
    wait_until("operations-service disponible", lambda: healthy(OPERATIONS))
    back = time.time()
    incident = wait_incident("operations-service", timeout=60)
    begun = calendar.timegm(time.strptime(incident["startedAt"][:19], "%Y-%m-%dT%H:%M:%S"))
    expect(incident["id"] not in known and started < begun < back - 20, True,
           f"empezó {back - begun:.0f} s antes de que el servicio volviera")
    expect([i["component"] for i in incidents() if i["id"] not in known], ["operations-service"],
           "incidentes (4 errores aislados no abren uno en el gateway)")


def scenario_blind():
    """Oracle, donde se guardan los incidentes, cuelga 2 minutos: su incidente queda registrado al volver."""
    settle()
    last = {i["id"] for i in incidents(component="oracle")}
    started = time.time()
    compose("pause", "oracle")
    time.sleep(120)
    compose("unpause", "oracle")
    ended = time.time()
    incident = wait_until("incidente de Oracle", lambda: next(
        (i for i in incidents(component="oracle") if i["id"] not in last), None), 90)
    print(f"    registrado {time.time() - ended:.0f} s después de volver")
    begun = calendar.timegm(time.strptime(incident["startedAt"][:19], "%Y-%m-%dT%H:%M:%S"))
    expect(started < begun < ended, True, f"indica cuándo empezó: {begun - started:.0f} s después de colgarse")
    wait_incident("oracle", ("RECOVERED",), 150)
    expect([i for i in incidents(component="observability") if i["state"] != "CLOSED"], [], "incidentes de observabilidad")


def scenario_silence():
    """El aviso de final se pierde: el incidente se recupera igualmente, y no antes de saberlo."""
    settle()
    compose("kill", "config-server")
    incident = wait_incident("config-server")
    compose("kill", "operations-service")
    compose("start", "config-server")
    # Un Grafana nuevo no recuerda la alerta: nadie avisará de que terminó.
    compose("up", "-d", "--no-deps", "--force-recreate", "observability")
    compose("start", "operations-service")
    wait_until("operations-service disponible", lambda: healthy(OPERATIONS))
    started = time.monotonic()
    wait_until("Grafana disponible", lambda: request(GRAFANA + "/api/health")[0] == 200, 120)
    expect(incidents(component="config-server")[0]["state"], "OPEN", "mientras no se sabe")
    wait_incident("config-server", ("RECOVERED",), 330)
    detail = incident_detail(incident)
    print(f"    recuperado a los {time.monotonic() - started:.0f} s: {detail['history'][-2]['detail']}")
    expect("not repeated since" in detail["history"][-2]["detail"], True, "se dedujo del silencio")
    expect([i for i in incidents(component="observability") if i["state"] != "CLOSED"], [], "incidentes de observabilidad")


def scenario_watchdog():
    """Las alertas dejan de llegar: también es un incidente, y los demás no se dan por terminados."""
    settle()
    failed = str(uuid.uuid4())
    send_dead_letter(failed)
    pending = wait_incident("event-processor")
    started = time.monotonic()
    compose("kill", "observability")
    wait_incident("observability", timeout=300)
    print(f"    incidente sobre las alertas a los {time.monotonic() - started:.0f} s")
    expect(incidents(component="event-processor")[0]["state"], "OPEN", "el incidente anterior")
    compose("start", "observability")
    wait_incident("observability", ("RECOVERED",), 180)
    expect(incidents(component="event-processor")[0]["id"], pending["id"], "sigue siendo el mismo")
    expect(incidents(component="event-processor")[0]["state"], "OPEN", "y sigue abierto")


def scenario_identity():
    """Keycloak caído más de lo que dura un token: las alertas siguen llegando, también la suya."""
    settle()
    lifespan(30)
    try:
        expired = token("operator")
        compose("kill", "keycloak")
        time.sleep(100)  # Los servicios admiten 60 s de diferencia entre relojes.
        expect(request(GATEWAY + "/api/v1/failures", token=expired)[0], 401, "un token emitido antes de la caída")
        compose("kill", "dynamodb")
        unclosed = lambda: set(sql("OPERATIONS_OWNER", ENV["OPERATIONS_OWNER_DB_PASSWORD"],
                                   "SELECT component FROM incident WHERE state = 'OPEN'").split())
        wait_until("incidentes de ambos", lambda: unclosed() >= {"keycloak", "dynamodb"}, 90)
        print("    registrados sin que nadie pueda obtener un token:", sorted(unclosed()))
    finally:
        compose("start", "dynamodb", "keycloak")
        wait_until("Keycloak disponible", lambda: request("http://localhost:18180/realms/eirp")[0] == 200, 120)
        lifespan(300)
        _tokens.clear()


def lifespan(seconds):
    """Cambia la duración de los tokens en Keycloak."""
    admin = form("http://localhost:18180/realms/master/protocol/openid-connect/token", grant_type="password", client_id="admin-cli",
                 username="admin", password=ENV["KEYCLOAK_ADMIN_PASSWORD"])["access_token"]
    change = urllib.request.Request("http://localhost:18180/admin/realms/eirp", json.dumps({"accessTokenLifespan": seconds}).encode(),
                                    {"Authorization": "Bearer " + admin, "Content-Type": "application/json"}, method="PUT")
    urllib.request.urlopen(change, timeout=10).close()
    _tokens.clear()


def scenario_exposure():
    """Desde fuera solo se llega a las API a través del gateway."""
    document = json.loads(subprocess.run(["docker", "compose", "-f", "compose.yaml", "config", "--format", "json"], cwd=ROOT,
                                         env={**os.environ, **ENV}, capture_output=True, check=True, text=True, encoding="utf-8").stdout)
    published = {name for name, service in document["services"].items() if service.get("ports")}
    expect(sorted(published), ["api-gateway", "dynamodb", "keycloak", "observability", "oracle", "rabbitmq", "web-console"], "publican algún puerto")
    for path in ("/actuator/env", "/order-service/actuator/prometheus", "/api/v1/unknown"):
        expect(request(GATEWAY + path, token=token("metrics-reader"))[0], 404, path)
    alerts = {"Authorization": "Basic " + base64.b64encode(f"grafana:{ENV['ALERTS_PASSWORD']}".encode()).decode()}
    fake = {"alerts": [{"status": "firing", "labels": {"alertname": "Fake", "component": "fake"}}]}
    expect(request(GATEWAY + "/internal/alerts", fake, alerts)[0], 404, "alerta a través del gateway")
    own_page = {"X-EIRP-Console": "1", "Origin": CONSOLE}
    expect(request(CONSOLE + "/internal/alerts", fake, {**alerts, **own_page})[0], 404, "alerta a través de la consola")
    expect("build" in request(CONSOLE + "/actuator/info", headers=own_page)[1], False, "la consola publica su versión")
    expect(request(OPERATIONS + "/internal/alerts", fake)[0], 401, "alerta sin credenciales")
    expect(incidents(component="fake"), [], "incidentes por alertas falsas")
    status, text = token_error(lambda: form(TOKENS, grant_type="password", client_id="eirp-cli", username="operator",
                                            password=ENV["DEMO_USER_PASSWORD"]))
    expect((status, text), (400, "unauthorized_client"), "token a cambio de una contraseña")
    expect(token_error(lambda: device_token(device_request())), (400, "authorization_pending"), "terminal sin aprobar")


def token_error(attempt):
    try:
        attempt()
    except urllib.error.HTTPError as error:
        return error.code, json.load(error)["error"]
    raise AssertionError("Keycloak entregó un token")


def browser(name):
    """Recorre la consola con un navegador. Sus comprobaciones están en console/e2e/run.ts."""
    folder = ROOT / "console" / "e2e"
    if not (folder / "node_modules").exists():
        subprocess.run([shutil.which("npm"), "ci", "--ignore-scripts"], cwd=folder, check=True, capture_output=True)
    result = subprocess.run([shutil.which("node"), "run.ts", name], cwd=folder, env={**os.environ, **ENV})
    if result.returncode:
        raise AssertionError(f"consola: {name}")


def scenario_console_recovery():
    """De un fallo en la DLQ a un incidente cerrado, en el navegador y sin recargar. El reproceso, con el teclado."""
    settle()
    browser("recovery")


def scenario_console_partial():
    """Decisiones sobre varios fallos y sobre uno que otra persona cambia a la vez."""
    settle()
    browser("partial")


def scenario_console_roles():
    """Cada rol ve lo suyo, y ningún token llega al navegador."""
    settle()
    browser("roles")


def scenario_console_attacks():
    """Una página ajena y un mensaje con código no consiguen actuar en nombre de quien usa la consola."""
    settle()
    browser("attacks")


def scenario_console_broker():
    """RabbitMQ caído y consola congelada: se consulta en vez de esperar avisos, y se reconecta sola."""
    settle()
    try:
        browser("broker")
    finally:
        compose("up", "-d", "--no-build", "rabbitmq", "web-console")


def scenario_console_operations():
    """operations-service caído: datos anteriores marcados, y ninguna decisión repetida."""
    settle()
    try:
        browser("operations")
    finally:
        compose("up", "-d", "--no-build", "operations-service")


def scenario_console_identity():
    """Keycloak caído más de lo que dura un acceso: la sesión se conserva."""
    settle()
    lifespan(30)
    try:
        browser("identity")
    finally:
        compose("start", "keycloak")
        wait_until("Keycloak disponible", lambda: request("http://localhost:18180/realms/eirp")[0] == 200, 120)
        lifespan(300)


def scenario_console_burst():
    """200 fallos a la vez: una actualización por segundo como máximo, y el resultado final correcto."""
    settle()
    browser("burst")


def scenario_console_accessibility():
    """Las páginas cumplen WCAG 2.2 AA en lo que se puede comprobar solo, en claro, oscuro y a lo ancho de un teléfono."""
    settle()
    browser("accessibility")


SCENARIOS = {name.removeprefix("scenario_"): function
             for name, function in list(globals().items()) if name.startswith("scenario_")}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("scenarios", nargs="*", metavar="|".join(SCENARIOS))
    parser.add_argument("--keep", action="store_true", help="conservar el entorno")
    args = parser.parse_args()
    unknown = set(args.scenarios) - set(SCENARIOS)
    if unknown:
        parser.error(f"escenarios desconocidos: {', '.join(sorted(unknown))}")

    # Los dos entornos juntos no caben en la memoria de Docker, que deja de responder.
    if subprocess.run(["docker", "ps", "-q", "--filter", "label=com.docker.compose.project=eirp"],
                      capture_output=True, text=True, check=True).stdout.strip():
        sys.exit("El entorno local está en marcha. Detenlo antes con: docker compose stop")

    if sys.platform == "win32":
        # Si el equipo se suspende, los plazos vencen sin que nada haya fallado. Solo dura lo que este proceso.
        ctypes.windll.kernel32.SetThreadExecutionState(0x80000001)

    failures = []
    try:
        print("Preparando el entorno...", flush=True)
        shutil.copytree(ROOT / "config", CONFIG, dirs_exist_ok=True)
        compose("up", "-d", "--build")
        wait_until("servicios disponibles", lambda: all(map(healthy, (GATEWAY, ORDERS, EVENTS, OPERATIONS)))
                   and request("http://localhost:18180/realms/eirp")[0] == 200
                   and request(GRAFANA + "/api/health")[0] == 200
                   and request(CONSOLE + "/")[0] == 200, 240)
        for name in args.scenarios or SCENARIOS:
            started = time.monotonic()
            print(f"\n[{name}] {SCENARIOS[name].__doc__}", flush=True)
            try:
                SCENARIOS[name]()
                print(f"    CORRECTO en {time.monotonic() - started:.0f} s", flush=True)
            except (AssertionError, RuntimeError) as error:
                failures.append(name)
                print(f"    FALLO: {error}", flush=True)
                break  # El entorno puede haber quedado con componentes detenidos.
    finally:
        if not args.keep:
            compose("down", "-v")
            shutil.rmtree(CONFIG, ignore_errors=True)
    print("\nFallaron: " + ", ".join(failures) if failures else "\nTodos los escenarios son correctos.")
    return bool(failures)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
