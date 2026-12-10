# ACL policy used by Prometheus (read-only).
# - service/node read: Consul service discovery (consul_sd_configs)
# - agent read: Consul's own metrics (/v1/agent/metrics?format=prometheus)
service_prefix "" { policy = "read" }
node_prefix    "" { policy = "read" }
agent_prefix   "" { policy = "read" }
