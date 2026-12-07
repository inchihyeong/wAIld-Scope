from app.reconciliation import reconcile_silver_results


class FakeClickHouse:
    def __init__(self) -> None:
        self.snapshots = [
            {"analysis_run_id": 10, "event_id": "00000000-0000-0000-0000-000000000010"},
            {"analysis_run_id": 20, "event_id": "00000000-0000-0000-0000-000000000020"},
        ]
        self.writes: list[tuple[dict, str]] = []

    def pending_run_snapshots(self, *, batch_size: int) -> list[dict]:
        return self.snapshots[:batch_size]

    def existing_silver_run_ids(self, analysis_run_ids: list[int]) -> set[int]:
        assert analysis_run_ids == [10, 20]
        return {10}

    def write_silver_result(self, snapshot: dict, *, write_source: str) -> None:
        self.writes.append((snapshot, write_source))


def test_reconcile_replays_only_missing_snapshot() -> None:
    clickhouse = FakeClickHouse()

    result = reconcile_silver_results(clickhouse=clickhouse, batch_size=500)

    assert result == {"checked": 2, "already_present": 1, "replayed": 1}
    assert clickhouse.writes == [(clickhouse.snapshots[1], "RECONCILIATION")]
