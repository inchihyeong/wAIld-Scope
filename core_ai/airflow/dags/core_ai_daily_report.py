"""Daily LLM report: gather Gold metrics, write prose with gpt-5.2, deliver to Java.

Runs every morning at 08:30 KST and reports on the previous (complete) local
day. By then the hourly core_ai_elt run has rebuilt Gold many times past
midnight, so yesterday's numbers are final. Reruns are safe: the report id is
derived from the date, storage replaces, and Java upserts on reportId.

Manual backfill: trigger with {"report_date": "2026-08-01"} in the run conf.
"""

from datetime import timedelta

import pendulum
from airflow.sdk import dag, get_current_context, task


@dag(
    dag_id="core_ai_daily_report",
    schedule="30 8 * * *",
    start_date=pendulum.datetime(2026, 1, 1, tz="Asia/Seoul"),
    catchup=False,
    max_active_runs=1,
    tags=["core-ai", "report", "llm"],
)
def core_ai_daily_report():
    @task(retries=3, retry_delay=timedelta(minutes=5))
    def generate_and_deliver() -> dict:
        from app.clickhouse import ClickHouseWriter
        from app.daily_report import run_daily_report

        context = get_current_context()
        dag_run = context.get("dag_run")
        conf = dict(getattr(dag_run, "conf", None) or {})
        return run_daily_report(
            clickhouse=ClickHouseWriter(),
            report_date=conf.get("report_date"),
        )

    generate_and_deliver()


core_ai_daily_report()
