from types import SimpleNamespace

from app import worker


class _FlakyClickHouse:
    def __init__(self) -> None:
        self.bronze_attempts = 0
        self.calls: list[str] = []

    def ensure_bronze_table(self) -> None:
        self.bronze_attempts += 1
        self.calls.append("bronze")
        if self.bronze_attempts == 1:
            raise ConnectionError("ClickHouse is still starting")

    def ensure_silver_table(self) -> None:
        self.calls.append("silver")

    def ensure_operational_tables(self) -> None:
        self.calls.append("operational")

    def ensure_reid_tables(self) -> None:
        self.calls.append("reid")


def test_initialize_clickhouse_retries_after_startup_race(monkeypatch) -> None:
    clickhouse = _FlakyClickHouse()
    sleeps: list[float] = []
    monkeypatch.setattr(
        worker,
        "get_settings",
        lambda: SimpleNamespace(worker_poll_seconds=2.0),
    )
    monkeypatch.setattr(worker.time, "sleep", sleeps.append)

    worker._initialize_clickhouse(clickhouse)

    assert clickhouse.calls == ["bronze", "bronze", "silver", "operational", "reid"]
    assert sleeps == [2.0]
