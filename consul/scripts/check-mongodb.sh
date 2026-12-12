#!/bin/sh
# Consul script check for MongoDB (see consul/config/services-broker.hcl).
#
# The database sits on a private Docker network that Consul cannot reach, so the check asks
# its exporter (percona/mongodb_exporter), which is on both networks and authenticates with
# the read-only "mongodb_exporter" user: mongodb_up 1 means "the server accepts an
# authenticated connection and answers commands".
#
# Usage:  check-mongodb.sh <exporter-host:port>
# Exit codes follow the Consul convention: 0 = passing, 1 = warning, other = critical.

target="${1:?usage: check-mongodb.sh <exporter-host:port>}"

if ! metrics=$(curl -fsS --max-time 8 "http://${target}/metrics" 2>&1); then
  echo "CRITICAL: exporter ${target} unreachable, database state unknown: ${metrics}"
  exit 2
fi

version=$(printf '%s\n' "$metrics" | sed -n 's/^mongodb_version_info{.*mongodb="\([^"]*\)".*/\1/p' | head -n 1)

if printf '%s\n' "$metrics" | grep -Eq '^mongodb_up(\{[^}]*\})? 1$'; then
  echo "OK: MongoDB ${version} answers commands (checked through ${target})"
  exit 0
fi

echo "CRITICAL: MongoDB does not answer (mongodb_up=0 reported by ${target}); see: docker compose logs ${target%%-exporter*}"
exit 2
