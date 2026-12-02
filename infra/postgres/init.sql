-- Runs once, on first container start, against the POSTGRES_DB database ("platform").
-- Enables the extensions the platform schema needs (Flyway migrations assume these already
-- exist). (No identity-provider database: users/sessions/SSO live in the platform DB itself.)

CREATE EXTENSION IF NOT EXISTS pgcrypto;
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS citext;
