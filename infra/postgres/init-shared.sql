-- Shared PostgreSQL cluster on Machine 1: one database and one role per owning service (BE-U03).
-- Passwords here are for local development only. Deployed values come from .env.
CREATE ROLE identity_service LOGIN PASSWORD 'change-me';
CREATE ROLE rating_service LOGIN PASSWORD 'change-me';
CREATE ROLE membership_event_service LOGIN PASSWORD 'change-me';
CREATE ROLE booking_service LOGIN PASSWORD 'change-me';
CREATE ROLE payment_service LOGIN PASSWORD 'change-me';
CREATE ROLE notification_service LOGIN PASSWORD 'change-me';

CREATE DATABASE identity_directory OWNER identity_service;
CREATE DATABASE review_directory OWNER rating_service;
CREATE DATABASE membership_db OWNER membership_event_service;
CREATE DATABASE booking_db OWNER booking_service;
CREATE DATABASE payment_db OWNER payment_service;
CREATE DATABASE notification_db OWNER notification_service;

REVOKE CONNECT ON DATABASE identity_directory, review_directory, membership_db, booking_db, payment_db, notification_db FROM PUBLIC;
