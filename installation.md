# Installation Guide: Running the Project with Docker Compose

This guide explains how to build, configure, start, stop and troubleshoot the whole
system (Consul + 5 Spring Boot microservices) with **Docker Compose**.
For *how* the system is designed, see [architecture.md](architecture.md).

---

## 1. Prerequisites

| Software | Version (tested) | Notes |
|---|---|---|
| Docker Engine | 29.x (tested with 29.9.3) | Linux, Docker Desktop (macOS/Windows) or WSL2 |
| Docker Compose | v2.20+ plugin (tested with v5.7.1) | Use `docker compose` (with a space), not the legacy `docker-compose` |
| Git | any | to clone the repository |
| A UUID generator | any | `/proc/sys/kernel/random/uuid` (Linux/WSL), `uuidgen` (macOS) or PowerShell `[guid]::NewGuid()` |

You do **not** need Java or Maven on your machine: the images compile the code inside
Docker with JDK 21. (To run the unit tests outside Docker you need JDK 21+ and Maven, see §11.)

**Resources:** about 2 GB of free RAM (5 JVMs at most 512 MB each, plus Consul
using about 100 MB) and about 3 GB of disk for images and build cache.

**Free host ports:** `8080` (API gateway) and `8500` (Consul UI/API). Both can be changed in `.env`.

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

# Replace the three placeholder tokens with fresh random UUIDs (Linux / WSL / macOS).
# Uses the Linux kernel generator, or `uuidgen` where /proc is not available (macOS):
gen_uuid() { cat /proc/sys/kernel/random/uuid 2>/dev/null || uuidgen | tr 'A-Z' 'a-z'; }
for v in CONSUL_MANAGEMENT_TOKEN CONSUL_AGENT_TOKEN CONSUL_APP_TOKEN; do
  sed -i.bak "s/^$v=.*/$v=$(gen_uuid)/" .env
done
rm -f .env.bak
chmod 600 .env
grep TOKEN .env     # check: three different, non-empty UUIDs
```

> The three tokens **must be different** and **must be UUIDs** (Consul requirement).
> On Windows without WSL, generate them in PowerShell with `[guid]::NewGuid()` and edit `.env` by hand.

### 2.2 Environment variables

| Variable | Required | Default | Purpose |
|---|---|---|---|
| `CONSUL_MANAGEMENT_TOKEN` | yes | – | Consul **admin** token. You use it to **log in to the Consul UI**. Consul reads it only on its very first start (see §9.3) |
| `CONSUL_AGENT_TOKEN` | yes | – | Token of the Consul agent itself (node registration) |
| `CONSUL_APP_TOKEN` | yes | – | Limited token used by the 5 Spring Boot services (register their own name, read the catalog, read `config/`) |
| `CONSUL_HOST_PORT` | no | `8500` | Host port for the Consul UI/API |
| `GATEWAY_HOST_PORT` | no | `8080` | Host port for the API gateway |

If a required variable is missing, Compose stops immediately with a clear message, e.g.
`required variable CONSUL_APP_TOKEN is missing a value: set CONSUL_APP_TOKEN in .env`.

---

## 3. Build and start

```bash
docker compose up --build
```

What happens, in order:

1. **Build**: the shared `Dockerfile` compiles each of the 5 modules with Maven
   and creates the images `sample-spring-cloud-consul/<service>:1.2`.
   The first build downloads all Maven dependencies (≈5 min); later builds take seconds
   thanks to a BuildKit cache.
2. **consul** starts and becomes *healthy* when it has elected a leader.
3. **consul-init** creates the ACL policies and tokens, then exits with code 0.
4. **account / customer / product / order-service** start, register in Consul and become *healthy*.
5. **gateway-service** starts last and is published on `localhost:8080`.

From a clean machine with a warm Maven cache, everything is healthy in about **75 seconds**.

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
account-service    Up (healthy)
consul             Up (healthy)
consul-init        Exited (0)          <- normal: it is a one-shot job
customer-service   Up (healthy)
gateway-service    Up (healthy)
order-service      Up (healthy)
product-service    Up (healthy)
```

---

## 4. Access the application and management UI

| What | URL | Credentials |
|---|---|---|
| **API gateway** (the application) | http://localhost:8080 | none |
| **Consul Web UI** | http://localhost:8500/ui | the `CONSUL_MANAGEMENT_TOKEN` value from `.env` |
| Consul HTTP API | http://localhost:8500/v1/... | header `X-Consul-Token: <token>` |

The individual microservices are **not** published on the host. They are reachable only
through the gateway (or from inside the Docker network).

### 4.1 Try the application

```bash
# Read data (in-memory seed data)
curl localhost:8080/account/1
curl localhost:8080/customer/1
curl localhost:8080/product/1
curl localhost:8080/customer/withAccounts/1     # customer-service calls account-service

# Create an order (order-service calls product, customer and account services)
curl -X POST localhost:8080/order/ -H 'Content-Type: application/json' \
     -d '{"customerId":2,"productIds":[1,3]}'
# -> {"id":1,"status":"ACCEPTED","price":2850,"accountId":4,...}

# Accept the order: withdraws the price from the account
curl -X PUT localhost:8080/order/1
# -> {"id":1,"status":"DONE",...}

curl localhost:8080/account/4                   # balance reduced by 2850
```

| Gateway path | Forwarded to | Example |
|---|---|---|
| `/account/**` | account-service | `GET /account/1`, `GET /account/customer/1`, `PUT /account/withdraw/1/100` |
| `/customer/**` | customer-service | `GET /customer/1`, `GET /customer/withAccounts/1` |
| `/product/**` | product-service | `GET /product/1`, `POST /product/ids` with body `[1,2]` |
| `/order/**` | order-service | `POST /order/`, `PUT /order/{id}` |

The gateway removes the prefix: `/order/1` becomes `/1` on order-service.

### 4.2 Use the Consul UI

1. Open http://localhost:8500/ui. Without logging in you see almost nothing (ACL `default_policy = deny`).
2. Click **Log in** (top right) and paste your management token:
   ```bash
   grep CONSUL_MANAGEMENT_TOKEN .env
   ```
3. Useful pages:
   - **Services**: all 5 services, their container IPs and health checks (green = passing).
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
```

Services also watch these keys and refresh automatically. Properties bound at startup
(like the one above) need a restart.

---

## 5. Stop, restart and rebuild

| Goal | Command |
|---|---|
| Stop and remove all containers + network (**data kept**) | `docker compose down` |
| Stop **and delete all data** (Consul KV/ACL, logs) | `docker compose down -v` |
| Stop without removing containers | `docker compose stop` |
| Start stopped containers again | `docker compose start` |
| Restart one service | `docker compose restart order-service` |
| Rebuild and restart after code changes | `docker compose up --build -d` |
| Rebuild only one service | `docker compose up --build -d order-service` |
| Force rebuild without layer cache | `docker compose build --no-cache && docker compose up -d` |
| Remove the project's images too | `docker compose down --rmi local` |

`docker compose up --build` only rebuilds images whose inputs changed. Thanks to the
Dockerfile layout, changing `order-service/src` rebuilds only the order-service image.

---

## 6. Logs and status

```bash
docker compose ps                              # status + health of every container
docker compose logs -f                         # follow all logs
docker compose logs -f order-service           # follow one service
docker compose logs --since 5m gateway-service # last 5 minutes
docker compose logs consul-init                # result of the ACL setup job
docker stats $(docker compose ps -q)           # live CPU / memory usage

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

## 7. Docker networks, ports and volumes in this project

### 7.1 Network

All containers join one user-defined bridge network, `sample-spring-cloud-consul_consul-net`.
On a user-defined network Docker runs an internal DNS server, so a container can reach
another one **by its service name**: the services call `http://consul:8500`.
Containers get private IPs such as `172.19.0.x`; each Spring service registers that IP
in Consul, and other services and the gateway call it directly.

```bash
docker network inspect sample-spring-cloud-consul_consul-net
```

### 7.2 Internal vs. published ports

| Container | Internal (container) port | Published on host |
|---|---|---|
| gateway-service | 8080 | **`localhost:${GATEWAY_HOST_PORT:-8080}`** |
| consul | 8500 (HTTP/UI), 8300–8302 (cluster), 8600 (DNS) | **`localhost:${CONSUL_HOST_PORT:-8500}`** (8500 only) |
| account / customer / product / order-service | 8080 | not published |

All 4 business services listen on the **same** port 8080 without conflict, because each
container has its own network namespace (its own IP). `ports: "8080:8080"` in the compose
file means `host:container`: setting `GATEWAY_HOST_PORT=9090` makes the gateway available at
`localhost:9090` while it still listens on 8080 inside Docker.

### 7.3 Volumes and persistent data

| Volume | Mounted at | Contains | Survives `down`? | Survives `down -v`? |
|---|---|---|---|---|
| `sample-spring-cloud-consul_consul-data` | `/consul/data` in consul | Consul KV config, service catalog, **ACL tokens and policies** | ✅ | ❌ |
| `sample-spring-cloud-consul_app-logs` | `/app/logs` in the apps | logback log files | ✅ | ❌ |

> **Application data (accounts, customers, products, orders) is not persisted.**
> The services keep it in Java lists in memory, by design of the project. Every restart of a
> service restores its seed data (e.g. balances back to 50000, order IDs starting at 1).

Inspect or back up a volume:

```bash
docker volume ls --filter label=com.docker.compose.project=sample-spring-cloud-consul
docker run --rm -v sample-spring-cloud-consul_consul-data:/data -v "$PWD":/backup alpine:3.22 \
       tar czf /backup/consul-data-backup.tgz -C /data .
```

Bind mounts (read-only files from the repository): `consul/config/server.hcl` (Consul server
configuration) and `consul/init/` (the ACL setup script and policies).

---

## 8. Project files related to Docker

| File | Purpose |
|---|---|
| `Dockerfile` | Shared multi-stage build for all 5 modules (`--build-arg MODULE=<module>`) |
| `.dockerignore` | Keeps `target/`, `.git`, `.env`, docs and IDE files out of the build context |
| `docker-compose.yml` | All services, network, volumes, health checks and startup order |
| `.env.example` / `.env` | Template / your local secrets and ports |
| `consul/config/server.hcl` | Consul server settings (single node, UI, ACL deny-by-default) |
| `consul/init/init-acl.sh` | Idempotent ACL setup run by `consul-init` |
| `consul/init/*-policy.hcl` | ACL rules for the agent and the applications |

---

## 9. Troubleshooting

### 9.1 `Bind for 0.0.0.0:8080 failed: port is already allocated`
Another process uses the port. Find it with `ss -ltnp | grep 8080` (Linux) or change the port in `.env`:
`GATEWAY_HOST_PORT=9080` (or `CONSUL_HOST_PORT=9500`), then `docker compose up -d`.

### 9.2 `required variable CONSUL_..._TOKEN is missing a value`
The `.env` file is missing or incomplete. Create it as described in §2.1.

### 9.3 `consul-init` fails: "management token rejected after 60s"
Consul reads `CONSUL_MANAGEMENT_TOKEN` **only on its first start** and then stores the ACL
state in the `consul-data` volume. If you changed the token in `.env` afterwards, the volume
still holds the old one. Either put the old value back, or reset Consul's data
(this deletes KV entries you created):

```bash
docker compose down -v
docker compose up --build
```

### 9.4 A service stays `unhealthy` / restarts in a loop
```bash
docker compose logs <service> | grep -E "ERROR|Caused by" | head
docker inspect --format '{{json .State.Health}}' sample-spring-cloud-consul-<service>-1
```
- `Error registering service with consul ... 403`: wrong `CONSUL_APP_TOKEN`, or `consul-init`
  did not run successfully (`docker compose logs consul-init`).
- `I/O error on PUT .../v1/agent/service/register`: Consul is not reachable. A Spring service
  **cannot start without Consul** (registration failure is fatal), which is why Compose waits for
  `consul` to be healthy first.
- `Killed` / exit code 137 / `OOMKilled: true`: out of memory. Raise `mem_limit` in `docker-compose.yml`.

### 9.5 The gateway returns `503 Service Unavailable`
The target service has no registered instance (stopped, crashed or still starting).
Check `docker compose ps` and the **Services** page in the Consul UI. When the service is
healthy again the gateway recovers automatically within a few seconds.

### 9.6 The gateway returns `404` for a valid-looking URL
Only the prefixes `/account`, `/customer`, `/product` and `/order` are routed. URLs such as
`/order-service/...` (service-ID based) are intentionally **not** exposed (see architecture.md §8).
Note that the order-creation endpoint has a trailing slash: `POST /order/`.

### 9.7 Consul shows `exited with code 1` after `docker compose down`
This is expected. A Consul **server** does not leave the cluster on shutdown
(`Shutdown without a Leave`) so that it can restore its state and leadership on the next start.
The logs show `shutdown complete` just before.

### 9.8 Logstash warnings: `Log destination localhost:5000: connection failed`
order-service and product-service have a Logstash appender in `logback-spring.xml`, but the
project contains no Logstash server. These warnings are harmless; logs still go to the console
and to the `app-logs` volume.

### 9.9 Changes to the code are not visible
Rebuild the image: `docker compose up --build -d <service>`. A plain `docker compose up`
reuses the existing image.

### 9.10 Starting completely from scratch
```bash
docker compose down -v --rmi local    # removes containers, network, volumes and project images
docker compose up --build
```

---

## 10. Command reference

```bash
docker compose up --build                 # build + start (foreground, Ctrl+C to stop)
docker compose up --build -d --wait       # build + start in background, wait for health
docker compose down                       # stop + remove containers (keep data)
docker compose down -v                    # ... and delete volumes
docker compose ps                         # status
docker compose logs -f [service]          # logs
docker compose restart <service>          # restart one service
docker compose up --build -d <service>    # rebuild one service
docker compose exec <service> sh          # shell inside a container
docker compose config                     # show the final configuration (.env values resolved; prints secrets!)
docker compose top                        # processes in each container
```

---

## 11. Running the unit tests (outside Docker)

The image build skips tests because they start Consul with Testcontainers, which needs
access to a Docker daemon. Run them on your machine (JDK 21+, Maven, Docker running):

```bash
mvn test
```
