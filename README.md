# 🛒 Microservices with Spring Cloud Consul

A demo **microservices system** built with **Spring Boot** and **Spring Cloud**, where
**HashiCorp Consul** handles service discovery and configuration.
It models a small shop: customers with bank accounts buy products, and each order is priced,
paid and recorded as an event.

The whole system (services, databases, message broker and monitoring) starts with a single
`docker compose up`.

---

## ✨ Key Features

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
    client([Client]) -->|HTTP :8080| gw[API Gateway]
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
| ☕ Backend | Java 21, Spring Boot 4, Spring Cloud (Gateway, OpenFeign, LoadBalancer, Consul) |
| 🗄️ Data | PostgreSQL, Spring Data JPA, Flyway, MongoDB |
| 📨 Messaging | RabbitMQ |
| 📊 Monitoring | Prometheus, Loki, Grafana, Grafana Alloy, cAdvisor, exporters |
| 🐳 Infrastructure | Docker, Docker Compose, Maven |
| 🧪 Testing | JUnit 5, Testcontainers, Hoverfly |

---

## 🚀 Getting Started

**Prerequisites:** Docker Engine and the Docker Compose v2 plugin. Java and Maven are not needed.

```bash
# 1. Create your configuration, then fill in the tokens and passwords
#    (copy-paste script in docs/installation.md §2.1)
cp .env.example .env

# 2. Build and start everything
docker compose up --build -d

# 3. Try it
curl localhost:8080/customer/withAccounts/1
curl -X POST localhost:8080/order/ -H 'Content-Type: application/json' \
     -d '{"customerId":2,"productIds":[1,3]}'

# Stop (data is kept)
docker compose down
```

| 🌐 Interface | URL |
|---|---|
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
- 🚪 [gateway.md](docs/gateway.md): how the API gateway works
- 📨 [broker.md](docs/broker.md): the RabbitMQ → MongoDB event pipeline
- 📊 [supervision.md](docs/supervision.md): monitoring and dashboards
- 🛠️ [operations.md](docs/operations.md): runbook and useful commands
