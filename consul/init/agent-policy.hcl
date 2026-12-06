# ACL policy for the Consul agent itself: it must register its own node
# and sync service/health-check state into the catalog.
node_prefix    "" { policy = "write" }
service_prefix "" { policy = "read" }
