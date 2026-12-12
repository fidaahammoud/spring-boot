# ACL policy for the Spring Boot microservices (least privilege).

# Each service may register/deregister only its own name.
service "account-service"  { policy = "write" }
service "customer-service" { policy = "write" }
service "product-service"  { policy = "write" }
service "order-service"    { policy = "write" }
service "gateway-service"  { policy = "write" }
service "order-event-consumer" { policy = "write" }

# Discovery: read every service and node in the catalog
# (needed by Feign/LoadBalancer and by the gateway's lb:// routes).
service_prefix "" { policy = "read" }
node_prefix    "" { policy = "read" }

# Spring Cloud Consul Config reads keys under config/ (e.g. config/order-service/...).
key_prefix "config/" { policy = "read" }

# Spring's Consul health indicator queries agent information.
agent_prefix "" { policy = "read" }
