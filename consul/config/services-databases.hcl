# PostgreSQL databases registered in Consul (one per data-owning service).
#
# Loaded by the Consul server from /consul/config (mounted read-only, see docker-compose.yml)
# and registered with the "config_file_service_registration" ACL token that consul-init
# sets on the agent (policy consul/init/registration-policy.hcl).
#
# - address/port: the address the owning service uses (Docker DNS name on its private
#   network). Only the owning service and the database's exporter can reach it.
# - meta: descriptive only. NEVER put passwords or other secrets here: Consul metadata is
#   readable by every token with service:read.
#   metrics_address / metrics_path / metrics_job tell Prometheus where to scrape the
#   database's exporter (consul_sd_configs, see monitoring/prometheus/prometheus.yml).
# - check: a script check (allowed by enable_local_script_checks, config files only) that
#   verifies the engine really answers queries, through the exporter
#   (consul/scripts/check-postgres.sh).
# - The "environment" metadata is the Consul node metadata (node_meta, set from
#   DEPLOYMENT_ENVIRONMENT in docker-compose.yml), shared by every service of the node.

services {
  id      = "account-db"
  name    = "account-db"
  address = "account-db"
  port    = 5432
  tags    = ["database", "postgresql", "metrics"]
  meta {
    db_engine       = "postgresql"
    db_version      = "18.7"
    db_name         = "account_db"
    db_role         = "primary"
    owner_service   = "account-service"
    docker_network  = "account-db-net"
    metrics_address = "account-db-exporter:9187"
    metrics_path    = "/metrics"
    metrics_job     = "postgres"
  }
  check {
    id       = "account-db-postgres"
    name     = "PostgreSQL answers queries"
    args     = ["/bin/sh", "/consul/scripts/check-postgres.sh", "account-db-exporter:9187"]
    interval = "15s"
    timeout  = "10s"
  }
}

services {
  id      = "customer-db"
  name    = "customer-db"
  address = "customer-db"
  port    = 5432
  tags    = ["database", "postgresql", "metrics"]
  meta {
    db_engine       = "postgresql"
    db_version      = "18.7"
    db_name         = "customer_db"
    db_role         = "primary"
    owner_service   = "customer-service"
    docker_network  = "customer-db-net"
    metrics_address = "customer-db-exporter:9187"
    metrics_path    = "/metrics"
    metrics_job     = "postgres"
  }
  check {
    id       = "customer-db-postgres"
    name     = "PostgreSQL answers queries"
    args     = ["/bin/sh", "/consul/scripts/check-postgres.sh", "customer-db-exporter:9187"]
    interval = "15s"
    timeout  = "10s"
  }
}

services {
  id      = "product-db"
  name    = "product-db"
  address = "product-db"
  port    = 5432
  tags    = ["database", "postgresql", "metrics"]
  meta {
    db_engine       = "postgresql"
    db_version      = "18.7"
    db_name         = "product_db"
    db_role         = "primary"
    owner_service   = "product-service"
    docker_network  = "product-db-net"
    metrics_address = "product-db-exporter:9187"
    metrics_path    = "/metrics"
    metrics_job     = "postgres"
  }
  check {
    id       = "product-db-postgres"
    name     = "PostgreSQL answers queries"
    args     = ["/bin/sh", "/consul/scripts/check-postgres.sh", "product-db-exporter:9187"]
    interval = "15s"
    timeout  = "10s"
  }
}

services {
  id      = "order-db"
  name    = "order-db"
  address = "order-db"
  port    = 5432
  tags    = ["database", "postgresql", "metrics"]
  meta {
    db_engine       = "postgresql"
    db_version      = "18.7"
    db_name         = "order_db"
    db_role         = "primary"
    owner_service   = "order-service"
    docker_network  = "order-db-net"
    metrics_address = "order-db-exporter:9187"
    metrics_path    = "/metrics"
    metrics_job     = "postgres"
  }
  check {
    id       = "order-db-postgres"
    name     = "PostgreSQL answers queries"
    args     = ["/bin/sh", "/consul/scripts/check-postgres.sh", "order-db-exporter:9187"]
    interval = "15s"
    timeout  = "10s"
  }
}
