#!/usr/bin/env python3
"""
Live resilience test of the running stack (docs/resilience.md): REALLY stops account-service with
`docker compose stop`, checks that order-service and customer-service fail fast with clear 503s, that
their circuit breakers open, that no order is lost or paid twice, then restarts account-service and
checks the recovery (half-open test calls, circuit closed, each order paid exactly once).

    python3 -I scripts/resilience_live_test.py [--gateway http://localhost:8080] [--prometheus http://127.0.0.1:9090] [--with-alert]

Takes about 1.5 minutes (--with-alert: about 4, the outage lasts until the Prometheus alert
CircuitBreakerOpen fires, with a client retrying meanwhile). account-service is unavailable meanwhile (do not run it on a stack someone
else is using) and is started again even if a check fails. Uses its own test data (helpers and
credentials of e2e_api_test.py); orders cannot be deleted and stay in order_db.
Exit code 0 when every check passed. Python standard library only.
"""
import argparse
import json
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True   # no scripts/__pycache__ left behind
import e2e_api_test as e2e  # noqa: E402  (same directory)

check, expect, sql = e2e.check, e2e.expect, e2e.sql


def call_with_headers(method, path):
    """(status, body, headers, seconds) of an admin call through the gateway."""
    req = urllib.request.Request(e2e.GATEWAY + path, method=method)
    req.add_header("Authorization", e2e.basic(e2e.ADMIN))
    start = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=40) as resp:
            text = resp.read().decode()
            return resp.status, (json.loads(text) if text else None), resp.headers, time.monotonic() - start
    except urllib.error.HTTPError as e:
        text = e.read().decode()
        try:
            body = json.loads(text) if text else None
        except ValueError:
            body = text
        return e.code, body, e.headers, time.monotonic() - start


def compose(*args):
    subprocess.run(["docker", "compose", *args], check=True, capture_output=True, text=True)


def wait_healthy(service, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        out = subprocess.run(["docker", "compose", "ps", "--format", "{{.Health}}", service],
                             capture_output=True, text=True).stdout.strip()
        if out == "healthy":
            return True
        time.sleep(3)
    return False


def prometheus(query):
    url = PROMETHEUS + "/api/v1/query?" + urllib.parse.urlencode({"query": query})
    with urllib.request.urlopen(url, timeout=10) as resp:
        result = json.loads(resp.read())["data"]["result"]
    return float(result[0]["value"][1]) if result else None


def wait_prometheus(query, expected, timeout=45):
    deadline = time.monotonic() + timeout
    value = None
    while time.monotonic() < deadline:
        value = prometheus(query)
        if value == expected:
            return value
        time.sleep(3)
    return value


def logs_since(service, since):
    return subprocess.run(["docker", "compose", "logs", "--no-log-prefix", "--since", since, service],
                          capture_output=True, text=True).stdout


def status(order_id):
    return sql("order-db", f"SELECT status FROM orders WHERE id = {int(order_id)}")


def is_open_detail(body, service):
    return isinstance(body, dict) and str(body.get("detail", "")).startswith(
        f"{service} is temporarily unavailable (circuit breaker open")


def main():
    run = e2e.RUN
    print(f"== resilience run {run} against {e2e.GATEWAY}")
    print("-- setup (all services healthy)")
    p = expect("create product", "POST", "/product/", 200, {"name": f"RES-{run}", "price": 1000})
    c = expect("create customer", "POST", "/customer/", 200, {"name": f"RES {run}", "type": "NEW"})
    a = expect("create account", "POST", "/account/", 200, {"number": f"RES-{run}", "balance": 100000, "customerId": c["id"]})
    orders = [expect("create order", "POST", "/order/", 200, {"customerId": c["id"], "productIds": [p["id"]]})["id"]
              for _ in range(4)]
    check("orders ACCEPTED, price 1000 (NEW customer, no discount)",
          all(status(o) == "ACCEPTED" for o in orders), [status(o) for o in orders])
    expect("pay order 1", "PUT", f"/order/{orders[0]}", 200)
    check("balance 99000 after one payment", e2e.balance(a["id"]) == 99000, e2e.balance(a["id"]))

    since = time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime())
    print("-- outage: docker compose stop account-service")
    compose("stop", "account-service")
    try:
        # customer-service -> account-service: retried connection failures, then 503 (never an empty list).
        code, body, _, secs = call_with_headers("GET", f"/customer/withAccounts/{c['id']}")
        check("customer with accounts -> 503 while account-service is down", code == 503, f"{code} {body}")
        check("  answered within the 8 s order-service budget", secs < 8, f"{secs:.1f} s")

        # order-service -> account-service: the withdrawal is not sent, order back to ACCEPTED.
        code, body, _, secs = call_with_headers("PUT", f"/order/{orders[1]}")
        check("pay order 2 -> 503", code == 503, f"{code} {body}")
        check("  order 2 back to ACCEPTED (not sent, can be retried)", status(orders[1]) == "ACCEPTED", status(orders[1]))

        opened = None
        for i in range(8):   # window: 1 success + failures; opens at >= 50 % of >= 5 calls
            code, body, headers, secs = call_with_headers("PUT", f"/order/{orders[1]}")
            if is_open_detail(body, "account-service"):
                opened = (code, body, headers, secs, i)
                break
        check("order-service circuit to account-service OPENS after repeated failures", opened is not None, f"{code} {body}")
        if opened:
            code, body, headers, secs, _ = opened
            check("  fast failure: 503 in < 0.5 s, no connection attempt", code == 503 and secs < 0.5, f"{code} {secs:.2f} s")
            check("  Retry-After: 15 (account-service wait in open state)", headers.get("Retry-After") == "15",
                  headers.get("Retry-After"))
            check("  problem+json body", "application/problem+json" in headers.get("Content-Type", ""), headers.get("Content-Type"))
        check("no order left PROCESSING (nothing in an unknown state)",
              all(status(o) in ("ACCEPTED", "DONE") for o in orders), [status(o) for o in orders])

        # customer-service has its own circuit (3 attempts per request: opens on the 2nd request).
        call_with_headers("GET", f"/customer/withAccounts/{c['id']}")
        code, body, headers, secs = call_with_headers("GET", f"/customer/withAccounts/{c['id']}")
        check("customer-service circuit to account-service OPEN: fast 503 with Retry-After: 10",
              code == 503 and is_open_detail(body, "account-service") and headers.get("Retry-After") == "10" and secs < 0.5,
              f"{code} {body} Retry-After={headers.get('Retry-After')} {secs:.2f} s")

        # The rest of the system keeps working.
        expect("products still served", "GET", f"/product/{p['id']}", 200)
        expect("orders still listed", "GET", f"/order/{orders[0]}", 200)

        logs = logs_since("order-service", since)
        check("order-service log: WARN circuit 'account-service' CLOSED to OPEN",
              "Circuit breaker 'account-service' State transition from CLOSED to OPEN" in logs and "WARN" in logs)
        check("Prometheus: order-service circuit 'account-service' was open",
              wait_prometheus('max_over_time(resilience4j_circuitbreaker_state{service_name="order-service",'
                              'name="account-service",state="open"}[2m])', 1.0) == 1.0)

        if WITH_ALERT:   # a client keeps trying, as during a real outage: OPEN / HALF_OPEN cycles
            firing, deadline = False, time.monotonic() + 240
            while time.monotonic() < deadline and not firing:
                code, body, _, _ = call_with_headers("PUT", f"/order/{orders[1]}")
                if code != 503:
                    break
                firing = prometheus('ALERTS{alertname="CircuitBreakerOpen",alertstate="firing",'
                                    'service_name="order-service",name="account-service"}') == 1.0
                time.sleep(5)
            check("alert CircuitBreakerOpen firing for order-service -> account-service", firing)
            check("  order 2 still ACCEPTED after the long outage", status(orders[1]) == "ACCEPTED", status(orders[1]))
    finally:
        print("-- recovery: docker compose start account-service")
        compose("start", "account-service")
    check("account-service healthy again", wait_healthy("account-service"))

    # Half-open test calls: retry the payment like a client honouring Retry-After would.
    paid, attempts, deadline = None, 0, time.monotonic() + 120
    while time.monotonic() < deadline:
        attempts += 1
        code, body, headers, _ = call_with_headers("PUT", f"/order/{orders[1]}")
        if code == 200:
            paid = body
            break
        time.sleep(min(int(headers.get("Retry-After") or 2), 5))
    check(f"pay order 2 after recovery -> 200 ({attempts} attempts)", paid is not None and paid.get("status") == "DONE", paid)
    check("  order 2 DONE", status(orders[1]) == "DONE", status(orders[1]))
    expect("pay order 2 again", "PUT", f"/order/{orders[1]}", 409)
    expect("pay order 3", "PUT", f"/order/{orders[2]}", 200)
    expect("pay order 4", "PUT", f"/order/{orders[3]}", 200)
    check("balance 96000: 4 orders paid, each exactly once", e2e.balance(a["id"]) == 96000, e2e.balance(a["id"]))
    check("order-service circuit 'account-service' CLOSED again (Prometheus)",
          wait_prometheus('resilience4j_circuitbreaker_state{service_name="order-service",name="account-service",state="closed"}', 1.0) == 1.0)

    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        code, body, headers, _ = call_with_headers("GET", f"/customer/withAccounts/{c['id']}")
        if code == 200:
            break
        time.sleep(min(int(headers.get("Retry-After") or 2), 5))
    check("customer with accounts -> 200 after recovery", code == 200, f"{code} {body}")

    print("-- cleanup")
    expect("delete account", "DELETE", f"/account/{a['id']}", 200)
    expect("delete customer", "DELETE", f"/customer/{c['id']}", 200)
    expect("delete product", "DELETE", f"/product/{p['id']}", 200)

    print(f"== {e2e.results['passed']} passed, {e2e.results['failed']} failed")
    return 0 if e2e.results["failed"] == 0 else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--gateway", default="http://localhost:8080")
    parser.add_argument("--prometheus", default="http://127.0.0.1:9090")
    parser.add_argument("--with-alert", action="store_true")
    args = parser.parse_args()
    WITH_ALERT = args.with_alert
    e2e.GATEWAY = args.gateway.rstrip("/")
    PROMETHEUS = args.prometheus.rstrip("/")
    e2e.ADMIN, e2e.VIEWER = e2e.credentials("ADMIN"), e2e.credentials("VIEWER")
    if not e2e.ADMIN:
        sys.exit("APP_ADMIN_PASSWORD is not set (environment or .env): see docs/security.md")
    sys.exit(main())
