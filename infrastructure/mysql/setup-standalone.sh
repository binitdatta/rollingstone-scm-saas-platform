#!/usr/bin/env bash
# Creates the Rollingstone SCM databases and accounts on a standalone MySQL 8.x server (default 127.0.0.1:3306).
#
#   ./infrastructure/mysql/setup-standalone.sh
#
# Safe to re-run: it never drops anything, and a re-run re-syncs the account passwords with infrastructure/.env.
#
# Admin login: SCM_MYSQL_ADMIN_USER (default root). The password is taken from the SCM_MYSQL_ADMIN_PASSWORD
# environment variable if set, otherwise prompted without echo. It is never written to disk.
#
# Database-per-service: every microservice owns exactly one schema, and no service account is granted another
# service's schema. Two accounts per service:
#   <svc>_owner : DDL rights. Used ONLY by Flyway to apply migrations.
#   <svc>_app   : DML rights (SELECT/INSERT/UPDATE/DELETE). Used by the running application, so a SQL-injection bug
#                 cannot DROP or ALTER tables.
# Both accounts must connect over TLS (REQUIRE SSL).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ENV_FILE="$HERE/../.env"
[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE" >&2; exit 1; }

HOST="${SCM_MYSQL_HOST:-127.0.0.1}"
PORT="${SCM_MYSQL_PORT:-3306}"
ADMIN="${SCM_MYSQL_ADMIN_USER:-root}"
MYSQL_BIN="${MYSQL_BIN:-mysql}"

secret() {
  local v
  v="$(grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-)"
  [ -n "$v" ] || { echo "$1 is missing or empty in $ENV_FILE" >&2; exit 1; }
  printf "%s" "$v" | sed "s/'/''/g"      # SQL string-literal escaping
}

if [ -z "${SCM_MYSQL_ADMIN_PASSWORD:-}" ]; then
  read -r -s -p "MySQL password for ${ADMIN}@${HOST}:${PORT}: " SCM_MYSQL_ADMIN_PASSWORD
  echo
fi
export MYSQL_PWD="$SCM_MYSQL_ADMIN_PASSWORD"   # keeps the password off the command line and out of `ps`

run() { "$MYSQL_BIN" --protocol=TCP -h "$HOST" -P "$PORT" -u "$ADMIN" --ssl-mode=REQUIRED "$@"; }

echo "Server: $(run -N -e "SELECT CONCAT(VERSION(), ' | TLS ', (SELECT VARIABLE_VALUE FROM performance_schema.session_status WHERE VARIABLE_NAME = 'Ssl_version'))")"

run <<SQL
-- ---------- Platform Management Service ----------
CREATE DATABASE IF NOT EXISTS scm_platform_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'scm_platform_owner'@'%' IDENTIFIED BY '$(secret SCM_PLATFORM_DB_OWNER_PASSWORD)' REQUIRE SSL;
CREATE USER IF NOT EXISTS 'scm_platform_app'@'%'   IDENTIFIED BY '$(secret SCM_PLATFORM_DB_APP_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_platform_owner'@'%' IDENTIFIED BY '$(secret SCM_PLATFORM_DB_OWNER_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_platform_app'@'%'   IDENTIFIED BY '$(secret SCM_PLATFORM_DB_APP_PASSWORD)' REQUIRE SSL;
GRANT ALL PRIVILEGES ON scm_platform_db.* TO 'scm_platform_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON scm_platform_db.* TO 'scm_platform_app'@'%';

-- ---------- Audit Service ----------
CREATE DATABASE IF NOT EXISTS scm_audit_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'scm_audit_owner'@'%' IDENTIFIED BY '$(secret SCM_AUDIT_DB_OWNER_PASSWORD)' REQUIRE SSL;
CREATE USER IF NOT EXISTS 'scm_audit_app'@'%'   IDENTIFIED BY '$(secret SCM_AUDIT_DB_APP_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_audit_owner'@'%' IDENTIFIED BY '$(secret SCM_AUDIT_DB_OWNER_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_audit_app'@'%'   IDENTIFIED BY '$(secret SCM_AUDIT_DB_APP_PASSWORD)' REQUIRE SSL;
GRANT ALL PRIVILEGES ON scm_audit_db.* TO 'scm_audit_owner'@'%';
-- Audit app grants are narrowed (no UPDATE/DELETE on audit_event) when the audit service is built.

-- ---------- API Gateway Service ----------
CREATE DATABASE IF NOT EXISTS scm_gateway_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS 'scm_gateway_owner'@'%' IDENTIFIED BY '$(secret SCM_GATEWAY_DB_OWNER_PASSWORD)' REQUIRE SSL;
CREATE USER IF NOT EXISTS 'scm_gateway_app'@'%'   IDENTIFIED BY '$(secret SCM_GATEWAY_DB_APP_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_gateway_owner'@'%' IDENTIFIED BY '$(secret SCM_GATEWAY_DB_OWNER_PASSWORD)' REQUIRE SSL;
ALTER USER 'scm_gateway_app'@'%'   IDENTIFIED BY '$(secret SCM_GATEWAY_DB_APP_PASSWORD)' REQUIRE SSL;
GRANT ALL PRIVILEGES ON scm_gateway_db.* TO 'scm_gateway_owner'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON scm_gateway_db.* TO 'scm_gateway_app'@'%';
SQL

echo "Databases and accounts are in place:"
run -t -e "SELECT s.SCHEMA_NAME AS database_name,
                  (SELECT COUNT(*) FROM information_schema.TABLES t WHERE t.TABLE_SCHEMA = s.SCHEMA_NAME) AS tables,
                  (SELECT COUNT(*) FROM information_schema.TABLES t WHERE t.TABLE_SCHEMA = s.SCHEMA_NAME
                      AND t.TABLE_NAME = 'flyway_schema_history') AS flyway_managed
             FROM information_schema.SCHEMATA s
            WHERE s.SCHEMA_NAME IN ('scm_platform_db', 'scm_audit_db', 'scm_gateway_db')
            ORDER BY 1"

# A schema created by running database/*.sql by hand has tables but no Flyway history; Flyway then refuses to start.
UNMANAGED="$(run -N -e "SELECT GROUP_CONCAT(s.SCHEMA_NAME) FROM information_schema.SCHEMATA s
  WHERE s.SCHEMA_NAME IN ('scm_platform_db','scm_audit_db','scm_gateway_db')
    AND EXISTS (SELECT 1 FROM information_schema.TABLES t WHERE t.TABLE_SCHEMA = s.SCHEMA_NAME)
    AND NOT EXISTS (SELECT 1 FROM information_schema.TABLES t WHERE t.TABLE_SCHEMA = s.SCHEMA_NAME AND t.TABLE_NAME = 'flyway_schema_history')")"
if [ -n "$UNMANAGED" ] && [ "$UNMANAGED" != "NULL" ]; then
  echo
  echo "WARNING: $UNMANAGED already contain(s) tables that Flyway did not create (database/*.sql run by hand?)."
  echo "The service will refuse to start against it. Nothing was dropped. If the data there is disposable:"
  echo "  DROP DATABASE <name>;  then re-run this script, and the service's Flyway migration builds it again."
fi
