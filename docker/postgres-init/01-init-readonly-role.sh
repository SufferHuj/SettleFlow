#!/bin/sh
set -eu

RO_USER="${POSTGRES_RO_USER:-settleflow_ro}"
RO_PASSWORD="${POSTGRES_RO_PASSWORD:-change_me_local_ro}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<-EOSQL
    DO \$\$
    BEGIN
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${RO_USER}') THEN
            EXECUTE format('CREATE ROLE %I LOGIN PASSWORD %L', '${RO_USER}', '${RO_PASSWORD}');
        END IF;
    END
    \$\$;

    ALTER ROLE "${RO_USER}" SET default_transaction_read_only = on;
    GRANT CONNECT ON DATABASE "${POSTGRES_DB}" TO "${RO_USER}";
    GRANT USAGE ON SCHEMA public TO "${RO_USER}";
    GRANT SELECT ON ALL TABLES IN SCHEMA public TO "${RO_USER}";
    ALTER DEFAULT PRIVILEGES FOR ROLE "${POSTGRES_USER}" IN SCHEMA public
        GRANT SELECT ON TABLES TO "${RO_USER}";
    ALTER DEFAULT PRIVILEGES FOR ROLE "${POSTGRES_USER}" IN SCHEMA public
        GRANT USAGE, SELECT ON SEQUENCES TO "${RO_USER}";
EOSQL
