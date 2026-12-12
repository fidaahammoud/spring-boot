# Event-driven architecture: RabbitMQ, order-event-consumer and MongoDB

Every time an order is created, **order-service** publishes an `order.created` event to
**RabbitMQ**. A dedicated service, **order-event-consumer**, consumes those events and stores
them in **MongoDB** (collection `order_events`). order-service never touches MongoDB.

RabbitMQ and MongoDB are registered in **Consul**, scraped by **Prometheus** (discovered
through Consul) and shown in two **Grafana** dashboards, with alert rules.

> Day-to-day commands (RabbitMQ, MongoDB, Consul, Prometheus, Grafana, end-to-end diagnosis):
> **[operations.md](operations.md)**.

Contents

1. [Architecture](#1-architecture)
2. [Components, URLs and ports](#2-components-urls-and-ports)
3. [RabbitMQ configuration](#3-rabbitmq-configuration)
4. [Message format](#4-message-format)
5. [Producer: order-service](#5-producer-order-service)
6. [Consumer: order-event-consumer](#6-consumer-order-event-consumer)
7. [MongoDB data model](#7-mongodb-data-model)
8. [Registration in Consul](#8-registration-in-consul)
9. [Monitoring: Prometheus, Grafana, alerts](#9-monitoring-prometheus-grafana-alerts)
10. [Failure behaviour](#10-failure-behaviour)
11. [Configuration reference](#11-configuration-reference)
12. [Tests](#12-tests)
13. [Decisions and assumptions](#13-decisions-and-assumptions)
14. [Known limitations](#14-known-limitations)
15. [Files](#15-files)

---

## 1. Architecture

```mermaid
flowchart LR
    client([Client]) -->|POST /order/| gw[gateway-service :8080]
    gw -->|lb://order-service| os[order-service]
    os -->|JPA| odb[(order-db<br/>PostgreSQL)]
    os -->|"publish order.created<br/>(persistent, confirmed)"| ex{{exchange<br/>orders · topic}}

    subgraph rabbit [RabbitMQ 4.4.1 · rabbitmq]
        ex -->|routing key order.created| q[[quorum queue<br/>order.created]]
        q -.->|nack / delivery-limit| dlx{{exchange<br/>orders.dlx}}
        dlx --> dlq[[quorum queue<br/>order.created.dlq]]
    end

    q -->|"consume (manual ack)"| c[order-event-consumer]
    c -->|insert, unique eventId| mdb[(order-events-db<br/>MongoDB 8.0<br/>order_events)]

    subgraph obs [Discovery and supervision]
        consul[Consul<br/>catalog + checks + DNS]
        prom[Prometheus]
        graf[Grafana]
    end

    consul -. "checks: TCP 5672, HTTP 15692/metrics" .-> rabbit
    consul -. "script check via exporter" .-> mexp[order-events-db-exporter]
    mexp --> mdb
    c -. "self-registration" .-> consul
    prom -- "consul_sd_configs (tag metrics)" --> consul
    prom -- ":15692/metrics" --> rabbit
    prom -- ":9216/metrics" --> mexp
    prom -- "/actuator/prometheus" --> c
    graf --> prom
```

Sequence of one order:

```mermaid
sequenceDiagram
    participant C as Client
    participant O as order-service
    participant P as order-db
    participant R as RabbitMQ
    participant W as order-event-consumer
    participant M as MongoDB
    C->>O: POST /order/ {customerId, productIds:[1,2,1]}
    O->>P: INSERT orders (commit)
    loop one event per distinct product
        O->>R: basic.publish orders / order.created (persistent, mandatory)
        R-->>O: publisher confirm (ack)
    end
    O-->>C: 200 {id, status, price...}
    R->>W: deliver (prefetch 10)
    W->>M: insertOne (unique index on eventId)
    M-->>W: acknowledged
    W->>R: basic.ack
```

The order is committed in PostgreSQL **before** the events are published, and the HTTP response
does not depend on RabbitMQ: if the broker is down, the order is still created and returned (§10).

## 2. Components, URLs and ports

| Component | Compose service | Image | URL / port on the host | Credentials |
|---|---|---|---|---|
| API (gateway) | `gateway-service` | built | http://localhost:8080 | none |
| RabbitMQ management UI + HTTP API | `rabbitmq` | `rabbitmq:4.4.1-management` | http://localhost:15672 | `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` |
| RabbitMQ Prometheus endpoint | `rabbitmq` | – | http://127.0.0.1:15692/metrics (loopback only) | none |
| RabbitMQ AMQP | `rabbitmq` | – | `127.0.0.1:5672` (loopback only) | application users, see §3.4 |
| Topology + users setup (one-shot) | `rabbitmq-init` | `curlimages/curl:8.24.0` | – | admin |
| Consumer | `order-event-consumer` | built (`sample-spring-cloud-consul/order-event-consumer:1.2`) | not published (port 8080 internal: actuator only) | – |
| MongoDB | `order-events-db` | `mongo:8.0.40` | not published (27017 internal) | `MONGO_ROOT_*`, `ORDER_EVENTS_DB_PASSWORD` |
| MongoDB exporter | `order-events-db-exporter` | `percona/mongodb_exporter:0.55.0` | not published (9216 internal) | `MONGODB_EXPORTER_PASSWORD` |
| Consul UI / API | `consul` | `hashicorp/consul:1.22.7` | http://localhost:8500/ui | `CONSUL_MANAGEMENT_TOKEN` |
| Consul DNS | `consul` | – | `127.0.0.1:8600` TCP + UDP | – (agent `dns` token) |
| Prometheus | `prometheus` | `prom/prometheus:v3.16.0` | http://127.0.0.1:9090 | none |
| Grafana | `grafana` | `grafana/grafana:13.3.2` | http://localhost:3000 | `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` |

Networks (all prefixed `sample-spring-cloud-consul_`):

| Network | Members | Why |
|---|---|---|
| `broker-net` | rabbitmq, rabbitmq-init, order-service, order-event-consumer | AMQP traffic. Not `internal` because the broker's ports are published |
| `order-events-db-net` (internal) | order-events-db, order-event-consumer, order-events-db-exporter | MongoDB reachable by its owner and its exporter only (database-per-service, like the PostgreSQL databases) |
| `monitoring-net` | + rabbitmq, order-events-db-exporter | Consul health checks and Prometheus scraping |
| `consul-net` | + order-event-consumer | registration in Consul, configuration from Consul KV |

Volumes: `rabbitmq-data` (users, topology, persistent messages), `order-events-db-data` (MongoDB).

Start order (`depends_on` + `condition`): `rabbitmq` healthy → `rabbitmq-init` completed →
`order-service` and `order-event-consumer`; `order-events-db` healthy → `order-event-consumer`
and `order-events-db-exporter`. order-service also still waits for Consul, `consul-init` and its
own database.

## 3. RabbitMQ configuration

### 3.1 Topology

Defined in [`rabbitmq/init/definitions.json`](../rabbitmq/init/definitions.json), imported by the
`rabbitmq-init` job (`POST /api/definitions`) on every `docker compose up` (idempotent: existing
objects are kept, missing ones created).

| Object | Name | Type / properties |
|---|---|---|
| Exchange | `orders` | `topic`, durable. Future events (`order.accepted`...) can use the same exchange with other routing keys |
| Routing key | `order.created` | |
| Queue | `order.created` | **quorum** queue (replicated log, messages always persisted), durable, bound to `orders` with `order.created` |
| Dead-letter exchange | `orders.dlx` | `topic`, durable |
| Dead-letter queue | `order.created.dlq` | quorum queue, durable, bound to `orders.dlx` with `order.created`. No consumer on purpose: messages wait for a human (operations.md) |
| Policy | `order-created-dead-letter` | applies to `^order\.created$`: `dead-letter-exchange = orders.dlx`, `dead-letter-routing-key = order.created`, `delivery-limit = 10` |

Dead-lettering is configured with a **policy**, not with queue arguments: it can be changed with
`rabbitmqctl set_policy` without deleting and re-creating the queue.

A message reaches `order.created.dlq` when:
- the consumer rejects it (`basic.nack`, `requeue=false`): invalid message, or MongoDB still
  failing after the retries (§6);
- it has been delivered/requeued more than 10 times (`delivery-limit`, a quorum-queue protection
  against poison messages that crash a consumer in a loop).

Durability: durable exchanges and queues, persistent messages (`delivery_mode=2`) published with
**publisher confirms**: when order-service gets the confirm, the message is on disk.

### 3.2 Files and plugins

| File (repository) | Mounted at | Content |
|---|---|---|
| `rabbitmq/enabled_plugins` | `/etc/rabbitmq/enabled_plugins` | `rabbitmq_management`, `rabbitmq_prometheus`, `rabbitmq_shovel`, `rabbitmq_shovel_management` |
| `rabbitmq/rabbitmq.conf` | `/etc/rabbitmq/conf.d/20-project.conf` | `prometheus.return_per_object_metrics = true` (one series per queue), `disk_free_limit.absolute = 1GB` |
| `rabbitmq/init/definitions.json` | `/init/` in rabbitmq-init | topology (§3.1) |
| `rabbitmq/init/init-rabbitmq.sh` | `/init/` in rabbitmq-init | imports the topology, creates the application users |

Plugins:
- **rabbitmq_management**: UI and HTTP API on port 15672;
- **rabbitmq_prometheus**: metrics on port 15692 (`/metrics`), per object (queue, connection,
  channel) thanks to `return_per_object_metrics`;
- **rabbitmq_shovel** (+ UI): used to **replay** the dead-letter queue (operations.md).

The container runs as the `rabbitmq` user (`user: rabbitmq`), see §13.

### 3.3 Why the topology is not loaded at boot

RabbitMQ can import a definitions file at boot (`load_definitions`), but then it **does not
create the default administrator** (`RABBITMQ_DEFAULT_USER/PASS`), and the file would have to
contain the users and their password hashes, i.e. secrets in the repository. The `rabbitmq-init`
job uses the admin account (from `.env`) to import the same file through the HTTP API instead.

### 3.4 Users and permissions

| User | Created by | Used by | configure | write | read |
|---|---|---|---|---|---|
| `admin` (`RABBITMQ_ADMIN_USER`) | the image, first start (`RABBITMQ_DEFAULT_USER/PASS`) | people, rabbitmq-init, shovels | `.*` | `.*` | `.*` |
| `order-publisher` | rabbitmq-init (`RABBITMQ_PUBLISHER_PASSWORD`) | order-service | `^$` | `^orders$` | `^$` |
| `order-consumer` | rabbitmq-init (`RABBITMQ_CONSUMER_PASSWORD`) | order-event-consumer | `^$` | `^$` | `^order\.created$` |

Least privilege: the publisher can only publish to `orders`; the consumer can only read
`order.created`; neither can declare or delete anything. A leaked application password cannot
be used to read other queues or change the topology. Dead-lettering is done by the broker
itself, so the consumer needs no write permission on `orders.dlx`.

## 4. Message format

One event **per distinct product** of the order: an order with `productIds: [1, 2, 1]` produces
two events, product 1 with `quantity: 2` and product 2 with `quantity: 1`.

JSON body (UTF-8):

| Field | Type | Required | Description |
|---|---|---|---|
| `eventId` | string (UUID v4) | yes | Unique event id. Also the AMQP `message_id`. Unique index in MongoDB (idempotence) |
| `eventType` | string | yes | Always `order.created` |
| `eventVersion` | integer | no | Schema version (`1`). Incremented on incompatible changes |
| `source` | string | no | Producer (`order-service`) |
| `timestamp` | string (ISO-8601, UTC) | yes | When the order was created |
| `orderId` | integer | yes | Order id in order_db |
| `customerId` | integer | no | Customer of the order |
| `orderStatus` | string | no | Status decided at creation: `ACCEPTED` or `REJECTED` |
| `productId` | integer | yes | Ordered product |
| `quantity` | integer ≥ 1 | yes | Occurrences of the product in the order |

JSON Schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "order.created/v1",
  "type": "object",
  "required": ["eventId", "eventType", "timestamp", "orderId", "productId", "quantity"],
  "properties": {
    "eventId":      { "type": "string", "format": "uuid" },
    "eventType":    { "const": "order.created" },
    "eventVersion": { "type": "integer", "minimum": 1 },
    "source":       { "type": "string" },
    "timestamp":    { "type": "string", "format": "date-time" },
    "orderId":      { "type": "integer" },
    "customerId":   { "type": ["integer", "null"] },
    "orderStatus":  { "enum": ["ACCEPTED", "REJECTED", null] },
    "productId":    { "type": "integer" },
    "quantity":     { "type": "integer", "minimum": 1 }
  },
  "additionalProperties": true
}
```

Example (real message, logged by order-service):

```json
{"eventId":"a618ee2f-8564-4580-942a-ea6bd4382384","eventType":"order.created","eventVersion":1,"source":"order-service","timestamp":"2026-12-11T16:22:09.836038683Z","orderId":2,"customerId":1,"orderStatus":"ACCEPTED","productId":1,"quantity":2}
```

AMQP properties: `content_type=application/json`, `content_encoding=UTF-8`, `delivery_mode=2`
(persistent), `message_id=<eventId>`, `type=order.created`, `app_id=order-service`,
`timestamp=<order creation time>`. No Java type header: the two services share no code, only
this contract.

Compatibility: the consumer ignores unknown fields (tolerant reader), so the producer may add
fields without coordination. Removing or renaming a required field is a breaking change: bump
`eventVersion`.

## 5. Producer: order-service

Code: `order-service/src/main/java/pl/piomin/services/order/event/`
([`OrderEventPublisher`](../order-service/src/main/java/pl/piomin/services/order/event/OrderEventPublisher.java),
`OrderCreatedEvent`). Called by `OrderController.prepare()` (the `POST /` endpoint, reached
through the gateway as `POST /order/`) right **after** `repository.save(order)`.

- Spring AMQP `RabbitTemplate` (starter `spring-boot-starter-rabbitmq`), user `order-publisher`.
- Each event is sent inside `rabbitTemplate.invoke(...)` followed by
  `waitForConfirmsOrDie(5 s)` (**publisher confirms**, `publisher-confirm-type: simple`): the
  method returns only when the broker has the message on disk, or fails.
- `mandatory: true` + returns callback: an event that matches no queue (binding or queue
  deleted) is logged as an error and counted (`result="unroutable"`) instead of being silently
  dropped.
- **Never throws**: any `RuntimeException` (unknown host, connection refused, timeout, nack) is
  caught, logged with the eventId, orderId and productId (`ERROR Could not publish order.created
  event ...`) and counted in `order_events_published_total{result="failure"}`. The order is still
  returned with HTTP 200.
- `connection-timeout: 3s`: an unreachable broker cannot block a request for long.
- `management.health.rabbit.enabled: false`: RabbitMQ is not needed to serve HTTP requests, so
  its state does not make order-service DOWN (which would remove it from the gateway).
- No write to MongoDB, and no MongoDB driver on the classpath.

Metrics (Micrometer, `/actuator/prometheus`): `order_events_published_total{event_type, result}`
with `result` = `success` / `failure` / `unroutable`.

## 6. Consumer: order-event-consumer

New Maven module `order-event-consumer` (Spring Boot 4.2, same parent, same Dockerfile, same
conventions as the other services: Consul discovery + config, actuator, Micrometer). It has no
business API: port 8080 serves `/actuator/health` and `/actuator/prometheus` only.

Code: `order-event-consumer/src/main/java/pl/piomin/services/orderevents/`

| Class | Role |
|---|---|
| `OrderCreatedListener` | `@RabbitListener(queues = "order.created", ackMode = "MANUAL")`: parse, validate, store, ack/nack |
| `OrderCreatedEvent` | consumer-side copy of the contract (§4) + `validate()` |
| `OrderEventStore` | `MongoTemplate.insert()`; maps a duplicate key error to `DUPLICATE` |
| `OrderEventDocument` | MongoDB document and index declarations |
| `ConsumerConfiguration` | MongoDB client timeouts (server selection 5 s, connect 3 s) |

Processing of one message:

| Situation | Action | Result |
|---|---|---|
| Valid event, inserted | `basicAck` **after** MongoDB acknowledged the insert | `order_events_consumed_total{result="stored"}` |
| Same `eventId` already stored (redelivery, replay, duplicate publish) | duplicate key error caught → `basicAck` | `result="duplicate"`, WARN log |
| Body is not JSON, or a required field is missing / invalid | `basicNack(requeue=false)` immediately, no retry | broker dead-letters it to `order.created.dlq`; `result="invalid"` |
| MongoDB error (`DataAccessException`) | retried in-process: 1 try + 4 retries, backoff 1 s, 2 s, 4 s, 8 s (max 10 s), each try failing after at most 5 s | success → ack; still failing → `basicNack(requeue=false)` → DLQ, `result="failed"` |
| Consumer stops before acking | nothing | RabbitMQ redelivers the message to the next consumer; the unique index absorbs the duplicate |

Settings: prefetch 10, one consumer thread (keeps the queue order), `missing-queues-fatal: false`
(waits for the queue instead of crashing). Retry and timeouts are configurable
(`order-events.retry.*`, `order-events.mongodb.*`, §11).

**Idempotence**: the unique index on `eventId` guarantees **at most one document per event**,
whatever the number of deliveries. Together with manual acks after the write, the pipeline is
**at-least-once delivery, exactly-once storage**.

Health: the consumer's `/actuator/health` includes RabbitMQ and MongoDB; if either is down the
consumer reports DOWN (Docker health and its Consul check go unhealthy/critical) and recovers by
itself when the dependency is back (Spring AMQP reconnects every 5 s).

Metrics: `order_events_consumed_total{result}`, `order_events_store_seconds` (timer: time to
store, retries included), plus the standard Spring/RabbitMQ/MongoDB client metrics.

## 7. MongoDB data model

- Container `order-events-db`, image `mongo:8.0.40`, standalone, WiredTiger cache 256 MB
  (`--wiredTigerCacheSizeGB 0.25`, sized for `mem_limit: 512m`).
- Database **`order_events`**, collection **`order_events`**.
- Users (created on the **first start** by [`mongodb/init/01-create-users.js`](../mongodb/init/01-create-users.js)):

| User | Database | Roles | Used by |
|---|---|---|---|
| `root` (`MONGO_ROOT_USER`) | admin | root | people (mongosh, mongodump) |
| `order_events_user` | order_events | `readWrite` on `order_events` | order-event-consumer |
| `mongodb_exporter` | admin | `clusterMonitor`, `read` on `local` and `order_events` | the exporter |

Document (real example):

```js
{
  _id: ObjectId('6b1c2332fed1248d4bff62ed'),
  eventId: 'f35a4826-85f1-44f1-a7c5-f562722e5fad',
  eventType: 'order.created',
  eventVersion: 1,
  source: 'order-service',
  timestamp: ISODate('2026-12-11T16:22:09.836Z'),   // BSON date: range queries work
  orderId: Long('2'),
  customerId: Long('1'),
  orderStatus: 'ACCEPTED',
  productId: Long('2'),
  quantity: 1,
  receivedAt: ISODate('2026-12-11T16:22:10.305Z'),  // when the consumer stored it
  routingKey: 'order.created',
  _class: 'pl.piomin.services.orderevents.OrderEventDocument'
}
```

Indexes (declared on `OrderEventDocument`, created by the consumer at startup with
`spring.data.mongodb.auto-index-creation: true`):

| Name | Keys | Purpose |
|---|---|---|
| `_id_` | `_id` | default |
| `eventId_unique` | `eventId` (**unique**) | idempotence |
| `orderId` | `orderId` | events of an order |
| `productId_timestamp` | `productId: 1, timestamp: -1` | events / sales of a product, latest first |
| `timestamp_desc` | `timestamp: -1` | latest events, time ranges |

## 8. Registration in Consul

### 8.1 Method: configuration file

RabbitMQ and MongoDB are registered from
[`consul/config/services-broker.hcl`](../consul/config/services-broker.hcl), mounted read-only in
the Consul container, exactly like the PostgreSQL databases (`services-databases.hcl`) and the
supervision components (`services-monitoring.hcl`). The consumer, a Spring Boot service,
registers itself through Spring Cloud Consul (like the other services).

Why a configuration file rather than an HTTP API call at startup:
- same method as the rest of the project (one way to read the catalog);
- declarative and versioned with the code; no extra container or script that could fail;
- Consul re-registers the services every time it starts (the file is the source of truth), and
  the checks keep running even when RabbitMQ is stopped, so its state is visible (`critical`)
  instead of the service simply disappearing;
- script checks are only allowed from local configuration files
  (`enable_local_script_checks`), which the MongoDB check needs.

ACL: the registrations use the agent's `config_file_service_registration` token, whose policy
([`consul/init/registration-policy.hcl`](../consul/init/registration-policy.hcl)) now allows
`service "rabbitmq"` and `service "order-events-db"`; the application policy allows
`service "order-event-consumer"`. Since a registration refused by ACLs at Consul's start is not
retried, `consul-init` ends with `consul reload` (re-registers them once the policies exist).

### 8.2 Services

| Service | Address:port | Tags | Metadata (main) | Health checks |
|---|---|---|---|---|
| `rabbitmq` | `rabbitmq:5672` | `amqp`, `management`, `metrics`, `broker` | `amqp_port=5672`, `management_port=15672`, `metrics_port=15692`, `management_url`, `metrics_address=rabbitmq:15692`, `metrics_job=rabbitmq`, `exchange`, `queues` | `rabbitmq-amqp`: TCP `rabbitmq:5672` every 10 s; `rabbitmq-prometheus`: HTTP GET `http://rabbitmq:15692/metrics` every 15 s |
| `order-events-db` | `order-events-db:27017` | `database`, `mongodb`, `metrics` | `db_engine=mongodb`, `db_name=order_events`, `owner_service=order-event-consumer`, `metrics_address=order-events-db-exporter:9216`, `metrics_job=mongodb` | `order-events-db-mongodb`: script [`check-mongodb.sh`](../consul/scripts/check-mongodb.sh) (`mongodb_up 1` through the exporter: authenticated connection + command) |
| `order-event-consumer` | `order-event-consumer:8080` | `spring-boot`, `metrics` | `metrics_path=/actuator/prometheus` | HTTP `/actuator/health` (Spring Cloud Consul) |

A Consul service has one port: the AMQP port is the service port, the management and metrics
ports are in the metadata. The checks do not use the management API because it needs a
password, which would end up in the (versioned) Consul file; the metrics endpoint needs none.
MongoDB is on an internal network that Consul cannot reach, hence the check through its
exporter (same pattern as the PostgreSQL databases).

### 8.3 DNS

Consul's DNS interface is now published on `127.0.0.1:8600` (TCP and UDP). With ACLs in
deny-by-default mode, DNS needs a token: `consul-init` creates a read-only `dns` policy/token
(`CONSUL_DNS_TOKEN`) and sets it as the agent's `dns` token.

```
$ dig @127.0.0.1 -p 8600 rabbitmq.service.consul SRV +short
1 1 5672 rabbitmq.
```

Services are registered with their Docker DNS name (not an IP: IPs change and the containers
have several networks), so Consul answers with a **CNAME / SRV target `rabbitmq.`**, which Docker
DNS resolves inside the containers. Only healthy instances are returned.

## 9. Monitoring: Prometheus, Grafana, alerts

### 9.1 Metrics and scraping

Prometheus discovers the targets through Consul (`consul_sd_configs`, tag `metrics`, existing
job `consul-services` of [`monitoring/prometheus/prometheus.yml`](../monitoring/prometheus/prometheus.yml)):
nothing RabbitMQ-specific was added to prometheus.yml. The metadata `metrics_address`,
`metrics_path` and `metrics_job` give the scrape address and the `job` label.

| Target (`job`) | Scraped URL | Main metrics |
|---|---|---|
| `rabbitmq` | `http://rabbitmq:15692/metrics` | `rabbitmq_queue_messages{,_ready,_unacked}{queue}`, `rabbitmq_queue_consumers`, `rabbitmq_queue_messages_published_total`, `rabbitmq_connections`, `rabbitmq_channels`, `rabbitmq_global_messages_*_total` (received, routed, confirmed, delivered, acknowledged, dead_lettered, unroutable), `rabbitmq_process_resident_memory_bytes`, `rabbitmq_disk_space_available_bytes`, `rabbitmq_alarms_*`, `rabbitmq_identity_info` |
| `mongodb` | `http://order-events-db-exporter:9216/metrics` | `mongodb_up`, `mongodb_connections`, `mongodb_op_counters_total`, `mongodb_collstats_storageStats_count{collection="order_events"}`, `mongodb_dbstats_*`, `mongodb_ss_*` |
| `spring-boot` (`service_name="order-event-consumer"` / `"order-service"`) | `/actuator/prometheus` | `order_events_consumed_total`, `order_events_store_seconds_*`, `order_events_published_total`, `rabbitmq_*` client metrics |

Static fallback: none was added. If Consul becomes unavailable, Prometheus keeps the last list
of targets it received and keeps scraping them; a static job would scrape RabbitMQ twice and
duplicate every series (see §13).

### 9.2 Grafana dashboards

Provisioned from `monitoring/grafana/dashboards/` (folder *Supervision*, reloaded every 30 s),
data source `prometheus` (provisioned in `monitoring/grafana/provisioning/datasources/`).

| Dashboard (uid) | Content |
|---|---|
| **RabbitMQ - Overview (official)** (`rabbitmq-overview`) | The official *RabbitMQ-Overview* dashboard published by the RabbitMQ team (rabbitmq-server v4.4.1, `deps/rabbitmq_prometheus/docker/grafana/dashboards`, MPL 2.0), adapted: data source uid, Kubernetes `namespace` variable fixed to empty. Totals (ready, unacked, in/out rates, publishers, consumers, connections, channels, queues, nodes), node table, memory/disk/file descriptors before blocking, published/routed/confirmed/unroutable, delivered/redelivered/acked, queue/channel/connection churn |
| **RabbitMQ - Order events pipeline** (`rabbitmq-order-events`) | Built for this project, variable `queue`. **Status**: RabbitMQ UP/DOWN, nodes, connections, channels, consumers on `order.created`, DLQ size, consumer UP/DOWN, MongoDB UP/DOWN. **Counters**: ready/unacked on `order.created`, published/s, delivered/s, events in MongoDB, publish failures (1 h), broker memory % of the watermark, free disk. **Queues**: messages ready and unacknowledged per queue, consumers per queue, dead-letter queue (size + dead-letterings), consumer utilisation. **Throughput**: per-queue published/delivered/acked, broker received/routed/confirmed/delivered/acknowledged/unroutable, application published/consumed by result, MongoDB write time. **Resources**: broker memory vs watermark, disk vs limit, alarms, MongoDB operations, connections, collection size. **Alerts**: firing alerts of the broker group |

The official dashboard covers the broker in general but has no per-queue or dead-letter view;
the project dashboard covers every required item (node state, connections and channels, ready
and unacked per queue, publish and consume rates, consumers, memory and disk, DLQ) and the
consumer/MongoDB side.

### 9.3 Alert rules

Group `broker` in [`monitoring/prometheus/rules/alerts.yml`](../monitoring/prometheus/rules/alerts.yml)
(no Alertmanager in this stack: alerts are visible in Prometheus → Alerts and in the dashboard).

| Alert | Expression (simplified) | For | Severity |
|---|---|---|---|
| `RabbitMQDown` | `up{job="rabbitmq"} == 0` or absent | 1 m | critical |
| `RabbitMQQueueBacklog` | `rabbitmq_queue_messages_ready{queue="order.created"} > 100` | 5 m | warning |
| `RabbitMQNoConsumer` | `rabbitmq_queue_consumers{queue="order.created"} == 0` | 2 m | critical |
| `RabbitMQDeadLetterQueueNotEmpty` | `rabbitmq_queue_messages{queue="order.created.dlq"} > 0` | 1 m | warning |
| `RabbitMQResourceAlarm` | memory or disk alarm raised | – | critical |
| `OrderEventsPublishFailures` | `increase(order_events_published_total{result!="success"}[5m]) > 0` | – | warning |
| `MongoDBDown` | `mongodb_up == 0` | 30 s | critical |

The existing `TargetDown` and `ContainerUnhealthy` rules also cover the new targets/containers.

## 10. Failure behaviour

Tested on this machine (see the final report for the commands and outputs).

| Failure | What happens | What you see | Recovery |
|---|---|---|---|
| **RabbitMQ down** | `POST /order/` still answers 200 (the order is in order_db). Publishing fails fast (unknown host / refused): the event is **lost** (no outbox, §14). Consumer health DOWN, it retries the connection every 5 s | order-service `ERROR Could not publish order.created event <id> (orderId=…)`; Consul checks `rabbitmq-amqp`/`rabbitmq-prometheus` **critical**; alerts `RabbitMQDown`, `OrderEventsPublishFailures`; dashboard RabbitMQ DOWN | Automatic when the broker is back: producer and consumer reconnect; persistent messages in the quorum queues survive the restart |
| **MongoDB down** | Messages keep arriving in `order.created`. Each one is retried ~40 s then dead-lettered to `order.created.dlq`. Consumer health DOWN | consumer `ERROR Event NOT stored after retries, sent to the dead-letter queue`; Consul `order-events-db-mongodb` critical; alerts `MongoDBDown`, `RabbitMQDeadLetterQueueNotEmpty` | Restart MongoDB, then **replay the DLQ** (operations.md §1.6): idempotent, already-stored events are ignored |
| **Consumer down** | Events accumulate in `order.created` (durable, persistent). Nothing is lost | `consumers 0` on the queue; consumer deregistered from Consul; alerts `RabbitMQNoConsumer` (2 m), then `RabbitMQQueueBacklog` if > 100 | Restart it: the backlog is consumed in order (tested: 8 pending events stored after restart) |
| **Consul down** | No impact on the event flow: AMQP and MongoDB connections use Docker DNS, not Consul. The gateway cannot resolve new instances; Prometheus keeps its last discovered targets | Consul UI unreachable; `consul` container unhealthy | Restart Consul: the configuration-file services are re-registered at start, Spring services re-register |
| **Invalid message** (not JSON, missing field) | Rejected at once to the DLQ, no retry; the consumer continues with the next message | consumer `ERROR Invalid message rejected to the dead-letter queue`; `RabbitMQDeadLetterQueueNotEmpty` | Inspect it, fix the producer, purge it (operations.md §1.6) |
| **Broker memory/disk alarm** | RabbitMQ blocks publishing connections: order-service's publish times out after the confirm timeout (5 s) and logs the failure; the order is created | `RabbitMQResourceAlarm`, `OrderEventsPublishFailures` | Free memory/disk (drain queues, `docker system df`) |
| **Duplicate delivery** (consumer killed after insert but before ack, DLQ replay, double publish) | Second insert hits the unique index → acked as duplicate | consumer `WARN Duplicate event ignored` | Nothing to do |

## 11. Configuration reference

Environment variables (`.env`, template `.env.example`; no secret is stored in the repository):

| Variable | Required | Default | Used by |
|---|---|---|---|
| `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` | password yes | `admin` / – | rabbitmq (first start), rabbitmq-init, people |
| `RABBITMQ_PUBLISHER_PASSWORD` | yes | – | rabbitmq-init (user `order-publisher`), order-service (`SPRING_RABBITMQ_PASSWORD`) |
| `RABBITMQ_CONSUMER_PASSWORD` | yes | – | rabbitmq-init (user `order-consumer`), order-event-consumer |
| `RABBITMQ_MANAGEMENT_HOST_PORT` | no | `15672` | management UI (all interfaces, login required) |
| `RABBITMQ_METRICS_HOST_PORT` | no | `15692` | metrics, 127.0.0.1 only |
| `RABBITMQ_AMQP_HOST_PORT` | no | `5672` | AMQP, 127.0.0.1 only |
| `MONGO_ROOT_USER` / `MONGO_ROOT_PASSWORD` | password yes | `root` / – | order-events-db (first start) |
| `ORDER_EVENTS_DB_PASSWORD` | yes | – | user `order_events_user` (first start) and order-event-consumer (`SPRING_MONGODB_PASSWORD`) |
| `MONGODB_EXPORTER_PASSWORD` | yes | – | user `mongodb_exporter` (first start) and the exporter |
| `CONSUL_DNS_TOKEN` | yes (UUID) | – | consul-init: agent `dns` token |
| `CONSUL_DNS_HOST_PORT` | no | `8600` | Consul DNS on 127.0.0.1 |

Passwords: generate them with `openssl rand -hex 24` (hex only: rabbitmq-init writes them into
JSON). RabbitMQ admin and the three MongoDB passwords are applied on the **first start only**
(empty volume); the two RabbitMQ application passwords are re-applied by `rabbitmq-init` on
every start. Changing a first-start password: operations.md §6.

Application properties (defaults in each `application.yml`, overridable by environment variable):

| Property | Service | Default |
|---|---|---|
| `spring.rabbitmq.host` / `username` | both | `localhost` / `order-publisher` or `order-consumer` (Compose: `SPRING_RABBITMQ_HOST=rabbitmq`) |
| `order-events.exchange` / `routing-key` / `confirm-timeout` | order-service | `orders` / `order.created` / `5s` |
| `order-events.queue` | consumer | `order.created` |
| `order-events.retry.max-retries` / `initial-delay` / `max-delay` | consumer | `4` / `1s` / `10s` |
| `order-events.mongodb.server-selection-timeout` / `connect-timeout` | consumer | `5s` / `3s` |
| `spring.rabbitmq.listener.simple.prefetch` | consumer | `10` |
| `spring.mongodb.host` / `database` / `username` | consumer | `localhost` / `order_events` / `order_events_user` (Compose: `SPRING_MONGODB_HOST=order-events-db`) |

## 12. Tests

```bash
mvn -pl order-service,order-event-consumer test     # needs Docker (Testcontainers)
```

| Test class | Type | What it checks |
|---|---|---|
| `OrderEventPublisherTest` (order-service) | unit (mocked RabbitTemplate) | one event per product with quantities; message properties (persistent, JSON, message_id = eventId); broker down and missing confirm do not throw and are counted; nothing published without id/products |
| `OrderEventPublisherRabbitMQTest` (order-service) | Testcontainers `rabbitmq:4.4.1-management` + the real `definitions.json` | the event reaches queue `order.created`, persistent, nothing dead-lettered; an unreachable broker does not throw |
| `OrderCreatedListenerTest` (consumer) | unit (mocked channel/store) | ack after store; ack on duplicate; nack without retry for invalid JSON / missing field; MongoDB failure retried then nack; transient failure recovers |
| `OrderEventConsumerIntegrationTest` (consumer) | Spring Boot + Testcontainers RabbitMQ + `mongo:8.0.40` | event stored with all fields; same eventId twice → one document; invalid message lands in `order.created.dlq`; unique index exists |

## 13. Decisions and assumptions

Choices made without asking, with the reason and the alternative.

| # | Decision | Why | Alternative |
|---|---|---|---|
| 1 | **One event per distinct product** of an order, `quantity` = number of occurrences of the product id | The order model has a list of `productIds` (no quantity field) and the required message has a single `productId` + `quantity` | One event per order with an `items` array (fewer messages, but not the required format) |
| 2 | Events are published for **every created order, ACCEPTED or REJECTED**, with `orderStatus` in the message | Both are created (saved) orders; consumers can filter | Publish ACCEPTED orders only |
| 3 | Publish **after** the PostgreSQL commit, synchronously with publisher confirms, errors swallowed | Simple, no lost order; meets "the application must not crash" | **Transactional outbox** (table in order_db + relay): no event lost even when RabbitMQ is down; more moving parts |
| 4 | Exchange `orders` (**topic**), routing key and queue `order.created`, DLX `orders.dlx`, DLQ `order.created.dlq` | Clear names; a topic exchange lets future `order.*` events share the exchange | direct exchange; one exchange per event type |
| 5 | **Quorum queues** + DLX by **policy** + `delivery-limit 10` | Recommended durable queue type in RabbitMQ 4 (classic mirrored queues are gone); policy changeable at runtime; poison-message protection | Classic durable queues; DLX in queue arguments |
| 6 | Topology in `definitions.json` imported by a **`rabbitmq-init` job** through the HTTP API, applications declare nothing | Boot-time import disables the default admin user (§3.3); least-privilege app users cannot declare | Spring `Declarables` in the apps (needs `configure` permission) |
| 7 | Two **least-privilege application users** + admin, passwords from `.env` | A leaked app password cannot touch other queues or the topology | One shared admin account |
| 8 | RabbitMQ container runs as **`user: rabbitmq`** | Healthcheck / `docker compose exec` run as root otherwise, and a CLI call made before the server writes its Erlang cookie creates a root-owned cookie: the node crashes (`eacces`, observed) | Set an explicit Erlang cookie (needs another secret) |
| 9 | Healthcheck `rabbitmq-diagnostics check_port_connectivity` | Healthy only when AMQP, management and metrics listeners accept connections | `rabbitmq-diagnostics ping` (node up, listeners not checked) |
| 10 | Consumer as a **new Maven module (Java / Spring Boot)** with the shared Dockerfile, registered by Spring Cloud Consul | Same language, conventions, logging, metrics and Consul integration as the rest | A small Node/Python worker (another toolchain) |
| 11 | **In-process retry** (Spring Framework `RetryTemplate`, 4 retries, exponential backoff) then **nack → DLQ**; invalid messages → DLQ at once | Bounded time per message, no hot requeue loop; poison messages isolated; DLQ replay documented | Requeue on failure (relies on `delivery-limit`), delayed retry queues with TTL |
| 12 | **eventId = random UUID**, unique index in MongoDB | Simple; covers redelivery and replay duplicates | Deterministic id (hash of orderId+productId) would also dedupe re-publications, but collides if order_db is reset |
| 13 | MongoDB **`order-events-db`**, database & collection `order_events`, on an **internal network**, not published | Same database-per-service pattern as the PostgreSQL databases | Publish 27017 on 127.0.0.1 for GUI tools (can be added with an override file) |
| 14 | `mongo:8.0.40` (8.0 series) rather than 8.3 / 9.0 | 8.0 is the long-supported major; the Percona exporter supports it | latest 9.0 |
| 15 | Users created by `/docker-entrypoint-initdb.d` script (first start only) | Native mechanism of the official image, no extra job | an idempotent init job like the PostgreSQL `*-monitoring-init` |
| 16 | **Consul registration by configuration file** (§8.1) | Same as the rest of the project, declarative, survives restarts, checks keep reporting when RabbitMQ is down | HTTP API registration by an init container |
| 17 | Consul checks: **TCP 5672 + HTTP 15692/metrics** for RabbitMQ; **script check through the exporter** for MongoDB | No credentials needed in the versioned Consul file | HTTP check on the management API `/api/health/checks/alarms` (needs a password in the file) |
| 18 | `consul-init` ends with **`consul reload`** | A registration refused by ACLs when Consul starts before the policy is updated is not retried (observed) | Restart Consul after consul-init |
| 19 | Consul **DNS published on 127.0.0.1:8600** with a dedicated read-only **`dns` token** (`CONSUL_DNS_TOKEN`) | Needed for `dig @localhost -p 8600 ...` with deny-by-default ACLs; least privilege | Give the anonymous token read access (opens the whole catalog to anyone) |
| 20 | Published ports: management on all interfaces (login), **metrics and AMQP on 127.0.0.1 only** | Same rule as Prometheus/Grafana: unauthenticated endpoints stay local | Not publishing AMQP at all |
| 21 | `prometheus.return_per_object_metrics = true` | Per-queue metrics (ready/unacked/consumers per queue, DLQ) on the standard `/metrics` endpoint | Scrape `/metrics/detailed?family=...` in a second job |
| 22 | **No static Prometheus fallback job** | Prometheus keeps the last Consul targets if Consul fails; a static job would double every series | A static job with a `rabbitmq-static` name and dashboards filtering on it |
| 23 | Official dashboard **plus** a project dashboard | The official one has no per-queue/DLQ/consumer views | Only a custom dashboard |
| 24 | Percona **mongodb_exporter** with collStats/indexStats on `order_events.order_events` | Requested "if relevant": gives up/connections/ops/collection size and the Consul check | No MongoDB metrics |
| 25 | `management.health.rabbit.enabled=false` in **order-service** only | The broker must not take order-service out of the gateway; the consumer keeps it (it cannot work without RabbitMQ) | Keep it everywhere |
| 26 | MongoDB client **timeouts 5 s / 3 s** in the consumer | With the driver default (30 s per operation), one event blocked the listener for minutes and the health endpoint hung (observed) | Keep defaults |
| 27 | Documentation in **English** | All existing documentation of the repository is in English | French |
| 28 | `order-service` **waits** for RabbitMQ at startup (`depends_on: service_healthy`) although it tolerates its absence at runtime | Requested start ordering; avoids publish failures on a cold start | `required: false` dependency |

## 14. Known limitations

- **Events can be lost when RabbitMQ is unreachable**: the order is saved, the publish fails
  and is only logged/counted (`OrderEventsPublishFailures`). A transactional outbox would close
  this gap (decision 3).
- Publishing is synchronous: a slow broker adds up to `confirm-timeout` (5 s) per event to the
  `POST /order/` response time.
- Single RabbitMQ node and single MongoDB instance: quorum queues bring durability, not high
  availability here (one replica).
- `delivery-limit` also counts manual `get` with requeue in the management UI ("peek"): peeking
  more than 10 times at the same message dead-letters it.
- The DLQ is drained by people, not automatically (deliberate: invalid messages need a fix).
- The first-start passwords (RabbitMQ admin, MongoDB) are stored in their volumes: changing them
  in `.env` alone is not enough (operations.md §6).
- No Alertmanager: alerts are visible but not notified (existing project choice).

## 15. Files

| File | Purpose |
|---|---|
| `rabbitmq/enabled_plugins`, `rabbitmq/rabbitmq.conf` | Broker plugins and settings |
| `rabbitmq/init/definitions.json`, `rabbitmq/init/init-rabbitmq.sh` | Topology and application users (rabbitmq-init) |
| `mongodb/init/01-create-users.js` | MongoDB users (first start) |
| `order-service/src/main/java/.../order/event/*` | Event, publisher, configuration |
| `order-service/src/main/java/.../order/controller/OrderController.java` | Publishes after saving the order |
| `order-event-consumer/` | Consumer module (pom, code, `application.yml`, tests) |
| `consul/config/services-broker.hcl`, `consul/scripts/check-mongodb.sh` | Consul registrations and MongoDB check |
| `consul/init/dns-policy.hcl`, `registration-policy.hcl`, `app-services-policy.hcl`, `init-acl.sh` | ACL policies, DNS token, reload |
| `monitoring/prometheus/rules/alerts.yml` | Group `broker` |
| `monitoring/grafana/dashboards/rabbitmq-overview.json`, `rabbitmq-order-events.json` | Dashboards |
| `docker-compose.yml`, `.env.example`, `Dockerfile`, `pom.xml` | Services, variables, new module |
