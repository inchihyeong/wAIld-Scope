"""Replay durable ClickHouse run snapshots that are missing from analytical Silver."""

import json
import logging

from app.clickhouse import ClickHouseWriter

logger = logging.getLogger(__name__)


def reconcile_silver_results(
    *, clickhouse: ClickHouseWriter, batch_size: int = 500
) -> dict[str, int]:
    """Append missing Silver rows from immutable operational snapshots."""
    snapshots = clickhouse.pending_run_snapshots(batch_size=batch_size)
    run_ids = [int(snapshot["analysis_run_id"]) for snapshot in snapshots]
    existing = clickhouse.existing_silver_run_ids(run_ids)
    replayed = 0
    for snapshot in snapshots:
        run_id = int(snapshot["analysis_run_id"])
        if run_id in existing:
            continue
        clickhouse.write_silver_result(snapshot, write_source="RECONCILIATION")
        replayed += 1
    return {
        "checked": len(snapshots),
        "already_present": len(existing),
        "replayed": replayed,
    }


def main() -> None:
    logging.basicConfig(level="INFO")
    result = reconcile_silver_results(clickhouse=ClickHouseWriter())
    logger.info("Silver reconciliation completed: %s", json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
