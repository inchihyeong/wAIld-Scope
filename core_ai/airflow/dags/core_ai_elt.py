"""Batch-only Core AI data orchestration.

Online inference never waits for this DAG. FastAPI records the Bronze event and the
Core AI worker writes the operational result first; this DAG builds analytical models
afterward and checks that ClickHouse has no unreconciled operational results.
"""

from datetime import timedelta

import pendulum
from airflow.sdk import dag, get_current_context, task


@dag(
    dag_id="core_ai_elt",
    schedule="15 * * * *",
    start_date=pendulum.datetime(2026, 1, 1, tz="Asia/Seoul"),
    catchup=False,
    max_active_runs=1,
    tags=["core-ai", "elt", "clickhouse"],
)
def core_ai_elt():
    @task
    def reconcile_operational_results() -> dict[str, int]:
        """Replay missing ClickHouse run snapshots before dbt builds."""
        from app.clickhouse import ClickHouseWriter
        from app.reconciliation import reconcile_silver_results

        clickhouse = ClickHouseWriter()
        # gold_reid_separation_daily reads the re-ID tables, which are created
        # lazily by the worker. On an environment where identity never ran they
        # would be missing and dbt build would fail, taking Gold delivery with
        # it. The statements are CREATE IF NOT EXISTS, so this is a no-op once
        # the worker has been up.
        clickhouse.ensure_reid_tables()
        return reconcile_silver_results(clickhouse=clickhouse)

    @task(retries=3, retry_delay=timedelta(minutes=2))
    def pull_spring_corrections() -> dict:
        """Replay human verification results into Silver before dbt builds.

        Runs before dbt so the next Gold snapshot already reflects corrections
        (docs/CORE_AI_SYNC.md section 5). Skips itself while the Spring endpoint
        is disabled.
        """
        from app.clickhouse import ClickHouseWriter
        from app.corrections import pull_and_apply_corrections

        return pull_and_apply_corrections(clickhouse=ClickHouseWriter())

    @task.bash
    def dbt_build() -> str:
        return (
            "dbt build --project-dir /opt/airflow/dbt "
            "--profiles-dir /opt/airflow/dbt --target clickhouse"
        )

    @task(retries=3, retry_delay=timedelta(minutes=2))
    def deliver_gold_to_java() -> dict:
        """Deliver the fully tested Gold snapshot to Java using a stable run ID."""
        from app.clickhouse import ClickHouseWriter
        from app.gold_delivery import export_and_deliver_gold

        context = get_current_context()
        return export_and_deliver_gold(
            clickhouse=ClickHouseWriter(),
            airflow_run_id=str(context["run_id"]),
        )

    reconciliation = reconcile_operational_results()
    corrections = pull_spring_corrections()
    gold_build = dbt_build()
    gold_delivery = deliver_gold_to_java()
    reconciliation >> corrections >> gold_build >> gold_delivery


core_ai_elt()
