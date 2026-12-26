# Resilience: circuit breakers, retries, bulkheads and timeouts

How order-service and customer-service protect themselves when another service is down, slow or
overloaded (Resilience4j 2.4). The gateway has none of this (see
[gateway.md](gateway.md) §8): resilience lives where one service calls another.

**Rules this design keeps:**

- a failure is never hidden behind invented data (no empty account list, no default price): the
  answer is a `503` that says which service failed and, when known, when to retry;
- a payment (`PUT /withdraw`) is **never sent twice automatically**, by anyone;
- a client error (HTTP 4xx: unknown customer, not enough funds…) is an answer, not an outage.

---

## 1. Calls protected

| Caller | Dependency (Resilience4j instance) | Call | Repeatable? | Circuit breaker | Retry | Bulkhead |
|---|---|---|---|---|---|---|
| order-service | `product-service` | `POST /ids` (prices of the ordered products) | yes (read) | ✅ | ✅ | 20 |
| order-service | `customer-service` | `GET /withAccounts/{id}` | yes (read) | ✅ | ✅ | 20 |
| order-service | `account-service` | `PUT /withdraw/{account}/{amount}` | **no** (moves money) | ✅ | ❌ never | 10 |
| customer-service | `account-service` | `GET /customer/{id}` (accounts of a customer) | yes (read) | ✅ | ✅ | 20 |

Each instance is named after the service it protects, so one failing dependency never opens the
circuit of another. The code goes through one class per service, `ResilientCalls`
(`idempotent(...)` for reads, `once(...)` for the withdrawal), instead of annotations: the
decorator order and the exceptions are explicit and unit-tested.

Decorator order, outermost first: **bulkhead → retry → circuit breaker → call**.

- The circuit breaker is innermost: every attempt is recorded, and an open circuit fails at once
  with `CallNotPermittedException`, which is never retried.
- The bulkhead is outermost: a rejected call is neither retried nor counted as a failure of the
  dependency, and the permit covers the retry waits (the request thread is busy during them).

## 2. Configuration (`application.yml`, `resilience4j.*`)

Changed values apply after a restart of the service.

### 2.1 Circuit breaker

| Setting | Value | Meaning |
|---|---|---|
| `sliding-window-type` / `-size` | `COUNT_BASED` / `10` | the last 10 calls decide |
| `minimum-number-of-calls` | `5` | no decision before 5 calls |
| `failure-rate-threshold` | `50` % | opens when half the recent calls failed |
| `slow-call-rate-threshold` | `80` % | opens when most recent calls were slow (a stuck service) |
| `slow-call-duration-threshold` | product 2 s, customer 4 s, account 5 s (order-service); 1.5 s (customer-service) | about half the read timeout |
| `wait-duration-in-open-state` | `10s`; **`15s`** for account-service in order-service | fail fast that long, then test again; also the `Retry-After` value |
| `automatic-transition-from-open-to-half-open-enabled` | `true` | HALF_OPEN without waiting for a request (visible in Grafana) |
| `permitted-number-of-calls-in-half-open-state` | `3` | test calls; CLOSED again if fewer than 50 % fail, else OPEN |
| `ignore-exceptions` | `feign.FeignException$FeignClientException` | HTTP 4xx never counts |
| `register-health-indicator` | `false` | an open circuit must not make the caller DOWN (Docker, Consul, gateway would stop routing to it) |

HTTP 5xx, connection failures and timeouts count as failures.

### 2.2 Retry (reads only)

| Setting | Value |
|---|---|
| `max-attempts` | `3` (1 call + 2 retries) |
| `wait-duration` | `200ms` (order-service), `100ms` (customer-service), ×2 per retry, ±50 % jitter |
| `retry-exception-predicate` | `RequestNotSent` |

Only failures where the request **certainly never reached** the other service are retried:
connection refused, unknown host, no route, connect timeout. Not retried: an HTTP answer (4xx is
final, 5xx means the dependency already failed), a read timeout (the request may be in progress:
retrying a slow service adds load), a connection reset, an open circuit, a full bulkhead.

There is no retry instance for account-service in order-service, and `OrderService.accept` calls
it through `once(...)`.

### 2.3 Bulkhead (semaphore)

`max-concurrent-calls` 20 (account-service in order-service: 10), `max-wait-duration` 100 ms:
at most 20 of Tomcat's 200 request threads can wait on one dependency; above that a request waits
100 ms, then gets `503 … is overloaded (too many concurrent calls); retry later`.

### 2.4 Timeouts (OpenFeign)

The Feign timeouts are the only time limit of a call. There is **no Resilience4j TimeLimiter**: it
needs the call on another thread (`CompletableFuture`), and cancelling it would not stop the HTTP
request anyway; the socket timeouts do.

| Caller → dependency | Connect | Read | Why |
|---|---|---|---|
| order → product-service | 2 s | 5 s | simple database read |
| order → customer-service | 2 s | 8 s | customer-service itself calls account-service (3 attempts × 1 s connect + waits, or 3 s read) |
| order → account-service | 2 s | 10 s | the payment: generous, a timeout leaves an unknown outcome (§4) |
| customer → account-service | 1 s | 3 s | simple database read; must fit 3 attempts in order-service's 8 s |

Worst case of `POST /order/`: product-service 3 × 2 s connect + waits (~6.6 s), then
customer-service up to 8 s: about 15 s, well under the gateway's 30 s response timeout.

## 3. What the client receives (fallbacks)

| Situation | Status | `detail` | Header |
|---|---|---|---|
| Dependency answered 5xx / could not be reached / timed out | `503` | `product-service is unavailable (status 500)`, `account-service is unavailable` | – |
| Circuit open | `503` | `account-service is temporarily unavailable (circuit breaker open, recent calls failed); retry in 15 s` | `Retry-After: 15` (the configured wait) |
| Bulkhead full | `503` | `account-service is overloaded (too many concurrent calls); retry later` | – |
| Dependency answered 4xx | unchanged (`404`/`409`/`422`, [testing.md](testing.md) §3) | | |

Bodies are RFC 9457 `application/problem+json`, as for every other error. A `503` while creating an
order means nothing was saved.

## 4. The withdrawal: never paid twice

`PUT /order/{id}` moves the order ACCEPTED → PROCESSING → DONE ([testing.md](testing.md) §4). What
happens when the withdrawal fails:

| Failure | Sent? | Order afterwards | Client gets |
|---|---|---|---|
| account-service answered 4xx/5xx | answered, nothing withdrawn | ACCEPTED (409 for not enough funds) | 409 / 503 |
| connection refused, connect timeout, unknown host | no | ACCEPTED: accept again later | 503 |
| circuit open, bulkhead full | no (refused by Resilience4j) | ACCEPTED | 503 (+ `Retry-After`) |
| read timeout, connection reset after sending | **unknown** | stays **PROCESSING**; ERROR log "Withdrawal outcome UNKNOWN"; an operator checks the balance | 503 |

### 4.1 Bug found and fixed: the JDK client resent the payment by itself

`ResilienceIntegrationTest` showed **two** `PUT /withdraw` requests for one accept when the
connection was reset after the request was sent. Neither Resilience4j nor Feign's retryer did that:
the JDK `HttpURLConnection` (Feign's default client) silently sends a request a second time when
reading the response fails, for every method except POST, unless the request is written in
streaming mode. With a real account-service this means **charging the customer twice**, invisible
to the application. (It existed before this work; `SendOnceFeignClientTest` documents it with the
plain client.)

Fix in order-service, two parts:

1. `SendOnceFeignClient` (the delegate of Spring Cloud's load-balancing Feign client): a request
   without a body that is not GET/HEAD is sent in fixed-length streaming mode (`Content-Length: 0`),
   which the JDK never resends; requests with a body are streamed too. GET/HEAD are unchanged.
2. `http.keepAlive=false` (first line of `OrderApplication.main`, surefire `argLine` for the tests):
   without it, a pooled connection that account-service had closed (restart) failed only once the
   withdrawal was written, so a simple restart left the next order in PROCESSING. A new connection
   fails at connect instead (order back to ACCEPTED). Cost: one TCP handshake per call on the Docker
   network. A WARN is logged at startup if the property is missing.

customer-service only reads from account-service, where a resend is harmless: it keeps the default
client.

## 5. Monitoring

- **Metrics** (Micrometer, bound automatically, scraped by Prometheus): `resilience4j_circuitbreaker_state`,
  `_failure_rate`, `_slow_call_rate`, `_calls_seconds_*{kind=successful|failed|ignored}`,
  `_not_permitted_calls_total`, `resilience4j_retry_calls_total{kind}`,
  `resilience4j_bulkhead_available_concurrent_calls`. Labels: `service_name` = caller, `name` = dependency.
- **Grafana**: dashboard **Resilience - Circuit breakers** (`resilience`, folder Supervision):
  state per circuit and over time, failure and slow-call rates, calls by outcome, calls refused by
  an open circuit, retries, call duration, bulkhead usage. Variable *Caller*.
- **Alerts** (`monitoring/prometheus/rules/alerts.yml`, group `resilience`):
  `CircuitBreakerOpen` (a circuit was OPEN during the last minute, for 1 min) and `BulkheadFull`
  (no free permit for 1 min), both `warning`.
- **Logs** (`ResilienceEventLogging`): every state change; CLOSED → OPEN is a WARN (with failure and
  slow-call rates), so it shows in the *Logs* dashboard; each retry is an INFO line. Retries stop
  when the circuit opens, so an outage logs a few lines, not one per request.

## 6. Tests

| Test | Kind | What it proves |
|---|---|---|
| `ResilientCallsTest` (order-service) | Resilience4j auto-configuration + `application.yml`, fake calls | one instance per dependency, metrics, retry only for "not sent" failures, backoff, writes never retried, 4xx ignored, slow calls open, half-open → open, independent circuits, bulkhead rejection without opening |
| `OrderServiceTest` | unit | open circuit / full bulkhead on the withdrawal → ACCEPTED + 503 (+ `Retry-After`); open product/customer circuit → 503, nothing saved |
| `ResilienceIntegrationTest` (order-service) | real HTTP: Feign, load balancer, PostgreSQL; WireMock for the 3 services | 5xx → 503 not retried; stopped service retried, circuit opens, fast 503 with `Retry-After`, half-open, recovery; read timeout cut and not retried; connection reset not retried; **withdrawal sent once** on reset (unknown → PROCESSING) and on refused (→ ACCEPTED, paid once after recovery); open account circuit keeps orders ACCEPTED |
| `SendOnceFeignClientTest` | WireMock | plain JDK client sends twice; `SendOnceFeignClient` once; GET stays GET, POST body unchanged |
| `CustomerControllerTests` | integration | 3 attempts on connection refused; open circuit → fast 503 with `Retry-After: 10`, account-service not called; 4xx not retried nor counted |
| `scripts/resilience_live_test.py` | live stack | **really stops account-service**: 503s within budget, both circuits open, fast 503 + `Retry-After`, no order PROCESSING, other services keep working, WARN log, Prometheus metric; after restart: paid once each (balance exact), circuit closed. `--with-alert`: keeps the outage until `CircuitBreakerOpen` fires |

```sh
mvn test -pl order-service,customer-service
python3 -I scripts/resilience_live_test.py               # ~1.5 min, account-service down meanwhile
python3 -I scripts/resilience_live_test.py --with-alert  # ~4 min
```

Results 2026-12-24: 87 order-service and 12 customer-service tests pass; live script 39/39 with
`--with-alert`; `e2e_api_test.py --with-mongo` 130/130.

## 7. Decisions

| Decision | Why |
|---|---|
| Resilience4j, programmatic (`ResilientCalls`), not `@CircuitBreaker` annotations / Spring Cloud CircuitBreaker | explicit decorator order and exception handling per use case, easy to unit-test; the payment needs a different combination than the reads |
| Version 2.4.0, BOM imported before Spring Cloud's | first release with `resilience4j-spring-boot4`; Spring Cloud 2026.0 still manages 2.3.x |
| Retry only when the request was not sent | the only case where repeating is always safe and useful |
| No retry for the withdrawal at all | money: an unknown outcome is left to a human (PROCESSING), never guessed |
| No TimeLimiter | Feign socket timeouts already bound each call (§2.4) |
| Health indicators off | an open circuit means a *dependency* is down; the caller itself still serves other requests |
| `Retry-After` = configured open-state wait | simple and stable; the circuit may reopen if the test calls fail |
| No shared library between the services | each service keeps its own small copy of `ResilientCalls`, `RequestNotSent`, `ResilienceEventLogging` (project style: independent modules) |

## 8. Known limitations

- State is per service instance (in memory): with several instances each has its own circuits.
- Without traffic a circuit stays HALF_OPEN after an outage until its 3 test calls arrive
  (harmless: calls are allowed). That is why the alert ignores HALF_OPEN.
- `Retry-After` is the full configured wait, not the time left.
- An unknown withdrawal outcome (read timeout, reset after sending) still needs an operator: there
  is no idempotency key in account-service to ask "was this payment done?".
- The gateway has no circuit breaker or retry of its own ([gateway.md](gateway.md) §8).

## 9. Files

| File | Role |
|---|---|
| `pom.xml` | Resilience4j BOM 2.4.0 |
| `order-service/pom.xml`, `customer-service/pom.xml` | `resilience4j-spring-boot4`, WireMock (tests); order-service: surefire `-Dhttp.keepAlive=false` |
| `*/src/main/resources/application.yml` | `resilience4j.*` and Feign timeouts |
| `*/resilience/ResilientCalls.java` | decorators per call |
| `*/resilience/RequestNotSent.java` | retry predicate |
| `*/resilience/ResilienceEventLogging.java` | state change and retry logs |
| `order-service/.../resilience/SendOnceFeignClient.java` | Feign client that never resends a write (§4.1) |
| `order-service/.../OrderApplication.java` | `http.keepAlive=false` |
| `OrderService.java`, `CustomerController.java` | use of `ResilientCalls`, 503 fallbacks |
| `monitoring/grafana/dashboards/resilience.json` | dashboard |
| `monitoring/prometheus/rules/alerts.yml` | group `resilience` |
| `scripts/resilience_live_test.py` | live outage test |
