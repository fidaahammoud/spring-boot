#!/bin/sh
# Creates (or updates) the read-only "postgres_exporter" role in one PostgreSQL database.
# Run by the one-shot containers <db>-monitoring-init (docker-compose.yml) before the
# database's exporter starts. Idempotent: safe on every `docker compose up`, on new and on
# existing data volumes (the image's initdb scripts would only run on an empty volume).
#
# Privileges: LOGIN + the built-in pg_monitor role (read statistics views and settings),
# CONNECT on the database, at most 3 connections. No access to the business tables.
#
# Environment: PGHOST, PGDATABASE, PGUSER, PGPASSWORD (database owner, from .env)
#              EXPORTER_PASSWORD (POSTGRES_EXPORTER_PASSWORD from .env)
set -eu
: "${EXPORTER_PASSWORD:?EXPORTER_PASSWORD is not set}"

i=0
until pg_isready -q; do
  i=$((i + 1))
  if [ "$i" -ge 60 ]; then echo "ERROR: $PGHOST not ready after 60s" >&2; exit 1; fi
  sleep 1
done

# client_min_messages=warning: no "role already granted" NOTICE on re-runs.
PGOPTIONS="-c client_min_messages=warning" psql -v ON_ERROR_STOP=1 -q -v role=postgres_exporter -v pw="$EXPORTER_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN', :'role')
 WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role') \gexec
SELECT format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION CONNECTION LIMIT 3 PASSWORD %L', :'role', :'pw') \gexec
SELECT format('GRANT pg_monitor TO %I', :'role') \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), :'role') \gexec
SQL

echo "Role postgres_exporter ready in database $PGDATABASE on $PGHOST."
