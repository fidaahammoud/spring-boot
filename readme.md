# Microservices With Spring Cloud Consul Demo Project [![Twitter](https://img.shields.io/twitter/follow/piotr_minkowski.svg?style=social&logo=twitter&label=Follow%20Me)](https://twitter.com/piotr_minkowski)

[![CircleCI](https://circleci.com/gh/piomin/sample-spring-cloud-consul.svg?style=svg)](https://circleci.com/gh/piomin/sample-spring-cloud-consul)

[![SonarCloud](https://sonarcloud.io/images/project_badges/sonarcloud-black.svg)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Bugs](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=bugs)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Coverage](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=coverage)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)
[![Lines of Code](https://sonarcloud.io/api/project_badges/measure?project=piomin_sample-spring-cloud-consul&metric=ncloc)](https://sonarcloud.io/dashboard?id=piomin_sample-spring-cloud-consul)

In this project I'm demonstrating you how to use Hashicorp's **Consul** as a discovery and configuration server with [Spring Cloud Consul](https://spring.io/projects/spring-cloud-consul) and other Spring Cloud projects for building microservice-based architecture.

## Quick Start with Docker Compose (recommended)

The whole system (Consul + gateway + 4 microservices + 4 PostgreSQL databases + RabbitMQ, an event consumer and MongoDB + the Prometheus/Loki/Grafana supervision stack) runs with Docker Compose.
You only need Docker Engine and the Docker Compose v2 plugin; Java, Maven and PostgreSQL are not required.

```bash
cp .env.example .env
# fill in 6 random UUIDs (Consul tokens) and 12 random passwords (databases, monitoring role, Grafana, RabbitMQ, MongoDB):
# see installation.md §2.1 for a copy-paste script
docker compose up --build        # build and start everything
docker compose down              # stop and remove the containers (all data is kept in volumes)
docker compose down -v           # ... and delete all data (databases, Consul, RabbitMQ, MongoDB, metrics, logs, Grafana)
```

| What | URL / command |
|---|---|
| Application (API gateway) | http://localhost:8080, e.g. `curl localhost:8080/customer/withAccounts/1` |
| Consul Web UI | http://localhost:8500/ui (log in with `CONSUL_MANAGEMENT_TOKEN` from `.env`) |
| Grafana (dashboards, logs) | http://localhost:3000 (`GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` from `.env`) |
| Prometheus | http://127.0.0.1:9090 |
| RabbitMQ management | http://localhost:15672 (`RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` from `.env`) |
| RabbitMQ metrics | http://127.0.0.1:15692/metrics |
| Consul DNS | `dig @127.0.0.1 -p 8600 rabbitmq.service.consul` |
| Stored order events (MongoDB) | see [operations.md](operations.md) §2, e.g. `docker compose exec order-events-db sh -c 'mongosh -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin order_events'` |
| A service's database (SQL shell) | `docker compose exec account-db psql -U account_user -d account_db` (also `customer`, `product`, `order`) |

📘 **[installation.md](installation.md)**: setup, configuration, commands, logs, volumes and troubleshooting.
🏗️ **[architecture.md](architecture.md)**: architecture, service communication, Docker containers, networks, volumes and diagrams.
🚪 **[gateway.md](gateway.md)**: how the API gateway works: routes, filters, service discovery, security and error handling.
📊 **[supervision.md](supervision.md)**: monitoring and observability: Prometheus, Loki, Grafana (http://localhost:3000), Alloy, exporters, Consul registration of databases, dashboards.
📨 **[broker.md](broker.md)**: event-driven architecture: `order.created` events through RabbitMQ to MongoDB, consumer, Consul registration, metrics, dashboards, alerts, failure behaviour, decisions.
🛠️ **[operations.md](operations.md)**: runbook: tested commands for RabbitMQ, MongoDB, Consul, Prometheus and Grafana, and end-to-end diagnosis.

## Getting Started (without Docker Compose)
1. To build and run sample applications you need to have Maven, JDK 21+ and Docker. However, the simplest way to start with it is through any IDE like Intellij or Eclipse. Stop the Compose stack first (`docker compose down`), because it uses the same port 8500.
2. First, you have to run Consul on Docker container (the old `consul` image on Docker Hub is deprecated; use the official `hashicorp/consul` image)
```
$ docker run -d --name consul-1 -p 8500:8500 -e CONSUL_BIND_INTERFACE=eth0 hashicorp/consul:1.22.7
```
3. Each data service needs its own PostgreSQL database. The local defaults in each `application.yml` expect them on ports 5433 (account), 5434 (customer), 5435 (product) and 5436 (order), with database `<service>_db` and user `<service>_user`. The password is never stored in the repository; pass it with `SPRING_DATASOURCE_PASSWORD`. For example, for account-service:
```
$ docker run -d --name account-db -p 127.0.0.1:5433:5432 -e POSTGRES_DB=account_db -e POSTGRES_USER=account_user -e POSTGRES_PASSWORD=<password> postgres:18.7-alpine
```
4. Then you can compile your application with Maven `mvn clean install` command and using `java -jar ...` command. Or you can just build it and run using your IDE. Flyway creates the tables and demo data on the first start. No `server.port` is configured, so every application listens on port 8080 by default: when running several of them on one machine, give each one a different port with the `SERVER_PORT` environment variable, e.g. `SERVER_PORT=8081 SPRING_DATASOURCE_PASSWORD=<password> java -jar account-service/target/account-service-1.2.jar`.

## Architecture
Our sample microservices-based system consists of the following modules:
- **gateway-service** - a module that uses Spring Cloud Gateway for running Spring Boot application that acts as a proxy/gateway in our architecture.
- **account-service** -  a module containing the first of our sample microservices that allows to perform CRUD operation on accounts, stored in its own PostgreSQL database (`account_db`)
- **customer-service** - a module containing the second of our sample microservices that allows to perform CRUD operation on customers, stored in its own PostgreSQL database (`customer_db`). It communicates with account-service.
- **product-service** - a module containing the third of our sample microservices that allows to perform CRUD operation on products, stored in its own PostgreSQL database (`product_db`).
- **order-service** - a module containing the fourth of our sample microservices that allows to perform CRUD operation on orders, stored in its own PostgreSQL database (`order_db`). It communicates with all other microservices, and publishes an `order.created` event to RabbitMQ for each product of a new order.
- **order-event-consumer** - consumes the `order.created` events from RabbitMQ and stores them in MongoDB (`order_events`), see [broker.md](broker.md).

**Technologies:** Java 21, Spring Boot 4.2, Spring Cloud 2026.0 (Consul discovery and config, Gateway, OpenFeign, LoadBalancer), Spring Data JPA / Hibernate, Flyway, PostgreSQL 18, Spring AMQP / RabbitMQ 4.4, Spring Data MongoDB / MongoDB 8.0, HashiCorp Consul 1.22, Docker Compose.

**Database per service:** every data-owning service has its own PostgreSQL container, database, user and volume, on a private Docker network that only that service can reach. Services never read each other's databases: they exchange data only through REST calls (Feign). The schema of each database is managed by Flyway migrations in `<service>/src/main/resources/db/migration`. See [architecture.md](architecture.md) for details and diagrams.

The following picture (from the original article) illustrates the architecture described above; it predates the PostgreSQL databases, which are shown in [architecture.md](architecture.md).

<img src="https://piotrminkowski.files.wordpress.com/2019/11/microservices-consul-1-1.png" title="Architecture"><br/>

When running sample applications we can test more advanced scenario. We may leverage **Zone Affinity** mechanism to prefer communication inside a single zone. We can also start a cluster of Consul modes started locally on Docker containers. Here's the picture illustrating such an architecture:

<img src="https://piotrminkowski.files.wordpress.com/2019/11/microservices-consul-2.png" title="Architecture"><br/>

## Description
Detailed description can be found here: [Microservices with Spring Boot, Spring Cloud Gateway and Consul Cluster](https://piotrminkowski.com/2019/11/06/microservices-with-spring-boot-spring-cloud-gateway-and-consul-cluster/)
