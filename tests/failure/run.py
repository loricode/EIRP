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
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = "eirp-failure"
ORDERS, EVENTS, RABBIT = "http://127.0.0.1:18081", "http://127.0.0.1:18082", "http://127.0.0.1:25672"
# Contraseñas de un entorno efímero que solo escucha en 127.0.0.1.
ENV = {
    "ORACLE_ADMIN_PASSWORD": "failure1", "ORDERS_DB_PASSWORD": "failure2", "FULFILLMENT_DB_PASSWORD": "failure3",
    "RABBITMQ_USER": "eirp", "RABBITMQ_PASSWORD": "failure4", "RETRY_DELAYS": "1s,2s,3s",
    "ORACLE_PORT": "11521", "RABBITMQ_PORT": "15673", "RABBITMQ_UI_PORT": "25672", "DYNAMODB_PORT": "18000",
    "ORDER_SERVICE_PORT": "18081", "EVENT_PROCESSOR_PORT": "18082",
}


def compose(*args, stdin=None):
    # Las variables del proceso tienen prioridad sobre las del archivo .env.
    result = subprocess.run(["docker", "compose", "-p", PROJECT, *args], cwd=ROOT, env={**os.environ, **ENV}, input=stdin,
                            capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        raise RuntimeError(f"docker compose {' '.join(args)}\n{result.stdout}{result.stderr}")
    return result.stdout


def request(url, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data, {"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req, timeout=10) as response:
            return response.status, response.read().decode()
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode()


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
        status, text = request(ORDERS + "/api/v1/orders", body, {"Idempotency-Key": key})
        return json.loads(text)["eventId"] if status == 202 else None

    return wait_until("orden aceptada", attempt, 60)


def place_orders(count):
    with ThreadPoolExecutor(8) as pool:
        return list(pool.map(lambda _: place_order(), range(count)))


def event(event_id):
    status, text = request(f"{EVENTS}/api/v1/events/{event_id}")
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
    text = request(ORDERS + "/actuator/prometheus")[1]
    return float(next(line for line in text.splitlines() if line.startswith(name)).split()[-1])


def sql(user, password, query):
    out = compose("exec", "-T", "oracle", "sqlplus", "-s", "-L", f"{user}/{password}@//localhost/FREEPDB1",
                  stdin=f"SET HEADING OFF FEEDBACK OFF PAGESIZE 0\n{query};\nEXIT\n")
    return out.strip()


def stock(sku="KEYBOARD-01"):
    return int(sql("FULFILLMENT", ENV["FULFILLMENT_DB_PASSWORD"], f"SELECT available FROM inventory WHERE sku = '{sku}'"))


def dead_letters():
    credentials = base64.b64encode(f"{ENV['RABBITMQ_USER']}:{ENV['RABBITMQ_PASSWORD']}".encode()).decode()
    headers = {"Authorization": "Basic " + credentials}
    _, text = request(RABBIT + "/api/queues/%2F/order-events.dlq/get",
                      {"count": 500, "ackmode": "ack_requeue_true", "encoding": "auto"}, headers)
    return {m["properties"].get("message_id"): m["properties"].get("headers", {}) for m in json.loads(text)}


def expect(actual, expected, what):
    if actual != expected:
        raise AssertionError(f"{what}: se esperaba {expected} y se obtuvo {actual}")
    print(f"    {what}: {actual}")


def scenario_isolation():
    """Cada servicio usa su esquema y no puede leer el del otro."""
    for user, table in (("ORDERS", "FULFILLMENT.inventory"), ("FULFILLMENT", "ORDERS.orders")):
        output = sql(user, ENV[f"{user}_DB_PASSWORD"], f"SELECT COUNT(*) FROM {table}")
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
    """Oracle caído más tiempo que los reintentos: los eventos acaban en la DLQ con su motivo."""
    before = stock()
    compose("pause", "event-processor")
    events = place_orders(5)
    wait_until("eventos publicados", lambda: metric("eirp_outbox_pending") == 0)
    compose("kill", "oracle")
    compose("unpause", "event-processor")
    wait_status(events, "DEAD_LETTERED", 120)
    dead = dead_letters()
    expect(all(e in dead for e in events), True, "los 5 eventos están en la DLQ")
    expect({dead[e]["x-eirp-attempts"] for e in events}, {4}, "intentos registrados")
    print("    motivo:", dead[events[0]]["x-eirp-reason"][:110])
    expect([h["status"] for h in event(events[0])["history"]], ["RETRYING"] * 3 + ["DEAD_LETTERED"], "historial")
    compose("start", "oracle")
    wait_until("Oracle disponible", lambda: healthy(ORDERS) and healthy(EVENTS), 120)
    expect(before - stock(), 0, "unidades descontadas")
    wait_status([place_order()], "PROCESSED")
    print("    el flujo vuelve a funcionar")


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
    expect(any(e in dead_letters() for e in events), False, "algún evento en la DLQ")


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
        wait_until("servicios disponibles", lambda: healthy(ORDERS) and healthy(EVENTS), 180)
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
