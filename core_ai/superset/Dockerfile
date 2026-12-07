ARG SUPERSET_VERSION=6.1.0
FROM apache/superset:${SUPERSET_VERSION}

USER root

RUN . /app/.venv/bin/activate && \
    uv pip install --no-cache-dir "clickhouse-connect==0.15.1"

COPY --chown=superset superset_config.py /app/pythonpath/superset_config.py
COPY --chown=superset bootstrap_datasets.py /app/pythonpath/bootstrap_datasets.py

ENV SUPERSET_CONFIG_PATH=/app/pythonpath/superset_config.py

USER superset
