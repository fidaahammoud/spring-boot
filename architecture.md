# Architecture

This document describes the **actual** architecture of this repository and how it runs
under Docker Compose. Setup and commands are in [installation.md](installation.md).

---

## 1. Overview

`sample-spring-cloud-consul` is a demo **microservices system** built with Spring Boot and
Spring Cloud. It uses **HashiCorp Consul** for two jobs:

- **Service discovery**: every service registers itself in Consul and finds the others there,
  so no service has a hard-coded address.
- **Distributed configuration**: services read Spring properties from Consul's Key/Value store.

Four business services (accounts, customers, products, orders) sit behind a
**Spring Cloud Gateway** that is the single entry point for clients.

```mermaid
flowchart LR
    client([Client<br/>browser / curl])
    subgraph docker["Docker network: consul-net"]
        gw[gateway-service<br/>Spring Cloud Gateway]
        acc[account-service]
        cus[customer-service]
        prd[product-service]
        ord[order-service]
        consul[(Consul<br/>discovery + KV + UI)]
    end
    client -- "HTTP :8080" --> gw
    gw -- "/account/**" --> acc
    gw -- "/customer/**" --> cus
    gw -- "/product/**" --> prd
    gw -- "/order/**" --> ord
    cus -- Feign --> acc
    ord -- Feign --> prd
    ord -- Feign --> cus
    ord -- Feign --> acc
    gw & acc & cus & prd & ord -. "register, discover,<br/>read config" .-> consul
    admin([Operator]) -- "UI :8500 (token)" --> consul
```

---

## 2. Technologies

| Area | Technology | Version |
|---|---|---|
| Language / runtime | Java | 21 (Eclipse Temurin JRE in containers) |
| Framework | Spring Boot | 4.2.0 |
| Cloud stack | Spring Cloud | 2026.0.0 |
| Service discovery + config | Spring Cloud Consul (discovery, config) | 5.1.0 |
| Infrastructure | HashiCorp Consul (`hashicorp/consul`) | 1.22.7 |
| API gateway | Spring Cloud Gateway, reactive/WebFlux server | 5.1.0 |
| Synchronous calls | Spring Cloud OpenFeign + Spring Cloud LoadBalancer | 2026.0.0 train |
| Web layer | Spring MVC (`spring-boot-starter-webmvc`, Tomcat 11) | – |
| Observability | Spring Boot Actuator, Micrometer tracing bridge (OpenTelemetry, no exporter configured) | – |
| Logging | Logback (console + file; Logstash TCP appender in order/product, no Logstash server) | – |
| Build | Maven multi-module (parent `pom.xml` + 5 modules) | 3.10 in the build image |
| Tests | JUnit 5, Testcontainers (Consul), Hoverfly | – |
| Containers | Docker, Docker Compose | Engine 29.x, Compose v2.20+ |

**Not used:** no database, no message broker (Kafka/RabbitMQ), no cache (Redis).
All communication is **synchronous HTTP/JSON**, and there is no asynchronous or
event-driven communication.

---

## 3. Components and responsibilities

| Service | Responsibility | Data | Calls |
|---|---|---|---|
| **gateway-service** | Single entry point; routes by path prefix, strips the prefix, load-balances via Consul | – | all 4 services |
| **account-service** | CRUD on bank accounts, withdrawals (`PUT /withdraw/{id}/{amount}`), lookup by customer | 9 seeded accounts (balance 50000, 3 per customer) | – |
| **customer-service** | CRUD on customers; `GET /withAccounts/{id}` joins a customer with its accounts | 3 seeded customers (NEW, REGULAR, VIP) | account-service |
| **product-service** | CRUD on products, bulk lookup `POST /ids` | 10 seeded products (prices 800–3500) | – |
| **order-service** | Prices an order, applies discounts, chooses an account, accepts the order and withdraws the money | orders created at runtime | product, customer, account |
| **Consul** | Service registry, health checking, KV configuration store, Web UI, ACL security | catalog, KV, ACLs (persisted) | health-checks every service |
| **consul-init** | One-shot job that creates ACL policies and tokens | – | Consul API |

**Storage:** every business service keeps its data in a Java `ArrayList` (in memory).
Data is reset to the seed values whenever a service restarts. This is by design of the demo.

### 3.1 Order business logic (order-service)

- **Discount:** REGULAR −5 %, VIP −10 %, NEW 0 %, plus **1 % per previous order** of the same customer.
- **Account choice:** the first account of the customer whose balance is greater than the
  discounted price → status `ACCEPTED`; if none → `REJECTED`.
- **Accept** (`PUT /order/{id}`) → `PUT /withdraw/{accountId}/{price}` on account-service → status `DONE`.

---

## 4. Communication

### 4.1 Client → gateway → service (synchronous)

The gateway (`gateway-service/src/main/resources/application.yml`) defines 4 routes:

| Route ID | Predicate | Filter | Target |
|---|---|---|---|
| account-service | `Path=/account/**` | `RewritePath=/account/(?<path>.*), /${path}` | `lb://account-service` |
| customer-service | `Path=/customer/**` | `RewritePath=/customer/...` | `lb://customer-service` |
| order-service | `Path=/order/**` | `RewritePath=/order/...` | `lb://order-service` |
| product-service | `Path=/product/**` | `RewritePath=/product/...` | `lb://product-service` |

`lb://<name>` means "ask Spring Cloud LoadBalancer for an instance of `<name>`", and the
LoadBalancer gets the instance list from Consul. With several instances it balances
round-robin.

### 4.2 Service → service (synchronous, Feign)

Feign clients are declared as interfaces, for example `@FeignClient(name = "account-service")`.
The name is resolved via Consul at call time, so no URL is configured anywhere.

### 4.3 Sequence: creating and accepting an order

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant G as gateway-service
    participant K as Consul
    participant O as order-service
    participant P as product-service
    participant CU as customer-service
    participant A as account-service

    C->>G: POST /order/ {customerId, productIds}
    G->>K: instances of order-service? (cached)
    G->>O: POST /
    O->>P: POST /ids [productIds]
    P-->>O: products (prices)
    O->>CU: GET /withAccounts/{customerId}
    CU->>A: GET /customer/{customerId}
    A-->>CU: accounts
    CU-->>O: customer + accounts
    O->>O: discount + choose account with enough balance
    O-->>G: order (ACCEPTED / REJECTED)
    G-->>C: 200 order

    C->>G: PUT /order/{id}
    G->>O: PUT /{id}
    O->>A: PUT /withdraw/{accountId}/{price}
    A-->>O: updated account
    O-->>G: order (DONE)
    G-->>C: 200 order
```

### 4.4 Service discovery and health checking

```mermaid
sequenceDiagram
    participant S as Spring service (e.g. product-service)
    participant K as Consul
    participant X as Any caller (gateway / Feign)
    S->>K: PUT /v1/agent/service/register<br/>{name, address = container IP, port 8080,<br/>check: HTTP /actuator/health every 10s} (app token)
    loop every 10 s
        K->>S: GET http://172.19.0.x:8080/actuator/health
        S-->>K: 200 UP → passing
    end
    X->>K: GET /v1/health/service/product-service (app token)
    K-->>X: [172.19.0.x:8080]
    X->>S: HTTP request
    Note over S,K: on shutdown (docker stop) the service deregisters itself
```

Because a container's hostname is a random ID that Consul cannot resolve,
the services register with their **IP address** (`SPRING_CLOUD_CONSUL_DISCOVERY_PREFERIPADDRESS=true`).

### 4.5 Configuration management (Consul KV)

Each service imports configuration with `spring.config.import=optional:consul:consul:8500`
(set by Docker via `SPRING_CONFIG_IMPORT`). Spring Cloud Consul Config reads, in increasing priority:

1. `config/application/`: shared by all services
2. `config/<spring.application.name>/`: service-specific

Each **key is a property name** (e.g. `config/product-service/management.endpoint.health.show-details = always`).
`optional:` means a service still starts when no keys exist (the default state).
Services **watch** these folders and publish a refresh event when a key changes, so
`@RefreshScope` beans and rebindable properties update live; others need a restart.

The `application.yml` files still say `localhost:8500` for running outside Docker;
inside Docker the environment variables override them (Spring Boot relaxed binding:
`SPRING_CLOUD_CONSUL_HOST` → `spring.cloud.consul.host`).

---

## 5. Dockerized architecture

### 5.1 Containers

```mermaid
flowchart TB
    subgraph host["Host machine"]
        p8080(["localhost:8080"])
        p8500(["localhost:8500"])
        subgraph net["bridge network: sample-spring-cloud-consul_consul-net"]
            consul["consul<br/>hashicorp/consul:1.22.7<br/>:8500"]
            init["consul-init<br/>(one-shot, exits 0)"]
            gw["gateway-service<br/>:8080"]
            acc["account-service<br/>:8080"]
            cus["customer-service<br/>:8080"]
            prd["product-service<br/>:8080"]
            ord["order-service<br/>:8080"]
        end
        v1[("volume<br/>consul-data")]
        v2[("volume<br/>app-logs")]
    end
    p8080 --> gw
    p8500 --> consul
    consul --- v1
    acc & prd & ord & cus & gw --- v2
    init -. "creates ACL tokens" .-> consul
```

| Container | Image | Built from | Internal port | Host port | Memory limit | Restart |
|---|---|---|---|---|---|---|
| consul | `hashicorp/consul:1.22.7` | official image | 8500 (+8300-8302, 8600) | 8500 | – | unless-stopped |
| consul-init | `hashicorp/consul:1.22.7` | official image | – | – | – | no (one-shot) |
| account-service | `sample-spring-cloud-consul/account-service:1.2` | `Dockerfile`, `MODULE=account-service` | 8080 | – | 512 MB | unless-stopped |
| customer-service | `.../customer-service:1.2` | `MODULE=customer-service` | 8080 | – | 512 MB | unless-stopped |
| product-service | `.../product-service:1.2` | `MODULE=product-service` | 8080 | – | 512 MB | unless-stopped |
| order-service | `.../order-service:1.2` | `MODULE=order-service` | 8080 | – | 512 MB | unless-stopped |
| gateway-service | `.../gateway-service:1.2` | `MODULE=gateway-service` | 8080 | 8080 | 512 MB | unless-stopped |

Measured memory usage: ~210–240 MB per Spring service, ~100 MB for Consul.

### 5.2 Image build (shared multi-stage Dockerfile)

```mermaid
flowchart LR
    src["repo: pom.xml + module POMs<br/>+ MODULE/src"] --> b
    subgraph b["Stage 1: build<br/>maven:3.10.2-eclipse-temurin-21-noble"]
        mvn["mvn -pl MODULE -am package -DskipTests<br/>(~/.m2 in BuildKit cache mount)"]
    end
    b -- "app.jar only" --> r
    subgraph r["Stage 2: runtime<br/>eclipse-temurin:21-jre-noble"]
        run["user spring (uid 999)<br/>java -jar app.jar<br/>-XX:MaxRAMPercentage=75"]
    end
```

- One Dockerfile serves all 5 modules (they are built identically from the same parent POM).
- Only the selected module's `src` is copied, so changing one service does not rebuild the others.
- The runtime image contains no JDK, Maven or source code, and runs as a non-root user.
- The heap is sized from the container limit: 75 % of 512 MB ≈ 384 MB.

### 5.3 Network

A single user-defined **bridge** network, `consul-net`. Docker's embedded DNS resolves
service names (`consul` → 172.19.0.2). Spring services find **each other** through Consul
(by registered IP), and find **Consul** through Docker DNS.

Only two ports are published to the host: the gateway (application entry point) and Consul
(management UI). The business services are reachable only inside the network, so clients
must go through the gateway.

### 5.4 Volumes

| Volume | Used by | Content |
|---|---|---|
| `consul-data` | consul | Raft data: KV store, catalog, ACL policies/tokens, persisted agent token |
| `app-logs` | all Spring services (`/app/logs`) | `account.log`, `order.log`, `product.log` |

Bind mounts (read-only): `consul/config/server.hcl`, `consul/init/`.

### 5.5 Startup order and health checks

```mermaid
flowchart LR
    c["consul<br/>healthy = leader elected<br/>(GET /v1/status/leader)"]
    i["consul-init<br/>completed successfully<br/>(ACL tokens exist)"]
    s["account / customer /<br/>product / order-service<br/>healthy = GET /actuator/health 200"]
    g["gateway-service<br/>healthy = /actuator/health"]
    c -- service_healthy --> i
    c -- service_healthy --> s
    i -- service_completed_successfully --> s
    s -- service_healthy --> g
```

| Service | Health check | Interval / retries / start period |
|---|---|---|
| consul | `curl /v1/status/leader` returns an address on `:8300` | 5 s / 20 / 5 s |
| Spring services | `curl -f http://localhost:8080/actuator/health` | 10 s / 10 / 40 s |

Why this order matters: a Spring Cloud Consul service **fails to start** if it cannot register
with Consul, and registration needs the app ACL token created by `consul-init`. The gateway
starts last so it never receives traffic for services that do not exist yet.

There are two separate kinds of health check:
- **Docker** health checks decide startup order and the `docker compose ps` status.
- **Consul** health checks (HTTP to each registered IP every 10 s) decide which instances
  are discoverable.

---

## 6. Security model (Consul ACL)

Consul runs with `acl.default_policy = "deny"`: anonymous requests see an empty catalog
and cannot read or write KV.

```mermaid
flowchart LR
    env[".env<br/>(git-ignored)"] --> mt & at & apt
    mt["CONSUL_MANAGEMENT_TOKEN<br/>policy: global-management"] --> ui["Operator in the Consul UI"]
    at["CONSUL_AGENT_TOKEN<br/>policy: agent"] --> ag["Consul agent<br/>(node registration)"]
    apt["CONSUL_APP_TOKEN<br/>policy: app-services"] --> apps["5 Spring services"]
```

| Policy | Rules |
|---|---|
| `global-management` (built-in) | everything |
| `agent` | `node_prefix "" write`, `service_prefix "" read` |
| `app-services` | `service "<each of the 5 names>" write`, `service_prefix "" read`, `node_prefix "" read`, `key_prefix "config/" read`, `agent_prefix "" read` |

So an application can register **only its own service name** and can only **read** configuration.
The management token is applied once as `initial_management` (ACL bootstrap) and then lives in
`consul-data`. `consul-init` is idempotent: it creates or updates policies and creates tokens
only if they do not exist.

---

## 7. Management UI

| Infrastructure service | UI | URL | Auth |
|---|---|---|---|
| Consul | Built-in Consul Web UI (`ui_config.enabled = true`) | http://localhost:8500/ui | ACL token login (management token) |

From the UI you can see services, instances (container IPs), health-check status and output,
edit KV configuration, and manage ACL tokens and policies.

No other management UIs are included because the project has no other infrastructure
(no database, broker or cache).

---

## 8. Changes made to the original project for Docker

These were found by testing the stack. Without them the system did not run correctly:

| File | Change | Reason |
|---|---|---|
| `order-service/pom.xml` | `spring-boot-restclient` no longer `test`-scoped | Spring Cloud Consul needs it at runtime; the `test` scope overrode the transitive dependency, so the jar failed with `ClassNotFoundException: HttpClientSettings` |
| `order-service/.../client/AccountClient.java` | `@PathVariable("accountId") Long id` | The parameter name did not match `{accountId}`, so Feign called `/withdraw//<amount>` (404 → order accept failed with 500) |
| `gateway-service/.../application.yml` | Routes moved to `spring.cloud.gateway.server.webflux.*` | Gateway 5.x renamed the prefix; the old properties were silently ignored (every route returned 404) |
| same | `discovery.locator.enabled: false` | After any Consul config refresh, the auto-generated locator routes lost their `Path` predicates and matched every request (all routes → 404). It also exposed `lb://consul` through the gateway |
| same | `spring.cloud.consul.config.watch.wait-time: 5` | The gateway's Reactor Netty HTTP client has a 10 s read timeout, shorter than Consul's default 55 s long poll, which caused repeated `ReadTimeoutException` |

Outside Docker the services still default to `localhost:8500` and port 8080, as before.

---

## 9. Known limitations

- **In-memory data**: restarting a service resets its data. A database would be needed for real persistence.
- **Single Consul server**: fine for development, not highly available. The README's zone
  affinity / Consul cluster scenario (profiles `zone1`/`zone2`) is not part of the Compose setup.
- **Single instance per service**: the Consul service ID equals the service name, so scaling
  (`--scale`) would make instances overwrite each other's registration.
- **Logstash appender** in order/product services points to a non-existent server (harmless warnings).
- `gateway-service/src/main/resources/bootstrap.yml` is not loaded by Spring Boot 4 (no bootstrap starter) and has no effect.
- The `REJECTED` order path cannot be triggered with the seed data (no order can exceed a 50000 balance).
