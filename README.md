# 🛒 Microservices with Spring Cloud Consul

A demo **microservices system** built with **Spring Boot** and **Spring Cloud**, where
**HashiCorp Consul** handles service discovery and configuration.
It models a small shop: customers with bank accounts buy products, and each order is priced,
paid and recorded as an event.

The whole system (web frontend, services, databases, message broker and monitoring) starts with
a single `docker compose up`.

---

## ✨ Key Features

- 🖥️ **Web console (Angular)**: a dashboard plus customer, account, product and order management
  (create, pay, withdraw), served by Nginx and using the gateway's APIs.
- 🧭 **Service discovery & config with Consul**: services find each other by name and read
  their settings from Consul's Key/Value store (secured with ACL tokens).
- 🚪 **Single entry point**: a Spring Cloud Gateway routes `/account`, `/customer`,
  `/product` and `/order` requests to the right service, with load balancing.
- 🗄️ **Database per service**: each business service owns its own PostgreSQL database,
  with demo data loaded by Flyway on the first start.
- 💳 **Order workflow**: an order is priced with discounts (customer category + loyalty),
  paid from an account with enough balance, then accepted (`ACCEPTED` → `DONE`).
- 📨 **Event-driven pipeline**: every new order publishes `order.created` events to
  RabbitMQ; a dedicated consumer stores them in MongoDB (with retries and a dead-letter queue).
- 📊 **Monitoring**: Prometheus metrics, Loki logs and ready-made Grafana dashboards for
  every service, database and the broker.
- 🔍 **Database UI**: Compass Web to browse the MongoDB event store in the browser.

---

## 🏗️ Architecture

```mermaid
flowchart LR
    browser([Browser]) -->|HTTP :4200| fe[frontend<br/>Angular + Nginx]
    fe -->|/api/*| gw[API Gateway]
    client([API client]) -->|HTTP :8080| gw
    gw --> acc[account-service]
    gw --> cus[customer-service]
    gw --> prd[product-service]
    gw --> ord[order-service]
    cus -. Feign .-> acc
    ord -. Feign .-> acc & cus & prd
    acc --> accdb[(PostgreSQL)]
    cus --> cusdb[(PostgreSQL)]
    prd --> prddb[(PostgreSQL)]
    ord --> orddb[(PostgreSQL)]
    ord -->|order.created| rmq{{RabbitMQ}}
    rmq --> oec[order-event-consumer] --> mdb[(MongoDB)]
    consul[(Consul)] -. discovery + config .- gw & acc & cus & prd & ord & oec
```

| Component | Role |
|---|---|
| **frontend** | Angular web console served by Nginx; proxies `/api/*` to the gateway |
| **gateway-service** | Single entry point, routes requests to the services |
| **account-service** | Bank accounts and withdrawals |
| **customer-service** | Customers, with their accounts |
| **product-service** | Product catalog |
| **order-service** | Prices, pays and accepts orders; publishes events |
| **order-event-consumer** | Stores order events in MongoDB |
| **Consul** | Service registry, health checks, configuration |

Services call each other over HTTP with OpenFeign. The order events are the only
asynchronous part.

---

## 🧰 Technologies Used

| Area | Technologies |
|---|---|
| 🖥️ Frontend | Angular 22, TypeScript, Angular Material, Tailwind CSS, RxJS, Nginx, Vitest, Playwright |
| ☕ Backend | Java 21, Spring Boot 4, Spring Cloud (Gateway, OpenFeign, LoadBalancer, Consul) |
| 🗄️ Data | PostgreSQL, Spring Data JPA, Flyway, MongoDB |
| 📨 Messaging | RabbitMQ |
| 📊 Monitoring | Prometheus, Loki, Grafana, Grafana Alloy, cAdvisor, exporters |
| 🐳 Infrastructure | Docker, Docker Compose, Maven |

---

## 🚀 Getting Started

**Prerequisites:** Docker Engine and the Docker Compose v2 plugin. Java and Maven are not needed.

```bash
# 1. Create your configuration, then fill in the tokens and passwords
#    (copy-paste script in docs/installation.md §2.1)
cp .env.example .env

# 2. Build and start everything
docker compose up --build -d

# 3. Open the web console: http://localhost:4200
#    or call the API directly (HTTP Basic, user from .env; docs/security.md):
set -a; . ./.env; set +a
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/customer/withAccounts/1
curl -u "admin:$APP_ADMIN_PASSWORD" -X POST localhost:8080/order/ -H 'Content-Type: application/json' \
     -d '{"customerId":2,"productIds":[1,3]}'

# Stop (data is kept)
docker compose down
```

| 🌐 Interface | URL |
|---|---|
| **Web console (frontend)** | http://localhost:4200 |
| API Gateway | http://localhost:8080 |
| Consul UI | http://localhost:8500/ui |
| Grafana | http://localhost:3000 |
| RabbitMQ management | http://localhost:15672 |
| Compass Web (MongoDB) | http://localhost:8081 |

Logins for these UIs are in your `.env` file.

---

## 📚 Learn More

- 📘 [installation.md](docs/installation.md): setup, configuration and troubleshooting
- 🏗️ [architecture.md](docs/architecture.md): detailed architecture and diagrams
- 🖥️ [frontend.md](docs/frontend.md): the Angular web console (architecture, Docker, tests)
- 🚪 [gateway.md](docs/gateway.md): how the API gateway works
- 🔐 [security.md](docs/security.md): login, roles, CSRF and their limits
- 📨 [broker.md](docs/broker.md): the RabbitMQ → MongoDB event pipeline
- 🛡️ [resilience.md](docs/resilience.md): circuit breakers, retries, bulkheads and timeouts between services
- 📊 [supervision.md](docs/supervision.md): monitoring and dashboards
- 🛠️ [operations.md](docs/operations.md): runbook and useful commands
- 🧪 [testing.md](docs/testing.md): tests, API error contract, order lifecycle, backend audit
