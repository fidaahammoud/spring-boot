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
