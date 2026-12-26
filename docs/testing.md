# Testing, API contract and backend audit

This document describes how the backend is tested, the error contract of the API and the
business rules that the tests protect. It also records the backend audit of 2026-12-21:
what was wrong and what changed.

- [1. How to run the tests](#1-how-to-run-the-tests)
- [2. What the tests cover](#2-what-the-tests-cover)
- [3. API error contract](#3-api-error-contract)
- [4. Order lifecycle](#4-order-lifecycle)
- [5. Backend audit (2026-12-21)](#5-backend-audit-2026-12-21)

---

## 1. How to run the tests

| Suite | Command | Needs |
|---|---|---|
| Unit + integration tests (all modules) | `mvn test` | Docker (Testcontainers starts PostgreSQL, Consul, RabbitMQ, MongoDB) |
| One module | `mvn test -pl order-service` | same |
| End-to-end API test of the running stack | `python3 scripts/e2e_api_test.py --with-mongo` | `docker compose up -d` done, gateway on `localhost:8080` |
| Live resilience test (stops account-service!) | `python3 -I scripts/resilience_live_test.py [--with-alert]` | same + Prometheus on `127.0.0.1:9090` ([resilience.md](resilience.md) §6) |
| Frontend unit / component tests | `cd frontend && npm test` | Node.js 22 + `npm ci` |
| Frontend end-to-end (real browser, running stack) | `cd frontend && npm run e2e:docker` | stack up, frontend on `localhost:4200`; Docker pulls the Playwright image |

The end-to-end script works **through the gateway** with real services, databases, RabbitMQ and
MongoDB. It creates its own products, customer and accounts (names end with a per-run number),
checks every answer and the rows in PostgreSQL (`docker compose exec … psql`), checks the
`order.created` events in MongoDB (`--with-mongo`), then deletes what the API allows deleting.
Orders cannot be deleted (no endpoint): each run leaves 3 orders of its deleted customer in
`order_db`. Options: `--gateway http://host:port`. Exit code 0 = every check passed.

## 2. What the tests cover

| Module | Test class | Kind | What it proves |
|---|---|---|---|
| order-service | `DiscountPolicyTest` | unit | discount percentages, loyalty cap, exact integer prices, no negative price |
| order-service | `OrderServiceTest` | unit (Mockito) | duplicate products charged, account choice (`>=`), REJECTED orders, 422/503 mapping, accept state machine, payment failures (refused / not sent / unknown outcome), free orders |
| order-service | `OrderControllerTest` | integration: HTTP + PostgreSQL (Flyway) + Consul; other services mocked | create → read → accept → DB rows; client-sent fields ignored; accept twice → 409 and one withdrawal; **5 concurrent accepts → exactly one withdrawal**; 400/404/422 bodies; DB CHECK constraints |
| order-service | `ResilientCallsTest`, `ResilienceIntegrationTest` (WireMock), `SendOnceFeignClientTest` | unit + real HTTP | circuit breakers, retries, bulkheads, timeouts; withdrawal never sent twice ([resilience.md](resilience.md) §6) |
| order-service | `OrderEventPublisherTest`, `OrderEventPublisherRabbitMQTest` | unit + real RabbitMQ | event content, quantities, broker failures never fail the order |
| account-service | `AccountControllerTests` | integration: HTTP + PostgreSQL + Consul | CRUD; withdraw ok / not enough funds (409) / zero or negative (400); whole balance; 404s; validation; unique numbers; sorted accounts; **10 concurrent withdrawals never overdraw**; DB constraints |
| customer-service | `CustomerControllerTests` | integration; account-service mocked | CRUD, `withAccounts`, 404 without calling account-service, account-service down → 503 (3 attempts), open circuit → fast 503 + `Retry-After`, 4xx not retried, delete refused while accounts exist, validation, DB constraints |
| product-service | `ProductControllerTests` | integration | CRUD, 404 for unknown id, bulk lookup, validation, DB constraint |
| gateway-service | `GatewayControllerTest` | integration with real Consul | own health, unknown route 404, `/*/actuator/prometheus` blocked, route without instance → 503, timeouts bound |
| order-event-consumer | `OrderCreatedListenerTest`, `OrderEventConsumerIntegrationTest` | unit + real RabbitMQ/MongoDB | ack/nack, retries, DLQ, idempotence |
| (stack) | `scripts/e2e_api_test.py` | end-to-end | ~130 checks: full order workflow across 4 services, 4 PostgreSQL databases, RabbitMQ and MongoDB |
| frontend | `*.spec.ts` (Vitest) | unit / component | error mapping, API URLs, withdraw / order-create / order-accept flows, list states ([frontend.md](frontend.md) §6) |
| frontend | `e2e/*.e2e.ts` (Playwright) | end-to-end through the browser | CRUD, withdrawal, order create → accept → second accept 409 → rejection, outages of account-service and the gateway |

## 3. API error contract

Every error answered by a service is an **RFC 9457 problem**, content type
`application/problem+json`:

```json
{"detail":"Not enough funds: id=2, amount=100000","status":409,"title":"Conflict"}
```

Validation errors add `errors` (field → message):

```json
{"detail":"Invalid request content","status":400,"title":"Bad Request","errors":{"customerId":"must not be null","productIds":"must not be empty"}}
```

| Status | When | Examples |
|---|---|---|
| `400` | malformed JSON, wrong type, missing/invalid field, `null` in an id list | `PUT /account/withdraw/1/-5`, `POST /order/` with `productIds: []`, `PUT /product/` without `id` |
| `404` | the id **in the path** (or the `id` of a `PUT` body) does not exist | `GET /customer/9999`, `DELETE /product/9999`, `PUT /order/9999` |
| `409` | the request conflicts with the current state | accept a non-ACCEPTED order; not enough funds; duplicate account number; delete a customer who still has accounts; paying account deleted |
| `422` | an order names a customer or product that does not exist | `POST /order/` with `productIds: [99999]` |
| `503` | a service needed for the request failed, is unreachable, its circuit breaker is open (`Retry-After` header) or it is overloaded ([resilience.md](resilience.md) §3) | account-service stopped → `GET /customer/withAccounts/1`, `POST /order/`, `PUT /order/{id}` |
| `500` | unexpected bug (nothing internal is returned in the body) | – |

Errors produced by the **gateway** itself (no route, no instance) keep Spring Boot's WebFlux format
(gateway.md §8).

## 4. Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> ACCEPTED: POST / (an account can pay)
    [*] --> REJECTED: POST / (no account can pay)
    ACCEPTED --> PROCESSING: PUT /{id} (atomic compare-and-set)
    PROCESSING --> DONE: withdrawal succeeded
    PROCESSING --> ACCEPTED: withdrawal refused or not sent (409 / 503)
    PROCESSING --> PROCESSING: outcome unknown (read timeout) - operator
    REJECTED --> [*]
    DONE --> [*]
```

- `PUT /{id}` on any status other than `ACCEPTED` → `409`, **no money moves**. Two concurrent
  requests: one wins the `ACCEPTED → PROCESSING` update, the other gets `409`.
- No database transaction is held while account-service is called; the status column is the lock.
- **Operator procedure** for an order left in `PROCESSING` (log line
  `Withdrawal outcome UNKNOWN for order <id> (account <a>, amount <p>)`): compare the account
  balance with the expected value. If the money was **not** withdrawn:
  `UPDATE orders SET status='ACCEPTED' WHERE id=<id> AND status='PROCESSING';` (the order can be
  accepted again). If it **was** withdrawn: set `DONE` instead.
- Withdrawal "not sent" means: connection refused, unknown host, no route, or connect timeout.
  The connect-timeout case was observed on the stack: a just-stopped container's address does not
  answer until Consul/load-balancer caches refresh.

## 5. Backend audit (2026-12-21)

### 5.1 Problems found

| # | Where | Problem | Impact |
|---|---|---|---|
| 1 | account `withdraw` | negative amounts accepted | `PUT /withdraw/9/-1` **added** money (reproduced on the stack) |
| 2 | order `accept` | no status check | accepting twice withdrew twice; a REJECTED order → 500 (`/withdraw//0`); concurrent accepts could each withdraw |
| 3 | order pricing | product ids de-duplicated by `findAllById` | `[1,2,1]` charged product 1 once (operations.md showed 2475 instead of 3500) while the event said quantity 2 |
| 4 | order pricing | unknown product ids silently skipped | an order with only unknown products cost 0 and was ACCEPTED |
| 5 | order discount | `double` arithmetic | prices 1 unit too low in some cases (e.g. 800 at 42 % → 463 instead of 464) |
| 6 | order discount | no cap, every order counted (also REJECTED / never paid) | discount could be raised by spamming orders; 100 % after 90–100 orders, then **negative prices** |
| 7 | order account choice | `balance > price` | an account holding exactly the price was not used, though withdrawal accepts it |
| 8 | order create | client-sent `price`/`accountId` kept on REJECTED orders | stored data chosen by the client |
| 9 | account lookup | no `ORDER BY` | "first account that can pay" was not deterministic |
| 10 | all services | unknown id → 500 (product: 200 + empty body); validation absent | `null` names, negative prices/balances, `null` type (→ NPE in the discount) accepted |
| 11 | customer `withAccounts` | account-service failure → 500; unknown customer called account-service first | — |
| 12 | customer delete | allowed with accounts | orphan accounts in account-service |
| 13 | gateway / Feign | no response timeout at the gateway; Feign 60 s read timeout | a stuck service held requests indefinitely |
| 14 | request logs | `CommonsRequestLoggingFilter` logs all headers | `Authorization`/`Cookie` would be shipped to Loki |
| 15 | account `main` | ignored command-line arguments | `--server.port` had no effect |
| 16 | tests | order flow, customer↔account and gateway tests were commented out | the core business logic had no automated test |

### 5.2 Changes

- **order-service**: business logic moved from the controller to `OrderService` and
  `DiscountPolicy`; request body `OrderRequest` (`customerId`, `productIds`, validated); new
  `GET /{id}`; `OrderRepository.changeStatus` (atomic compare-and-set); problem-details errors;
  Feign timeouts; migration `V2` (CHECK constraints, index `(customer_id, status)`).
- **account-service**: `@Positive` amount, 404/409 errors, unique account number (`V3`, also
  checked by the API), accounts sorted by id, row lock on update, `main(args)`.
- **customer-service**: validation, 404, 503 on account-service failure, delete refused while
  accounts exist (`409`), Feign timeouts, migration `V3`.
- **product-service**: validation, 404 instead of `200` + empty body, migration `V3`.
- **gateway-service**: `connect-timeout` 5000 ms, `response-timeout` 30 s.
- **All four business services**: `spring-boot-starter-validation`; RFC 9457 errors
  (`ApiExceptionHandler`); `Authorization`/`Cookie` headers no longer logged.
- **Migrations** use `CHECK … NOT VALID` so they never fail on rows written earlier; only the
  unique account number checks existing rows (verified clean on the running stack before applying).

### 5.3 Contract changes (deliberate)

| Before | After |
|---|---|
| unknown id → `500` (product: `200`, empty body) | `404` |
| business errors → `500` | `400` / `409` / `422` / `503` with a problem body |
| `PUT /order/{id}` on a DONE/REJECTED order withdrew again / 500 | `409`, nothing withdrawn |
| error body `{"timestamp","status","error","path"}` | RFC 9457 problem |
| loyalty discount: 1 % per order of any status, unbounded | 1 % per DONE order, at most 10 % |

Success responses (paths, methods, JSON fields, status `200`) are unchanged.
