import json
from datetime import UTC, date, datetime

import httpx
import pytest

from app.config import Settings
from app.gold_delivery import (
    GoldDeliveryError,
    build_gold_snapshot,
    deliver_gold_snapshot,
    gold_run_id,
)


class _QueryResult:
    def __init__(self, columns: list[str], rows: list[tuple]) -> None:
        self.column_names = columns
        self.result_rows = rows


class _FakeClient:
    def query(self, sql: str) -> _QueryResult:
        if "gold_daily_species_metrics" in sql:
            return _QueryResult(
                ["observed_date", "device_id", "average_identity_similarity"],
                [(date(2026, 7, 28), "DEVICE_01", float("nan"))],
            )
        if "gold_daily_species_regions" in sql:
            return _QueryResult(
                ["observed_date", "device_id", "latitude_grid"],
                [(date(2026, 7, 28), "DEVICE_01", 35.32)],
            )
        if "gold_robot_telemetry_minute" in sql:
            return _QueryResult(
                ["observed_minute", "device_id", "average_speed_mps"],
                [(datetime(2026, 7, 28, 1, 0, tzinfo=UTC), "ROBOT_01", 1.2)],
            )
        if "gold_robot_daily_operations" in sql:
            return _QueryResult(
                ["observed_date", "device_id", "sample_count"],
                [(date(2026, 7, 28), "ROBOT_01", 120)],
            )
        if "gold_robot_daily_activity" in sql:
            return _QueryResult(
                ["observed_date", "device_id", "mission_success_rate"],
                [(date(2026, 7, 28), "ROBOT_01", 0.95)],
            )
        if "gold_robot_mission_history" in sql:
            return _QueryResult(
                ["mission_id", "device_id", "mission_status"],
                [("mission-01", "ROBOT_01", "MISSION_COMPLETED")],
            )
        if "gold_robot_fault_history" in sql:
            return _QueryResult(
                ["fault_id", "device_id", "is_open", "cleared_at"],
                [("fault-01", "ROBOT_01", True, None)],
            )
        if "gold_robot_operation_status" in sql:
            return _QueryResult(
                ["device_id", "last_event_at", "is_on_mission"],
                [("ROBOT_01", datetime(2026, 7, 28, 1, 0, tzinfo=UTC), False)],
            )
        return _QueryResult(
            ["device_id", "last_seen_at", "sensor_status"],
            [("ROBOT_01", datetime(2026, 7, 28, 1, 0, tzinfo=UTC), "NORMAL")],
        )


class _FakeClickHouse:
    client = _FakeClient()


def _settings(**overrides) -> Settings:
    values = {
        "java_gold_delivery_enabled": True,
        "java_gold_base_url": "http://java.internal:8080",
        "java_gold_api_key": "secret",
        "java_gold_max_payload_bytes": 10_000_000,
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def test_gold_run_id_is_stable_for_airflow_retry() -> None:
    assert gold_run_id("scheduled__2026-07-28T01:00:00Z") == gold_run_id(
        "scheduled__2026-07-28T01:00:00Z"
    )
    assert gold_run_id("run-a") != gold_run_id("run-b")


def test_build_gold_snapshot_serializes_dates_and_non_finite_values() -> None:
    snapshot = build_gold_snapshot(
        clickhouse=_FakeClickHouse(),
        airflow_run_id="run-a",
        generated_at=datetime(2026, 7, 28, 1, 0, tzinfo=UTC),
    )

    metrics = snapshot["models"]["daily_species_metrics"]
    assert metrics["row_count"] == 1
    assert metrics["rows"][0]["observed_date"] == "2026-07-28"
    assert metrics["rows"][0]["average_identity_similarity"] is None
    assert snapshot["schema_version"] == 4
    assert set(snapshot["models"]) == {
        "daily_species_metrics",
        "daily_species_regions",
        "robot_telemetry_minute",
        "robot_daily_operations",
        "robot_latest_status",
        "robot_daily_activity",
        "robot_mission_history",
        "robot_fault_history",
        "robot_operation_status",
    }
    assert len(snapshot["content_sha256"]) == 64
    json.dumps(snapshot, allow_nan=False)


def test_deliver_gold_snapshot_sets_idempotency_headers() -> None:
    captured: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["request"] = request
        return httpx.Response(202, json={"status": "accepted"})

    snapshot = build_gold_snapshot(
        clickhouse=_FakeClickHouse(),
        airflow_run_id="run-a",
        generated_at=datetime(2026, 7, 28, 1, 0, tzinfo=UTC),
    )
    with httpx.Client(transport=httpx.MockTransport(handler)) as client:
        result = deliver_gold_snapshot(
            snapshot,
            settings=_settings(),
            client=client,
        )

    request = captured["request"]
    assert request.url.path == "/internal/v1/core-ai/gold-snapshots"
    assert request.headers["idempotency-key"] == snapshot["gold_run_id"]
    assert request.headers["x-content-sha256"] == snapshot["content_sha256"]
    assert request.headers["authorization"] == "Bearer secret"
    assert result["status"] == "DELIVERED"
    assert result["http_status"] == 202


def test_delivery_rejects_payload_over_configured_limit() -> None:
    snapshot = build_gold_snapshot(
        clickhouse=_FakeClickHouse(),
        airflow_run_id="run-a",
    )
    snapshot["padding"] = "x" * 2_000

    with pytest.raises(GoldDeliveryError, match="exceeds"):
        deliver_gold_snapshot(
            snapshot,
            settings=_settings(java_gold_max_payload_bytes=1024),
        )


def test_delivery_can_be_disabled_without_java_endpoint() -> None:
    snapshot = build_gold_snapshot(
        clickhouse=_FakeClickHouse(),
        airflow_run_id="run-a",
    )

    result = deliver_gold_snapshot(
        snapshot,
        settings=_settings(
            java_gold_delivery_enabled=False,
            java_gold_base_url=None,
        ),
    )

    assert result["status"] == "SKIPPED"
