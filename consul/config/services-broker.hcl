# Event-driven part of the project (see docs/broker.md): RabbitMQ and the MongoDB event store.
#
# Registered from this configuration file (like services-databases.hcl and
# services-monitoring.hcl) with the "config_file_service_registration" ACL token set by
# consul-init (policy consul/init/registration-policy.hcl):
#   - declarative and versioned with the code, no extra container or start-up script;
#   - re-registered automatically every time Consul starts (state lives in this file);
#   - the checks run inside the Consul agent, so a stopped container turns them critical.
# The consumer (order-event-consumer) is a Spring Boot service: it registers itself.
#
# Every service tagged "metrics" is scraped by Prometheus (consul_sd_configs): metadata
# metrics_address / metrics_path / metrics_job tell it where and under which job name.
# NEVER put passwords in meta: it is readable by every token with service:read.

# -----------------------------------------------------------------------------
# RabbitMQ: one service, three ports. The service port is AMQP (what clients use);
# the management and metrics ports are in the metadata (a Consul service has one port).
# -----------------------------------------------------------------------------
services {
  id      = "rabbitmq"
  name    = "rabbitmq"
  address = "rabbitmq"            # Docker DNS name (broker-net / monitoring-net)
  port    = 5672
  tags    = ["amqp", "management", "metrics", "broker"]
  meta {
    broker_version  = "4.4.1"
    amqp_port       = "5672"
    management_port = "15672"
    metrics_port    = "15692"
    management_url  = "http://rabbitmq:15672"
    metrics_address = "rabbitmq:15692"
    metrics_path    = "/metrics"
    metrics_job     = "rabbitmq"
    exchange        = "orders"
    queues          = "order.created,order.created.dlq"
  }
  checks = [
    # The AMQP listener accepts TCP connections (what the producer and the consumer need).
    {
      id       = "rabbitmq-amqp"
      name     = "AMQP port 5672 accepts connections"
      tcp      = "rabbitmq:5672"
      interval = "10s"
      timeout  = "3s"
    },
    # The node is running and its Prometheus endpoint answers (rabbitmq_prometheus plugin,
    # no credentials needed: the management API would need a password in this file).
    {
      id       = "rabbitmq-prometheus"
      name     = "Prometheus endpoint :15692/metrics"
      http     = "http://rabbitmq:15692/metrics"
      method   = "GET"
      interval = "15s"
      timeout  = "5s"
    },
  ]
}

# -----------------------------------------------------------------------------
# MongoDB: event store of order-event-consumer. It sits on a private network
# (order-events-db-net) that Consul cannot reach: the check asks its exporter.
# -----------------------------------------------------------------------------
services {
  id      = "order-events-db"
  name    = "order-events-db"
  address = "order-events-db"
  port    = 27017
  tags    = ["database", "mongodb", "metrics"]
  meta {
    db_engine       = "mongodb"
    db_version      = "8.0.40"
    db_name         = "order_events"
    db_role         = "primary"
    owner_service   = "order-event-consumer"
    docker_network  = "order-events-db-net"
    metrics_address = "order-events-db-exporter:9216"
    metrics_path    = "/metrics"
    metrics_job     = "mongodb"
  }
  check {
    id       = "order-events-db-mongodb"
    name     = "MongoDB answers commands"
    args     = ["/bin/sh", "/consul/scripts/check-mongodb.sh", "order-events-db-exporter:9216"]
    interval = "15s"
    timeout  = "10s"
  }
}
