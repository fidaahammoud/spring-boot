# ACL policy of the "config_file_service_registration" agent token: the services and checks
# defined in Consul configuration files (consul/config/services-*.hcl).
# Least privilege: write access to these exact service names only.

# PostgreSQL databases
service "account-db"  { policy = "write" }
service "customer-db" { policy = "write" }
service "product-db"  { policy = "write" }
service "order-db"    { policy = "write" }

# Supervision stack
service "prometheus"            { policy = "write" }
service "loki"                  { policy = "write" }
service "grafana"               { policy = "write" }
service "alloy"                 { policy = "write" }
service "cadvisor"              { policy = "write" }
service "node-exporter"         { policy = "write" }
service "docker-state-exporter" { policy = "write" }

# Event-driven part (services-broker.hcl)
service "rabbitmq"        { policy = "write" }
service "order-events-db" { policy = "write" }

# Registering a service on a node requires reading that node.
node_prefix "" { policy = "read" }
