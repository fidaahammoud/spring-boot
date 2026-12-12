# Supervision components registered in Consul (see docs/supervision.md).
#
# Every service tagged "metrics" is scraped automatically by Prometheus through Consul
# service discovery: adding a block here (or a Spring service with the tag) is enough to
# add a scrape target. Optional metadata read by Prometheus:
#   metrics_path    path of the metrics endpoint (default /metrics)
#   metrics_address host:port to scrape when it differs from the service address
#   metrics_job     value of the Prometheus "job" label (default: consul-services)
#   probe_module / probe_target   "module" and "target" URL parameters (json_exporter)
# Registered with the "config_file_service_registration" ACL token (consul-init).

services {
  id      = "prometheus"
  name    = "prometheus"
  address = "prometheus"
  port    = 9090
  tags    = ["monitoring", "metrics"]
  meta {
    component   = "metrics-storage"
    metrics_job = "prometheus"
  }
  check {
    id       = "prometheus-ready"
    name     = "Prometheus /-/ready"
    http     = "http://prometheus:9090/-/ready"
    interval = "15s"
    timeout  = "5s"
  }
}

services {
  id      = "loki"
  name    = "loki"
  address = "loki"
  port    = 3100
  tags    = ["monitoring", "metrics"]
  meta {
    component   = "log-storage"
    metrics_job = "loki"
  }
  check {
    id       = "loki-ready"
    name     = "Loki /ready"
    http     = "http://loki:3100/ready"
    interval = "15s"
    timeout  = "5s"
  }
}

services {
  id      = "grafana"
  name    = "grafana"
  address = "grafana"
  port    = 3000
  tags    = ["monitoring", "metrics", "ui"]
  meta {
    component   = "visualisation"
    metrics_job = "grafana"
  }
  check {
    id       = "grafana-health"
    name     = "Grafana /api/health (database ok)"
    http     = "http://grafana:3000/api/health"
    interval = "15s"
    timeout  = "5s"
  }
}

services {
  id      = "alloy"
  name    = "alloy"
  address = "alloy"
  port    = 12345
  tags    = ["monitoring", "metrics"]
  meta {
    component   = "log-collector"
    metrics_job = "alloy"
  }
  check {
    id       = "alloy-ready"
    name     = "Alloy /-/ready"
    http     = "http://alloy:12345/-/ready"
    interval = "15s"
    timeout  = "5s"
  }
}

services {
  id      = "cadvisor"
  name    = "cadvisor"
  address = "cadvisor"
  port    = 8080
  tags    = ["monitoring", "metrics", "exporter"]
  meta {
    component   = "container-metrics"
    metrics_job = "cadvisor"
  }
  check {
    id       = "cadvisor-health"
    name     = "cAdvisor /healthz"
    http     = "http://cadvisor:8080/healthz"
    interval = "15s"
    timeout  = "5s"
  }
}

# node-exporter runs in the host network namespace (it must see the host's network
# interfaces), so it is reached through the Docker host gateway.
services {
  id      = "node-exporter"
  name    = "node-exporter"
  address = "host.docker.internal"
  port    = 9100
  tags    = ["monitoring", "metrics", "exporter"]
  meta {
    component   = "host-metrics"
    metrics_job = "node"
  }
  check {
    id       = "node-exporter-http"
    name     = "Node Exporter landing page"
    http     = "http://host.docker.internal:9100/"
    interval = "15s"
    timeout  = "5s"
  }
}

# json_exporter turning the Docker API container list (all states, health) into metrics.
services {
  id      = "docker-state-exporter"
  name    = "docker-state-exporter"
  address = "docker-state-exporter"
  port    = 7979
  tags    = ["monitoring", "metrics", "exporter"]
  meta {
    component    = "container-state-metrics"
    metrics_job  = "docker-state"
    metrics_path = "/probe"
    probe_module = "containers"
    probe_target = "http://docker-socket-proxy:2375/containers/json?all=1"
  }
  check {
    id       = "docker-state-exporter-probe"
    name     = "Docker API reachable through the socket proxy"
    http     = "http://docker-state-exporter:7979/probe?module=containers&target=http%3A%2F%2Fdocker-socket-proxy%3A2375%2Fcontainers%2Fjson%3Flimit%3D1"
    interval = "30s"
    timeout  = "5s"
  }
}
