"""Initialize every ClickHouse table required by the original Core AI stack.

This module intentionally keeps the original lazy DDL methods as the source of
truth.  It only runs those methods against the configured external ClickHouse
service, so moving from the local Docker ClickHouse to ClickHouse Cloud does not
require duplicating or rewriting the team's schema.
"""

from app.clickhouse import ClickHouseWriter


def main() -> None:
    clickhouse = ClickHouseWriter()
    clickhouse.ensure_bronze_table()
    clickhouse.ensure_robot_telemetry_table()
    clickhouse.ensure_robot_operation_events_table()
    clickhouse.ensure_silver_table()
    clickhouse.ensure_sync_state_table()
    clickhouse.ensure_operational_tables()
    clickhouse.ensure_reid_tables()
    clickhouse.client.command("SELECT 1")
    print("ClickHouse Cloud schema initialization completed.")


if __name__ == "__main__":
    main()
