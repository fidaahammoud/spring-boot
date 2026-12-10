#!/bin/sh
# Consul script check for a PostgreSQL database (see consul/config/services-databases.hcl).
#
# The database sits on a private Docker network that Consul cannot reach, so the check asks
# the database's postgres_exporter, which is on both networks. The exporter opens a real
# connection, authenticates with the read-only "postgres_exporter" role and runs queries
# on every scrape: pg_up 1 therefore means "the engine accepts connections and answers SQL",
# not merely "the port is open".
#
# Usage:  check-postgres.sh <exporter-host:port>
# Exit codes follow the Consul convention: 0 = passing, 1 = warning, other = critical.

target="${1:?usage: check-postgres.sh <exporter-host:port>}"

if ! metrics=$(curl -fsS --max-time 8 "http://${target}/metrics" 2>&1); then
  echo "CRITICAL: exporter ${target} unreachable, database state unknown: ${metrics}"
  exit 2
fi

version=$(printf '%s\n' "$metrics" | sed -n 's/^pg_static{.*short_version="\([^"]*\)".*/\1/p' | head -n 1)

if printf '%s\n' "$metrics" | grep -q '^pg_up 1$'; then
  echo "OK: PostgreSQL ${version} accepts connections and answers queries (checked through ${target})"
  exit 0
fi

echo "CRITICAL: PostgreSQL does not answer (pg_up=0 reported by ${target}); see: docker compose logs ${target%%-exporter*}"
exit 2
