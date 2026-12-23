# Architecture

This document describes the **actual** architecture of this repository and how it runs
under Docker Compose. Setup and commands are in [installation.md](installation.md); the API
gateway is explained in detail in [gateway.md](gateway.md); the monitoring stack (Prometheus,
Loki, Grafana, Alloy, exporters) in [supervision.md](supervision.md); the event-driven part
(RabbitMQ, order-event-consumer, MongoDB) in [broker.md](broker.md).

---

## 1. Overview

`sample-spring-cloud-consul` is a demo **microservices system** built with Spring Boot and
Spring Cloud. It uses **HashiCorp Consul** for two jobs:

- **Service discovery**: every service registers itself in Consul and finds the others there,
  so no service has a hard-coded address.
- **Distributed configuration**: services read Spring properties from Consul's Key/Value store.

Four business services (accounts, customers, products, orders) sit behind a
**Spring Cloud Gateway** that is the single entry point for clients. Each business service owns
its data in its **own PostgreSQL database** (database-per-service).

Every order creation also produces `order.created` **events**: order-service publishes them to
**RabbitMQ**, and a dedicated **order-event-consumer** stores them in **MongoDB**. This
event-driven part is summarised in §13 and described in [broker.md](broker.md).

A **supervision stack** (Prometheus, Loki, Grafana, Grafana Alloy, cAdvisor, Node Exporter and one
postgres_exporter per database) runs in the same Compose project. It is summarised in §12 and
described in [supervision.md](supervision.md); it is left out of the diagrams below for readability.

```mermaid
flowchart LR
    client([Client<br/>browser / curl])
    subgraph docker["Docker Compose project"]
        fe[frontend<br/>Angular + Nginx :4200]
        gw[gateway-service<br/>Spring Cloud Gateway]
        acc[account-service]
        cus[customer-service]
        prd[product-service]
        ord[order-service]
        consul[(Consul<br/>discovery + KV + UI)]
        accdb[(account-db<br/>PostgreSQL)]
        cusdb[(customer-db<br/>PostgreSQL)]
        prddb[(product-db<br/>PostgreSQL)]
        orddb[(order-db<br/>PostgreSQL)]
        rmq{{RabbitMQ<br/>exchange orders}}
        oec[order-event-consumer]
        mdb[(order-events-db<br/>MongoDB)]
    end
    client -- "HTTP :8080 (API)" --> gw
    client -- "HTTP :4200 (web UI)" --> fe
    fe -- "/api/* proxy" --> gw
    gw -- "/account/**" --> acc
    gw -- "/customer/**" --> cus
    gw -- "/product/**" --> prd
    gw -- "/order/**" --> ord
    cus -- Feign --> acc
    ord -- Feign --> prd
    ord -- Feign --> cus
    ord -- Feign --> acc
    acc -- JDBC --> accdb
    cus -- JDBC --> cusdb
    prd -- JDBC --> prddb
    ord -- JDBC --> orddb
    ord -- "order.created (AMQP)" --> rmq
    rmq -- "queue order.created" --> oec
    oec -- insert --> mdb
    gw & acc & cus & prd & ord & oec -. "register, discover,<br/>read config" .-> consul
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
| Database | PostgreSQL (`postgres:18.7-alpine`), one instance per service | 18.7 |
| Data access | Spring Data JPA + Hibernate ORM (`spring-boot-starter-data-jpa`) | 4.2.0 / 7.4.15 |
| Schema migrations | Flyway (`spring-boot-starter-flyway`, `flyway-database-postgresql`) | 12.11.0 |
| Connection pool / driver | HikariCP / PostgreSQL JDBC driver | 7.1.0 / 42.7.14 |
| Observability | Spring Boot Actuator (health includes the database; `prometheus` endpoint on the 4 data services), Micrometer Prometheus registry, Micrometer tracing bridge (OpenTelemetry, no exporter configured) | – |
| Supervision | Prometheus, Loki, Grafana, Grafana Alloy, cAdvisor, Node Exporter, postgres_exporter, json_exporter, docker-socket-proxy ([supervision.md](supervision.md) §3) | 3.16.0, 3.7.11, 13.3.2, 1.22.0, 0.61.1, 1.13.1, 0.21.1, 0.8.0, 0.5.0 |
| Logging | Logback (console + file; Logstash TCP appender in order/product, no Logstash server) | – |
| Build | Maven multi-module (parent `pom.xml` + 5 modules) | 3.10 in the build image |
| Tests | JUnit 5, Testcontainers (Consul, PostgreSQL), Hoverfly | Testcontainers 2.0.5 |
| Containers | Docker, Docker Compose | Engine 29.x, Compose v2.20+ |

**Not used:** no message broker (Kafka/RabbitMQ), no cache (Redis). All communication between
services is **synchronous HTTP/JSON**; there is no asynchronous or event-driven communication.

---

## 3. Components and responsibilities

| Service | Responsibility | Owns (database → tables) | Calls |
|---|---|---|---|
| **gateway-service** | Single entry point; routes by path prefix, strips the prefix, load-balances via Consul | – (stateless) | all 4 services |
| **account-service** | CRUD on bank accounts, withdrawals (`PUT /withdraw/{id}/{amount}`), lookup by customer | `account_db` → `account` | – |
| **customer-service** | CRUD on customers; `GET /withAccounts/{id}` joins a customer with its accounts | `customer_db` → `customer` | account-service |
| **product-service** | CRUD on products, bulk lookup `POST /ids` | `product_db` → `product` | – |
| **order-service** | Prices an order, applies discounts, chooses an account, accepts the order and withdraws the money; publishes one `order.created` event per product to RabbitMQ | `order_db` → `orders`, `order_product` | product, customer, account; RabbitMQ |
| **Consul** | Service registry, health checking, KV configuration store, Web UI, ACL security | catalog, KV, ACLs (persisted) | health-checks every service |
| **consul-init** | One-shot job that creates ACL policies and tokens | – | Consul API |
| **account-db / customer-db / product-db / order-db** | PostgreSQL server for exactly one service | its service's database | – |
| **rabbitmq** (+ one-shot **rabbitmq-init**) | Message broker: exchange `orders`, quorum queues `order.created` and `order.created.dlq`; management UI; Prometheus endpoint. rabbitmq-init imports the topology and creates the application users | persistent messages, users, topology | – |
| **order-event-consumer** | Consumes `order.created` (manual ack, retries, dead-lettering) and stores each event once in MongoDB; no business API | `order_events` → `order_events` (MongoDB) | – |
| **order-events-db** (+ **order-events-db-exporter**) | MongoDB 8.0 event store, owned by order-event-consumer | `order_events` database | – |
| **Supervision** (13 containers + 4 one-shot jobs) | Metrics, logs, dashboards, alerting rules; see §12 and [supervision.md](supervision.md) | metrics, logs, Grafana data (own volumes) | scrapes / reads every component |

Demo data (9 accounts with balance 50000, 3 customers NEW/REGULAR/VIP, 10 products priced
800–3500) is inserted by a Flyway migration on the **first** start of each database; orders start
empty. After that, all data persists in the database volumes.

### 3.1 Order business logic (order-service)

- **Price:** sum of the product prices, **each occurrence counted** (`[1,1]` = product 1 twice).
  Unknown product or customer → `422`, nothing stored.
- **Discount** (`DiscountPolicy`, whole percent, integer arithmetic, rounded down): REGULAR −5 %,
  VIP −10 %, NEW 0 %, plus **1 % per previously completed (`DONE`) order** of the same customer, at
  most `order.discount.max-loyalty-percent` (default 10) — so at most −20 %.
- **Account choice:** the first account (lowest id) of the customer whose balance is **at least** the
  discounted price → status `ACCEPTED`; if none → `REJECTED` (no account, price 0). Client-sent
  `id`, `status`, `price` and `accountId` are ignored.
- **Accept** (`PUT /order/{id}`), only for an `ACCEPTED` order (otherwise `409`): atomic
  `ACCEPTED → PROCESSING`, then `PUT /withdraw/{accountId}/{price}` on account-service, then `DONE`.
  If account-service refuses (not enough funds, account deleted → `409`) or cannot be reached
  (`503`), the order goes back to `ACCEPTED` and can be retried. If the outcome is unknown (read
  timeout after sending), it stays `PROCESSING` and is logged for an operator (docs/testing.md §4).
- **Read** (`GET /order/{id}`).
- Every error is an RFC 9457 problem (`application/problem+json`); status codes: docs/testing.md §3.

---

## 4. Data architecture: database per service

### 4.1 Ownership and isolation

Each business service is the **only** owner of its data. Other services get that data only
through the owner's REST API, never from its database. This isolation is enforced at four levels:

| Level | How |
|---|---|
| Server | 4 separate PostgreSQL containers (not 4 schemas in one server) |
| Network | each database is on its own `internal` Docker network shared only with its service; other containers cannot resolve its name or reach its IP |
| Credentials | separate user and password per database (`<service>_user`, `<SERVICE>_DB_PASSWORD`); the other users do not exist on that server |
| Schema | each service manages its own tables with its own Flyway migrations |

```mermaid
flowchart TB
    subgraph cn["consul-net"]
        acc[account-service]
        cus[customer-service]
        prd[product-service]
        ord[order-service]
    end
    subgraph an["account-db-net (internal)"]
        accdb[("account-db<br/>account_db<br/>user account_user")]
    end
    subgraph cun["customer-db-net (internal)"]
        cusdb[("customer-db<br/>customer_db<br/>user customer_user")]
    end
    subgraph pn["product-db-net (internal)"]
        prddb[("product-db<br/>product_db<br/>user product_user")]
    end
    subgraph on["order-db-net (internal)"]
        orddb[("order-db<br/>order_db<br/>user order_user")]
    end
    acc --> accdb
    cus --> cusdb
    prd --> prddb
    ord --> orddb
    ord -. "REST only (Feign)" .-> acc & cus & prd
    cus -. "REST only (Feign)" .-> acc
```

### 4.2 Schemas and cross-service references

```mermaid
erDiagram
    ACCOUNT {
        bigint id PK "identity"
        varchar number
        integer balance
        bigint customer_id "customer in customer-service"
    }
    CUSTOMER {
        bigint id PK "identity"
        varchar name
        varchar type "NEW, REGULAR, VIP"
    }
    PRODUCT {
        bigint id PK "identity"
        varchar name
        integer price
    }
    ORDERS {
        bigint id PK "identity"
        varchar status "NEW ... DONE, REJECTED"
        integer price
        bigint customer_id "customer in customer-service"
        bigint account_id "account in account-service"
    }
    ORDER_PRODUCT {
        bigint order_id PK, FK
        integer position PK
        bigint product_id "product in product-service"
    }
    ORDERS ||--o{ ORDER_PRODUCT : "contains"
```

The only real foreign key is `order_product.order_id → orders.id`, because both tables are in
`order_db`. Columns that point to **another service's** data (`account.customer_id`,
`orders.customer_id`, `orders.account_id`, `order_product.product_id`) are plain ids stored by
value, with **no foreign keys**: the referenced rows live in another database, so referential
integrity across services is the application's job (it reads them through the owner's API).

- The table is named `orders` because `order` is a reserved SQL word.
- `Order.productIds` (a `List<Long>`) is mapped with `@ElementCollection` to `order_product`;
  `position` keeps the list order and allows the same product twice.
- `Customer.accounts` is `@Transient`: accounts belong to account-service and are fetched over HTTP.
- Enums are stored as text (`@Enumerated(STRING)`) with a `CHECK` constraint.
- Ids are generated by PostgreSQL (`GENERATED BY DEFAULT AS IDENTITY`). A client-supplied id in a
  `POST` is ignored, so create always creates.

### 4.3 Data access layer

| Concern | Implementation |
|---|---|
| Entities | `model/*.java` annotated with JPA (`@Entity`, `@Id`, …); same JSON shape as before |
| Repositories | Spring Data interfaces `AccountRepository`, `CustomerRepository`, `ProductRepository`, `OrderRepository extends JpaRepository<…, Long>`, plus derived queries `findByCustomerId`, `countByCustomerId` |
| Schema | Flyway, `src/main/resources/db/migration/V1__create_*.sql` (tables), `V2__insert_initial_*.sql` (demo data); Hibernate only **validates** (`ddl-auto: validate`) |
| Connection pool | HikariCP per service: max 10 connections, min 2 idle, 10 s connection timeout, pool name `<service>-db-pool` |
| Transactions | Spring Data default (one transaction per repository call); the withdrawal runs in one `@Transactional` method with a row lock (§4.4) |
| Open session in view | disabled (`spring.jpa.open-in-view: false`); `order_product` is loaded eagerly so the JSON response never needs a lazy load |
| Health | Spring Boot's `db` health indicator: if the database is down, `/actuator/health` is `DOWN`, so Docker and Consul see the service as unhealthy |

### 4.4 Consistency of withdrawals

`PUT /withdraw/{id}/{amount}` reads the balance, checks it and writes it back. With a shared,
persistent database two concurrent withdrawals could both read the same balance and one
update would be lost. The method is `@Transactional` and reads the account with
`SELECT … FOR UPDATE` (`AccountRepository.findByIdForUpdate`, `PESSIMISTIC_WRITE`), so concurrent
withdrawals on the same account are serialised. Tested: 20 parallel withdrawals of 100 → balance
reduced by exactly 2000.

### 4.5 Configuration

`application.yml` of each data service contains only **non-secret local defaults**:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5433/account_db   # 5433 account, 5434 customer, 5435 product, 5436 order
    username: account_user
    # no password in the repository
```

Docker Compose overrides them with environment variables (Spring Boot relaxed binding):

| Variable | Value in Compose |
|---|---|
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://account-db:5432/account_db` (Docker DNS name, never `localhost`) |
| `SPRING_DATASOURCE_USERNAME` | `account_user` |
| `SPRING_DATASOURCE_PASSWORD` | `${ACCOUNT_DB_PASSWORD}` from the git-ignored `.env` |

The same `.env` value is given to the PostgreSQL container as `POSTGRES_PASSWORD`, which creates the
user on first start.

---

## 5. Communication

### 5.1 Client → gateway → service (synchronous)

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

### 5.2 Service → service (synchronous, Feign)

Feign clients are declared as interfaces, for example `@FeignClient(name = "account-service")`.
The name is resolved via Consul at call time, so no URL is configured anywhere.

### 5.3 Sequence: creating and accepting an order

```mermaid
sequenceDiagram
    autonumber
    actor C as Client
    participant G as gateway-service
    participant O as order-service
    participant OD as order_db
    participant P as product-service
    participant CU as customer-service
    participant A as account-service
    participant AD as account_db

    C->>G: POST /order/ {customerId, productIds}
    G->>O: POST /
    O->>P: POST /ids [productIds]
    P-->>O: products (prices from product_db)
    O->>CU: GET /withAccounts/{customerId}
    CU->>A: GET /customer/{customerId}
    A->>AD: SELECT … WHERE customer_id = ?
    A-->>CU: accounts
    CU-->>O: customer (from customer_db) + accounts
    O->>OD: SELECT count(*) FROM orders WHERE customer_id = ?
    O->>O: discount + choose account with enough balance
    O->>OD: INSERT orders, order_product
    O-->>G: order (ACCEPTED / REJECTED)
    G-->>C: 200 order

    C->>G: PUT /order/{id}
    G->>O: PUT /{id}
    O->>OD: SELECT order
    O->>A: PUT /withdraw/{accountId}/{price}
    A->>AD: SELECT … FOR UPDATE, UPDATE balance, COMMIT
    A-->>O: updated account
    O->>OD: UPDATE orders SET status = 'DONE'
    O-->>G: order (DONE)
    G-->>C: 200 order
```

Each arrow into a database is a **local** transaction of one service. There is no distributed
transaction across services (see §11).

### 5.4 Service discovery and health checking

```mermaid
sequenceDiagram
    participant S as Spring service (e.g. product-service)
    participant K as Consul
    participant X as Any caller (gateway / Feign)
    S->>K: PUT /v1/agent/service/register<br/>{name, address = "product-service", port 8080,<br/>check: HTTP /actuator/health every 10s} (app token)
    loop every 10 s
        K->>S: GET http://product-service:8080/actuator/health
        S-->>K: 200 UP (incl. database) → passing
    end
    X->>K: GET /v1/health/service/product-service (app token)
    K-->>X: [product-service:8080]
    X->>S: HTTP request (Docker DNS → IP on consul-net)
    Note over S,K: on shutdown (docker stop) the service deregisters itself
```

Each service registers its **Compose service name** as its address
(`SPRING_CLOUD_CONSUL_DISCOVERY_HOSTNAME`), and Docker DNS resolves it. An IP address would be
ambiguous: the data services are on two networks (`consul-net` and their database network), and
an automatically chosen IP can belong to the database network, which the gateway and Consul
cannot reach (this happened during testing: all gateway calls timed out).

### 5.5 Configuration management (Consul KV)

Each service imports configuration with `spring.config.import=optional:consul:consul:8500`
(set by Docker via `SPRING_CONFIG_IMPORT`). Spring Cloud Consul Config reads, in increasing priority:

1. `config/application/`: shared by all services
2. `config/<spring.application.name>/`: service-specific

Each **key is a property name** (e.g. `config/product-service/management.endpoint.health.show-details = always`).
`optional:` means a service still starts when no keys exist (the default state).
Services **watch** these folders and publish a refresh event when a key changes, so
`@RefreshScope` beans and rebindable properties update live; others need a restart.

The `application.yml` files still say `localhost:8500` (Consul) and `localhost:543x` (databases)
for running outside Docker; inside Docker the environment variables override them (Spring Boot
relaxed binding: `SPRING_CLOUD_CONSUL_HOST` → `spring.cloud.consul.host`).
Database credentials are deliberately **not** stored in Consul KV (it holds no secrets).

---

## 6. Dockerized architecture

### 6.1 Containers

```mermaid
flowchart TB
    subgraph host["Host machine"]
        p8080(["localhost:8080"])
        p8500(["localhost:8500"])
        subgraph net["bridge network: consul-net"]
            consul["consul<br/>hashicorp/consul:1.22.7<br/>:8500"]
            init["consul-init<br/>(one-shot, exits 0)"]
            gw["gateway-service<br/>:8080"]
            acc["account-service<br/>:8080"]
            cus["customer-service<br/>:8080"]
            prd["product-service<br/>:8080"]
            ord["order-service<br/>:8080"]
        end
        accdb["account-db :5432"]
        cusdb["customer-db :5432"]
        prddb["product-db :5432"]
        orddb["order-db :5432"]
        v1[("consul-data")]
        v2[("app-logs")]
        va[("account-db-data")]
        vc[("customer-db-data")]
        vp[("product-db-data")]
        vo[("order-db-data")]
    end
    p8080 --> gw
    p8500 --> consul
    consul --- v1
    acc & prd & ord & cus & gw --- v2
    init -. "creates ACL tokens" .-> consul
    acc -- "account-db-net" --> accdb --- va
    cus -- "customer-db-net" --> cusdb --- vc
    prd -- "product-db-net" --> prddb --- vp
    ord -- "order-db-net" --> orddb --- vo
```

| Container | Image | Built from | Internal port | Host port | Memory limit | Restart |
|---|---|---|---|---|---|---|
| consul | `hashicorp/consul:1.22.7` | official image | 8500 (+8300-8302, 8600) | 8500 | – | unless-stopped |
| consul-init | `hashicorp/consul:1.22.7` | official image | – | – | – | no (one-shot) |
| account-db / customer-db / product-db / order-db | `postgres:18.7-alpine` | official image | 5432 | – | 256 MB each | unless-stopped |
| account-service | `sample-spring-cloud-consul/account-service:1.2` | `Dockerfile`, `MODULE=account-service` | 8080 | – | 512 MB | unless-stopped |
| customer-service | `.../customer-service:1.2` | `MODULE=customer-service` | 8080 | – | 512 MB | unless-stopped |
| product-service | `.../product-service:1.2` | `MODULE=product-service` | 8080 | – | 512 MB | unless-stopped |
| order-service | `.../order-service:1.2` | `MODULE=order-service` | 8080 | – | 512 MB | unless-stopped |
| gateway-service | `.../gateway-service:1.2` | `MODULE=gateway-service` | 8080 | 8080 | 512 MB | unless-stopped |
| frontend | `sample-spring-cloud-consul/frontend:1.0` | `frontend/Dockerfile` (Node build → Nginx) | 8080 | 4200 | 64 MB | unless-stopped |
| order-event-consumer | `.../order-event-consumer:1.2` | `MODULE=order-event-consumer` | 8080 (actuator only) | – | 512 MB | unless-stopped |
| rabbitmq | `rabbitmq:4.4.1-management` | official image | 5672, 15672, 15692 | 15672; 127.0.0.1:15692, 127.0.0.1:5672 | 512 MB | unless-stopped |
| rabbitmq-init | `curlimages/curl:8.24.0` | official image | – | – | 32 MB | no (one-shot) |
| order-events-db | `mongo:8.0.40` | official image | 27017 | – | 512 MB | unless-stopped |
| order-events-db-exporter | `percona/mongodb_exporter:0.55.0` | official image | 9216 | – | 64 MB | unless-stopped |

Measured memory usage: 315–360 MB per data service (JPA/Hibernate included), ~240 MB for the
gateway, ~40 MB per PostgreSQL container, ~50 MB for Consul. The supervision containers
(listed in [supervision.md](supervision.md) §3) add about 1 GB.

### 6.2 Image build (shared multi-stage Dockerfile)

```mermaid
flowchart LR
    src["repo: pom.xml + module POMs<br/>+ MODULE/src (incl. db/migration)"] --> b
    subgraph b["Stage 1: build<br/>maven:3.10.2-eclipse-temurin-21-noble"]
        mvn["mvn -pl MODULE -am package -DskipTests<br/>(~/.m2 in BuildKit cache mount)"]
    end
    b -- "app.jar only" --> r
    subgraph r["Stage 2: runtime<br/>eclipse-temurin:21-jre-noble"]
        run["user spring (uid 999)<br/>java -jar app.jar<br/>-XX:MaxRAMPercentage=75"]
    end
```

- One Dockerfile serves all 6 modules (they are built identically from the same parent POM).
- Only the selected module's `src` is copied, so changing one service does not rebuild the others.
- The Flyway migrations are resources inside the jar: the image carries its own schema.
- The runtime image contains no JDK, Maven or source code, and runs as a non-root user.
- The heap is sized from the container limit: 75 % of 512 MB ≈ 384 MB.

### 6.3 Networks

| Network | Type | Members |
|---|---|---|
| `consul-net` | bridge | consul, consul-init, gateway and the 4 business services, prometheus |
| `frontend-net` | bridge | frontend (Nginx) and gateway-service only |
| `account-db-net`, `customer-db-net`, `product-db-net`, `order-db-net` | bridge, `internal: true` | one service + its database (+ that database's exporter and monitoring-init job) |
| `monitoring-net` | bridge | consul and the supervision containers ([supervision.md](supervision.md) §13) |
| `docker-api-net` | bridge, `internal: true` | docker-socket-proxy, alloy, docker-state-exporter |
| `broker-net` | bridge | rabbitmq, rabbitmq-init, order-service, order-event-consumer |
| `order-events-db-net` | bridge, `internal: true` | order-events-db, order-event-consumer, order-events-db-exporter |

rabbitmq is also on `monitoring-net` (Consul checks, Prometheus); order-event-consumer is also on
`consul-net`. See [broker.md](broker.md) §2.

Docker's embedded DNS resolves service names, but only between containers that share a network.
Spring services find **each other** through Consul (by registered service name), find **Consul**
and **their database** through Docker DNS. The `internal` database networks have no route to the
outside world, and Docker refuses to publish ports of containers that are only on internal networks.

Published ports: the web frontend (4200), the gateway (application entry point, 8080), Consul (management UI, 8500; DNS on
`127.0.0.1:8600`), Grafana (3000, login required), the RabbitMQ management UI (15672, login
required), and on `127.0.0.1` only Prometheus (9090), RabbitMQ metrics (15692) and AMQP (5672);
Node Exporter uses the host network (port 9100). The business services and databases are reachable only inside Docker.

### 6.4 Volumes

| Volume | Used by | Content |
|---|---|---|
| `account-db-data`, `customer-db-data`, `product-db-data`, `order-db-data` | one PostgreSQL container each (`/var/lib/postgresql`) | the service's database files |
| `consul-data` | consul | Raft data: KV store, catalog, ACL policies/tokens, persisted agent token |
| `app-logs` | all Spring services (`/app/logs`) | `account.log`, `order.log`, `product.log` |
| `prometheus-data`, `loki-data`, `grafana-data`, `alloy-data` | supervision | metrics, logs, Grafana database, log read positions |
| `rabbitmq-data` | rabbitmq (`/var/lib/rabbitmq`) | users, topology, persistent messages |
| `order-events-db-data` | order-events-db (`/data/db`) | MongoDB event store |

Named volumes survive `docker compose down` and are deleted only by `docker compose down -v`.
Bind mounts (read-only): `consul/config/server.hcl`, `consul/config/services-*.hcl`,
`consul/scripts/`, `consul/init/`, `monitoring/**`, `rabbitmq/**`, `mongodb/init/`.

### 6.5 Startup order and health checks

```mermaid
flowchart LR
    c["consul<br/>healthy = leader elected"]
    d["account / customer /<br/>product / order-db<br/>healthy = pg_isready"]
    i["consul-init<br/>completed successfully<br/>(ACL tokens exist)"]
    s["account / customer /<br/>product / order-service<br/>Flyway migrate, register,<br/>healthy = /actuator/health"]
    g["gateway-service<br/>healthy = /actuator/health"]
    c -- service_healthy --> i
    c -- service_healthy --> s
    d -- "service_healthy<br/>(own database only)" --> s
    i -- service_completed_successfully --> s
    s -- service_healthy --> g
```

| Service | Health check | Interval / retries / start period |
|---|---|---|
| consul | `curl /v1/status/leader` returns an address on `:8300` | 5 s / 20 / 5 s |
| PostgreSQL | `pg_isready -h 127.0.0.1 -U $POSTGRES_USER -d $POSTGRES_DB` | 5 s / 20 / 10 s |
| Spring services | `curl -f http://localhost:8080/actuator/health` (includes the database) | 10 s / 10 / 40 s |

Why this order matters:
- A Spring Cloud Consul service **fails to start** if it cannot register with Consul, and
  registration needs the app ACL token created by `consul-init`.
- A data service **fails to start** if Flyway cannot reach its database, so it waits for its own
  database to be healthy. The `pg_isready` check uses TCP (`-h 127.0.0.1`) because during the
  first-start initialisation PostgreSQL listens only on a Unix socket; the check therefore stays
  "not ready" until initialisation has finished.
- The gateway starts last so it never receives traffic for services that do not exist yet.

There are two separate kinds of health check:
- **Docker** health checks decide startup order and the `docker compose ps` status.
- **Consul** health checks (HTTP to each registered service every 10 s) show each instance as
  passing or critical in the Consul UI. Because `/actuator/health` includes the database, a service
  whose database is down turns **critical** within seconds. The gateway and the Feign clients
  still call critical instances, though: Spring Cloud Consul's `query-passing` option is not enabled,
  so discovery returns every registered instance, healthy or not (tested; see [gateway.md](gateway.md) §7.4).

---

## 7. Security model

### 7.1 Consul ACL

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
| `app-services` | `service "<each of the 6 names>" write`, `service_prefix "" read`, `node_prefix "" read`, `key_prefix "config/" read`, `agent_prefix "" read` |
| `registration` (token `CONSUL_REGISTRATION_TOKEN`) | `service "<4 databases + 7 supervision components + rabbitmq + order-events-db>" write`, `node_prefix "" read`; used by the agent for the services defined in `consul/config/services-*.hcl` |
| `dns` (token `CONSUL_DNS_TOKEN`) | `service_prefix "" read`, `node_prefix "" read`; the agent's `dns` token, so that DNS queries on port 8600 resolve services despite deny-by-default |
| `prometheus` (token `CONSUL_PROMETHEUS_TOKEN`) | `service_prefix "" read`, `node_prefix "" read`, `agent_prefix "" read` (service discovery and Consul metrics) |

So an application can register **only its own service name** and can only **read** configuration.
The management token is applied once as `initial_management` (ACL bootstrap) and then lives in
`consul-data`. `consul-init` is idempotent: it creates or updates policies and creates tokens
only if they do not exist.

### 7.2 Database credentials

- One random password per database, only in `.env` (git-ignored, `chmod 600`). Compose refuses to
  start if one is missing or empty.
- No password in source code, `application.yml`, Consul KV or the images.
- Databases are not published on the host; each is reachable only from its own service's network.
- Each service connects as the user created for its database (the database's owner, which Flyway
  needs to create tables). There is no shared or cross-database user.
- The supervision exporters use a separate read-only role `postgres_exporter` (`pg_monitor`, no
  access to business tables, 3 connections max), password `POSTGRES_EXPORTER_PASSWORD`.

---

## 8. Management UI

| Infrastructure service | UI | URL | Auth |
|---|---|---|---|
| Application | Angular web console ([frontend.md](frontend.md)) | http://localhost:4200 | none (like the API) |
| Consul | Built-in Consul Web UI (`ui_config.enabled = true`) | http://localhost:8500/ui | ACL token login (management token) |
| Grafana | dashboards and logs ([supervision.md](supervision.md) §10) | http://localhost:3000 | `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` |
| Prometheus | targets, alerts, PromQL | http://127.0.0.1:9090 | none (loopback only) |
| PostgreSQL | none included: `psql` inside each database container (`docker compose exec <service>-db psql …`) | – | local socket inside the container |

From the Consul UI you can see services, instances, health-check status and output, edit KV
configuration, and manage ACL tokens and policies.

No database UI container (such as pgAdmin) is included, to avoid an extra, always-running
container with access to all four databases, which would also break the network isolation.
For a desktop client, installation.md §5.3 shows how to publish one database on
`127.0.0.1` temporarily.

---

## 9. Changes made to the original project

### 9.1 For Docker

These were found by testing the stack. Without them the system did not run correctly:

| File | Change | Reason |
|---|---|---|
| `order-service/pom.xml` | `spring-boot-restclient` no longer `test`-scoped | Spring Cloud Consul needs it at runtime; the `test` scope overrode the transitive dependency, so the jar failed with `ClassNotFoundException: HttpClientSettings` |
| `order-service/.../client/AccountClient.java` | `@PathVariable("accountId") Long id` | The parameter name did not match `{accountId}`, so Feign called `/withdraw//<amount>` (404 → order accept failed with 500) |
| `gateway-service/.../application.yml` | Routes moved to `spring.cloud.gateway.server.webflux.*` | Gateway 5.x renamed the prefix; the old properties were silently ignored (every route returned 404) |
| same | `discovery.locator.enabled: false` | After any Consul config refresh, the auto-generated locator routes lost their `Path` predicates and matched every request (all routes → 404). It also exposed `lb://consul` through the gateway |
| same | `spring.cloud.consul.config.watch.wait-time: 5` | The gateway's Reactor Netty HTTP client has a 10 s read timeout, shorter than Consul's default 55 s long poll, which caused repeated `ReadTimeoutException` |

### 9.2 For PostgreSQL

| File(s) | Change |
|---|---|
| 4 × `pom.xml` (account, customer, product, order) | + `spring-boot-starter-data-jpa`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, `postgresql` (runtime); tests: + `testcontainers-postgresql`, `spring-boot-testcontainers` (product also `spring-boot-resttestclient`) |
| `model/Account`, `Customer`, `Product`, `Order` | JPA annotations (`@Entity`, identity ids, enum as text, `@Transient` accounts, `@ElementCollection` product ids); fields and JSON unchanged |
| `repository/*Repository` | in-memory `ArrayList` classes replaced by Spring Data `JpaRepository` interfaces |
| `*Application.java` | removed the beans that created the repositories and the in-memory seed data |
| `controller/*Controller` | calls the Spring Data methods (`save`, `findById(..).orElseThrow()`, `findAllById`, `deleteById`); `POST` clears a client-sent id; `PUT` checks the entity exists; withdrawal is `@Transactional` with a row lock |
| `src/main/resources/db/migration/*.sql` | new: schema (V1) and the former seed data (V2) |
| `src/main/resources/application.yml` | + datasource (local defaults, no password), HikariCP, `open-in-view: false`, `ddl-auto: validate` |
| `docker-compose.yml`, `.env.example` | + 4 PostgreSQL services, 4 internal networks, 4 volumes, 4 password variables; services depend on their database and register by service name |
| tests | + PostgreSQL Testcontainer in the existing account, customer and order tests; new `ProductControllerTests` (CRUD) |

Business rules and API contracts (paths, methods, JSON fields, discount and account logic) are
unchanged. Behaviour that changed only because data is now persistent and handled by a database:
- Data and generated ids survive restarts; ids are never reused after a delete.
- `DELETE /{id}` now deletes the entity with that id. (The in-memory version removed the list
  element at **index** `id`, i.e. usually a different entity, or failed.)
- `PUT` of an unknown id fails with 500 (before: also 500, `IndexOutOfBoundsException`).

### 9.3 For supervision

| File(s) | Change |
|---|---|
| `docker-compose.yml`, `.env.example` | + supervision services, `monitoring-net`, `docker-api-net`, 4 volumes, 1 secret, new variables; Spring services: `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE`, Consul tags/metadata (`SPRING_APPLICATION_JSON`), Docker label `monitoring.log-format`; Consul: on `monitoring-net`, node metadata `environment`, new config files |
| 4 × `pom.xml` (account, customer, product, order) | + `micrometer-registry-prometheus` (runtime) |
| `gateway-service/.../application.yml` | + route `block-actuator-prometheus` (404 for `/*/actuator/prometheus`) |
| `consul/config/server.hcl` | + `enable_local_script_checks`, Prometheus telemetry |
| `consul/init/init-acl.sh` + 2 new policy files | + `registration` and `prometheus` policies and tokens |
| `consul/config/services-*.hcl`, `consul/scripts/`, `monitoring/` | new |

Business code is unchanged. See [supervision.md](supervision.md) §17.

### 9.4 For the event-driven part (RabbitMQ, MongoDB)

| File(s) | Change |
|---|---|
| `order-service/pom.xml`, `application.yml` | + `spring-boot-starter-rabbitmq` (tests: `testcontainers-rabbitmq`); RabbitMQ connection (user `order-publisher`), publisher confirms, mandatory, `order-events.*`, rabbit health indicator disabled |
| `order-service/.../event/*` (new), `OrderController.java` | `OrderEventPublisher` called after the order is saved; never throws |
| `order-event-consumer/` (new module), `pom.xml` (parent), `Dockerfile` | consumer service; added to the reactor and to the shared Dockerfile |
| `docker-compose.yml`, `.env.example` | + rabbitmq, rabbitmq-init, order-events-db, order-events-db-exporter, order-event-consumer; `broker-net`, `order-events-db-net`; 2 volumes; Consul DNS port and `services-broker.hcl`; order-service on `broker-net` |
| `rabbitmq/`, `mongodb/init/` (new) | broker plugins/config/topology/init script; MongoDB users |
| `consul/config/services-broker.hcl`, `consul/scripts/check-mongodb.sh`, `consul/init/dns-policy.hcl` (new); `init-acl.sh`, `registration-policy.hcl`, `app-services-policy.hcl` | registrations, MongoDB check, DNS token, reload after the ACL setup |
| `monitoring/prometheus/rules/alerts.yml`, `monitoring/grafana/dashboards/rabbitmq-*.json` | + group `broker` (7 rules), 2 dashboards |

Details: [broker.md](broker.md) §15.

### 9.5 Backend audit (business logic, validation, errors)

Business-rule fixes (negative withdrawals, double payment, duplicate products, discount arithmetic
and cap, `>=` balance), RFC 9457 errors with correct status codes, validation, DB constraints
(`V2`/`V3` migrations), timeouts, new `GET /order/{id}`, and tests for every service. Full list,
reasons and contract changes: [testing.md](testing.md) §5.

---

## 10. Testing summary

| Area | Verified |
|---|---|
| Unit/integration tests | `mvn test`: 93 tests in 6 modules (order 51, account 14, customer 9, product 4, gateway 5, order-event-consumer 10) against real PostgreSQL, Consul, RabbitMQ and MongoDB (Testcontainers); details in [testing.md](testing.md) |
| End-to-end API | `scripts/e2e_api_test.py`: 99 checks through the gateway on the running stack, including RabbitMQ → MongoDB, and a dependency-failure scenario ([testing.md](testing.md)) |
| Schema | Flyway applied V1 + V2 on each database; `ddl-auto: validate` passed; restarts report "Schema is up to date" |
| CRUD | create / read / update / delete through the gateway for accounts, customers and products; orders created and accepted |
| Persistence | data unchanged after `docker compose down` + `up`, after restarting one database, and after deleting/recreating containers |
| Isolation | other containers cannot resolve or connect to a foreign database; foreign users do not exist; databases have no internet access and no host port |
| Inter-service calls | order flow through 4 services and 2 databases; discount counts persisted orders |
| Concurrency | 20 parallel withdrawals → exact balance |
| Failure | database stopped → service `DOWN`, automatic recovery after restart |
| Event-driven part | publisher and consumer tests (`mvn test`: order-service 7, order-event-consumer 10, with real RabbitMQ and MongoDB in Testcontainers); orders → events in MongoDB; consumer stopped → backlog processed on restart; RabbitMQ stopped → order still created, Consul checks critical then passing; MongoDB stopped → retries, DLQ, replay; idempotence; alerts and dashboards ([broker.md](broker.md) §10, [operations.md](operations.md)) |
| Supervision | 17 Consul checks passing, 16 Prometheus targets up (now 21 and 19 with the event-driven part), logs of 22 services in Loki with `service_name`, all dashboard queries return data, persistence after re-creation, failure detection (database stopped → Consul critical + `PostgresDown`), isolation and API non-regression ([supervision.md](supervision.md)) |
| Web frontend | 63 Vitest unit/component tests; 6 Playwright browser scenarios against the running stack (CRUD, withdrawal, order create / accept / second accept → 409 / rejection, desktop + mobile) and 2 outage scenarios (account-service stopped, gateway stopped) ([frontend.md](frontend.md) §6) |

---

## 11. Known limitations

- **No distributed transaction**: accepting an order withdraws money in account-service, then saves
  `DONE` in order-service. If the second step fails, the money is withdrawn but the order is not
  `DONE`. A saga/outbox pattern would be needed for that guarantee; it was out of scope.
- **Orders stuck in `PROCESSING`** need an operator: only when the withdrawal's outcome is unknown
  (account-service did not answer in 10 s after receiving the request); see docs/testing.md §4.
- **No optimistic locking** on the `PUT /` full updates (account, customer, product): the last
  writer wins. An account update locks the row, so it cannot interleave with a withdrawal.
- **Cross-service references are not checked on creation**: an account may name a customer id that
  does not exist (account-service calling customer-service would create a dependency cycle).
- **Single Consul server**: fine for development, not highly available. The README's zone
  affinity / Consul cluster scenario (profiles `zone1`/`zone2`) is not part of the Compose setup.
- **No health-aware routing**: the gateway and Feign clients also call instances that Consul marks
  critical (`spring.cloud.consul.discovery.query-passing` is not enabled), so a service whose database
  is down keeps receiving requests that fail slowly with 500. Enabling it was tested and works
  (gateway.md §7.4) but is not part of the configuration.
- **Security only at the gateway**: login (session or HTTP Basic), two roles and CSRF are checked
  by the gateway ([security.md](security.md)); the services themselves trust every request and
  rely on only the gateway being published. No TLS, rate limiting, identity provider or
  authentication between services.
- **Single instance per service**: the Consul service ID equals the service name, so scaling
  (`--scale`) would make instances overwrite each other's registration.
- **Single PostgreSQL instance per service**: no replication or automated backups (use `pg_dump`,
  installation.md §5.5).
- **Logstash appender** in order/product services points to a non-existent server (harmless
  warnings; in product-service's tests it also delays the test JVM's exit by 30 s).
- `gateway-service/src/main/resources/bootstrap.yml` is not loaded by Spring Boot 4 (no bootstrap starter) and has no effect.
- **Supervision**: no Alertmanager (alerts are only displayed); the gateway's own metrics are not
  scraped (its actuator would be public); logs of one-shot jobs may be missing from Loki; see
  [supervision.md](supervision.md) §5.6, §7.2 and §16.

---

## 12. Supervision (summary)

| Concern | Implementation |
|---|---|
| Metrics | Prometheus discovers every Consul service tagged `metrics`: 4 Spring services, 4 databases (through their postgres_exporter), cAdvisor, Node Exporter, docker-state-exporter, Loki, Alloy, Grafana, Prometheus; plus Consul's own metrics |
| Logs | Grafana Alloy reads every container's stdout/stderr through a read-only Docker API proxy and sends them to Loki with the labels `service_name`, `compose_service`, `compose_project`, `container_name`, `environment`, `host` |
| Visualisation | Grafana with provisioned data sources and 8 dashboards (Docker, Host, Logs, Databases, Consul, Service, RabbitMQ overview, RabbitMQ order events) |
| Registry | Consul also holds the 4 databases (script check: real SQL through the exporter), the supervision components (HTTP checks), RabbitMQ (TCP + HTTP checks) and MongoDB (script check through its exporter) |
| Alerting | 16 Prometheus rules, 7 of them for the broker (no notification channel) |

Details, procedures and troubleshooting: [supervision.md](supervision.md).

---

## 13. Event-driven part (summary)

| Concern | Implementation |
|---|---|
| Producer | order-service publishes one `order.created` event per product of each new order to exchange `orders` (topic), persistent, with publisher confirms; a broker failure is logged and counted, never fails the order |
| Broker | RabbitMQ 4.4.1: quorum queue `order.created`, dead-letter exchange `orders.dlx` → `order.created.dlq` (policy, delivery-limit 10); least-privilege users `order-publisher` / `order-consumer` |
| Consumer | order-event-consumer (Spring Boot): manual ack after the MongoDB write, retries with backoff, nack → DLQ, idempotent thanks to a unique index on `eventId` |
| Storage | MongoDB 8.0 `order-events-db`, database/collection `order_events`, on an internal network |
| Discovery | RabbitMQ and MongoDB registered in Consul from `consul/config/services-broker.hcl`; Consul DNS on `127.0.0.1:8600` |
| Monitoring | `rabbitmq_prometheus` (15692) and Percona mongodb_exporter discovered through Consul; dashboards *RabbitMQ - Overview (official)* and *RabbitMQ - Order events pipeline*; alert group `broker` |

Design, decisions and failure behaviour: [broker.md](broker.md). Commands: [operations.md](operations.md).
