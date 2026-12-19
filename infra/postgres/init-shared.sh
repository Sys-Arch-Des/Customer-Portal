#!/bin/sh
# Shared PostgreSQL cluster on Machine 1: one database and one login role per owning service (BE-U03).
# Runs once, on an empty data volume (docker-entrypoint-initdb.d). Passwords come from .env.
set -eu

: "${IDENTITY_DB_PASSWORD:?set IDENTITY_DB_PASSWORD in .env}"
: "${RATING_DB_PASSWORD:?set RATING_DB_PASSWORD in .env}"
: "${MEMBERSHIP_DB_PASSWORD:?set MEMBERSHIP_DB_PASSWORD in .env}"
: "${BOOKING_DB_PASSWORD:?set BOOKING_DB_PASSWORD in .env}"
: "${PAYMENT_DB_PASSWORD:?set PAYMENT_DB_PASSWORD in .env}"
: "${NOTIFICATION_DB_PASSWORD:?set NOTIFICATION_DB_PASSWORD in .env}"

# \getenv reads each password inside psql, so it never appears on a command line, and :'var' quotes it as a
# SQL literal.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "${POSTGRES_DB:-$POSTGRES_USER}" <<'SQL'
\getenv identity_pw IDENTITY_DB_PASSWORD
\getenv rating_pw RATING_DB_PASSWORD
\getenv membership_pw MEMBERSHIP_DB_PASSWORD
\getenv booking_pw BOOKING_DB_PASSWORD
\getenv payment_pw PAYMENT_DB_PASSWORD
\getenv notification_pw NOTIFICATION_DB_PASSWORD

CREATE ROLE identity_service LOGIN PASSWORD :'identity_pw';
CREATE ROLE rating_service LOGIN PASSWORD :'rating_pw';
CREATE ROLE membership_event_service LOGIN PASSWORD :'membership_pw';
CREATE ROLE booking_service LOGIN PASSWORD :'booking_pw';
CREATE ROLE payment_service LOGIN PASSWORD :'payment_pw';
CREATE ROLE notification_service LOGIN PASSWORD :'notification_pw';

CREATE DATABASE identity_directory OWNER identity_service;
CREATE DATABASE review_directory OWNER rating_service;
CREATE DATABASE membership_db OWNER membership_event_service;
CREATE DATABASE booking_db OWNER booking_service;
CREATE DATABASE payment_db OWNER payment_service;
CREATE DATABASE notification_db OWNER notification_service;

-- A service role can connect only to the database it owns (not even to the maintenance database).
REVOKE CONNECT, TEMPORARY ON DATABASE
  postgres, identity_directory, review_directory, membership_db, booking_db, payment_db, notification_db
  FROM PUBLIC;
SQL
