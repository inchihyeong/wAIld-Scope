#!/bin/sh
set -eu

superset db upgrade

superset fab create-admin \
  --username "${SUPERSET_ADMIN_USERNAME}" \
  --firstname Core \
  --lastname Admin \
  --email "${SUPERSET_ADMIN_EMAIL}" \
  --password "${SUPERSET_ADMIN_PASSWORD}" || true

superset init

CLICKHOUSE_URI="$(
  python -c '
import os
from urllib.parse import quote, urlencode

username = quote(os.environ["CLICKHOUSE_BI_USERNAME"], safe="")
password = quote(os.environ["CLICKHOUSE_BI_PASSWORD"], safe="")
host = os.environ["CLICKHOUSE_HOST"]
port = os.environ.get("CLICKHOUSE_HTTP_PORT", "8443")
database = quote(os.environ.get("CLICKHOUSE_DATABASE", "core_ai"), safe="")
secure = os.environ.get("CLICKHOUSE_SECURE", "true").lower() in {"1", "true", "yes"}
query = urlencode({"secure": str(secure).lower()})
print(f"clickhousedb://{username}:{password}@{host}:{port}/{database}?{query}")
'
)"

superset set-database-uri \
  --database_name "Core AI Gold" \
  --uri "${CLICKHOUSE_URI}"

python /app/pythonpath/bootstrap_datasets.py
