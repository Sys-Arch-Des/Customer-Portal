#!/bin/sh
# Account shard (Identity) or review shard (Rating) on Machine 1 or 2: one database owned by the service role.
# Runs once, on an empty data volume. SHARD_DB, SHARD_ROLE and SHARD_ROLE_PASSWORD come from docker-compose.yml.
set -eu

: "${SHARD_DB:?SHARD_DB is required}"
: "${SHARD_ROLE:?SHARD_ROLE is required}"
: "${SHARD_ROLE_PASSWORD:?set the service database password in .env}"

# \getenv keeps the password off the command line; :"var" quotes an identifier, :'var' a literal.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "${POSTGRES_DB:-$POSTGRES_USER}" <<'SQL'
\getenv shard_db SHARD_DB
\getenv shard_role SHARD_ROLE
\getenv shard_pw SHARD_ROLE_PASSWORD
CREATE ROLE :"shard_role" LOGIN PASSWORD :'shard_pw';
CREATE DATABASE :"shard_db" OWNER :"shard_role";
REVOKE CONNECT, TEMPORARY ON DATABASE postgres, :"shard_db" FROM PUBLIC;
SQL
