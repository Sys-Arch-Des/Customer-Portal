#!/bin/sh
# Account shard (Identity) or review shard (Rating) on Machine 1 or 2: one database owned by the service role.
# Runs once, on an empty data volume. SHARD_DB, SHARD_ROLE and SHARD_ROLE_PASSWORD come from docker-compose.yml.
set -eu

: "${SHARD_DB:?SHARD_DB is required}"
: "${SHARD_ROLE:?SHARD_ROLE is required}"
: "${SHARD_ROLE_PASSWORD:?set the service database password in .env}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "${POSTGRES_DB:-$POSTGRES_USER}" \
  -v shard_db="$SHARD_DB" -v shard_role="$SHARD_ROLE" -v shard_pw="$SHARD_ROLE_PASSWORD" <<'SQL'
CREATE ROLE :"shard_role" LOGIN PASSWORD :'shard_pw';
CREATE DATABASE :"shard_db" OWNER :"shard_role";
REVOKE CONNECT, TEMPORARY ON DATABASE :"shard_db" FROM PUBLIC;
SQL
