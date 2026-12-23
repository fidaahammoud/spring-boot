# Operations runbook: RabbitMQ, MongoDB, Consul, Prometheus, Grafana

Copy-paste commands for the event-driven part of the project (design: [broker.md](broker.md)).
Every command below was run on the real stack; the "Expected" blocks are real outputs
(ids, counts and dates will differ on your machine).

Run everything from the repository root (where `docker-compose.yml` and `.env` are).

Contents

0. [Before you start](#0-before-you-start)
1. [RabbitMQ](#1-rabbitmq)
2. [MongoDB](#2-mongodb)
3. [Consul](#3-consul)
4. [Prometheus and Grafana](#4-prometheus-and-grafana)
5. [End-to-end diagnosis: an order was created but its event is not in MongoDB](#5-end-to-end-diagnosis)
6. [Changing passwords and other maintenance](#6-changing-passwords-and-other-maintenance)

---

## 0. Before you start

Load the `.env` values into your shell (needed by the commands that call an HTTP API with a
password or token; nothing is printed):

```bash
set -a; . ./.env; set +a
```

Two helpers used in this runbook (paste them once per terminal; they work in bash and zsh):

```bash
# Run a mongosh expression on order-events-db as root (credentials stay inside the container).
mongo_q() { docker compose exec -T order-events-db sh -c 'mongosh --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin order_events --eval "$1"' sh "$1"; }

# Run a Consul CLI command with the management token.
consul_cli() { docker compose exec -T -e CONSUL_HTTP_TOKEN="$CONSUL_MANAGEMENT_TOKEN" consul consul "$@"; }
```

| UI / endpoint | URL | Login |
|---|---|---|
| RabbitMQ management | http://localhost:15672 | `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD` |
| RabbitMQ metrics | http://127.0.0.1:15692/metrics | none (this machine only) |
| Consul UI | http://localhost:8500/ui | token `CONSUL_MANAGEMENT_TOKEN` |
| Consul DNS | `127.0.0.1:8600` (TCP/UDP) | none |
| Prometheus | http://127.0.0.1:9090 | none (this machine only) |
| Grafana | http://localhost:3000 | `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD` |
| API (create orders) | http://localhost:8080/order/ | none |

---

## 1. RabbitMQ

### 1.1 Management UI

Open **http://localhost:15672** and log in with `RABBITMQ_ADMIN_USER` / `RABBITMQ_ADMIN_PASSWORD`
from `.env`. Useful tabs: *Queues and Streams* → `order.created` (rates, consumers, *Get
messages*), `order.created.dlq`; *Exchanges* → `orders` (bindings, *Publish message*);
*Connections* (you should see `order-publisher` and `order-consumer`); *Admin → Shovel Status*.

Check the login from the command line:

```bash
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" localhost:15672/api/whoami
```
Expected: `{"name":"admin","tags":["administrator"],"is_internal_user":true}`

### 1.2 Node state

The node runs and is fully booted:

```bash
docker compose exec rabbitmq rabbitmq-diagnostics check_running
```
```
Checking if RabbitMQ is running on node rabbit@rabbitmq ...
RabbitMQ on node rabbit@rabbitmq is fully booted and running
```

Version, uptime, memory, listeners, alarms (long output):

```bash
docker compose exec rabbitmq rabbitmq-diagnostics status
```
```
Runtime

OS PID: 1
OS: Linux
Uptime (seconds): 961
Is under maintenance?: false
RabbitMQ version: 4.4.1
Node name: rabbit@rabbitmq
...
```

Memory or disk alarms (an alarm blocks every publisher):

```bash
docker compose exec rabbitmq rabbitmq-diagnostics alarms
```
```
Node rabbit@rabbitmq reported no alarms, local or clusterwide
```

The three listeners (AMQP 5672, management 15672, metrics 15692) accept connections (this is
the container's healthcheck):

```bash
docker compose exec rabbitmq rabbitmq-diagnostics check_port_connectivity
```
```
Successfully connected to ports 5672, 15672, 15692, 25672 on node rabbit@rabbitmq (using node hostname resolution)
```

### 1.3 Queues, exchanges, bindings, connections, consumers

Queues with their type, ready / unacknowledged messages and consumers:

```bash
docker compose exec rabbitmq rabbitmqctl list_queues name type durable messages_ready messages_unacknowledged consumers
```
```
name	type	durable	messages_ready	messages_unacknowledged	consumers
order.created.dlq	quorum	true	0	0	0
order.created	quorum	true	0	0	1
```
Normal state: `order.created` has 1 consumer and ~0 messages; `order.created.dlq` has 0
consumers (on purpose) and 0 messages. Quorum queue counters are refreshed every few seconds.

Exchanges of the project (the `amq.*` ones are built-in):

```bash
docker compose exec rabbitmq rabbitmqctl list_exchanges name type durable
```
```
name	type	durable
orders	topic	true
orders.dlx	topic	true
...
```

Bindings (the empty source is the default exchange):

```bash
docker compose exec rabbitmq rabbitmqctl list_bindings source_name destination_name destination_kind routing_key
```
```
source_name	destination_name	destination_kind	routing_key
	order.created.dlq	queue	order.created.dlq
	order.created	queue	order.created
orders.dlx	order.created.dlq	queue	order.created
orders	order.created	queue	order.created
```

Connections (who is connected, from where):

```bash
docker compose exec rabbitmq rabbitmqctl list_connections user peer_host state channels
```
```
user	peer_host	state	channels
order-consumer	172.26.0.3	running	2
order-publisher	172.26.0.4	running	1
```

Consumers (manual ack, prefetch 10):

```bash
docker compose exec rabbitmq rabbitmqctl list_consumers queue_name ack_required prefetch_count
```
```
queue_name	ack_required	prefetch_count
order.created	true	10
```

Dead-letter policy, users and permissions:

```bash
docker compose exec rabbitmq rabbitmqctl list_policies
docker compose exec rabbitmq rabbitmqctl list_permissions
```
```
vhost	name	pattern	apply-to	definition	priority
/	order-created-dead-letter	^order\.created$	queues	{"dead-letter-exchange":"orders.dlx","dead-letter-routing-key":"order.created","delivery-limit":10}	10

user	configure	write	read
admin	.*	.*	.*
order-consumer	^$	^$	^order\.created$
order-publisher	^$	^orders$	^$
```

One queue through the HTTP API (same data as the UI):

```bash
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" localhost:15672/api/queues/%2F/order.created \
  | python3 -c "import sys,json; q=json.load(sys.stdin); print(q['name'], q['type'], 'messages:', q['messages'], 'consumers:', q['consumers'])"
```
Expected: `order.created quorum messages: 0 consumers: 1`

### 1.4 Plugins

```bash
docker compose exec rabbitmq rabbitmq-plugins list -e
```
```
[E*] rabbitmq_management        4.4.1
[e*] rabbitmq_management_agent  4.4.1
[E*] rabbitmq_prometheus        4.4.1
[E*] rabbitmq_shovel            4.4.1
[E*] rabbitmq_shovel_management 4.4.1
[e*] rabbitmq_web_dispatch      4.4.1
```
`E` = enabled in `rabbitmq/enabled_plugins`, `e` = dependency, `*` = running. To add a plugin,
edit `rabbitmq/enabled_plugins` and run `docker compose restart rabbitmq`.

### 1.5 Look at a message without consuming it, purge a queue

**Peek** at up to 5 messages of `order.created` and put them back (`ack_requeue_true`):

```bash
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" -H 'content-type: application/json' \
  -X POST localhost:15672/api/queues/%2F/order.created/get \
  -d '{"count":5,"ackmode":"ack_requeue_true","encoding":"auto","truncate":2000}' \
  | python3 -c "import sys,json; [print(m['routing_key'], 'delivery_mode', m['properties']['delivery_mode'], m['payload'][:150]) for m in json.load(sys.stdin)]"
```
```
order.created delivery_mode 2 {"eventId":"f5602215-3b07-42fa-bdda-c1ba8edf9389","eventType":"order.created","eventVersion":1,"source":"order-service",...
```
(Prints nothing when the queue is empty, which is normal while the consumer runs: stop it first
with `docker compose stop order-event-consumer` to see messages accumulate.)

> ⚠️ A peek is a delivery + requeue: on `order.created` it counts towards the quorum
> `delivery-limit` (10). Do not peek the same message more than a few times.

**Purge** (delete all messages of a queue; irreversible):

```bash
docker compose exec rabbitmq rabbitmqctl purge_queue order.created.dlq
```
```
Purging queue 'order.created.dlq' in vhost '/' ...
```
Same through the API: `curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" -X DELETE localhost:15672/api/queues/%2F/order.created.dlq/contents` (HTTP 204).
Purging `order.created` loses events that are not yet in MongoDB: only do it on purpose.

### 1.6 Dead-letter queue: inspect, replay, purge

How many messages, and why they are there (`x-death` header: reason `rejected` = nack by the
consumer, `delivery_limit` = too many redeliveries):

```bash
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" -H 'content-type: application/json' \
  -X POST localhost:15672/api/queues/%2F/order.created.dlq/get \
  -d '{"count":10,"ackmode":"ack_requeue_true","encoding":"auto","truncate":500}' \
  | python3 -c "
import sys, json
for m in json.load(sys.stdin):
    d = (m['properties'].get('headers') or {}).get('x-death', [{}])[0]
    print(m['properties'].get('message_id'), '|', m['payload'][:60], '| reason:', d.get('reason'), '| from:', d.get('queue'), '| count:', d.get('count'))"
```
```
manual-invalid-1 | this is not an order.created event | reason: rejected | from: order.created | count: 1
```

Find the cause in the consumer logs (each dead-lettered message is logged with its id):

```bash
docker compose logs order-event-consumer | grep -E "NOT stored|Invalid message"
```
```
... ERROR ... Event NOT stored after retries, sent to the dead-letter queue: eventId=f80724d6-..., orderId=15: org.springframework.dao.DataAccessResourceFailureException: Timed out ...
... ERROR ... Invalid message rejected to the dead-letter queue (messageId=manual-invalid-1, redelivered=false): body is not a valid order.created JSON document: ...
```

**Replay** (after fixing the cause, e.g. MongoDB is back): a one-shot shovel moves every message
currently in the DLQ back to the `orders` exchange with routing key `order.created`, then
deletes itself. Safe to repeat: events already in MongoDB are ignored (unique `eventId`).

```bash
docker compose exec rabbitmq rabbitmqctl set_parameter shovel replay-order-created-dlq \
  '{"src-protocol":"amqp091","src-uri":"amqp://","src-queue":"order.created.dlq","src-delete-after":"queue-length","dest-protocol":"amqp091","dest-uri":"amqp://","dest-exchange":"orders","dest-exchange-key":"order.created"}'
```
```
Setting runtime parameter "replay-order-created-dlq" for component "shovel" to "{...}" in vhost "/" ...
```
Then check: the DLQ is empty and the consumer stored the events:

```bash
docker compose exec rabbitmq rabbitmqctl list_queues name messages consumers
docker compose logs --since 1m order-event-consumer | grep "Event stored"
```
```
order.created.dlq	0	0
order.created	0	1
... INFO ... Event stored: eventId=f80724d6-e56b-4182-9b96-e64112c7639e, orderId=15, productId=8, quantity=1
```
(`docker compose exec rabbitmq rabbitmqctl shovel_status` shows the shovel while it runs; it
is empty once done. UI equivalent: *Queues* → `order.created.dlq` → *Move messages*.)
An **invalid** message replayed this way goes straight back to the DLQ: purge it instead (§1.5).

### 1.7 Publish a test message manually

A valid event (new random `eventId`; `orderId` 999001 marks it as a test) through the
management API. The body is sent base64-encoded to avoid quoting problems:

```bash
EVENT_ID=$(cat /proc/sys/kernel/random/uuid)
BODY=$(printf '{"eventId":"%s","eventType":"order.created","eventVersion":1,"source":"manual-test","timestamp":"%s","orderId":999001,"customerId":1,"orderStatus":"ACCEPTED","productId":1,"quantity":1}' "$EVENT_ID" "$(date -u +%Y-%m-%dT%H:%M:%SZ)")
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" -H 'content-type: application/json' \
  -X POST localhost:15672/api/exchanges/%2F/orders/publish \
  -d "{\"routing_key\":\"order.created\",\"properties\":{\"delivery_mode\":2,\"content_type\":\"application/json\",\"message_id\":\"$EVENT_ID\"},\"payload\":\"$(printf %s "$BODY" | base64 -w0)\",\"payload_encoding\":\"base64\"}"
```
Expected: `{"routed":true}` (`false` = no queue bound for that routing key). Then:

```bash
docker compose logs --since 1m order-event-consumer | grep -E "Event stored|Duplicate"
```
```
... INFO ... Event stored: eventId=ca866dcc-e119-49f2-ba47-c159b1f2f234, orderId=999001, productId=1, quantity=1
```
Run the `curl` a second time (same `$EVENT_ID`) to see the idempotence:
`WARN ... Duplicate event ignored (already stored): eventId=ca866dcc-...`

An **invalid** message (to test the dead-letter path):

```bash
curl -s -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" -H 'content-type: application/json' \
  -X POST localhost:15672/api/exchanges/%2F/orders/publish \
  -d '{"routing_key":"order.created","properties":{"delivery_mode":2,"message_id":"manual-invalid-1"},"payload":"this is not an order.created event","payload_encoding":"string"}'
```
Expected: `{"routed":true}`, then 1 message in `order.created.dlq` (§1.6). Clean up the test
data afterwards: purge the DLQ (§1.5) and `mongo_q 'db.order_events.deleteMany({orderId: 999001})'`.

The normal way to produce events is of course to create an order:

```bash
set -a; . ./.env; set +a   # admin login for the API (docs/security.md)
curl -u "admin:$APP_ADMIN_PASSWORD" -s -X POST localhost:8080/order/ -H 'Content-Type: application/json' -d '{"customerId":1,"productIds":[1,2,1]}'
```
```
{"accountId":1,"customerId":1,"id":2,"price":3500,"productIds":[1,2,1],"status":"ACCEPTED"}
```
→ 2 events: product 1 with quantity 2, product 2 with quantity 1. The price charges product 1
twice (1000 + 1500 + 1000; customer 1 is NEW, no completed order yet). (Customers 1 to 3 exist in
the demo data; an unknown customer or product id is refused with `422` and publishes no event.)

### 1.8 Logs

```bash
docker compose logs -f rabbitmq                         # broker (connections, auth, alarms, definitions import)
docker compose logs rabbitmq-init                       # topology + users setup at the last start
docker compose logs -f order-event-consumer             # consumer
docker compose logs order-service | grep -E "Event published|Could not publish"     # producer side
docker compose logs order-event-consumer | grep -E "Event stored|Duplicate|NOT stored|Invalid message"
```
```
rabbitmq-init-1  | Topology imported (exchanges orders/orders.dlx, queues order.created/order.created.dlq, policy).
rabbitmq-init-1  | User 'order-publisher' ready (write: exchange orders).
rabbitmq-init-1  | User 'order-consumer' ready (read: queue order.created).
rabbitmq-init-1  | RabbitMQ setup complete.
order-service-1  | 16:22:10.056 INFO  Event published: {"eventId":"a618ee2f-...","eventType":"order.created",...,"orderId":2,...,"productId":1,"quantity":2}
order-event-consumer-1  | ... INFO ... Event stored: eventId=a618ee2f-..., orderId=2, productId=1, quantity=2
```
The same logs are in Grafana (Loki): dashboard *Logs – Explorer*, `service_name` = `rabbitmq`,
`order-event-consumer` or `order-service`.

---

## 2. MongoDB

### 2.1 Connect with mongosh

Interactive shell as root (the password is read inside the container, never typed):

```bash
docker compose exec order-events-db sh -c 'mongosh -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin order_events'
```
As the application user (read/write on `order_events` only, what the consumer uses):

```bash
docker compose exec order-events-db sh -c 'mongosh -u order_events_user -p "$ORDER_EVENTS_DB_PASSWORD" --authenticationDatabase order_events order_events'
```
Prompt: `order_events>`; leave with `exit`. One-shot expressions use the `mongo_q` helper (§0),
e.g. `mongo_q 'db.order_events.estimatedDocumentCount()'` → `43`.

MongoDB is not published on the host (internal network). For a GUI client, add a temporary
override that publishes `127.0.0.1:27017`, as described for PostgreSQL in installation.md §5.3.

### 2.2 Databases, collections, indexes

```bash
mongo_q 'db.adminCommand({listDatabases: 1, nameOnly: true}).databases.map(d => d.name)'
mongo_q 'db.getCollectionNames()'
mongo_q 'db.order_events.getIndexes().map(i => ({name: i.name, key: i.key, unique: !!i.unique}))'
```
```
[ 'admin', 'config', 'local', 'order_events' ]
[ 'order_events' ]
[
  { name: '_id_', key: { _id: 1 }, unique: false },
  { name: 'productId_timestamp', key: { productId: 1, timestamp: -1 }, unique: false },
  { name: 'eventId_unique', key: { eventId: 1 }, unique: true },
  { name: 'timestamp_desc', key: { timestamp: -1 }, unique: false },
  { name: 'orderId', key: { orderId: 1 }, unique: false }
]
```

### 2.3 Common queries on `order_events`

Latest events:

```bash
mongo_q 'db.order_events.find({}, {_id: 0, eventId: 1, orderId: 1, productId: 1, quantity: 1, timestamp: 1}).sort({timestamp: -1}).limit(3)'
```
```
[
  { eventId: 'ca866dcc-...', timestamp: ISODate('2026-12-11T16:43:23.000Z'), orderId: Long('999001'), productId: Long('1'), quantity: 1 },
  { eventId: 'df55c1cb-...', timestamp: ISODate('2026-12-11T16:36:43.157Z'), orderId: Long('25'), productId: Long('1'), quantity: 1 },
  ...
]
```

Events of one order / one product:

```bash
mongo_q 'db.order_events.find({orderId: 15}, {_id: 0, orderId: 1, productId: 1, quantity: 1, orderStatus: 1})'
mongo_q 'db.order_events.countDocuments({productId: 1})'
```
```
[
  { orderId: Long('15'), orderStatus: 'ACCEPTED', productId: Long('8'), quantity: 1 },
  { orderId: Long('15'), orderStatus: 'ACCEPTED', productId: Long('9'), quantity: 1 }
]
6
```

Count by event type:

```bash
mongo_q 'db.order_events.aggregate([{$group: {_id: "$eventType", events: {$sum: 1}}}])'
```
```
[ { _id: 'order.created', events: 43 } ]
```

Events in a period (last hour, or between two dates, UTC):

```bash
mongo_q 'db.order_events.countDocuments({timestamp: {$gte: new Date(Date.now() - 3600 * 1000)}})'
mongo_q 'db.order_events.countDocuments({timestamp: {$gte: ISODate("2026-12-11T16:00:00Z"), $lt: ISODate("2026-12-11T17:00:00Z")}})'
```
```
43
43
```

Orders and quantity per product (top 5):

```bash
mongo_q 'db.order_events.aggregate([{$group: {_id: "$productId", orders: {$addToSet: "$orderId"}, quantity: {$sum: "$quantity"}}}, {$project: {_id: 0, productId: "$_id", orders: {$size: "$orders"}, quantity: 1}}, {$sort: {quantity: -1}}, {$limit: 5}])'
```
```
[
  { quantity: 9, productId: Long('4'), orders: 9 },
  { quantity: 9, productId: Long('1'), orders: 6 },
  { quantity: 8, productId: Long('5'), orders: 8 },
  ...
]
```

### 2.4 Duplicates and the unique index

No `eventId` stored twice (expected: empty list):

```bash
mongo_q 'db.order_events.aggregate([{$group: {_id: "$eventId", n: {$sum: 1}}}, {$match: {n: {$gt: 1}}}]).toArray()'
```
```
[]
```
The unique index refuses a second document with an existing `eventId` (nothing is inserted):

```bash
mongo_q 'try { const e = db.order_events.findOne(); db.order_events.insertOne({eventId: e.eventId}); } catch (err) { print(err.message) }'
```
```
E11000 duplicate key error collection: order_events.order_events index: eventId_unique dup key: { eventId: "a618ee2f-8564-4580-942a-ea6bd4382384" }
```

### 2.5 Backup and restore

Backup of the `order_events` database into a compressed archive on the host:

```bash
docker compose exec -T order-events-db sh -c 'mongodump --quiet --archive --gzip -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --db order_events' > order_events-backup.archive.gz
ls -la order_events-backup.archive.gz
```
```
-rw-r--r-- 1 user user 2429 Dec 11 18:44 order_events-backup.archive.gz
```

Check a backup by restoring it into a **copy** (`order_events_restore_check`), then drop the copy:

```bash
docker compose exec -T order-events-db sh -c 'mongorestore --archive --gzip -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --nsFrom "order_events.*" --nsTo "order_events_restore_check.*"' < order_events-backup.archive.gz
docker compose exec -T order-events-db sh -c 'mongosh --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin order_events_restore_check --eval "print(db.order_events.countDocuments()); db.dropDatabase()"'
```
```
... 43 document(s) restored successfully. 0 document(s) failed to restore.
43
```

Restore into the real database, **keeping** existing documents (missing events are added,
existing ones are reported as failed duplicates: safe to run any time):

```bash
docker compose exec -T order-events-db sh -c 'mongorestore --archive --gzip -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --nsInclude "order_events.*"' < order_events-backup.archive.gz
```
```
... 0 document(s) restored successfully. 43 document(s) failed to restore.     <- all were already there
```
Full replacement (⚠️ **deletes** the current collection first): add `--drop` to the command
above. Stop the consumer during a full replacement (`docker compose stop order-event-consumer`).

### 2.6 Export to JSON / CSV

```bash
# JSON array (Extended JSON: dates as {"$date": ...})
docker compose exec -T order-events-db sh -c 'mongoexport --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --db order_events --collection order_events --jsonArray --sort "{timestamp: 1}"' > order_events.json
# CSV with chosen columns
docker compose exec -T order-events-db sh -c 'mongoexport --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin --db order_events --collection order_events --type csv --fields eventId,eventType,orderId,productId,quantity,orderStatus,timestamp' > order_events.csv
head -3 order_events.csv
```
```
eventId,eventType,orderId,productId,quantity,orderStatus,timestamp
a618ee2f-8564-4580-942a-ea6bd4382384,order.created,2,1,2,ACCEPTED,2026-12-11T16:22:09.836Z
f35a4826-85f1-44f1-a7c5-f562722e5fad,order.created,2,2,1,ACCEPTED,2026-12-11T16:22:09.836Z
```
Add `--query '{"productId": 1}'` to export a subset.

---

## 3. Consul

### 3.1 UI

Open **http://localhost:8500/ui**, click *Log in* and paste `CONSUL_MANAGEMENT_TOKEN` from `.env`.
*Services* shows `rabbitmq` (tags `amqp`, `broker`, `management`, `metrics`), `order-events-db`
and `order-event-consumer`; click a service → *Health checks* and *Metadata* (ports, URLs).

```bash
curl -s -o /dev/null -w "%{http_code}\n" localhost:8500/ui/
```
Expected: `200`

### 3.2 Services and members

```bash
consul_cli catalog services -tags
consul_cli members
```
```
...
order-event-consumer       metrics,spring-boot
order-events-db            database,metrics,mongodb
rabbitmq                   amqp,broker,management,metrics
...
Node           Address          Status  Type    Build   Protocol  DC   Partition  Segment
consul-server  172.21.0.3:8301  alive   server  1.22.7  2         dc1  default    <all>
```

Catalog entry with address, port and tags:

```bash
curl -s -H "X-Consul-Token: $CONSUL_MANAGEMENT_TOKEN" localhost:8500/v1/catalog/service/rabbitmq \
  | python3 -c "import sys,json; [print(s['ServiceName'], s['ServiceAddress'], s['ServicePort'], s['ServiceTags'], s['ServiceMeta']['management_port'], s['ServiceMeta']['metrics_port']) for s in json.load(sys.stdin)]"
```
```
rabbitmq rabbitmq 5672 ['amqp', 'management', 'metrics', 'broker'] 15672 15692
```

### 3.3 Health checks

```bash
curl -s -H "X-Consul-Token: $CONSUL_MANAGEMENT_TOKEN" localhost:8500/v1/health/service/rabbitmq \
  | python3 -c "import sys,json; [print(c['CheckID'], c['Status'], c['Output'][:80]) for e in json.load(sys.stdin) for c in e['Checks']]"
```
```
serfHealth passing Agent alive and reachable
rabbitmq-amqp passing TCP connect rabbitmq:5672: Success
rabbitmq-prometheus passing HTTP GET http://rabbitmq:15692/metrics: 200 OK Output: ...
```
When RabbitMQ is stopped (`docker compose stop rabbitmq`, ~15 s):
```
rabbitmq-amqp critical dial tcp 172.22.0.12:5672: connect: connection refused
rabbitmq-prometheus critical Get "http://rabbitmq:15692/metrics": dial tcp: lookup rabbitmq on 127.0.0.11:53: no such host
```
Replace `rabbitmq` by `order-events-db` or `order-event-consumer` for the other services.
Only healthy instances: add `?passing` (`.../health/service/rabbitmq?passing` → empty list when
critical). All checks of the cluster with their state:

```bash
curl -s -H "X-Consul-Token: $CONSUL_MANAGEMENT_TOKEN" localhost:8500/v1/health/state/any | grep -o '"Status":"[a-z]*"' | sort | uniq -c
```
Expected: `21 "Status":"passing"`

### 3.4 DNS

```bash
dig @127.0.0.1 -p 8600 rabbitmq.service.consul
dig @127.0.0.1 -p 8600 rabbitmq.service.consul SRV +short
```
```
rabbitmq.service.consul. 0	IN	CNAME	rabbitmq.
1 1 5672 rabbitmq.
```
The answer is a CNAME / SRV target `rabbitmq.` (the Docker DNS name the service is registered
with), resolvable inside the Docker networks. `dig` is in the `dnsutils` (Debian/Ubuntu) or
`bind-utils` package. Without it, use a throw-away container or Consul's own image:

```bash
docker run --rm --network host --entrypoint dig internetsystemsconsortium/bind9:9.20 @127.0.0.1 -p 8600 rabbitmq.service.consul SRV +short
docker compose exec consul nslookup -port=8600 -type=SRV rabbitmq.service.consul 127.0.0.1
```
```
1 1 5672 rabbitmq.

rabbitmq.service.consul	service = 1 1 5672 rabbitmq
```
An empty answer means: service critical (only healthy instances are returned) or the DNS token
is missing (rerun `docker compose up -d consul-init`).

### 3.5 Deregister and re-register a service

RabbitMQ and MongoDB come from `consul/config/services-broker.hcl`: deregistering removes them
until the next reload / restart of Consul, which re-registers them from the file.

```bash
consul_cli services deregister -id=rabbitmq
consul_cli catalog services | grep -c '^rabbitmq$'      # 0: gone
consul_cli reload                                        # re-reads consul/config/*.hcl
consul_cli catalog services | grep '^rabbitmq$'
```
```
Deregistered service: rabbitmq
0
Configuration reload triggered
rabbitmq
```
While deregistered, Prometheus stops scraping RabbitMQ (alert `RabbitMQDown` via `absent()`
after 1 minute). To remove a service **permanently**, delete its block from the `.hcl` file, then
`consul_cli reload`. Spring services (`order-event-consumer`) deregister themselves when stopped
and register again when started (`docker compose stop|start order-event-consumer`).

---

## 4. Prometheus and Grafana

### 4.1 URLs and logins

- Prometheus: **http://127.0.0.1:9090** (no login, this machine only). *Status → Targets*,
  *Alerts*, *Query*.
- Grafana: **http://localhost:3000**, `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD`.
  Dashboards → folder *Supervision* → **RabbitMQ - Order events pipeline** and
  **RabbitMQ - Overview (official)**.

### 4.2 Targets

```bash
curl -s 'localhost:9090/api/v1/targets?state=active' | python3 -c "
import sys, json
for t in json.load(sys.stdin)['data']['activeTargets']:
    l = t['labels']
    if l['job'] in ('rabbitmq', 'mongodb') or l.get('service_name') in ('order-event-consumer', 'order-service'):
        print(l['job'], l.get('service_name'), t['scrapeUrl'], t['health'])"
```
```
spring-boot order-service http://order-service:8080/actuator/prometheus up
rabbitmq rabbitmq http://rabbitmq:15692/metrics up
spring-boot order-event-consumer http://order-event-consumer:8080/actuator/prometheus up
mongodb order-events-db http://order-events-db-exporter:9216/metrics up
```
All targets: `curl -s localhost:9090/api/v1/targets | grep -o '"health":"[a-z]*"' | sort | uniq -c` → `19 "health":"up"`.

RabbitMQ's own endpoint, directly:

```bash
curl -s localhost:15692/metrics | grep '^rabbitmq_queue_messages_ready'
```
```
rabbitmq_queue_messages_ready{vhost="/",queue="order.created.dlq"} 0
rabbitmq_queue_messages_ready{vhost="/",queue="order.created"} 0
```

### 4.3 Useful PromQL queries

Run them in the Prometheus UI, or with `curl -s localhost:9090/api/v1/query --data-urlencode 'query=<expr>'`.

| Question | PromQL |
|---|---|
| Messages waiting, per queue | `rabbitmq_queue_messages_ready` |
| Delivered but not acked | `rabbitmq_queue_messages_unacked` |
| Consumers per queue (1 expected on order.created) | `rabbitmq_queue_consumers` |
| Messages in the DLQ | `rabbitmq_queue_messages{queue="order.created.dlq"}` |
| Publish rate per queue | `sum by (queue) (rate(rabbitmq_queue_messages_published_total[5m]))` |
| Delivery rate (broker) | `sum(rate(rabbitmq_global_messages_delivered_total[5m]))` |
| Dead-letterings per minute | `sum(rate(rabbitmq_global_messages_dead_lettered_rejected_total[5m])) * 60` |
| Events stored / duplicates / invalid / failed (1 h) | `sum by (result) (increase(order_events_consumed_total[1h]))` |
| Publish failures in order-service (1 h) | `sum(increase(order_events_published_total{result!="success"}[1h]))` |
| Broker memory, % of the watermark | `rabbitmq_process_resident_memory_bytes / rabbitmq_resident_memory_limit_bytes` |
| Documents in MongoDB | `mongodb_collstats_storageStats_count{collection="order_events"}` |
| Firing alerts | `ALERTS{alertstate="firing"}` |

Example:

```bash
curl -s localhost:9090/api/v1/query --data-urlencode 'query=rabbitmq_queue_consumers' \
  | python3 -c "import sys,json; [print(r['metric']['queue'], r['value'][1]) for r in json.load(sys.stdin)['data']['result']]"
```
```
order.created.dlq 0
order.created 1
```
Alerts currently firing (empty list when all is well):

```bash
curl -s localhost:9090/api/v1/alerts | python3 -c "import sys,json; [print(a['labels']['alertname'], a['state'], a['labels'].get('queue','')) for a in json.load(sys.stdin)['data']['alerts']]"
```
With the consumer stopped for 2+ minutes and a message in the DLQ:
```
RabbitMQNoConsumer firing order.created
RabbitMQDeadLetterQueueNotEmpty firing order.created.dlq
```

### 4.4 Reload the Prometheus configuration

After editing `monitoring/prometheus/prometheus.yml` or `rules/alerts.yml` (the lifecycle API is
disabled, so `POST /-/reload` returns 403: use the signal):

```bash
docker run --rm --entrypoint promtool -v "$PWD/monitoring/prometheus:/p:ro" prom/prometheus:v3.16.0 check rules /p/rules/alerts.yml
docker compose kill -s SIGHUP prometheus
curl -s localhost:9090/api/v1/rules | python3 -c "import sys,json; [print(g['name'], len(g['rules'])) for g in json.load(sys.stdin)['data']['groups']]"
```
```
  SUCCESS: 16 rules found
 Container sample-spring-cloud-consul-prometheus-1 Killed      <- only the HUP signal: it keeps running
availability 4
broker 7
resources 5
```

### 4.5 Grafana: data source and dashboards

Data source and provisioned dashboards:

```bash
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" localhost:3000/api/datasources/uid/prometheus/health
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" "localhost:3000/api/search?query=RabbitMQ" \
  | python3 -c "import sys,json; [print(d['uid'], '|', d['title'], '|', d.get('folderTitle')) for d in json.load(sys.stdin)]"
```
```
{"details":{"application":"Prometheus",...},"message":"Successfully queried the Prometheus API.","status":"OK"}
rabbitmq-order-events | RabbitMQ - Order events pipeline | Supervision
rabbitmq-overview | RabbitMQ - Overview (official) | Supervision
```

**Update a dashboard**: the dashboards are provisioned read-only from
`monitoring/grafana/dashboards/*.json`. Edit the JSON file (or: open the dashboard, *Edit* →
change → *Save* is refused → *Export → Export as JSON* and paste it into the file); Grafana
reloads the file within 30 s. Commit the file.

**Export** a dashboard to a file (e.g. after changes in a non-provisioned copy):

```bash
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" localhost:3000/api/dashboards/uid/rabbitmq-order-events \
  | python3 -c "import sys,json; d=json.load(sys.stdin)['dashboard']; d.pop('id',None); json.dump(d, open('rabbitmq-order-events.export.json','w'), indent=2); print(d['title'], 'version', d['version'], len(d['panels']), 'panels')"
```
```
RabbitMQ - Order events pipeline version 2 37 panels
```

**Import** a dashboard JSON through the API (here a copy under another uid, then deleted):

```bash
python3 -c "
import json; d=json.load(open('rabbitmq-order-events.export.json')); d['uid']='rabbitmq-import-test'; d['title']='RabbitMQ import test'; d.pop('version',None)
json.dump({'dashboard': d, 'overwrite': True, 'folderUid': ''}, open('import-body.json','w'))"
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" -H 'Content-Type: application/json' -X POST localhost:3000/api/dashboards/db -d @import-body.json
curl -s -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" -X DELETE localhost:3000/api/dashboards/uid/rabbitmq-import-test
```
```
{"folderUid":"","id":1227489143566336,"slug":"rabbitmq-import-test","status":"success","uid":"rabbitmq-import-test","url":"/d/rabbitmq-import-test/rabbitmq-import-test","version":1}
{"message":"Dashboard RabbitMQ import test deleted","title":"RabbitMQ import test","uid":"rabbitmq-import-test"}
```
To import a newer official *RabbitMQ-Overview* from grafana.com (id 10991) in the UI:
*Dashboards → New → Import*, id `10991`, data source *Prometheus*. To make it permanent, replace
`monitoring/grafana/dashboards/rabbitmq-overview.json` with the exported JSON (keep `uid`
`rabbitmq-overview`, data source uid `prometheus`, and set the `namespace` variable to a hidden
constant with an empty value, see broker.md §9.2).

---

## 5. End-to-end diagnosis

**Symptom: an order was created (`POST /order/` answered 200 with an `id`) but its event is not
in MongoDB.** Follow the path API → RabbitMQ → consumer → MongoDB; stop at the first step that
fails. Replace `15` by your order id.

**Step 0: overview.** Grafana → *RabbitMQ - Order events pipeline*: the status row tells you at
once whether RabbitMQ, the consumer or MongoDB is DOWN, whether `order.created` has a consumer,
and whether the DLQ is non-empty; the *Alerts* row lists firing broker alerts. Consul UI →
*Services*: any red check on `rabbitmq`, `order-events-db`, `order-event-consumer`?

```bash
docker compose ps rabbitmq order-event-consumer order-events-db order-service    # all Up (healthy)?
```

**Step 1: is the event in MongoDB after all?**

```bash
mongo_q 'db.order_events.find({orderId: 15}, {_id: 0, eventId: 1, productId: 1, quantity: 1, receivedAt: 1})'
```
Empty → continue.

**Step 2: did order-service publish it?**

```bash
docker compose logs order-service | grep -E '"orderId":15,|orderId=15,'
```
- `INFO Event published: {...,"orderId":15,...}` → the broker confirmed it: go to step 3.
- `ERROR Could not publish order.created event ... (orderId=15, ...)` → RabbitMQ was unreachable
  or refused it: the event is **lost** (no outbox). Check RabbitMQ (step 3) and, once fixed,
  republish it by hand (§1.7 with the real `orderId`, `productId`, `quantity`, `customerId`).
- `ERROR Event NOT routed to any queue` → the binding/queue is missing: run
  `docker compose up -d rabbitmq-init` (re-imports the topology) and republish.
- Nothing at all → the order creation failed before publishing (check the HTTP status), or the
  logs rotated: look in Grafana *Logs – Explorer* (`service_name=order-service`).

**Step 3: is RabbitMQ healthy and is the message stuck in a queue?**

```bash
docker compose exec rabbitmq rabbitmq-diagnostics check_running
docker compose exec rabbitmq rabbitmq-diagnostics alarms
docker compose exec rabbitmq rabbitmqctl list_queues name messages_ready messages_unacknowledged consumers
```
- `order.created` **messages_ready > 0 and consumers 0** → the consumer is down: step 4.
- `order.created` **messages_unacknowledged > 0** for a long time → the consumer holds it and
  is retrying (MongoDB problem): step 5.
- `order.created.dlq` **messages > 0** → it was dead-lettered: §1.6 shows why (`x-death`
  reason and the consumer log line). Fix the cause, then replay (§1.6).
- An alarm is raised → publishers are blocked: free memory/disk, then republish lost events.

**Step 4: is the consumer running and connected?**

```bash
docker compose ps order-event-consumer
docker compose exec order-event-consumer curl -s localhost:8080/actuator/health
docker compose exec rabbitmq rabbitmqctl list_connections user state
docker compose logs --tail 50 order-event-consumer
```
- Not running → `docker compose up -d order-event-consumer`; the backlog is consumed at once.
- Health `DOWN` → read `docker compose logs order-event-consumer`: RabbitMQ `ACCESS_REFUSED`
  (wrong `RABBITMQ_CONSUMER_PASSWORD`: rerun `docker compose up -d rabbitmq-init` then restart the
  consumer) or MongoDB authentication/timeout errors (step 5).
- No `order-consumer` connection → same as above.

**Step 5: is MongoDB reachable and writable?**

```bash
docker compose ps order-events-db
curl -s -H "X-Consul-Token: $CONSUL_MANAGEMENT_TOKEN" localhost:8500/v1/health/service/order-events-db \
  | python3 -c "import sys,json; [print(c['CheckID'], c['Status'], c['Output'][:80]) for e in json.load(sys.stdin) for c in e['Checks']]"
docker compose logs order-event-consumer | grep -E "NOT stored|Timed out|Authentication failed" | tail -5
mongo_q 'db.order_events.estimatedDocumentCount()'
```
- Check `critical` / container down → `docker compose up -d order-events-db`, wait for
  *healthy*, then replay the DLQ (§1.6).
- `Authentication failed` → `ORDER_EVENTS_DB_PASSWORD` in `.env` differs from the one stored in
  the volume: see §6.

**Step 6: confirm the fix**: create a new order (§1.7) and check `Event stored` in the consumer
logs and the document with step 1. In Grafana, *Application: events published / consumed* must
show the same rate for `published: success` and `consumed: stored`.

---

## 6. Changing passwords and other maintenance

**RabbitMQ application users** (`RABBITMQ_PUBLISHER_PASSWORD`, `RABBITMQ_CONSUMER_PASSWORD`):
change them in `.env`, then

```bash
docker compose up -d rabbitmq-init order-service order-event-consumer    # rabbitmq-init re-applies the passwords
```

**RabbitMQ admin** (`RABBITMQ_ADMIN_PASSWORD`, stored in the `rabbitmq-data` volume since the
first start): change it in the broker **and** in `.env` (same value):

```bash
set -a; . ./.env; set +a          # after editing .env
docker compose exec rabbitmq rabbitmqctl change_password "$RABBITMQ_ADMIN_USER" "$RABBITMQ_ADMIN_PASSWORD"
curl -s -o /dev/null -w "%{http_code}\n" -u "$RABBITMQ_ADMIN_USER:$RABBITMQ_ADMIN_PASSWORD" localhost:15672/api/whoami   # 200
```
Symptom of a mismatch: `rabbitmq-init` exits 1 with *management API not reachable or admin
login refused after 60s*, and order-service / the consumer do not start.

**MongoDB users** (stored in the `order-events-db-data` volume since the first start): change
the value in `.env`, then apply it inside MongoDB (the new value is read from the container
environment, so recreate the container first):

```bash
docker compose up -d order-events-db
docker compose exec order-events-db sh -c 'mongosh --quiet -u "$MONGO_INITDB_ROOT_USERNAME" -p "$MONGO_INITDB_ROOT_PASSWORD" --authenticationDatabase admin order_events --eval "db.changeUserPassword(\"order_events_user\", process.env.ORDER_EVENTS_DB_PASSWORD); print(\"ok\")"'
docker compose up -d order-event-consumer
```
Expected: `ok`. Same for the exporter with
`db.getSiblingDB("admin").changeUserPassword("mongodb_exporter", process.env.MONGODB_EXPORTER_PASSWORD)`
then `docker compose up -d order-events-db-exporter`. (For the root password itself, change it
with `db.getSiblingDB("admin").changeUserPassword(...)` using the old root password.)

**Reset the event store** (⚠️ deletes all stored events): `docker compose rm -sf order-events-db`
then `docker volume rm sample-spring-cloud-consul_order-events-db-data`, then
`docker compose up -d` (users are recreated from `.env`). Same pattern for RabbitMQ
(`rabbitmq-data`: users, topology and pending messages).

**Change the topology** (e.g. `delivery-limit`): edit `rabbitmq/init/definitions.json`, then
`docker compose up -d rabbitmq-init`. Changing a policy updates existing queues; changing queue
arguments of an existing queue requires deleting it first (and losing its messages).

**Rebuild after a code change**:
`docker compose up -d --build order-service order-event-consumer`.
