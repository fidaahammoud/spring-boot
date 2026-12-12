# Consul server configuration (single-node, for local development).
# Loaded from /consul/config by the official image entrypoint.
# The initial management token is NOT stored here: it comes from .env through
# the CONSUL_LOCAL_CONFIG environment variable (see docker-compose.yml).

datacenter       = "dc1"
node_name        = "consul-server"
server           = true
bootstrap_expect = 1          # one server is enough to elect a leader
client_addr      = "0.0.0.0"  # listen for HTTP API/UI on all container interfaces

ui_config {
  enabled = true
}

acl {
  enabled                  = true
  default_policy           = "deny"  # nothing is allowed without a valid token
  down_policy              = "extend-cache"
  enable_token_persistence = true    # keep the agent token set by consul-init across restarts
}

# --- Supervision (see docs/supervision.md) -----------------------------------------
# Allow script health checks, but ONLY those defined in local configuration files
# (services-databases.hcl). Script checks sent through the HTTP API stay refused.
enable_local_script_checks = true

# Expose Consul's own metrics in Prometheus format on /v1/agent/metrics?format=prometheus
# (read by Prometheus with its own ACL token, agent:read).
telemetry {
  prometheus_retention_time = "60s"
  disable_hostname          = true
}
