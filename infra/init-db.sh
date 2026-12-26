#!/bin/sh
# Cria os dois papéis do banco: nexus_owner (migrações) e nexus_app (aplicação, sujeito a RLS).
set -eu
psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d postgres \
  -v owner_pw="$NEXUS_DB_OWNER_PASSWORD" -v app_pw="$NEXUS_DB_APP_PASSWORD" -v db="${NEXUS_DB_NAME:-nexus}" <<'SQL'
create role nexus_owner login password :'owner_pw' nosuperuser nobypassrls;
create role nexus_app login password :'app_pw' nosuperuser nobypassrls;
create database :"db" owner nexus_owner;
SQL
