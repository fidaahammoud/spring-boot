# Supervision and observability

This document describes the **monitoring and observability stack** of this project: what each
component does, how they are wired together, how to run, check and maintain them.
Everything below was deployed and tested on the running Docker Compose stack (December 2026,
Docker Engine 29.x on WSL2, Compose v5).

Related documents: [architecture.md](architecture.md) (whole system),
[installation.md](installation.md) (setup and commands), [gateway.md](gateway.md) (API gateway).

---

## 1. Overview

The supervision stack answers three questions:

| Question | Answered by | Where to look |
|---|---|---|
| Is everything **up and healthy**? | Consul health checks, Docker health, Prometheus `up`, alert rules | Consul UI, dashboards *Docker – Containers overview*, *Consul – Overview* and *Service – Overview* |
| **How much** does each component use / do? | Prometheus metrics (cAdvisor, Node Exporter, Spring Micrometer, postgres_exporter) | dashboards *Host – System*, *Docker*, *Databases*, *Service* |
| **What happened**? | Logs of every container, centralised in Loki | dashboard *Logs – Explorer*, Grafana Explore |

Key design choices:

- **One Compose file.** All supervision services are defined in the existing `docker-compose.yml`;
  configuration files live in `monitoring/` and `consul/`.
- **Consul is the service registry for everything.** The application services, the 4 PostgreSQL
  databases and the supervision components are registered in Consul with real health checks.
  **Prometheus discovers its scrape targets from Consul** (tag `metrics`), so no host name of a
  service or exporter is written in the Prometheus configuration.
- **`service_name` is the common key.** It is the Docker Compose service name, which is also the
  Consul service name. The same value labels logs (Loki), container metrics (cAdvisor),
  container states, application metrics and database metrics, so one value filters everything.
- **Least privilege.** Read-only Docker API proxy instead of mounting the Docker socket in Alloy;
  read-only `postgres_exporter` database role; read-only Consul token for Prometheus; dedicated
  Consul token for config-file registrations; database networks stay isolated.

---

## 2. Global architecture

```mermaid
flowchart LR
    subgraph host["Docker host (WSL2)"]
        sock[["/var/run/docker.sock"]]
        ne["node-exporter<br/>host network :9100"]
        subgraph api["docker-api-net (internal)"]
            proxy["docker-socket-proxy<br/>GET only"]
        end
        subgraph mon["monitoring-net"]
            prom["Prometheus :9090"]
            loki["Loki :3100"]
            graf["Grafana :3000"]
            alloy["Alloy :12345"]
            cad["cAdvisor :8080"]
            dse["docker-state-exporter<br/>(json_exporter) :7979"]
            pe["4 × postgres_exporter :9187"]
            consul["Consul :8500"]
        end
        subgraph cn["consul-net"]
            apps["account / customer /<br/>product / order-service<br/>/actuator/prometheus"]
            gw["gateway-service"]
        end
        dbs[("4 × PostgreSQL<br/>each on its own internal network")]
    end
    sock --> proxy
    proxy --> alloy & dse
    alloy -- "push logs" --> loki
    prom -- "service discovery (tag metrics)" --> consul
    prom -- scrape --> cad & dse & pe & apps & ne & loki & alloy & graf & consul
    pe -- "SQL (postgres_exporter role)" --> dbs
    consul -- "health checks" --> pe & prom & loki & graf & alloy & cad & dse & ne
    graf -- PromQL --> prom
    graf -- LogQL --> loki
    user([Operator]) -- "http://localhost:3000" --> graf
```

Consul and Prometheus are on both `consul-net` and `monitoring-net`; the exporters are on
`monitoring-net` and on their database's private network. cAdvisor reads host directories and
the Docker socket directly (see §5.3).

---

## 3. Components

| Component | Image | Role | Port (internal) | Published |
|---|---|---|---|---|
| Prometheus | `prom/prometheus:v3.16.0` | Collects and stores metrics, evaluates alert rules | 9090 | `127.0.0.1:9090` |
| Loki | `grafana/loki:3.7.11` | Stores and indexes logs | 3100 | – |
| Grafana | `grafana/grafana:13.3.2` | Dashboards, log and metric exploration | 3000 | `0.0.0.0:3000` (login) |
| Grafana Alloy | `grafana/alloy:v1.22.0` | Discovers containers, reads their logs, sends them to Loki | 12345 | – |
| cAdvisor | `ghcr.io/google/cadvisor:v0.61.1` | CPU / memory / network / disk I/O of each running container | 8080 | – |
| Node Exporter | `prom/node-exporter:v1.13.1` | Host CPU, memory, disks, filesystems, network, load | 9100 (host network) | host port 9100 |
| postgres_exporter ×4 | `prometheuscommunity/postgres-exporter:v0.21.1` | PostgreSQL metrics, one per database | 9187 | – |
| docker-state-exporter | `prometheuscommunity/json-exporter:v0.8.0` | State and health of **all** containers (also stopped ones) from the Docker API | 7979 | – |
| docker-socket-proxy | `tecnativa/docker-socket-proxy:v0.5.0` | Read-only filter in front of the Docker API | 2375 | – |
| `<db>-monitoring-init` ×4 | `postgres:18.7-alpine` | One-shot: creates/updates the `postgres_exporter` role | – | – |

Measured memory at rest: Grafana ~330 MB, Loki ~165 MB, Prometheus ~150 MB, cAdvisor ~100 MB,
Alloy ~95 MB, socket proxy ~35 MB, docker-state-exporter ~20 MB, Node Exporter ~20 MB,
each postgres_exporter ~10 MB (≈ 1 GB in total). Every container has a `mem_limit`.

---

## 4. Communication between services

| From | To | Protocol / port | Purpose |
|---|---|---|---|
| Prometheus | Consul `:8500` | HTTP, token `CONSUL_PROMETHEUS_TOKEN` | service discovery, Consul metrics |
| Prometheus | Spring services `:8080/actuator/prometheus` | HTTP (consul-net) | application metrics |
| Prometheus | `*-db-exporter:9187`, `cadvisor:8080`, `docker-state-exporter:7979`, `loki:3100`, `alloy:12345`, `grafana:3000`, itself | HTTP (monitoring-net) | metrics |
| Prometheus | `host.docker.internal:9100` | HTTP via the Docker host gateway | host metrics |
| postgres_exporter | its database `:5432` | PostgreSQL protocol, role `postgres_exporter` | database statistics |
| Consul | exporters and supervision components | HTTP / script checks (monitoring-net) | health checks |
| Alloy, docker-state-exporter | docker-socket-proxy `:2375` | HTTP (docker-api-net), GET only | container list, logs |
| Alloy | Loki `:3100/loki/api/v1/push` | HTTP | log shipping |
| Grafana | Prometheus `:9090`, Loki `:3100` | HTTP | queries |

---

## 5. Metrics

### 5.1 Prometheus

Configuration: `monitoring/prometheus/prometheus.yml`, rules: `monitoring/prometheus/rules/alerts.yml`.

- Scrape and rule-evaluation interval: **15 s** (timeout 10 s).
- Retention: `PROMETHEUS_RETENTION_TIME` (default **15d**) **and** `PROMETHEUS_RETENTION_SIZE`
  (default **5GB**), whichever is reached first. Data in the `prometheus-data` volume.
- Two scrape jobs in the configuration file:

| Job (config) | Targets | How |
|---|---|---|
| `consul-services` | every Consul service with the tag `metrics` | `consul_sd_configs` + relabelling |
| `consul` | Consul's own metrics (`/v1/agent/metrics?format=prometheus`) | static `consul:8500`, bearer token |

The `job` label of the discovered targets comes from the Consul metadata `metrics_job`:

| `job` | Consul service(s) | Metrics path |
|---|---|---|
| `spring-boot` | account-, customer-, product-, order-service, order-event-consumer | `/actuator/prometheus` |
| `rabbitmq` | rabbitmq (scrapes `rabbitmq:15692`, plugin rabbitmq_prometheus) | `/metrics` |
| `mongodb` | order-events-db (scrapes `order-events-db-exporter:9216`) | `/metrics` |
| `postgres` | account-db, customer-db, product-db, order-db (scrapes `<db>-exporter:9187`) | `/metrics` |
| `cadvisor` | cadvisor | `/metrics` |
| `node` | node-exporter | `/metrics` |
| `docker-state` | docker-state-exporter | `/probe?module=containers&target=…` |
| `prometheus`, `loki`, `alloy`, `grafana` | the supervision components themselves | `/metrics` |
| `consul` | Consul server (static job) | `/v1/agent/metrics` |

19 targets in total (16 before the event-driven part, + rabbitmq, mongodb, order-event-consumer);
all `up` after deployment. Details of the broker part: [broker.md](broker.md) §9.

**Relabelling rules** (consul-services job), in order:

| Consul data | Becomes |
|---|---|
| meta `metrics_address` | `__address__` (where to scrape; databases → their exporter) |
| meta `metrics_path` | `__metrics_path__` |
| meta `probe_module`, `probe_target` | URL parameters `module`, `target` (json_exporter) |
| meta `metrics_job` | `job` |
| service name | `service_name` |
| node meta `environment` | `environment` |
| meta `db_engine`, `db_name`, `owner_service`, `db_role` | labels of the same name |
| Consul health of the instance | `consul_health` (`passing` / `warning` / `critical`) on the synthetic `up` series **only**: it is dropped from scraped samples (`labeldrop`), so a health change does not create new series for every metric. `TargetDown` aggregates it away (`max without (consul_health) (up)`) so a health change does not restart its `for` period |

Metric relabelling then fixes the per-container series: for cAdvisor, `service_name` is replaced
by the container's Compose service (`com.docker.compose.service`, fallback: container name) and
`compose_project` is added; for docker-state, the leading `/` of Docker container names is removed.

**Adding a target:** register a service in Consul with the tag `metrics` (and the metadata above
if needed). A Spring service in `docker-compose.yml` gets it automatically from the shared
`x-spring-service` settings. No change to `prometheus.yml` is needed.

### 5.2 Alert rules

`monitoring/prometheus/rules/alerts.yml` (18 rules: the 9 below + the group `broker`, 7 rules
for RabbitMQ / MongoDB / the event pipeline, listed in [broker.md](broker.md) §9.3, + the group
`resilience`, 2 rules for the circuit breakers and bulkheads, listed in [resilience.md](resilience.md) §5). There is **no Alertmanager**: firing alerts
are visible in the Prometheus UI (*Alerts*), as the `ALERTS` metric and in the "Anomalies"
panels of the dashboards.

| Alert | Condition |
|---|---|
| `TargetDown` | a target cannot be scraped for 1 min |
| `ContainerUnhealthy` | a **running** container's Docker health check is `unhealthy` for 1 min |
| `ContainerRestarting` | more than 2 container starts in 15 min |
| `PostgresDown` | `pg_up == 0` for 30 s |
| `PostgresConnectionsHigh` | client connections > 80 % of `max_connections` for 5 min |
| `ContainerMemoryNearLimit` | working set > 90 % of the container's memory limit for 5 min |
| `HostHighCpu` | host CPU > 90 % for 10 min |
| `HostLowMemory` | < 10 % host memory available for 5 min |
| `HostLowDiskSpace` | < 10 % free on a filesystem for 5 min |

### 5.3 cAdvisor (container metrics)

- Reads cgroup statistics (`/sys`), Docker's data directory and the Docker socket (all read-only).
- Options: `--docker_only` (containers only), `--housekeeping_interval=15s`,
  `--store_container_labels=false` + `--whitelisted_container_labels=com.docker.compose.service,com.docker.compose.project`
  (only two labels, to keep cardinality low), unused metric groups disabled.
- Runs **unprivileged** (tested: privileged mode gave no additional metric on this host).
- Main metrics: `container_cpu_usage_seconds_total`, `container_memory_working_set_bytes`,
  `container_spec_memory_limit_bytes`, `container_network_{receive,transmit}_bytes_total`,
  `container_fs_{reads,writes}_bytes_total`, `container_start_time_seconds`.
- cAdvisor only sees **running** containers; states of all containers come from docker-state-exporter.
- Limitation: per-container filesystem **usage** (`container_fs_usage_bytes`) is not available with
  Docker 29's containerd image store; disk **I/O** is.

### 5.4 Node Exporter (host metrics)

- Runs with `network_mode: host` and `pid: host`, and reads the host root filesystem mounted
  read-only at `/host` (`--path.rootfs=/host`). Host networking is required to measure the host's
  network interfaces instead of the container's own.
- It therefore listens on the host's port `NODE_EXPORTER_PORT` (9100); Prometheus and Consul reach
  it through `host.docker.internal` (Docker host gateway, `extra_hosts`).
- Excluded mount points: pseudo filesystems, Docker's internal mounts, and WSL2 system mounts
  (`/usr/src/linux-headers-*` is a fixed-size image that is always 100 % full and caused a false
  `HostLowDiskSpace` alert; `/mnt/wslg/*` and `/usr/lib/wsl/*` mirror other disks).
- Main metrics: `node_cpu_seconds_total`, `node_load{1,5,15}`, `node_memory_*`,
  `node_filesystem_{avail,size}_bytes`, `node_disk_*`, `node_network_*`, `node_boot_time_seconds`.

### 5.5 Database exporters (postgres_exporter)

Database inventory (all registered in Consul, see §6.3):

| Consul service | Engine / version | Address (Docker DNS) | Database | Owner service | Exporter |
|---|---|---|---|---|---|
| `account-db` | PostgreSQL 18.7 | `account-db:5432` (account-db-net) | `account_db` | account-service | `account-db-exporter:9187` |
| `customer-db` | PostgreSQL 18.7 | `customer-db:5432` (customer-db-net) | `customer_db` | customer-service | `customer-db-exporter:9187` |
| `product-db` | PostgreSQL 18.7 | `product-db:5432` (product-db-net) | `product_db` | product-service | `product-db-exporter:9187` |
| `order-db` | PostgreSQL 18.7 | `order-db:5432` (order-db-net) | `order_db` | order-service | `order-db-exporter:9187` |

There is no other database engine in the project (no MySQL, MongoDB, Redis, Elasticsearch…),
so no other exporter is installed. There is no external database.

**One exporter per database**, on that database's private network and on `monitoring-net`:
this keeps the database-per-service isolation (no container joins two database networks).

**Technical account.** Each exporter connects as the role `postgres_exporter`:
`LOGIN`, member of the built-in **`pg_monitor`** role (read statistics views and settings),
`CONNECT` on its database, `CONNECTION LIMIT 3`, not superuser, cannot create anything,
**cannot read business tables** (tested: `permission denied for table account`). The password is
`POSTGRES_EXPORTER_PASSWORD` from `.env`, passed as an environment variable (not in the process
arguments). The role is created by the one-shot job `<db>-monitoring-init`
(`monitoring/postgres/create-monitoring-role.sh`), which is idempotent and works on existing
data volumes (the image's `docker-entrypoint-initdb.d` scripts would only run on an empty volume).

Collectors: the defaults (database, locks, replication, settings, stat_activity, stat_bgwriter,
stat_database, stat_user_tables, statio_user_tables, wal, roles…) plus `postmaster` (uptime),
`stat_checkpointer` (PostgreSQL 17+) and `long_running_transactions`. Collected:

| Need | Metrics |
|---|---|
| Health | `pg_up`, `pg_exporter_last_scrape_error`, `pg_scrape_collector_success` |
| Connections (total / active / available) | `pg_stat_activity_count{state}`, `pg_stat_database_numbackends`, `pg_settings_max_connections`, `pg_settings_superuser_reserved_connections` |
| Query statistics | `pg_stat_database_xact_commit/rollback`, `tup_fetched/returned/inserted/updated/deleted`, `pg_stat_user_tables_seq_scan/idx_scan` |
| Performance | cache hit (`blks_hit` / `blks_read`), `pg_stat_activity_max_tx_duration`, `pg_locks_count`, temp files, checkpoints |
| Errors | rollbacks, `pg_stat_database_deadlocks`, `pg_stat_database_conflicts` |
| Replication | `pg_replication_is_replica`, `pg_replication_lag_seconds` (all databases are standalone primaries) |
| Size / maintenance | `pg_database_size_bytes`, `pg_stat_user_tables_n_dead_tup`, `pg_wal_size_bytes` |
| Info | `pg_static{short_version}`, `pg_postmaster_start_time_seconds` |

Seen from the applications: HikariCP pool metrics (`hikaricp_connections_active/idle/pending/max`)
from the Spring services.

Not collected: per-query statistics (`pg_stat_statements`) would need
`shared_preload_libraries` in the databases and a restart; see §16.

### 5.6 Application metrics (Spring Boot)

- `micrometer-registry-prometheus` was added (runtime scope) to account, customer, product and
  order-service; `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,prometheus` exposes
  `/actuator/prometheus` on their **internal** port 8080.
- The gateway has a route (`block-actuator-prometheus`, order −1) that answers **404** for
  `/<anything>/actuator/prometheus`, so these metrics cannot be read from outside through the
  gateway ([gateway.md](gateway.md) §4.4).
- The **gateway** itself keeps only `health` exposed: its port is published on the host, so its own
  `/actuator/prometheus` would be public. It is therefore not scraped (no `metrics` tag); it is still
  monitored through cAdvisor, docker-state, Consul and its logs (see §16).
- Main metrics: `http_server_requests_seconds_*` (rate, errors, latency per URI and status),
  `jvm_memory_*`, `process_cpu_usage`, `hikaricp_connections_*`, `logback_events_total`.

### 5.7 Container states (docker-state-exporter)

`json_exporter` with module `containers` (`monitoring/json-exporter/config.yml`) reads
`GET /containers/json?all=1` through the socket proxy and produces:

| Metric | Labels |
|---|---|
| `docker_container_state_info` (=1) | `container_name`, `service_name`, `compose_service`, `compose_project`, `state` (running, exited, created, restarting, paused, dead) |
| `docker_container_health_info` (=1) | same + `health` (healthy, unhealthy, starting, none) |
| `docker_container_created_timestamp_seconds` | creation time |

Docker keeps the last health status of a **stopped** container, so "unhealthy" queries are
combined with `state="running"`.

---

## 6. Consul integration

### 6.1 Principles

- Consul is the single registry: applications, databases and supervision components.
- **No duplicates**: each service is registered once (verified: 1 instance per service name).
- **No secrets in metadata**: metadata is readable by every token with `service:read`. Tested: no
  password or token appears in the catalog.
- Environment: the Consul **node metadata** `environment` (set from `DEPLOYMENT_ENVIRONMENT` in
  `CONSUL_LOCAL_CONFIG`) applies to every service of the node and becomes the Prometheus label
  `environment`.

Registered services (21 checks, all passing after deployment):

| Consul service | Registered by | Tags | Health check |
|---|---|---|---|
| account-, customer-, product-, order-service | the application (Spring Cloud Consul, `CONSUL_APP_TOKEN`) | `spring-boot`, `metrics` | HTTP `/actuator/health` every 10 s (includes the database) |
| gateway-service | the application | `spring-boot` | HTTP `/actuator/health` |
| account-db, customer-db, product-db, order-db | `consul/config/services-databases.hcl` | `database`, `postgresql`, `metrics` | script check through the exporter, 15 s |
| prometheus | `consul/config/services-monitoring.hcl` | `monitoring`, `metrics` | HTTP `/-/ready` |
| loki | same | `monitoring`, `metrics` | HTTP `/ready` |
| grafana | same | `monitoring`, `metrics`, `ui` | HTTP `/api/health` |
| alloy | same | `monitoring`, `metrics` | HTTP `/-/ready` |
| cadvisor | same | `monitoring`, `metrics`, `exporter` | HTTP `/healthz` |
| node-exporter | same (address `host.docker.internal`) | `monitoring`, `metrics`, `exporter` | HTTP `/` |
| docker-state-exporter | same | `monitoring`, `metrics`, `exporter` | HTTP probe of the Docker API through the proxy, 30 s |
| order-event-consumer | the application | `spring-boot`, `metrics` | HTTP `/actuator/health` (includes RabbitMQ and MongoDB) |
| rabbitmq | `consul/config/services-broker.hcl` | `amqp`, `management`, `metrics`, `broker` | TCP `rabbitmq:5672` (10 s) + HTTP `:15692/metrics` (15 s) |
| order-events-db | same | `database`, `mongodb`, `metrics` | script check through the MongoDB exporter (`check-mongodb.sh`), 15 s |
| consul | Consul itself | – | serf health |

Not registered: `docker-socket-proxy` (internal network only, not meant to be discovered),
the one-shot jobs, and the PostgreSQL exporters as separate services (they are reached through
their database's metadata `metrics_address`, which avoids two entries per database).

### 6.2 Application services

Unchanged registration mechanism (Spring Cloud Consul, service name = Compose service name,
address = Docker DNS name, port 8080). Added through the shared `x-spring-service` settings in
`docker-compose.yml` (`SPRING_APPLICATION_JSON`):

- tags `spring-boot`, `metrics` (gateway: `spring-boot` only);
- metadata `metrics_path=/actuator/prometheus`, `metrics_job=spring-boot`.

### 6.3 Databases

`consul/config/services-databases.hcl` (loaded by the Consul server from `/consul/config`, mounted
read-only). Example entry:

```hcl
services {
  id      = "account-db"
  name    = "account-db"
  address = "account-db"        # what account-service uses (Docker DNS, account-db-net)
  port    = 5432
  tags    = ["database", "postgresql", "metrics"]
  meta {
    db_engine = "postgresql"   db_version = "18.7"   db_name = "account_db"
    db_role = "primary"        owner_service = "account-service"
    docker_network = "account-db-net"
    metrics_address = "account-db-exporter:9187"  metrics_path = "/metrics"  metrics_job = "postgres"
  }
  check {
    id = "account-db-postgres"   name = "PostgreSQL answers queries"
    args = ["/bin/sh", "/consul/scripts/check-postgres.sh", "account-db-exporter:9187"]
    interval = "15s"   timeout = "10s"
  }
}
```

Registration uses the agent token **`config_file_service_registration`** (Consul ≥ 1.17), set by
`consul-init` with `CONSUL_REGISTRATION_TOKEN` (policy `registration`: write on these exact service
names, read on nodes). It is persisted by `enable_token_persistence`, so registrations survive
restarts.

### 6.4 Health checks

| Kind | Used for | Why |
|---|---|---|
| HTTP | applications, supervision components | they expose a health/ready endpoint |
| **Script** (`args`) | databases | the database networks are isolated (`internal`, one per database); Consul cannot reach PostgreSQL directly and must not join those networks |

`consul/scripts/check-postgres.sh <exporter>` fetches the exporter's metrics; the exporter opens a
real connection, authenticates and runs SQL queries on every scrape, so **`pg_up 1` means the
engine accepts connections and answers queries**, not just "port open". Output examples:

```
OK: PostgreSQL 18.7.0 accepts connections and answers queries (checked through account-db-exporter:9187)
CRITICAL: PostgreSQL does not answer (pg_up=0 reported by product-db-exporter:9187); see: docker compose logs product-db
CRITICAL: exporter <name> unreachable, database state unknown: …
```

Script checks are enabled with `enable_local_script_checks = true` (`consul/config/server.hcl`):
only checks from **local configuration files** may run scripts; script checks sent through the
HTTP API remain refused.

Tested: stopping `product-db` turned the check **critical** (and `PostgresDown` fired) within
50 s; after `docker compose start product-db` it was **passing** again and the application recovered.

### 6.5 ACL tokens added

| Token (`.env`) | Policy (`consul/init/*.hcl`) | Rules | Used by |
|---|---|---|---|
| `CONSUL_REGISTRATION_TOKEN` | `registration` | `service "<db and supervision names>" write`, `node_prefix "" read` | Consul agent (`config_file_service_registration`) |
| `CONSUL_PROMETHEUS_TOKEN` | `prometheus` | `service_prefix "" read`, `node_prefix "" read`, `agent_prefix "" read` | Prometheus (Compose secret `/run/secrets/consul_prometheus_token`) |

Both are created idempotently by `consul-init`. The Prometheus token cannot write (tested: KV
write → 403) and is not in Prometheus' environment (it is a Compose secret file).

### 6.6 Discovery

- Prometheus: `consul_sd_configs` filtered on tag `metrics` (refresh 30 s).
- Applications: unchanged (Feign / gateway `lb://` resolve service names through Consul).
- Query by hand (management token): `curl -H "X-Consul-Token: …" localhost:8500/v1/catalog/service/account-db`.

---

## 7. Log collection (Loki + Alloy)

### 7.1 Loki

Configuration: `monitoring/loki/loki-config.yml`. Single binary, filesystem storage in the
`loki-data` volume, TSDB index (schema v13, daily index), single tenant (`auth_enabled: false`,
Loki is not published).

- **Retention**: `LOKI_RETENTION_PERIOD` (default `168h` = 7 days), applied by the compactor
  (every 10 min, deletions after a 2 h delay).
- `discover_log_levels: true`: Loki adds the structured-metadata field **`detected_level`**
  (`error`, `warn`, `info`, `debug`, `unknown`) to each line.
- Structured metadata, volume queries and pattern ingester (Grafana *Logs Drilldown*) enabled.
- Environment variables are expanded in the file (`-config.expand-env=true`); **never write the
  `${...}` syntax in a comment** of this file, Loki would fail to start.

### 7.2 Grafana Alloy

Configuration: `monitoring/alloy/config.alloy`.

1. `discovery.docker` lists running containers every 10 s **through `docker-socket-proxy`**
   (`tcp://docker-socket-proxy:2375`); Alloy never mounts the Docker socket.
2. `discovery.relabel` builds the labels (§8).
3. `loki.source.docker` follows the stdout/stderr of each container (all containers of the host).
4. `loki.process`:
   - removes ANSI colour codes (so `|= "ERROR"` also matches coloured lines);
   - for containers with the Docker label `monitoring.log-format=spring-boot` (all Spring
     services, via `x-spring-service`), joins **Java stack traces** into one entry: a new entry
     starts with a timestamp (`2026-12-07T10:00:00` or `10:00:00.000`). Tested: a 500 error
     produced one 58-line entry.
5. `loki.write` sends to `http://loki:3100/loki/api/v1/push` and adds `environment` and `host`.

Read positions are stored in the `alloy-data` volume: after a restart Alloy resumes where it
stopped (tested: no duplicate lines).

Limitation: Docker discovery only lists **running** containers, so one-shot jobs that finish in a
few seconds (`consul-init`, `*-monitoring-init`) may not have their logs in Loki. Use
`docker compose logs consul-init` for them.

---

## 8. Label standard and `service_name`

| Label | Value | Source |
|---|---|---|
| **`service_name`** | Compose service name (`account-service`, `order-db`, `grafana`…) | `com.docker.compose.service`; fallback: container name; last resort: `unknown` |
| `compose_service` | Compose service name (empty outside Compose) | `com.docker.compose.service` |
| `compose_project` | `sample-spring-cloud-consul` | `com.docker.compose.project` |
| `container_name` | e.g. `sample-spring-cloud-consul-account-service-1` | Docker container name |
| `environment` | `DEPLOYMENT_ENVIRONMENT` (`dev`) | Alloy environment variable |
| `host` | Docker host name (e.g. `LAPTOP-…`) | host's `/etc/hostname`, mounted read-only |
| `detected_level` | `error`, `warn`, `info`… (structured metadata, not an index label) | Loki |

Rules:

- `service_name` is the primary dimension of every dashboard and query; the same value is used in
  Consul and in Prometheus (`service_name` label on every metric).
- **Nothing is hard-coded**: no container or service name appears in the Alloy configuration.
  Tested: a new container labelled as Compose service `dyn-test` appeared in Loki as
  `service_name="dyn-test"`, and in Prometheus (docker-state, cAdvisor) without any change; a
  container started outside Compose received `service_name` = its container name.
- Container IDs, image names and log levels are **not** index labels (high cardinality / per-line
  values). Index labels have few distinct values: 22 `service_name` values on this stack.

---

## 9. LogQL examples

```logql
# All logs of a service
{service_name="account-service"}

# Errors of a service (text search)
{service_name="gateway-service"} |= "ERROR"

# Errors by detected level (also catches "ERROR", "Exception" lines detected by Loki)
{service_name="order-service"} | detected_level=~"error|fatal|critical"

# Service and environment
{service_name="product-service", environment="dev"}

# Exceptions of all Spring services (regex on the label)
{service_name=~".+-service"} |= "Exception"

# Number of lines per service over 5 minutes
sum by (service_name) (count_over_time({service_name=~".+"}[5m]))

# Errors per service per minute
sum by (service_name) (count_over_time({service_name=~".+"} | detected_level="error" [1m]))

# Lines per level for the databases
sum by (service_name, detected_level) (count_over_time({service_name=~".+-db"}[15m]))

# Health-check failures logged by Consul
{service_name="consul"} |= "Check is now critical"
```

Useful PromQL:

```promql
up                                                  # every target, 1 = scraped
pg_up                                               # database availability
sum by (service_name) (rate(container_cpu_usage_seconds_total{name!=""}[5m]))
sum by (service_name) (container_memory_working_set_bytes{name!=""})
count by (state) (docker_container_state_info)
sum by (service_name, state) (pg_stat_activity_count{backend_type="client backend"})
sum by (service_name, status) (rate(http_server_requests_seconds_count{uri!~"/actuator.*"}[5m]))
ALERTS{alertstate="firing"}
```

---

## 10. Grafana

### 10.1 Access

- URL: **http://localhost:3000** (`GRAFANA_HOST_PORT`).
- User `GRAFANA_ADMIN_USER` (default `admin`), password `GRAFANA_ADMIN_PASSWORD` from `.env`.
  These are applied **only on the first start** (empty `grafana-data` volume); afterwards change
  the password in the UI (*Profile → Change password*) or with
  `docker compose exec grafana grafana cli admin reset-admin-password <new>`.
- Sign-up and anonymous access are disabled; telemetry/update checks disabled.
- Home dashboard: *Docker – Containers overview*.

### 10.2 Data sources (provisioned)

`monitoring/grafana/provisioning/datasources/datasources.yml`:

| Name | uid | URL | Notes |
|---|---|---|---|
| Prometheus (default) | `prometheus` | `http://prometheus:9090` | `timeInterval: 15s`, POST queries |
| Loki | `loki` | `http://loki:3100` | `maxLines: 1000` |

Not editable in the UI (`editable: false`); both connection tests return OK.

### 10.3 Dashboards (provisioned)

`monitoring/grafana/provisioning/dashboards/dashboards.yml` loads every JSON file of
`monitoring/grafana/dashboards/` into the folder **Supervision** (rescanned every 30 s; UI changes
cannot be saved: edit the JSON files). All panels use real data; every panel query was executed
through Grafana's query API during validation.

| Dashboard (uid) | Variables | Content |
|---|---|---|
| **RabbitMQ - Overview (official)** (`rabbitmq-overview`) | `rabbitmq_cluster`, `endpoint` | official dashboard of the RabbitMQ team, adapted (broker.md §9.2) |
| **RabbitMQ - Order events pipeline** (`rabbitmq-order-events`) | `queue` | broker status, per-queue ready/unacked/consumers, DLQ, rates, application events, memory/disk, MongoDB, firing broker alerts (broker.md §9.2) |
| **Docker – Containers overview** (`docker-overview`) | `compose_project`, `service_name` | total / running / stopped / healthy / unhealthy / restarting counts; state + health table; anomalies (firing alerts, containers not running or unhealthy); CPU, memory, memory vs limit, restarts, network in/out, disk I/O per service |
| **Host – System** (`host-system`) | `instance` | CPU %, memory %, root disk %, load per core, cores/RAM, uptime; CPU by mode; load 1/5/15; memory and swap; disk space per mount point and free space table; disk throughput and busy time; network traffic and errors |
| **Logs – Explorer** (`logs`) | `service_name`, `environment`, `container_name`, `host` (from Loki), `search` (text) | lines, errors, warnings, services; volume per service and per level; errors per service; live log view prefixed with `[service_name]`; error and warning panels |
| **Databases – PostgreSQL** (`databases`) | `database` (Consul service name, from `pg_up`) | status (UP/DOWN), uptime, role; inventory table (version, address, owner, size); connections by state, used/max, available, active; HikariCP pools; transactions, rows, cache hit, longest transaction, locks, seq/index scans; rollbacks/deadlocks/conflicts, temp files, dead tuples, exporter errors; replication lag, WAL, checkpoints; container CPU/memory |
| **Consul – Overview** (`consul-overview`) | none | cluster & Raft (scraped, leader, autopilot, failure tolerance, servers/members, leadership changes, version; commit and FSM apply latency, writes, log index, thread saturation); catalog & health (services, instances, nodes; passing/warning/critical counts from `up{consul_health}`, health table, unhealthy services, registrations); RPC, HTTP API and ACL (rates, latency per endpoint, blocking queries, errors, ACL-blocked registrations, token cache); Consul runtime (uptime, CPU, memory, goroutines, file descriptors, GC); Prometheus discovery (discovered targets up/down, SD failures, Consul queries, config reload) |
| **Resilience - Circuit breakers** (`resilience`) | `service` (caller) | circuit state per caller → dependency and over time, failure / slow-call rates, calls by outcome, calls refused by an open circuit, retries, call duration, bulkhead usage (resilience.md §5) |
| **Service – Overview** (`service-overview`) | `service_name` (single) | container state, Docker health, scraped by Prometheus, uptime, errors in logs, firing alerts; CPU, memory vs limit, network; HTTP rate, errors, response time, JVM heap, Hikari pool, logback events (Spring services); log volume by level, recent errors, recent events |

Variables are queried dynamically (Loki label values / Prometheus `label_values`), so new
services appear automatically. Units: bytes, bytes/s, %, seconds, req/s as appropriate.

---

## 11. Volumes and persistence

| Volume | Container path | Content | Tested after container re-creation |
|---|---|---|---|
| `prometheus-data` | `/prometheus` | TSDB | same sample count over a fixed past window |
| `loki-data` | `/loki` | chunks, index, compactor | all lines still queryable |
| `grafana-data` | `/var/lib/grafana` | users, preferences, annotations (SQLite) | annotation + preference kept, 5 dashboards present |
| `alloy-data` | `/var/lib/alloy/data` | read positions | no duplicate lines after restart |

Bind mounts (read-only): `monitoring/**` configuration files, `consul/config/services-*.hcl`,
`consul/scripts/`, host `/etc/hostname` (Alloy), host directories for cAdvisor / Node Exporter,
the Docker socket (proxy and cAdvisor only).

`docker compose down` keeps all volumes; `docker compose down -v` deletes them (all metrics, logs,
Grafana users **and** the databases and Consul data).

---

## 12. Ports

| Port | Bound to | Service | Authentication |
|---|---|---|---|
| 8080 | all interfaces | gateway-service (unchanged) | none (application) |
| 8500 | all interfaces | Consul UI/API (unchanged) | ACL token |
| **3000** | all interfaces | **Grafana** | login |
| **9090** | **127.0.0.1 only** | **Prometheus** UI/API | none, hence loopback only |
| **9100** | host network (all interfaces) | **Node Exporter** | none (read-only host metrics) |
| 3100, 12345, 8080 (cAdvisor), 9187, 7979, 2375 | not published | Loki, Alloy, cAdvisor, exporters, proxy | – |

Change them with `GRAFANA_HOST_PORT`, `PROMETHEUS_HOST_PORT`, `NODE_EXPORTER_PORT` in `.env`.

---

## 13. Docker networks

| Network | Type | Members |
|---|---|---|
| `consul-net` (existing) | bridge | consul, consul-init, 5 Spring services, **prometheus** |
| `monitoring-net` (new) | bridge | prometheus, loki, grafana, alloy, cadvisor, docker-state-exporter, 4 db exporters, **consul** |
| `docker-api-net` (new) | bridge, `internal` | docker-socket-proxy, alloy, docker-state-exporter |
| `account-db-net`, … `order-db-net` (existing) | bridge, `internal` | the database, its service, **its exporter** and **its monitoring-init job** |
| host network | – | node-exporter |

Tested isolation: an exporter cannot resolve another database; Grafana and Prometheus cannot
reach any database; Grafana cannot reach the Docker proxy; the proxy answers **403** to any write
(`POST …/stop`) and to non-allowed endpoints (`/images`).

---

## 14. Operations

### 14.1 Configuration (`.env`)

| Variable | Default | Purpose |
|---|---|---|
| `CONSUL_REGISTRATION_TOKEN` | – (UUID, required) | token for config-file registrations |
| `CONSUL_PROMETHEUS_TOKEN` | – (UUID, required) | Prometheus' read-only Consul token |
| `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` | `admin` / – (required) | first Grafana administrator |
| `POSTGRES_EXPORTER_PASSWORD` | – (required) | password of the `postgres_exporter` role |
| `DEPLOYMENT_ENVIRONMENT` | `dev` | `environment` label / Consul node metadata |
| `GRAFANA_HOST_PORT`, `PROMETHEUS_HOST_PORT`, `NODE_EXPORTER_PORT` | 3000, 9090, 9100 | ports |
| `PROMETHEUS_RETENTION_TIME`, `PROMETHEUS_RETENTION_SIZE`, `LOKI_RETENTION_PERIOD` | 15d, 5GB, 168h | retention |

Generate the secrets (Linux/WSL/macOS):

```bash
for v in CONSUL_REGISTRATION_TOKEN CONSUL_PROMETHEUS_TOKEN; do
  sed -i "s/^$v=.*/$v=$(cat /proc/sys/kernel/random/uuid)/" .env; done
sed -i "s/^GRAFANA_ADMIN_PASSWORD=.*/GRAFANA_ADMIN_PASSWORD=$(openssl rand -hex 16)/" .env
sed -i "s/^POSTGRES_EXPORTER_PASSWORD=.*/POSTGRES_EXPORTER_PASSWORD=$(openssl rand -hex 24)/" .env
```

### 14.2 Start

```bash
docker compose up -d --build --wait        # whole stack, including supervision (~35 s once built)
```

Startup order: Consul → consul-init (tokens) → Prometheus; databases → `<db>-monitoring-init` →
exporters; Loki + proxy → Alloy; Prometheus + Loki → Grafana. Applications start as before.

### 14.3 Stop

```bash
docker compose down                         # everything; data volumes are kept
docker compose stop prometheus loki grafana alloy cadvisor node-exporter \
  docker-state-exporter docker-socket-proxy \
  account-db-exporter customer-db-exporter product-db-exporter order-db-exporter
                                            # supervision only; applications keep running
```

Stopping supervision does not affect the applications. The Consul checks of stopped components
turn critical (expected).

### 14.4 Restart / reload

```bash
docker compose restart grafana              # one component
docker compose kill -s SIGHUP prometheus    # reload prometheus.yml and alert rules without restart
docker compose restart alloy loki           # after editing their configuration
docker compose restart consul               # after editing consul/config/*.hcl (or: consul reload)
docker compose up -d                        # after editing docker-compose.yml (recreates what changed)
```

Dashboards: edit the JSON files; Grafana reloads them within 30 s.

### 14.5 Verify that everything works

```bash
docker compose ps                                           # all Up / healthy, init jobs Exited (0)
set -a; . ./.env; set +a
# Consul: every check passing
curl -s -H "X-Consul-Token: $CONSUL_MANAGEMENT_TOKEN" localhost:8500/v1/health/state/any \
  | grep -o '"Status":"[a-z]*"' | sort | uniq -c
# Prometheus: every target up
curl -s localhost:9090/api/v1/targets | grep -o '"health":"[a-z]*"' | sort | uniq -c
curl -s localhost:9090/api/v1/query --data-urlencode 'query=pg_up'
# Loki: services that sent logs
docker compose exec grafana curl -s http://loki:3100/loki/api/v1/label/service_name/values
# Grafana: data sources
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" localhost:3000/api/datasources/uid/prometheus/health
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" localhost:3000/api/datasources/uid/loki/health
# The gateway must hide the metrics
curl -u "admin:$APP_ADMIN_PASSWORD" -s -o /dev/null -w '%{http_code}\n' localhost:8080/account/actuator/prometheus   # 404
```

Expected: 21 passing Consul checks, 19 `up` targets, 4 × `pg_up 1`, two `OK` data sources.
(Broker checks: [operations.md](operations.md).)

### 14.6 Diagnostic commands

```bash
docker compose logs -f alloy                        # discovery / shipping errors
docker compose logs loki | grep -i error
docker compose logs prometheus | grep -i -E 'error|warn'
docker compose logs account-db-exporter             # database connection errors
docker compose logs account-db-monitoring-init      # role creation
docker compose exec consul consul members           # (needs a token for most commands)
curl -s localhost:9090/api/v1/alerts                # firing alerts
curl -s localhost:9090/api/v1/rules                 # rule health
docker compose exec docker-state-exporter wget -qO- \
  'http://localhost:7979/probe?module=containers&target=http://docker-socket-proxy:2375/containers/json?all=1' | head
docker compose exec grafana curl -s http://alloy:12345/-/ready     # Alloy UI is at http://alloy:12345 inside Docker
docker stats --no-stream                            # memory vs limits
```

---

## 15. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `required variable CONSUL_REGISTRATION_TOKEN … is missing` (or another supervision variable) | Add the new variables to `.env` (see `.env.example`, §14.1). |
| `node-exporter: path / is mounted on / but it is not a shared or slave mount` | Do not add `rslave` to the `/:/host` mount on WSL2 (the root mount is private). |
| Loki restarts with `failed parsing config: unable to parse variable name` | A `${…}` sequence in `loki-config.yml`, including in a comment. |
| Alloy logs `403 Forbidden` from the Docker daemon | The proxy refuses an endpoint: Docker discovery needs `CONTAINERS=1` and `NETWORKS=1`. |
| Database check critical: `exporter … unreachable` | The exporter is down: `docker compose ps <db>-exporter`, `docker compose logs <db>-exporter`. |
| Database check critical: `pg_up=0` | The database is down, or the role password is wrong: `docker compose logs <db>`; re-run `docker compose up <db>-monitoring-init` after changing `POSTGRES_EXPORTER_PASSWORD`, then restart the exporter. |
| Database services missing in Consul | `consul-init` failed or the registration token was not applied: `docker compose logs consul-init`, then `docker compose up consul-init`. |
| A Prometheus target is `down` | Check the Consul entry (address, `metrics_*` metadata) and that the container is on `monitoring-net` or `consul-net`. |
| Prometheus has no targets at all | Wrong `CONSUL_PROMETHEUS_TOKEN` (not created): `docker compose logs prometheus | grep -i consul`. |
| No logs for a new container | Alloy rediscovers every 10 s; check `docker compose logs alloy`. One-shot containers that exit in seconds may be missed (§7.2). |
| Grafana login refused after changing `GRAFANA_ADMIN_PASSWORD` | The password is only used on first start; reset it with `grafana cli admin reset-admin-password`. |
| Grafana: "Cannot save provisioned dashboard" | Expected; edit `monitoring/grafana/dashboards/*.json`. |
| `HostLowDiskSpace` on a mount you don't care about | Add it to `--collector.filesystem.mount-points-exclude` of node-exporter. |
| Port 3000 / 9090 / 9100 already in use | Change `GRAFANA_HOST_PORT` / `PROMETHEUS_HOST_PORT` / `NODE_EXPORTER_PORT`. |
| `postgres_exporter`: `Error loading config … postgres_exporter.yml` warning | Harmless: that optional file is only for multi-target auth modules. |

---

## 16. Maintenance and evolution

- **Add an application service**: define it in `docker-compose.yml` with `<<: *spring-service`; it
  registers in Consul with the `metrics` tag, gets scraped, and its logs are labelled
  automatically. Add its name to `consul/init/app-services-policy.hcl` (existing rule).
- **Add a non-Spring service with metrics**: add a `services { … tags = ["metrics"] … }` block to
  `consul/config/services-monitoring.hcl` and its name to `consul/init/registration-policy.hcl`,
  then `docker compose up consul-init` and restart Consul.
- **Add a database**: Compose service + `<db>-monitoring-init` + `<db>-exporter` (copy an existing
  set), a block in `services-databases.hcl`, its name in `registration-policy.hcl`. For another
  engine use its exporter (e.g. `mysqld_exporter`, `redis_exporter`) and an adapted check script.
- **Upgrade images**: change the tags in `docker-compose.yml`, `docker compose pull`, `docker compose up -d`.
  Read the release notes of Loki (schema/config changes) and Grafana before major upgrades.
- **Retention / disk**: adjust the `*_RETENTION_*` variables; Prometheus also enforces the size limit.
- **Alerting**: add Alertmanager (or Grafana alerting contact points) to send notifications; rules
  are already defined.
- **Query statistics**: enable `pg_stat_statements` (needs `shared_preload_libraries` and a database
  restart) and the exporter's `--collector.stat_statements`.
- **Gateway metrics**: to scrape the gateway safely, move its actuator to a separate, unpublished
  management port (`MANAGEMENT_SERVER_PORT`); Spring Cloud Consul then registers an extra
  `gateway-service-management` service, which needs its own ACL rule.
- **Tracing**: the services already include the Micrometer OpenTelemetry bridge; adding Tempo and an
  OTLP exporter would complete metrics + logs with traces.
- **Backups**: Grafana content to keep is in the JSON files (dashboards) and `grafana-data` (users).
  Metrics and logs are operational data with limited retention; back up their volumes only if needed.

---

## 17. Files of the supervision stack

| File | Purpose |
|---|---|
| `docker-compose.yml` | all services (supervision section at the end), networks, volumes, secret |
| `.env.example` | supervision variables (section "Supervision") |
| `monitoring/prometheus/prometheus.yml` | scrape configuration (Consul discovery) |
| `monitoring/prometheus/rules/alerts.yml` | alert rules |
| `monitoring/loki/loki-config.yml` | Loki |
| `monitoring/alloy/config.alloy` | log discovery, labels, processing |
| `monitoring/grafana/provisioning/datasources/datasources.yml` | data sources |
| `monitoring/grafana/provisioning/dashboards/dashboards.yml` | dashboard provider |
| `monitoring/grafana/dashboards/*.json` | the 8 dashboards (2 for RabbitMQ, see broker.md) |
| `monitoring/json-exporter/config.yml` | Docker container states → metrics |
| `monitoring/postgres/create-monitoring-role.sh` | `postgres_exporter` role |
| `consul/config/server.hcl` | + script checks (local files only), + Prometheus telemetry |
| `consul/config/services-databases.hcl` | database registrations and checks |
| `consul/config/services-monitoring.hcl` | supervision component registrations |
| `consul/config/services-broker.hcl`, `consul/scripts/check-mongodb.sh` | RabbitMQ and MongoDB registrations and checks ([broker.md](broker.md)) |
| `consul/scripts/check-postgres.sh` | database health check |
| `consul/init/registration-policy.hcl`, `prometheus-policy.hcl`, `init-acl.sh` | new ACL policies/tokens |
| `*/pom.xml` (4 data services) | + `micrometer-registry-prometheus` |
| `gateway-service/src/main/resources/application.yml` | + route blocking `/*/actuator/prometheus` |
