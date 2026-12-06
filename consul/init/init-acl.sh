#!/bin/sh
# One-shot ACL setup, run by the consul-init container.
# Idempotent: safe to run on every `docker compose up`.
set -eu

export CONSUL_HTTP_ADDR="${CONSUL_HTTP_ADDR:-http://consul:8500}"
export CONSUL_HTTP_TOKEN="$CONSUL_MANAGEMENT_TOKEN"

echo "Waiting for the Consul ACL system to accept the management token..."
i=0
until consul acl token read -self >/dev/null 2>&1; do
  i=$((i + 1))
  if [ "$i" -ge 60 ]; then
    echo "ERROR: management token rejected after 60s." >&2
    echo "If you changed CONSUL_MANAGEMENT_TOKEN after the first start, the old one is" >&2
    echo "still stored in the consul-data volume (see installation.md, troubleshooting)." >&2
    exit 1
  fi
  sleep 1
done

# create_policy <name> <rules-file> <description>
create_policy() {
  if consul acl policy read -name "$1" >/dev/null 2>&1; then
    consul acl policy update -name "$1" -rules "@$2" >/dev/null
    echo "Policy '$1' updated."
  else
    consul acl policy create -name "$1" -rules "@$2" -description "$3" >/dev/null
    echo "Policy '$1' created."
  fi
}

# create_token <secret> <policy> <description>  (the secret comes from .env)
create_token() {
  if CONSUL_HTTP_TOKEN="$1" consul acl token read -self >/dev/null 2>&1; then
    echo "Token for '$2' already exists."
  else
    consul acl token create -secret "$1" -policy-name "$2" -description "$3" >/dev/null
    echo "Token for '$2' created."
  fi
}

create_policy agent        /init/agent-policy.hcl        "Consul agent: node registration"
create_policy app-services /init/app-services-policy.hcl "Spring Boot microservices"

create_token "$CONSUL_AGENT_TOKEN" agent        "Consul server agent token"
create_token "$CONSUL_APP_TOKEN"   app-services "Token used by the Spring Boot microservices"

# Give the running agent its token (persisted thanks to enable_token_persistence).
consul acl set-agent-token agent "$CONSUL_AGENT_TOKEN" >/dev/null
echo "Agent token applied. Consul ACL setup complete."
