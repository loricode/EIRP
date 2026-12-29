"""Pruebas de fallo de extremo a extremo.

Levantan un entorno propio (proyecto de Compose "eirp-failure", con sus puertos y volúmenes), detienen
componentes reales y comprueban que ninguna orden se pierde ni se aplica dos veces. Solo usan la
biblioteca estándar de Python.

    python tests/failure/run.py            # todos los escenarios y limpieza final
    python tests/failure/run.py oracle     # solo uno
    python tests/failure/run.py --keep     # conserva el entorno al terminar
"""
import argparse
import base64
import json
import os
import pathlib
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = "eirp-failure"
ORDERS, EVENTS, OPERATIONS = "http://127.0.0.1:18081", "http://127.0.0.1:18082", "http://127.0.0.1:18083"
RABBIT = "http://127.0.0.1:25672"
TOKENS = "http://localhost:18180/realms/eirp/protocol/openid-connect/token"
# Contraseñas de un entorno efímero que solo escucha en 127.0.0.1.
ENV = {
    "ORACLE_ADMIN_PASSWORD": "failure1", "ORDERS_DB_PASSWORD": "failure2", "FULFILLMENT_DB_PASSWORD": "failure3",
    "RABBITMQ_USER": "eirp", "RABBITMQ_PASSWORD": "failure4", "RETRY_DELAYS": "1s,2s,3s",
    "ORACLE_PORT": "11521", "RABBITMQ_PORT": "15673", "RABBITMQ_UI_PORT": "25672", "DYNAMODB_PORT": "18000",
    "ORDER_SERVICE_PORT": "18081", "EVENT_PROCESSOR_PORT": "18082", "OPERATIONS_SERVICE_PORT": "18083",
    "OPERATIONS_OWNER_DB_PASSWORD": "failure5", "OPERATIONS_DB_PASSWORD": "failure6", "KEYCLOAK_PORT": "18180",
    "KEYCLOAK_ADMIN_PASSWORD": "failure7", "DEMO_USER_PASSWORD": "failure8", "DEMO_CLIENT_SECRET": "failure9",
    "OPERATIONS_CLIENT_SECRET": "failure10",
}


def compose(*args, stdin=None):
    # Las variables del proceso tienen prioridad sobre las del archivo .env.
    result = subprocess.run(["docker", "compose", "-p", PROJECT, *args], cwd=ROOT, env={**os.environ, **ENV}, input=stdin,
                            capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        raise RuntimeError(f"docker compose {' '.join(args)}\n{result.stdout}{result.stderr}")
    return result.stdout


def request(url, body=None, headers=None, token=None):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json", **(headers or {})}
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        with urllib.request.urlopen(urllib.request.Request(url, data, headers), timeout=10) as response:
            return response.status, response.read().decode()
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode()


_tokens, _tokens_lock = {}, threading.Lock()


def token(name):
    """Token de Keycloak para un usuario o un sistema, reutilizado mientras le queden 60 s."""
    with _tokens_lock:
        value, expires = _tokens.get(name, (None, 0))
        if time.monotonic() < expires - 60:
            return value
        if name in ("operator", "viewer", "auditor"):
            form = {"grant_type": "password", "client_id": "eirp-cli", "username": name,
                    "password": ENV["DEMO_USER_PASSWORD"]}
        else:
            form = {"grant_type": "client_credentials", "client_id": name, "client_secret": ENV["DEMO_CLIENT_SECRET"]}
        with urllib.request.urlopen(TOKENS, urllib.parse.urlencode(form).encode(), timeout=10) as response:
            answer = json.load(response)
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


def place_order(quantity=1, sku="KEYBOARD-01"):
    """Registra una orden reintentando con la misma clave, como haría un cliente real."""
    key = str(uuid.uuid4())
    body = {"customerId": "FAILURE-TEST", "lines": [{"sku": sku, "quantity": quantity}]}

    def attempt():
        status, text = request(ORDERS + "/api/v1/orders", body, {"Idempotency-Key": key}, token("demo-store"))
        return json.loads(text)["eventId"] if status == 202 else None

    return wait_until("orden aceptada", attempt, 60)


def place_orders(count):
    with ThreadPoolExecutor(8) as pool:
        return list(pool.map(lambda _: place_order(), range(count)))


def event(event_id):
    status, text = request(f"{EVENTS}/api/v1/events/{event_id}", token=token("operator"))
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


def send_dead_letter(event_id, quantity=1):
    """Simula un evento que agotó sus reintentos, sin esperar a que lo haga."""
    payload = json.dumps({
        "eventId": event_id, "eventType": "OrderAccepted", "schemaVersion": 1, "occurredAt": "2026-12-29T10:00:00Z",
        "correlationId": "failure-test", "data": {"orderId": str(uuid.uuid4()), "customerId": "FAILURE-TEST",
                                                  "lines": [{"sku": "KEYBOARD-01", "quantity": quantity}]}})
    answer = rabbit_api("/exchanges/%2F/amq.default/publish", {
        "routing_key": "order-events.dlq", "payload": payload, "payload_encoding": "string",
        "properties": {"delivery_mode": 2, "message_id": event_id, "content_type": "application/json",
                       "headers": {"x-eirp-attempts": 4, "x-eirp-reason": "simulated"}}})
    if not answer["routed"]:
        raise RuntimeError("La DLQ no recibió el mensaje")


def failures():
    """Todos los fallos por eventId."""
    found, before = {}, ""
    while True:
        status, text = request(f"{OPERATIONS}/api/v1/failures?limit=100{before}", token=token("viewer"))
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
    status, text = request(OPERATIONS + "/api/v1/failures/replays",
                           {"failureIds": [known[e]["id"] for e in event_ids], "reason": reason}, token=token("operator"))
    expect(status, 202, "respuesta al reproceso")
    expect(sum(r["accepted"] for r in json.loads(text)["results"]), len(event_ids), "reprocesos aceptados")


def expect(actual, expected, what):
    if actual != expected:
        raise AssertionError(f"{what}: se esperaba {expected} y se obtuvo {actual}")
    print(f"    {what}: {actual}")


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
    before = stock()
    compose("kill", "rabbitmq")
    events = place_orders(100)
    expect(int(metric("eirp_outbox_pending")), 100, "eventos pendientes con RabbitMQ caído")
    expect(metric("eirp_outbox_oldest_age_seconds") > 0, True, "la antigüedad del pendiente aumenta")
    compose("start", "rabbitmq")
    wait_status(events, "PROCESSED", 120)
    expect(int(metric("eirp_outbox_pending")), 0, "eventos pendientes tras recuperarlo")
    expect(before - stock(), 100, "unidades descontadas")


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
    before = stock()
    compose("pause", "event-processor")
    events = place_orders(12)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    compose("kill", "oracle")
    compose("unpause", "event-processor")
    wait_status(events, "DEAD_LETTERED", 120)
    expect([h["status"] for h in event(events[0])["history"]], ["RETRYING"] * 3 + ["DEAD_LETTERED"], "historial")
    compose("start", "oracle")
    wait_until("servicios disponibles", lambda: all(map(healthy, (ORDERS, EVENTS, OPERATIONS))), 120)
    known = wait_failures(events, "OPEN")
    print("    motivo:", known[events[0]]["reason"][:100])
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
    order = lambda **how: request(ORDERS + "/api/v1/orders", body, {"Idempotency-Key": "same-key"}, **how)
    expect(order()[0], 401, "orden sin token")
    expect(order(token=token("viewer"))[0], 403, "orden con un usuario lector")
    status, text = order(token=token("demo-store"))
    expect(status, 202, "orden de demo-store")
    first = json.loads(text)["orderId"]
    expect(json.loads(order(token=token("demo-marketplace"))[1])["orderId"] != first, True,
           "misma clave, otro sistema: otra orden")
    expect(request(f"{ORDERS}/api/v1/orders/{first}", token=token("demo-marketplace"))[0], 404, "orden ajena")
    replays = {"failureIds": [str(uuid.uuid4())], "reason": "x"}
    expect(request(OPERATIONS + "/api/v1/failures/replays", replays, token=token("viewer"))[0], 403, "reproceso por un lector")
    expect(request(OPERATIONS + "/api/v1/audit", token=token("operator"))[0], 403, "auditoría para un operador")
    expect(request(OPERATIONS + "/api/v1/audit", token=token("auditor"))[0], 200, "auditoría para un auditor")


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

    failures = []
    try:
        print("Preparando el entorno...", flush=True)
        compose("up", "-d", "--build")
        wait_until("servicios disponibles", lambda: all(map(healthy, (ORDERS, EVENTS, OPERATIONS)))
                   and request("http://localhost:18180/realms/eirp")[0] == 200, 240)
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
    print("\nFallaron: " + ", ".join(failures) if failures else "\nTodos los escenarios son correctos.")
    return bool(failures)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
