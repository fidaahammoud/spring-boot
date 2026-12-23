# Installation Guide: Running the Project with Docker Compose

This guide explains how to build, configure, start, stop and troubleshoot the whole
system (Consul + 5 Spring Boot microservices + 4 PostgreSQL databases) with **Docker Compose**.
For *how* the system is designed, see [architecture.md](architecture.md).

---

## 1. Prerequisites

| Software | Version (tested) | Notes |
|---|---|---|
| Docker Engine | 29.x (tested with 29.9.3) | Linux, Docker Desktop (macOS/Windows) or WSL2 |
| Docker Compose | v2.20+ plugin (tested with v5.7.1) | Use `docker compose` (with a space), not the legacy `docker-compose` |
| Git | any | to clone the repository |
| A UUID generator | any | `/proc/sys/kernel/random/uuid` (Linux/WSL), `uuidgen` (macOS) or PowerShell `[guid]::NewGuid()` |
| A password generator | any | `openssl rand -hex 24`, or `/dev/urandom` (see §2.1) |

You do **not** need Java, Maven or PostgreSQL on your machine: the images compile the code
inside Docker with JDK 21, and PostgreSQL runs in containers. (To run the tests outside
Docker you need JDK 21+ and Maven, see §12.)

**Resources:** about 2.5 GB of free RAM. Measured usage: 240–360 MB per Spring service
(limit 512 MB each), about 40 MB per PostgreSQL container (limit 256 MB each) and about 50 MB
for Consul. About 3.5 GB of disk for images and build cache.

**Free host ports:** `8080` (API gateway) and `8500` (Consul UI/API). Both can be changed in `.env`.
PostgreSQL is **not** published on the host, so it never conflicts with a PostgreSQL you
already run locally on 5432.

Check your environment:

```bash
docker --version            # Docker version 29.x
docker compose version      # Docker Compose version v2.20+ / v5.x
docker info > /dev/null && echo "Docker daemon is running"
```

---

## 2. Project setup

```bash
git clone <repository-url> sample-spring-cloud-consul
cd sample-spring-cloud-consul
```

### 2.1 Create the `.env` file

Docker Compose automatically reads a file named `.env` next to `docker-compose.yml`
and substitutes its values into `${VARIABLE}` placeholders in the compose file.
`.env` contains secrets, so it is listed in `.gitignore` and **must never be committed**.
The repository ships a template, `.env.example`.

```bash
cp .env.example .env

# Fill in 6 random UUIDs (Consul tokens) and 14 random passwords (4 databases, the database
# monitoring role, Grafana, RabbitMQ x3, MongoDB x3, the application's admin and viewer logins).
# Works on Linux / WSL / macOS:
gen_uuid() { cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen | tr 'A-Z' 'a-z'; }
gen_pw()   { openssl rand -hex 24 2>/dev/null || head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n'; }
for v in CONSUL_MANAGEMENT_TOKEN CONSUL_AGENT_TOKEN CONSUL_APP_TOKEN \
         CONSUL_REGISTRATION_TOKEN CONSUL_PROMETHEUS_TOKEN CONSUL_DNS_TOKEN; do
  sed -i.bak "s/^$v=.*/$v=$(gen_uuid)/" .env
done
for v in ACCOUNT_DB_PASSWORD CUSTOMER_DB_PASSWORD PRODUCT_DB_PASSWORD ORDER_DB_PASSWORD \
         POSTGRES_EXPORTER_PASSWORD GRAFANA_ADMIN_PASSWORD \
         RABBITMQ_ADMIN_PASSWORD RABBITMQ_PUBLISHER_PASSWORD RABBITMQ_CONSUMER_PASSWORD \
         MONGO_ROOT_PASSWORD ORDER_EVENTS_DB_PASSWORD MONGODB_EXPORTER_PASSWORD \
         APP_ADMIN_PASSWORD APP_VIEWER_PASSWORD; do
  sed -i.bak "s/^$v=.*/$v=$(gen_pw)/" .env
done
rm -f .env.bak
chmod 600 .env
grep -E 'TOKEN|PASSWORD' .env    # check: 20 different, non-empty values
grep APP_ADMIN .env               # your login for http://localhost:4200 (and the API)
```

> The six tokens **must be different** and **must be UUIDs** (Consul requirement).
> Passwords must be hexadecimal (`openssl rand -hex 24`): the RabbitMQ ones are written into JSON.
>
> **Upgrading an existing `.env`** (created before the supervision stack): append the
> "Supervision" section of `.env.example` to your `.env` and fill in its two tokens and two
> passwords; nothing else changes.
> **Upgrading an existing `.env`** (created before RabbitMQ/MongoDB): append the
> "Event-driven part" section of `.env.example` and the `CONSUL_DNS_TOKEN` / `CONSUL_DNS_HOST_PORT`
> lines, then fill in the token and the six passwords (`docker compose up` refuses to start
> while one is empty).
> **Upgrading an existing `.env`** (created before the login): append the "Login" lines of
> `.env.example` and fill in `APP_ADMIN_PASSWORD` (and `APP_VIEWER_PASSWORD`, or empty the
> viewer username to disable it); the gateway refuses to start without an admin password.
> On Windows without WSL, generate them in PowerShell with `[guid]::NewGuid()` and edit `.env` by hand.

### 2.2 Environment variables

| Variable | Required | Default | Purpose |
|---|---|---|---|
| `CONSUL_MANAGEMENT_TOKEN` | yes | – | Consul **admin** token. You use it to **log in to the Consul UI**. Consul reads it only on its very first start (see §10.3) |
| `CONSUL_AGENT_TOKEN` | yes | – | Token of the Consul agent itself (node registration) |
| `CONSUL_APP_TOKEN` | yes | – | Limited token used by the 5 Spring Boot services (register their own name, read the catalog, read `config/`) |
| `ACCOUNT_DB_PASSWORD` | yes | – | Password of `account_user` on `account-db` |
| `CUSTOMER_DB_PASSWORD` | yes | – | Password of `customer_user` on `customer-db` |
| `PRODUCT_DB_PASSWORD` | yes | – | Password of `product_user` on `product-db` |
| `ORDER_DB_PASSWORD` | yes | – | Password of `order_user` on `order-db` |
| `CONSUL_HOST_PORT` | no | `8500` | Host port for the Consul UI/API |
| `GATEWAY_HOST_PORT` | no | `8080` | Host port for the API gateway |
| `CONSUL_REGISTRATION_TOKEN` | yes | – | Consul token that registers the databases and supervision components defined in `consul/config/services-*.hcl` |
| `CONSUL_PROMETHEUS_TOKEN` | yes | – | Read-only Consul token of Prometheus (service discovery) |
| `CONSUL_DNS_TOKEN` | yes | – | Read-only token of Consul's DNS interface (`dig @127.0.0.1 -p 8600 rabbitmq.service.consul`) |
| `CONSUL_DNS_HOST_PORT` | no | `8600` | Consul DNS, published on 127.0.0.1 (TCP + UDP) |
| `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` | password yes | `admin` / – | RabbitMQ administrator (management UI), applied on RabbitMQ's **first** start only |
| `RABBITMQ_PUBLISHER_PASSWORD` / `RABBITMQ_CONSUMER_PASSWORD` | yes | – | RabbitMQ users `order-publisher` (order-service) and `order-consumer` (order-event-consumer), (re)applied by `rabbitmq-init` at every start |
| `RABBITMQ_MANAGEMENT_HOST_PORT` / `RABBITMQ_METRICS_HOST_PORT` / `RABBITMQ_AMQP_HOST_PORT` | no | `15672` / `15692` / `5672` | RabbitMQ ports (metrics and AMQP on 127.0.0.1 only) |
| `MONGO_ROOT_USER` / `MONGO_ROOT_PASSWORD` | password yes | `root` / – | MongoDB administrator, first start only |
| `ORDER_EVENTS_DB_PASSWORD` | yes | – | MongoDB user `order_events_user` (first start) and order-event-consumer |
| `MONGODB_EXPORTER_PASSWORD` | yes | – | MongoDB user `mongodb_exporter` (first start) and the exporter |
| `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` | password yes | `admin` / – | Grafana administrator, applied on Grafana's **first** start only |
| `POSTGRES_EXPORTER_PASSWORD` | yes | – | Password of the read-only `postgres_exporter` role created in each database |
| `DEPLOYMENT_ENVIRONMENT` | no | `dev` | `environment` label of logs and metrics |
| `GRAFANA_HOST_PORT` / `PROMETHEUS_HOST_PORT` / `NODE_EXPORTER_PORT` | no | `3000` / `9090` / `9100` | Supervision ports (Prometheus on 127.0.0.1 only) |
| `PROMETHEUS_RETENTION_TIME` / `PROMETHEUS_RETENTION_SIZE` / `LOKI_RETENTION_PERIOD` | no | `15d` / `5GB` / `168h` | Retention of metrics and logs |

The supervision variables are explained in [supervision.md](supervision.md) §14.1, the
RabbitMQ/MongoDB ones in [broker.md](broker.md) §11 (changing them later: [operations.md](operations.md) §6).

Each database password is used twice: by the PostgreSQL container to create its user
**on the very first start** (when the data volume is empty), and by the owning service to
log in. Changing it later in `.env` alone breaks the login, see §10.4.

If a required variable is missing or empty, Compose stops immediately with a clear message, e.g.
`required variable ACCOUNT_DB_PASSWORD is missing a value: set ACCOUNT_DB_PASSWORD in .env`.

Database names, users and hosts are not secrets, so they are fixed in `docker-compose.yml`
(see §5.1).

---

## 3. Build and start

```bash
docker compose up --build
```

What happens, in order:

1. **Build**: the shared `Dockerfile` compiles each of the 6 modules with Maven
   and creates the images `sample-spring-cloud-consul/<service>:1.2`.
   The first build downloads all Maven dependencies (≈5 min); later builds take seconds
   thanks to a BuildKit cache.
2. **consul** and the 4 **PostgreSQL** containers start in parallel. On its first start each
   PostgreSQL container creates its database and user, then becomes *healthy*.
3. **consul-init** creates the ACL policies and tokens, then exits with code 0.
4. **account / customer / product / order-service** start once Consul, `consul-init` **and their
   own database** are ready. On startup **Flyway** creates or upgrades the tables and loads the
   demo data (first start only). Then each service registers in Consul and becomes *healthy*.
5. **gateway-service** starts last and is published on `localhost:8080`.
   **rabbitmq** and **order-events-db** (MongoDB) start in parallel with the databases;
   **rabbitmq-init** then imports the topology and creates the RabbitMQ users (exits 0);
   order-service also waits for it, and **order-event-consumer** waits for it and for MongoDB.
   See [broker.md](broker.md).
6. In parallel, the **supervision stack** starts: `<db>-monitoring-init` jobs create the
   `postgres_exporter` role in each database, then the exporters, Prometheus, Loki, Alloy,
   cAdvisor, Node Exporter and Grafana (http://localhost:3000). See [supervision.md](supervision.md) §14.2.

From scratch (no images, no volumes) with a warm Maven cache, everything is healthy in about
**90 seconds**, image build included; the containers themselves need about 55 seconds.

Run in the background instead (recommended for daily use):

```bash
docker compose up --build -d          # start detached
docker compose up --build -d --wait   # ...and block until every service is healthy
```

Check the status:

```bash
docker compose ps
```

Expected:

```
SERVICE            STATUS
account-db         Up (healthy)
account-service    Up (healthy)
consul             Up (healthy)
consul-init        Exited (0)          <- normal: it is a one-shot job (shown with ps -a)
customer-db        Up (healthy)
customer-service   Up (healthy)
gateway-service    Up (healthy)
order-db           Up (healthy)
order-service      Up (healthy)
order-event-consumer  Up (healthy)
order-events-db    Up (healthy)
product-db         Up (healthy)
product-service    Up (healthy)
rabbitmq           Up (healthy)
rabbitmq-init      Exited (0)          <- one-shot job
```

plus the supervision containers (prometheus, grafana, loki, alloy, cadvisor, node-exporter,
docker-socket-proxy, docker-state-exporter, 4 × `<db>-exporter`, all `Up`) and the 4
`<db>-monitoring-init` jobs (`Exited (0)`, one-shot).

---

## 4. Access the application and management UI

| What | URL | Credentials |
|---|---|---|
| **Web console** (Angular frontend) | http://localhost:4200 | none |
| **API gateway** (the application API) | http://localhost:8080 | none |
| **Consul Web UI** | http://localhost:8500/ui | the `CONSUL_MANAGEMENT_TOKEN` value from `.env` |
| Consul HTTP API | http://localhost:8500/v1/... | header `X-Consul-Token: <token>` |
| PostgreSQL databases | not published, see §5 | the `*_DB_PASSWORD` values from `.env` |
| **Grafana** (dashboards, logs) | http://localhost:3000 | `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` from `.env` |
| Prometheus | http://127.0.0.1:9090 (this machine only) | none |
| **RabbitMQ management** | http://localhost:15672 | `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` from `.env` |
| RabbitMQ metrics | http://127.0.0.1:15692/metrics (this machine only) | none |
| Consul DNS | `dig @127.0.0.1 -p 8600 rabbitmq.service.consul` | none |
| MongoDB (event store) | not published: `docker compose exec order-events-db ...`, see [operations.md](operations.md) §2 | `MONGO_ROOT_*` from `.env` |

The individual microservices and databases are **not** published on the host. The services are
reachable only through the gateway; the databases only from their own service (or with
`docker compose exec`, §5.2).

### 4.1 Try the application

Open **http://localhost:4200**: the web console lets you do everything below from the browser
(dashboard, customers, accounts, withdrawals, products, orders). See [frontend.md](frontend.md).
The same operations with `curl` through the gateway:

Data is stored in PostgreSQL, so everything you create or change **survives restarts**. The
example outputs below are for a fresh installation (first start, demo data only).

```bash
# Every API call needs a login (docs/security.md): HTTP Basic with the admin user from .env
set -a; . ./.env; set +a

# Read data (demo data loaded by Flyway on the first start)
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/account/1
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/customer/1
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/product/1
curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/customer/withAccounts/1     # customer-service calls account-service

# Create an order (order-service calls product, customer and account services)
curl -u "admin:$APP_ADMIN_PASSWORD" -X POST localhost:8080/order/ -H 'Content-Type: application/json' \
     -d '{"customerId":2,"productIds":[1,3]}'
# -> {"id":1,"status":"ACCEPTED","price":2850,"accountId":4,...}

# Accept the order: withdraws the price from the account
curl -u "admin:$APP_ADMIN_PASSWORD" -X PUT localhost:8080/order/1
# -> {"id":1,"status":"DONE",...}

curl -u "admin:$APP_ADMIN_PASSWORD" localhost:8080/account/4                   # balance 50000 - 2850 = 47150

# Create, update and delete (same pattern for /account/, /customer/ and /product/)
curl -u "admin:$APP_ADMIN_PASSWORD" -X POST localhost:8080/product/ -H 'Content-Type: application/json' -d '{"name":"Laptop","price":5000}'
# -> {"name":"Laptop","price":5000,"id":11}
curl -u "admin:$APP_ADMIN_PASSWORD" -X PUT  localhost:8080/product/ -H 'Content-Type: application/json' -d '{"id":11,"name":"Laptop","price":4500}'
curl -u "admin:$APP_ADMIN_PASSWORD" -X DELETE localhost:8080/product/11
```

| Gateway path | Forwarded to | Example |
|---|---|---|
| `/account/**` | account-service | `GET /account/1`, `GET /account/customer/1`, `PUT /account/withdraw/1/100`, `POST /account/`, `PUT /account/`, `DELETE /account/1` |
| `/customer/**` | customer-service | `GET /customer/1`, `GET /customer/withAccounts/1`, `POST /customer/ids` with body `[1,2]` |
| `/product/**` | product-service | `GET /product/1`, `POST /product/ids` with body `[1,2]` |
| `/order/**` | order-service | `POST /order/`, `GET /order/{id}`, `PUT /order/{id}` |

The gateway removes the prefix: `/order/1` becomes `/1` on order-service. Create and update
requests need the **trailing slash** (`POST /product/`, `PUT /product/`), see §10.8.

### 4.2 Use the Consul UI

1. Open http://localhost:8500/ui. Without logging in you see almost nothing (ACL `default_policy = deny`).
2. Click **Log in** (top right) and paste your management token:
   ```bash
   grep CONSUL_MANAGEMENT_TOKEN .env
   ```
3. Useful pages:
   - **Services**: all 5 services, their addresses (the Compose service names) and health checks (green = passing).
     The service health check includes the database connection.
   - **Key/Value**: centralized configuration (see §4.3).
   - **Access Controls → Policies / Tokens**: the `agent` and `app-services` policies created by `consul-init`.

### 4.3 Change configuration through Consul (Key/Value)

Each service reads Spring properties from these Consul KV folders:

- `config/application/`: shared by **all** services
- `config/<service-name>/`: one service only (e.g. `config/product-service/`)

The **key name is the property name** and the value is the property value. Example:
in the UI create the key `config/product-service/management.endpoint.health.show-details` with the
value `always`, restart the service (`docker compose restart product-service`), then:

```bash
docker compose exec product-service curl -s localhost:8080/actuator/health
# -> {..."db":{"status":"UP","details":{"database":"PostgreSQL",...}}...}
```

Services also watch these keys and refresh automatically. Properties bound at startup
(like the one above) need a restart.

---

## 5. PostgreSQL databases

### 5.1 One database per service

Every service that stores data has its **own PostgreSQL container, database, user, password,
volume and private network**. No service can reach another service's database.
gateway-service stores nothing and has no database.

| Service | Database container | Database | User | Password variable | Volume | Network |
|---|---|---|---|---|---|---|
| account-service | `account-db` | `account_db` | `account_user` | `ACCOUNT_DB_PASSWORD` | `account-db-data` | `account-db-net` |
| customer-service | `customer-db` | `customer_db` | `customer_user` | `CUSTOMER_DB_PASSWORD` | `customer-db-data` | `customer-db-net` |
| product-service | `product-db` | `product_db` | `product_user` | `PRODUCT_DB_PASSWORD` | `product-db-data` | `product-db-net` |
| order-service | `order-db` | `order_db` | `order_user` | `ORDER_DB_PASSWORD` | `order-db-data` | `order-db-net` |

All containers use the image `postgres:18.7-alpine`. Each service connects with
`jdbc:postgresql://<service>-db:5432/<service>_db`, using the Compose service name as the host
name (Docker DNS), never `localhost`.

Tables, created by Flyway migrations in `<service>/src/main/resources/db/migration/`:

| Database | Tables |
|---|---|
| `account_db` | `account`, `flyway_schema_history` |
| `customer_db` | `customer`, `flyway_schema_history` |
| `product_db` | `product`, `flyway_schema_history` |
| `order_db` | `orders`, `order_product` (product ids of each order), `flyway_schema_history` |

### 5.2 Open a SQL shell (psql)

The `psql` client is inside every database container. Inside the container `$POSTGRES_USER` and
`$POSTGRES_DB` are already set, and local connections need no password:

```bash
docker compose exec account-db psql -U account_user -d account_db
docker compose exec customer-db psql -U customer_user -d customer_db
docker compose exec product-db psql -U product_user -d product_db
docker compose exec order-db psql -U order_user -d order_db
```

Useful commands inside psql: `\dt` (list tables), `\d account` (describe a table), `\q` (quit).

One-off queries without an interactive shell:

```bash
docker compose exec account-db psql -U account_user -d account_db -c 'select * from account order by id'
docker compose exec order-db psql -U order_user -d order_db -c 'select * from orders' -c 'select * from order_product'
docker compose exec account-db psql -U account_user -d account_db -c 'select version, description, installed_on from flyway_schema_history'
```

### 5.3 Connect with a GUI client (DBeaver, pgAdmin, IntelliJ…)

The databases are deliberately not published on the host. To reach one temporarily from a desktop
tool, create a file **outside the repository or don't commit it**, e.g. `docker-compose.db-ports.yml`:

```yaml
# Temporary: publish account-db on localhost:5433 for a GUI client.
services:
  account-db:
    ports:
      - "127.0.0.1:5433:5432"     # localhost only, never 0.0.0.0
    networks:
      - account-db-net
      - db-access                 # internal networks cannot publish ports
networks:
  db-access: {}
```

```bash
docker compose -f docker-compose.yml -f docker-compose.db-ports.yml up -d account-db
# connect to host 127.0.0.1, port 5433, database account_db, user account_user,
# password = ACCOUNT_DB_PASSWORD from .env

# when done: back to the normal (unpublished) setup
docker compose up -d account-db
docker network rm sample-spring-cloud-consul_db-access
```

The extra `db-access` network is needed because `account-db-net` is `internal: true`, and Docker does
not publish ports of a container that is only on internal networks.

### 5.4 Schema changes (Flyway migrations)

The schema is owned by **Flyway**, not by Hibernate (`spring.jpa.hibernate.ddl-auto=validate`):
Hibernate only checks at startup that the entities match the tables.

To change a schema, add a new file with the next version number, e.g.
`account-service/src/main/resources/db/migration/V3__add_account_currency.sql`, then rebuild the
service: `docker compose up --build -d account-service`. Flyway applies only the migrations that
are not yet in `flyway_schema_history`.

**Never edit a migration that has already run**: Flyway detects the checksum change and the
service refuses to start (§10.6).

### 5.5 Back up, reset and restore one database

```bash
# Back up (plain SQL; --clean lets the file overwrite existing tables on restore)
docker compose exec -T account-db sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --clean --if-exists' > account_db.sql

# Reset to the demo data: delete the service's database volume. Recreate the service too,
# because Flyway creates the tables when the service starts.
docker compose rm -sf account-service account-db
docker volume rm sample-spring-cloud-consul_account-db-data
docker compose up -d account-service            # also starts account-db (dependency)

# Restore a backup into the running database, then restart the service
docker compose exec -T account-db sh -c 'psql -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < account_db.sql
docker compose restart account-service
```

Replace `account` with `customer`, `product` or `order` for the other databases.

---

## 6. Stop, restart and rebuild

| Goal | Command |
|---|---|
| Stop and remove all containers + networks (**data kept**) | `docker compose down` |
| Stop **and delete all data** (databases, Consul KV/ACL, logs) | `docker compose down -v` |
| Stop without removing containers | `docker compose stop` |
| Start stopped containers again | `docker compose start` |
| Restart one service | `docker compose restart order-service` |
| Rebuild and restart after code changes | `docker compose up --build -d` |
| Rebuild only one service | `docker compose up --build -d order-service` |
| Force rebuild without layer cache | `docker compose build --no-cache && docker compose up -d` |
| Remove the project's images too | `docker compose down --rmi local` |

`docker compose up --build` only rebuilds images whose inputs changed. Thanks to the
Dockerfile layout, changing `order-service/src` rebuilds only the order-service image.

> ⚠️ `docker compose down -v` deletes **all databases**. Back up first if the data matters (§5.5).

---

## 7. Logs and status

```bash
docker compose ps                              # status + health of every container
docker compose logs -f                         # follow all logs
docker compose logs -f order-service           # follow one service
docker compose logs -f order-db                # PostgreSQL server log of order-service's database
docker compose logs --since 5m gateway-service # last 5 minutes
docker compose logs consul-init                # result of the ACL setup job
docker stats $(docker compose ps -q)           # live CPU / memory usage

# Database connection and migrations of a service at startup:
docker compose logs account-service | grep -E 'HikariPool|Database: jdbc|Flyway|Migrating|up to date'

# Why is a container unhealthy? Shows the last health-check outputs:
docker inspect --format '{{json .State.Health}}' sample-spring-cloud-consul-order-service-1

# Open a shell inside a running container
docker compose exec order-service sh
```

**Log files:** account, order and product services also write log files
(`account.log`, `order.log`, `product.log`) to the shared `app-logs` volume:

```bash
docker compose exec order-service ls -la /app/logs
docker compose exec order-service tail -f /app/logs/order.log
```

---

## 8. Docker networks, ports and volumes in this project

### 8.1 Networks

| Network | Members | Purpose |
|---|---|---|
| `consul-net` | consul, consul-init, all 5 services, prometheus | service ↔ service and service ↔ Consul traffic |
| `frontend-net` | frontend, gateway-service | Nginx → gateway (`/api/*` proxy); carries the UI's host port |
| `account-db-net` (internal) | account-service, account-db | account-service's database only |
| `customer-db-net` (internal) | customer-service, customer-db | customer-service's database only |
| `product-db-net` (internal) | product-service, product-db | product-service's database only |
| `order-db-net` (internal) | order-service, order-db | order-service's database only |
| `monitoring-net` | consul + supervision containers | metrics, logs, Consul health checks of the exporters |
| `docker-api-net` (internal) | docker-socket-proxy, alloy, docker-state-exporter | read-only Docker API |
| `broker-net` | rabbitmq, rabbitmq-init, order-service, order-event-consumer | AMQP (order.created events) |
| `order-events-db-net` (internal) | order-events-db, order-event-consumer, order-events-db-exporter | MongoDB event store only |

Prometheus is also on `consul-net`; each `<db>-exporter` and `<db>-monitoring-init` is also on
its database's network. Details: [supervision.md](supervision.md) §13.

Full names are prefixed with the project name, e.g. `sample-spring-cloud-consul_consul-net`.
On user-defined networks Docker runs an internal DNS server, so a container reaches another one
**by its service name** (`consul`, `account-db`…), but only if they share a network:
from customer-service, the name `account-db` does not even resolve.
`internal: true` networks also have no route to the outside world.

Each Spring service registers in Consul under its **Compose service name** (e.g. host
`account-service`, port 8080), which Docker DNS resolves to its address on `consul-net`.

```bash
docker network ls --filter label=com.docker.compose.project=sample-spring-cloud-consul
docker network inspect sample-spring-cloud-consul_account-db-net
```

### 8.2 Internal vs. published ports

| Container | Internal (container) port | Published on host |
|---|---|---|
| frontend (Nginx) | 8080 | **`localhost:${FRONTEND_HOST_PORT:-4200}`** |
| gateway-service | 8080 | **`localhost:${GATEWAY_HOST_PORT:-8080}`** |
| consul | 8500 (HTTP/UI), 8300–8302 (cluster), 8600 (DNS) | **`localhost:${CONSUL_HOST_PORT:-8500}`**; DNS on `127.0.0.1:${CONSUL_DNS_HOST_PORT:-8600}` (TCP + UDP) |
| account / customer / product / order-service | 8080 | not published |
| account / customer / product / order-db | 5432 | not published |
| grafana | 3000 | **`${GRAFANA_HOST_PORT:-3000}`** |
| prometheus | 9090 | **`127.0.0.1:${PROMETHEUS_HOST_PORT:-9090}`** (loopback only) |
| node-exporter | host network | listens on host port `${NODE_EXPORTER_PORT:-9100}` |
| loki, alloy, cadvisor, exporters, docker-socket-proxy | 3100, 12345, 8080, 9187, 7979, 2375 | not published |
| rabbitmq | 5672 (AMQP), 15672 (management), 15692 (metrics) | **`${RABBITMQ_MANAGEMENT_HOST_PORT:-15672}`**; `127.0.0.1:${RABBITMQ_METRICS_HOST_PORT:-15692}`, `127.0.0.1:${RABBITMQ_AMQP_HOST_PORT:-5672}` |
| order-event-consumer | 8080 (actuator only) | not published |
| order-events-db / order-events-db-exporter | 27017 / 9216 | not published |

All 4 business services listen on the **same** port 8080, and all 4 databases on the same port 5432,
without conflict, because each container has its own network namespace (its own IP).
`ports: "8080:8080"` in the compose file means `host:container`: setting `GATEWAY_HOST_PORT=9090`
makes the gateway available at `localhost:9090` while it still listens on 8080 inside Docker.

### 8.3 Volumes and persistent data

| Volume | Mounted at | Contains | Survives `down`? | Survives `down -v`? |
|---|---|---|---|---|
| `sample-spring-cloud-consul_account-db-data` | `/var/lib/postgresql` in account-db | accounts | ✅ | ❌ |
| `sample-spring-cloud-consul_customer-db-data` | `/var/lib/postgresql` in customer-db | customers | ✅ | ❌ |
| `sample-spring-cloud-consul_product-db-data` | `/var/lib/postgresql` in product-db | products | ✅ | ❌ |
| `sample-spring-cloud-consul_order-db-data` | `/var/lib/postgresql` in order-db | orders | ✅ | ❌ |
| `sample-spring-cloud-consul_consul-data` | `/consul/data` in consul | Consul KV config, service catalog, **ACL tokens and policies** | ✅ | ❌ |
| `sample-spring-cloud-consul_app-logs` | `/app/logs` in the apps | logback log files | ✅ | ❌ |
| `sample-spring-cloud-consul_prometheus-data` | `/prometheus` | metrics (15 days / 5 GB) | ✅ | ❌ |
| `sample-spring-cloud-consul_loki-data` | `/loki` | logs (7 days) | ✅ | ❌ |
| `sample-spring-cloud-consul_grafana-data` | `/var/lib/grafana` | Grafana users and settings | ✅ | ❌ |
| `sample-spring-cloud-consul_alloy-data` | `/var/lib/alloy/data` | log read positions | ✅ | ❌ |
| `sample-spring-cloud-consul_rabbitmq-data` | `/var/lib/rabbitmq` | RabbitMQ users, topology, persistent messages | ✅ | ❌ |
| `sample-spring-cloud-consul_order-events-db-data` | `/data/db` in order-events-db | MongoDB event store (`order_events`) | ✅ | ❌ |

PostgreSQL 18 images keep their data in `/var/lib/postgresql/18/docker`, so the volume is
mounted on the parent directory `/var/lib/postgresql` (the layout the official image expects).

Inspect volumes or back up the Consul data (for databases use `pg_dump`, §5.5):

```bash
docker volume ls --filter label=com.docker.compose.project=sample-spring-cloud-consul
docker run --rm -v sample-spring-cloud-consul_consul-data:/data -v "$PWD":/backup alpine:3.22 \
       tar czf /backup/consul-data-backup.tgz -C /data .
```

Bind mounts (read-only files from the repository): `consul/config/server.hcl` (Consul server
configuration), `consul/config/services-*.hcl` (databases and supervision components registered
in Consul), `consul/scripts/` (database health checks), `consul/init/` (the ACL setup script and
policies), `monitoring/` (supervision configuration), `rabbitmq/` (broker plugins, settings,
topology) and `mongodb/init/` (MongoDB users).

---

## 9. Project files related to Docker and the databases

| File | Purpose |
|---|---|
| `Dockerfile` | Shared multi-stage build for all 6 modules (`--build-arg MODULE=<module>`) |
| `.dockerignore` | Keeps `target/`, `.git`, `.env`, docs and IDE files out of the build context |
| `docker-compose.yml` | All services, databases, networks, volumes, health checks and startup order |
| `.env.example` / `.env` | Template / your local secrets and ports |
| `consul/config/server.hcl` | Consul server settings (single node, UI, ACL deny-by-default) |
| `consul/init/init-acl.sh` | Idempotent ACL setup run by `consul-init` |
| `consul/init/*-policy.hcl` | ACL rules for the agent, the applications, config-file registrations and Prometheus |
| `consul/config/services-databases.hcl`, `services-monitoring.hcl` | Databases and supervision components registered in Consul, with health checks |
| `consul/scripts/check-postgres.sh` | Consul health check of a database (through its exporter) |
| `consul/config/services-broker.hcl`, `consul/scripts/check-mongodb.sh` | RabbitMQ and MongoDB registered in Consul, MongoDB health check |
| `rabbitmq/`, `mongodb/init/`, `order-event-consumer/` | Event-driven part ([broker.md](broker.md) §15) |
| `monitoring/` | Prometheus, Loki, Alloy, Grafana, json_exporter configuration and the database monitoring-role script ([supervision.md](supervision.md) §17) |
| `<service>/src/main/resources/db/migration/*.sql` | Flyway migrations: schema (`V1__…`) and demo data (`V2__…`) |
| `<service>/src/main/resources/application.yml` | Datasource, connection pool and JPA settings (local defaults, no password) |

---

## 10. Troubleshooting

### 10.1 `Bind for 0.0.0.0:8080 failed: port is already allocated`
Another process uses the port. Find it with `ss -ltnp | grep 8080` (Linux) or change the port in `.env`:
`GATEWAY_HOST_PORT=9080` (or `CONSUL_HOST_PORT=9500`), then `docker compose up -d`.

### 10.2 `required variable ..._TOKEN / ..._DB_PASSWORD is missing a value`
The `.env` file is missing, incomplete, or still has an empty value from `.env.example`.
Fill it in as described in §2.1. Upgrading from a version without databases? Add the four
`*_DB_PASSWORD` lines from `.env.example` to your existing `.env`.

### 10.3 `consul-init` fails: "management token rejected after 60s"
Consul reads `CONSUL_MANAGEMENT_TOKEN` **only on its first start** and then stores the ACL
state in the `consul-data` volume. If you changed the token in `.env` afterwards, the volume
still holds the old one. Either put the old value back, or reset Consul's data
(this deletes KV entries you created **and all databases**):

```bash
docker compose down -v
docker compose up --build
```

### 10.4 `FATAL: password authentication failed for user "account_user"`
Same mechanism as §10.3: PostgreSQL sets the user's password **only when the volume is empty**.
If you changed `ACCOUNT_DB_PASSWORD` in `.env` afterwards, either put the old value back, or set
the new password inside the database (data kept):

```bash
docker compose exec account-db psql -U account_user -d account_db \
  -c "ALTER USER account_user PASSWORD '<new password from .env>'"
docker compose up -d account-service
```

or reset only that database (data lost, see §5.5).

### 10.5 A service stays `unhealthy` / restarts in a loop
```bash
docker compose logs <service> | grep -E "ERROR|Caused by" | head
docker inspect --format '{{json .State.Health}}' sample-spring-cloud-consul-<service>-1
```
- `Unable to obtain connection from database` with `UnknownHostException: account-db` (from Flyway
  at startup): the database container is not running or not on the same network. Check
  `docker compose ps account-db` and `docker compose logs account-db`, then `docker compose up -d`.
- `FATAL: password authentication failed`: see §10.4.
- `Error registering service with consul ... 403`: wrong `CONSUL_APP_TOKEN`, or `consul-init`
  did not run successfully (`docker compose logs consul-init`).
- `I/O error on PUT .../v1/agent/service/register`: Consul is not reachable. A Spring service
  **cannot start without Consul** (registration failure is fatal), which is why Compose waits for
  `consul` to be healthy first.
- `Killed` / exit code 137 / `OOMKilled: true`: out of memory. Raise `mem_limit` in `docker-compose.yml`.

If a **database stops while its service is running**, the service's health turns `DOWN` (Spring
Boot's database health check) and its requests fail with 500. When the database is back, the
connection pool reconnects automatically within seconds; no restart is needed.

### 10.6 `Validate failed: Migrations have failed validation` / `Schema-validation: missing column`
- *Checksum mismatch*: a migration file that had already run was edited. Revert the edit and put the
  change in a new `V<n+1>__…sql` file (§5.4). During development you can instead reset that database (§5.5).
- *Schema-validation*: a JPA entity was changed without a matching migration. Add the migration.

### 10.7 The gateway returns `503 Service Unavailable`
The target service has no registered instance (stopped, crashed or still starting).
Check `docker compose ps` and the **Services** page in the Consul UI. When the service is
healthy again the gateway recovers automatically within a few seconds.

Right after a service stops, the gateway may still use its cached instance list for a few seconds:
those first requests fail with `500` (`Connection refused` / `No route to host` in the gateway log)
before the gateway switches to `503`. See [gateway.md](gateway.md) §8.

### 10.8 The gateway returns `404` or `405` for a valid-looking URL
Only the prefixes `/account`, `/customer`, `/product` and `/order` are routed, and the gateway
removes them only when followed by a slash. Use `POST /order/`, `POST /product/`,
`PUT /account/` (with the trailing slash): `PUT /account` without it reaches the service as
`/account` and returns 405. URLs such as `/order-service/...` (service-ID based) are intentionally
**not** exposed (see architecture.md §9).

### 10.9 Which status codes the API returns
Unknown ids give `404`, invalid input `400`, a forbidden state change (accepting an order twice,
not enough funds, deleting a customer who still has accounts, duplicate account number) `409`, an
order naming an unknown customer or product `422`, an unavailable dependency `503`. Every error body
is an RFC 9457 problem (`application/problem+json`) with a `detail` message. Full table:
[testing.md](testing.md) §3.

### 10.10 Consul shows `exited with code 1` after `docker compose down`
This is expected. A Consul **server** does not leave the cluster on shutdown
(`Shutdown without a Leave`) so that it can restore its state and leadership on the next start.
The logs show `shutdown complete` just before.

### 10.11 Logstash warnings: `Log destination ...:5000: connection failed`
order-service and product-service have a Logstash appender in `logback-spring.xml`, but the
project contains no Logstash server. These warnings are harmless; logs still go to the console
and to the `app-logs` volume.

### 10.12 Changes to the code are not visible
Rebuild the image: `docker compose up --build -d <service>`. A plain `docker compose up`
reuses the existing image.

### 10.13 Starting completely from scratch
```bash
docker compose down -v --rmi local    # removes containers, networks, volumes (ALL DATA) and project images
docker compose up --build
```

### 10.14 Supervision problems (Grafana, Prometheus, Loki, exporters)
See [supervision.md](supervision.md) §15.

---

## 11. Command reference

```bash
docker compose up --build                 # build + start (foreground, Ctrl+C to stop)
docker compose up --build -d --wait       # build + start in background, wait for health
docker compose down                       # stop + remove containers (keep data)
docker compose down -v                    # ... and delete volumes (ALL DATA)
docker compose ps                         # status
docker compose logs -f [service]          # logs
docker compose restart <service>          # restart one service
docker compose up --build -d <service>    # rebuild one service
docker compose exec <service> sh          # shell inside a container
docker compose exec account-db psql -U account_user -d account_db   # SQL shell
docker compose config                     # show the final configuration (.env values resolved; prints secrets!)
docker compose top                        # processes in each container
docker compose kill -s SIGHUP prometheus  # reload Prometheus configuration and rules
docker compose exec rabbitmq rabbitmqctl list_queues name messages_ready messages_unacknowledged consumers
docker compose logs -f order-event-consumer                          # events stored in MongoDB
```

RabbitMQ, MongoDB, Consul DNS and end-to-end diagnosis commands: [operations.md](operations.md).

Supervision checks and diagnostic commands: [supervision.md](supervision.md) §14.

---

## 12. Running the tests (outside Docker)

The image build skips tests because they start **Consul and PostgreSQL with Testcontainers**,
which needs access to a Docker daemon. Run them on your machine (JDK 21+, Maven, Docker running):

```bash
mvn test
```

Each test class starts its own throwaway `postgres:18.7-alpine` container; Flyway creates the
schema and demo data in it, exactly as in Docker Compose. Your Compose databases are not touched.
Tests exist for account-service (5), customer-service (3), product-service (2),
order-service (7: event publisher, unit + real RabbitMQ) and order-event-consumer (10: listener
unit tests + RabbitMQ/MongoDB integration); the original order and gateway test methods are
commented out in the original project. The new tests start `rabbitmq:4.4.1-management` and
`mongo:8.0.40` containers ([broker.md](broker.md) §12).
