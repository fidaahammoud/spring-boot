#!/bin/sh
# One-shot RabbitMQ setup, run by the rabbitmq-init container (curlimages/curl) through the
# management HTTP API with the admin account. Idempotent: safe to run on every `docker compose up`.
#
#  1. imports the topology from definitions.json (exchanges, queues, bindings, dead-letter
#     policy): existing objects are left as they are, missing ones are created;
#  2. creates/updates the two application users with least-privilege permissions
#     (passwords come from .env, never from the repository):
#       order-publisher : may only publish to the "orders" exchange      (order-service)
#       order-consumer  : may only consume from the order.created queue  (order-event-consumer)
set -eu

API="${RABBITMQ_API:-http://rabbitmq:15672/api}"
AUTH="${RABBITMQ_ADMIN_USER}:${RABBITMQ_ADMIN_PASSWORD}"

# api <method> <path> [json-body]: fails (exit 1) on any HTTP status >= 400.
api() {
  if [ $# -ge 3 ]; then
    curl -fsS -u "$AUTH" -X "$1" -H 'content-type: application/json' --data "$3" "$API$2" >/dev/null
  else
    curl -fsS -u "$AUTH" -X "$1" "$API$2" >/dev/null
  fi
}

echo "Waiting for the RabbitMQ management API..."
i=0
until curl -fsS -u "$AUTH" "$API/overview" >/dev/null 2>&1; do
  i=$((i + 1))
  if [ "$i" -ge 60 ]; then
    echo "ERROR: management API not reachable or admin login refused after 60s." >&2
    echo "If you changed RABBITMQ_ADMIN_PASSWORD after the first start, the old one is still" >&2
    echo "stored in the rabbitmq-data volume (see docs/operations.md, RabbitMQ troubleshooting)." >&2
    exit 1
  fi
  sleep 1
done

# 1. Topology
curl -fsS -u "$AUTH" -X POST -H 'content-type: application/json' \
     --data @/init/definitions.json "$API/definitions" >/dev/null
echo "Topology imported (exchanges orders/orders.dlx, queues order.created/order.created.dlq, policy)."

# 2. Application users. JSON values are built with printf; passwords must not contain '"' or '\'
#    (generate them with: openssl rand -hex 24).
api PUT /users/order-publisher "$(printf '{"password":"%s","tags":""}' "$RABBITMQ_PUBLISHER_PASSWORD")"
api PUT /permissions/%2F/order-publisher '{"configure":"^$","write":"^orders$","read":"^$"}'
echo "User 'order-publisher' ready (write: exchange orders)."

api PUT /users/order-consumer "$(printf '{"password":"%s","tags":""}' "$RABBITMQ_CONSUMER_PASSWORD")"
api PUT /permissions/%2F/order-consumer '{"configure":"^$","write":"^$","read":"^order\\.created$"}'
echo "User 'order-consumer' ready (read: queue order.created)."

echo "RabbitMQ setup complete."
