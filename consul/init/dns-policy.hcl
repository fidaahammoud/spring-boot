# ACL policy of the agent's "dns" token: Consul DNS interface (port 8600), e.g.
#   dig @127.0.0.1 -p 8600 rabbitmq.service.consul
# Read-only: resolve services and nodes, nothing else.
service_prefix "" { policy = "read" }
node_prefix    "" { policy = "read" }
