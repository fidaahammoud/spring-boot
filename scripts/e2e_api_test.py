#!/usr/bin/env python3
"""
End-to-end API test of the running stack, through the gateway (docs/testing.md).

Creates its OWN products, customer and accounts (unique names per run), runs the business
workflows, checks every HTTP answer and the resulting database state, then deletes what the API
allows deleting (orders cannot be deleted: they stay in order_db as history).

    python3 scripts/e2e_api_test.py [--gateway http://localhost:8080] [--with-mongo]

Credentials (docs/security.md): APP_ADMIN_USERNAME / APP_ADMIN_PASSWORD (and the optional
APP_VIEWER_*) from the environment, otherwise from the repository's .env file. API calls use HTTP
Basic; the "security" section also checks the browser flow (session cookie + CSRF token).

--with-mongo also checks, with `docker compose exec`, that the order.created events reached MongoDB.
Exit code 0 when every check passed. Python standard library only.
"""
import argparse
import base64
import http.cookiejar
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

RUN = str(int(time.time()))
results = {"passed": 0, "failed": 0}


def credentials(role):
    """(username, password) of ADMIN or VIEWER, or None when not configured."""
    values = {}
    env_file = Path(__file__).resolve().parent.parent / ".env"
    if env_file.exists():
        for line in env_file.read_text().splitlines():
            key, sep, value = line.partition("=")
            if sep and not key.lstrip().startswith("#"):
                values[key.strip()] = value.strip().strip('"').strip("'")
    get = lambda k: os.environ.get(k) or values.get(k, "")
    user, password = get(f"APP_{role}_USERNAME") or ("admin" if role == "ADMIN" else ""), get(f"APP_{role}_PASSWORD")
    return (user, password) if user and password else None


def basic(user_password):
    return "Basic " + base64.b64encode(":".join(user_password).encode()).decode()


def call(method, path, body=None, raw=None, auth="admin", headers=None, opener=None, form=None):
    """auth: "admin" (default), "viewer", None (anonymous) or a ready Authorization header value."""
    if form is not None:
        data = urllib.parse.urlencode(form).encode()
    else:
        data = raw.encode() if raw is not None else (json.dumps(body).encode() if body is not None else None)
    req = urllib.request.Request(GATEWAY + path, data=data, method=method)
    if data is not None:
        req.add_header("Content-Type", "application/x-www-form-urlencoded" if form is not None else "application/json")
    if auth in ("admin", "viewer"):
        req.add_header("Authorization", basic(ADMIN if auth == "admin" else VIEWER))
    elif auth:
        req.add_header("Authorization", auth)
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with (opener.open if opener else urllib.request.urlopen)(req, timeout=40) as resp:
            text = resp.read().decode()
            return resp.status, (json.loads(text) if text else None), resp.headers.get("Content-Type", "")
    except urllib.error.HTTPError as e:
        text = e.read().decode()
        try:
            parsed = json.loads(text) if text else None
        except ValueError:
            parsed = text
        return e.code, parsed, e.headers.get("Content-Type", "")


def check(name, condition, detail=""):
    if condition:
        results["passed"] += 1
        print(f"  PASS  {name}")
    else:
        results["failed"] += 1
        print(f"  FAIL  {name}  {detail}")


def expect(name, method, path, status, body=None, raw=None, **kw):
    code, payload, ctype = call(method, path, body, raw, **kw)
    check(f"{method} {path} -> {status}  ({name})", code == status, f"got {code}: {payload}")
    if status >= 400:
        check(f"  problem+json body for {method} {path}", "application/problem+json" in ctype and isinstance(payload, dict)
              and payload.get("status") == status, f"content-type={ctype} body={payload}")
    return payload


def sql(service_db, query):
    out = subprocess.run(["docker", "compose", "exec", "-T", service_db, "sh", "-c",
                          'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc "$1"', "sh", query],
                         capture_output=True, text=True, check=True)
    return out.stdout.strip()


def mongo_count(order_id):
    expr = f"db.order_events.countDocuments({{orderId: {order_id}}})"
    out = subprocess.run(["docker", "compose", "exec", "-T", "order-events-db", "sh", "-c",
                          'mongosh --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" '
                          '--authenticationDatabase admin order_events --eval "$1"', "sh", expr],
                         capture_output=True, text=True, check=True)
    return int(out.stdout.strip())


def balance(account_id):
    return call("GET", f"/account/{account_id}")[1]["balance"]


def security_checks():
    print("-- security (gateway login, roles, CSRF)")
    expect("anonymous", "GET", "/product/", 401, auth=None)
    # No session and no Basic: the CSRF check runs before authorization (GatewaySecurityTest).
    expect("anonymous write", "POST", "/product/", 403, {"name": "x", "price": 1}, auth=None)
    # Unknown user name: never locks the real accounts (lockout is per user name).
    expect("wrong credentials", "GET", "/product/", 401, auth=basic((f"nobody-{RUN}", "wrong")))
    expect("health stays public", "GET", "/actuator/health", 200, auth=None)
    code, me, _ = call("GET", "/auth/me")
    check("GET /auth/me (Basic admin) -> ADMIN", code == 200 and me and "ADMIN" in me.get("roles", []), f"{code} {me}")
    if VIEWER:
        expect("viewer reads", "GET", "/product/", 200, auth="viewer")
        expect("viewer cannot write", "POST", "/product/", 403, {"name": "x", "price": 1}, auth="viewer")
        expect("viewer cannot delete", "DELETE", "/product/99999999", 403, auth="viewer")
    else:
        print("  SKIP  viewer checks (APP_VIEWER_* not set)")

    # Browser flow: session cookie + XSRF-TOKEN cookie echoed in X-XSRF-TOKEN.
    jar = http.cookiejar.CookieJar()
    browser = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    cookie = lambda name: next((c.value for c in jar if c.name == name), None)
    expect("browser: not logged in", "GET", "/auth/me", 401, auth=None, opener=browser)
    check("browser: XSRF-TOKEN cookie issued", cookie("XSRF-TOKEN") is not None)
    form = {"username": ADMIN[0], "password": ADMIN[1]}
    expect("browser: login without CSRF token", "POST", "/auth/login", 403, auth=None, opener=browser, form=form)
    csrf = {"X-XSRF-TOKEN": cookie("XSRF-TOKEN") or ""}
    expect("browser: wrong password", "POST", "/auth/login", 401, auth=None, opener=browser, headers=csrf,
           form={"username": f"nobody-{RUN}", "password": "wrong"})
    user = expect("browser: login", "POST", "/auth/login", 200, auth=None, opener=browser, headers=csrf, form=form)
    check("browser: login answers the user", isinstance(user, dict) and user.get("username") == ADMIN[0], f"{user}")
    check("browser: SESSION cookie set", cookie("SESSION") is not None)
    expect("browser: read with session", "GET", "/product/", 200, auth=None, opener=browser)
    csrf = {"X-XSRF-TOKEN": cookie("XSRF-TOKEN") or ""}
    expect("browser: write without CSRF token", "DELETE", "/product/99999999", 403, auth=None, opener=browser)
    expect("browser: write with CSRF token", "DELETE", "/product/99999999", 404, auth=None, opener=browser, headers=csrf)
    code, _, _ = call("POST", "/auth/logout", auth=None, opener=browser, headers=csrf)
    check("browser: logout -> 204", code == 204, f"got {code}")
    expect("browser: session gone after logout", "GET", "/product/", 401, auth=None, opener=browser)


def main():
    print(f"== run {RUN} against {GATEWAY}")
    security_checks()

    print("-- catalog and customer")
    p1 = expect("create product", "POST", "/product/", 200, {"name": f"E2E-A-{RUN}", "price": 1000})
    p2 = expect("create product", "POST", "/product/", 200, {"name": f"E2E-B-{RUN}", "price": 2500})
    expect("negative price", "POST", "/product/", 400, {"name": "x", "price": -1})
    expect("blank name", "POST", "/product/", 400, {"name": "", "price": 1})
    expect("read product", "GET", f"/product/{p1['id']}", 200)
    expect("unknown product", "GET", "/product/99999999", 404)
    expect("non-numeric id", "GET", "/product/abc", 400)

    c = expect("create customer", "POST", "/customer/", 200, {"name": f"E2E {RUN}", "type": "REGULAR"})
    expect("missing type", "POST", "/customer/", 400, {"name": "x"})
    expect("unknown type", "POST", "/customer/", 400, {"name": "x", "type": "GOLD"})
    expect("unknown customer", "GET", "/customer/99999999", 404)
    expect("unknown customer with accounts", "GET", "/customer/withAccounts/99999999", 404)

    a1 = expect("create small account", "POST", "/account/", 200, {"number": f"E2E-1-{RUN}", "balance": 500, "customerId": c["id"]})
    a2 = expect("create main account", "POST", "/account/", 200, {"number": f"E2E-2-{RUN}", "balance": 5000, "customerId": c["id"]})
    expect("duplicate account number", "POST", "/account/", 409, {"number": f"E2E-1-{RUN}", "balance": 1, "customerId": c["id"]})
    expect("negative balance", "POST", "/account/", 400, {"number": f"E2E-X-{RUN}", "balance": -1, "customerId": c["id"]})
    expect("missing customerId", "POST", "/account/", 400, {"number": f"E2E-Y-{RUN}", "balance": 1})
    expect("unknown account", "GET", "/account/99999999", 404)

    wa = expect("customer with accounts", "GET", f"/customer/withAccounts/{c['id']}", 200)
    check("accounts listed oldest first", [a["id"] for a in wa["accounts"]] == [a1["id"], a2["id"]], wa)

    print("-- withdrawals")
    expect("negative withdrawal (used to credit the account)", "PUT", f"/account/withdraw/{a1['id']}/-100", 400)
    expect("zero withdrawal", "PUT", f"/account/withdraw/{a1['id']}/0", 400)
    expect("insufficient funds", "PUT", f"/account/withdraw/{a1['id']}/501", 409)
    check("small account balance unchanged", balance(a1["id"]) == 500)

    print("-- order: create, read, accept")
    o1 = expect("create order with duplicate product", "POST", "/order/", 200,
                {"customerId": c["id"], "productIds": [p1["id"], p2["id"], p1["id"]], "status": "DONE", "price": 1, "accountId": a1["id"]})
    check("price = (1000+2500+1000) - 5% = 4275", o1["price"] == 4275, o1)
    check("status ACCEPTED, paid by the account that can pay", o1["status"] == "ACCEPTED" and o1["accountId"] == a2["id"], o1)
    check("DB row ACCEPTED/4275", sql("order-db", f"select status||'/'||price from orders where id={o1['id']}") == "ACCEPTED/4275")
    check("DB keeps 3 product lines in order",
          sql("order-db", f"select string_agg(product_id::text, ',' order by position) from order_product where order_id={o1['id']}")
          == f"{p1['id']},{p2['id']},{p1['id']}")
    got = expect("read order", "GET", f"/order/{o1['id']}", 200)
    check("read order matches", got == o1, got)

    done = expect("accept order", "PUT", f"/order/{o1['id']}", 200)
    check("order DONE", done["status"] == "DONE", done)
    check("main account debited 5000-4275=725", balance(a2["id"]) == 725)
    expect("accept twice", "PUT", f"/order/{o1['id']}", 409)
    check("no second debit", balance(a2["id"]) == 725)
    check("DB row DONE", sql("order-db", f"select status from orders where id={o1['id']}") == "DONE")

    print("-- order: loyalty discount and rejection")
    o2 = expect("order nobody can pay", "POST", "/order/", 200, {"customerId": c["id"], "productIds": [p1["id"]]})
    check("REJECTED (940 > 725 and 500), no account, price 0", o2["status"] == "REJECTED" and o2["accountId"] is None and o2["price"] == 0, o2)
    expect("accept rejected order", "PUT", f"/order/{o2['id']}", 409)

    print("-- order: payment fails at accept time, order stays payable")
    a2["balance"] = 3000
    expect("top up main account", "PUT", "/account/", 200, a2)
    o3 = expect("order", "POST", "/order/", 200, {"customerId": c["id"], "productIds": [p1["id"]]})
    check("loyalty: 1 completed order -> 6% -> 940", o3["price"] == 940 and o3["status"] == "ACCEPTED", o3)
    a2["balance"] = 100
    expect("drain main account", "PUT", "/account/", 200, a2)
    expect("accept without funds", "PUT", f"/order/{o3['id']}", 409)
    check("order back to ACCEPTED", call("GET", f"/order/{o3['id']}")[1]["status"] == "ACCEPTED")
    a2["balance"] = 3000
    expect("top up again", "PUT", "/account/", 200, a2)
    expect("accept again", "PUT", f"/order/{o3['id']}", 200)
    check("debited once: 3000-940=2060", balance(a2["id"]) == 2060)

    print("-- order: invalid requests")
    expect("unknown product", "POST", "/order/", 422, {"customerId": c["id"], "productIds": [99999999]})
    expect("unknown customer", "POST", "/order/", 422, {"customerId": 99999999, "productIds": [p1["id"]]})
    expect("no products", "POST", "/order/", 400, {"customerId": c["id"], "productIds": []})
    expect("no customer", "POST", "/order/", 400, {"productIds": [p1["id"]]})
    expect("malformed JSON", "POST", "/order/", 400, raw="{not json")
    expect("unknown order", "GET", "/order/99999999", 404)
    expect("accept unknown order", "PUT", "/order/99999999", 404)
    check("no order stored for the refused requests",
          sql("order-db", f"select count(*) from orders where customer_id={c['id']}") == "3")

    if WITH_MONGO:
        print("-- events (RabbitMQ -> order-event-consumer -> MongoDB)")
        deadline = time.time() + 20
        while time.time() < deadline and mongo_count(o1["id"]) < 2:
            time.sleep(1)
        check("order 1: one event per distinct product (2)", mongo_count(o1["id"]) == 2)
        check("rejected order also has its event", mongo_count(o2["id"]) == 1)

    print("-- deletions and referential rules")
    expect("delete customer that has accounts", "DELETE", f"/customer/{c['id']}", 409)
    expect("delete account", "DELETE", f"/account/{a1['id']}", 200)
    expect("delete account", "DELETE", f"/account/{a2['id']}", 200)
    expect("delete deleted account", "DELETE", f"/account/{a2['id']}", 404)
    expect("delete customer", "DELETE", f"/customer/{c['id']}", 200)
    expect("customer gone", "GET", f"/customer/{c['id']}", 404)
    for p in (p1, p2):
        expect("delete product", "DELETE", f"/product/{p['id']}", 200)
        expect("product gone", "GET", f"/product/{p['id']}", 404)

    print(f"== {results['passed']} passed, {results['failed']} failed")
    return 1 if results["failed"] else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--gateway", default="http://localhost:8080")
    parser.add_argument("--with-mongo", action="store_true")
    args = parser.parse_args()
    GATEWAY = args.gateway.rstrip("/")
    WITH_MONGO = args.with_mongo
    ADMIN, VIEWER = credentials("ADMIN"), credentials("VIEWER")
    if not ADMIN:
        sys.exit("APP_ADMIN_PASSWORD is not set (environment or .env): see docs/security.md")
    sys.exit(main())
