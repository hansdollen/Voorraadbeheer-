#!/bin/sh
# implements: [deployment.envs, T25] — app-rol zonder eigenaarsrechten (RLS geldt voor de app, niet voor Flyway-eigenaar); wachtwoord uit de omgeving
set -eu
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -c "CREATE ROLE voorraad_app LOGIN PASSWORD '${VOORRAAD_DB_PASSWORD}'"
