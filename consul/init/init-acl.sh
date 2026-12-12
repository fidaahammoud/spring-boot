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
    echo "still stored in the consul-data volume (see docs/installation.md, troubleshooting)." >&2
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
create_policy registration /init/registration-policy.hcl "Services defined in Consul config files (databases, supervision)"
create_policy prometheus   /init/prometheus-policy.hcl   "Prometheus: service discovery and Consul metrics (read-only)"
create_policy dns          /init/dns-policy.hcl          "Consul DNS interface (read-only)"

create_token "$CONSUL_AGENT_TOKEN"        agent        "Consul server agent token"
create_token "$CONSUL_APP_TOKEN"          app-services "Token used by the Spring Boot microservices"
create_token "$CONSUL_REGISTRATION_TOKEN" registration "Registers the services defined in Consul config files"
create_token "$CONSUL_PROMETHEUS_TOKEN"   prometheus   "Token used by Prometheus"
create_token "$CONSUL_DNS_TOKEN"          dns          "Token used by the Consul DNS interface"

# Give the running agent its tokens (persisted thanks to enable_token_persistence).
consul acl set-agent-token agent "$CONSUL_AGENT_TOKEN" >/dev/null
# Token used to register the services and checks of consul/config/services-*.hcl.
consul acl set-agent-token config_file_service_registration "$CONSUL_REGISTRATION_TOKEN" >/dev/null
# Token used to answer DNS queries (port 8600): without it, default_policy=deny hides everything.
consul acl set-agent-token dns "$CONSUL_DNS_TOKEN" >/dev/null
echo "Agent tokens applied."

# The agent registers the services of consul/config/services-*.hcl when it starts, possibly
# BEFORE this script has created or updated the registration policy (first start, or a service
# added to those files): such registrations are refused ("blocked by ACLs") and not retried.
# A reload re-registers them now that the policy allows it. Harmless when nothing changed.
consul reload >/dev/null
echo "Configuration reloaded (services from consul/config/services-*.hcl registered). Consul ACL setup complete."
