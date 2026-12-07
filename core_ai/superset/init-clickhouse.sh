#!/bin/sh
set -eu

validate_username() {
  variable_name="$1"
  username="$2"
  case "${username}" in
    ""|[0-9]*|*[!A-Za-z0-9_]*)
      echo "${variable_name} must match [A-Za-z_][A-Za-z0-9_]*" >&2
      exit 2
      ;;
  esac
}

validate_username "CLICKHOUSE_ADMIN_USERNAME" "${CLICKHOUSE_ADMIN_USERNAME}"
validate_username "CLICKHOUSE_BI_USERNAME" "${CLICKHOUSE_BI_USERNAME}"
validate_username "CLICKHOUSE_ANALYST_USERNAME" "${CLICKHOUSE_ANALYST_USERNAME}"

set -- \
  --host "${CLICKHOUSE_HOST}" \
  --port "${CLICKHOUSE_PORT}" \
  --user "${CLICKHOUSE_ADMIN_USERNAME}" \
  --password "${CLICKHOUSE_ADMIN_PASSWORD}" \
  --database "${CLICKHOUSE_DATABASE}"

case "${CLICKHOUSE_SECURE}" in
  true|TRUE|1|yes|YES) set -- "$@" --secure ;;
esac

clickhouse-client "$@" \
  --param_bi_password="${CLICKHOUSE_BI_PASSWORD}" \
  --query "
    CREATE USER IF NOT EXISTS ${CLICKHOUSE_BI_USERNAME}
    IDENTIFIED WITH sha256_password BY {bi_password:String}
  "

clickhouse-client "$@" \
  --param_bi_password="${CLICKHOUSE_BI_PASSWORD}" \
  --query "
    ALTER USER ${CLICKHOUSE_BI_USERNAME}
    IDENTIFIED WITH sha256_password BY {bi_password:String}
  "

clickhouse-client "$@" \
  --query "REVOKE SELECT ON ${CLICKHOUSE_DATABASE}.* FROM ${CLICKHOUSE_BI_USERNAME}"
clickhouse-client "$@" \
  --query "GRANT SELECT ON ${CLICKHOUSE_DATABASE}.gold_* TO ${CLICKHOUSE_BI_USERNAME}"

clickhouse-client "$@" \
  --param_analyst_password="${CLICKHOUSE_ANALYST_PASSWORD}" \
  --query "
    CREATE USER IF NOT EXISTS ${CLICKHOUSE_ANALYST_USERNAME}
    IDENTIFIED WITH sha256_password BY {analyst_password:String}
  "

clickhouse-client "$@" \
  --param_analyst_password="${CLICKHOUSE_ANALYST_PASSWORD}" \
  --query "
    ALTER USER ${CLICKHOUSE_ANALYST_USERNAME}
    IDENTIFIED WITH sha256_password BY {analyst_password:String}
  "

clickhouse-client "$@" \
  --query "GRANT SELECT ON ${CLICKHOUSE_DATABASE}.* TO ${CLICKHOUSE_ANALYST_USERNAME}"
