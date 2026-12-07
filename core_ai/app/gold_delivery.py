"""Build a versioned ClickHouse Gold snapshot and deliver it to Java."""

import hashlib
import json
import math
import uuid
from datetime import UTC, date, datetime
from decimal import Decimal
from typing import Any

import httpx

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings

GOLD_SCHEMA_VERSION = 4
GOLD_DELIVERY_PATH = "/internal/v1/core-ai/gold-snapshots"
GOLD_RUN_NAMESPACE = uuid.UUID("8e0a8430-9962-5f5a-a4ed-c84890a02d84")
GOLD_MODELS = {
    "daily_species_metrics": (
        "gold_daily_species_metrics",
        "observed_date, device_id, species, analysis_status, identity_status",
    ),
    "daily_species_regions": (
        "gold_daily_species_regions",
        (
            "observed_date, device_id, species, analysis_status, identity_status, "
            "latitude_grid, longitude_grid"
        ),
    ),
    "robot_telemetry_minute": (
        "gold_robot_telemetry_minute",
        "observed_minute, device_id",
    ),
    "robot_daily_operations": (
        "gold_robot_daily_operations",
        "observed_date, device_id",
    ),
    "robot_latest_status": (
        "gold_robot_latest_status",
        "device_id",
    ),
    "robot_daily_activity": (
        "gold_robot_daily_activity",
        "observed_date, device_id",
    ),
    "robot_mission_history": (
        "gold_robot_mission_history",
        "mission_started_at, device_id, mission_id",
    ),
    "robot_fault_history": (
        "gold_robot_fault_history",
        "raised_at, device_id, fault_id",
    ),
    "robot_operation_status": (
        "gold_robot_operation_status",
        "device_id",
    ),
}


class GoldDeliveryError(RuntimeError):
    """Raised when a Gold snapshot cannot be safely delivered."""


def gold_run_id(airflow_run_id: str) -> str:
    """Return the same external run ID for every retry of one Airflow DAG run."""
    value = uuid.uuid5(GOLD_RUN_NAMESPACE, airflow_run_id)
    return f"gold-{value}"


def _json_value(value: Any) -> Any:
    if value is None or isinstance(value, (str, bool, int)):
        return value
    if isinstance(value, float):
        return value if math.isfinite(value) else None
    if isinstance(value, Decimal):
        converted = float(value)
        return converted if math.isfinite(converted) else None
    if isinstance(value, datetime):
        # ClickHouse values are UTC but may arrive as naive datetimes. The
        # backend asked for an explicit offset (CORE_AI_SYNC.md 6.2-1), so a
        # missing tzinfo is stamped UTC before serializing.
        stamped = value.replace(tzinfo=UTC) if value.tzinfo is None else value
        return stamped.astimezone(UTC).isoformat()
    if isinstance(value, date):
        return value.isoformat()
    if isinstance(value, uuid.UUID):
        return str(value)
    if isinstance(value, (list, tuple)):
        return [_json_value(item) for item in value]
    if isinstance(value, dict):
        return {str(key): _json_value(item) for key, item in value.items()}
    return str(value)


def _read_model(clickhouse: ClickHouseWriter, table: str, order_by: str) -> dict[str, Any]:
    result = clickhouse.client.query(f"SELECT * FROM {table} ORDER BY {order_by}")
    columns = list(result.column_names)
    rows = [
        {
            column: _json_value(value)
            for column, value in zip(columns, row, strict=True)
        }
        for row in result.result_rows
    ]
    return {
        "row_count": len(rows),
        "columns": columns,
        "rows": rows,
    }


def build_gold_snapshot(
    *,
    clickhouse: ClickHouseWriter,
    airflow_run_id: str,
    generated_at: datetime | None = None,
) -> dict[str, Any]:
    """Read all web-facing Gold tables into one immutable, versioned transfer payload."""
    timestamp = generated_at or datetime.now(UTC)
    models = {
        external_name: _read_model(clickhouse, table, order_by)
        for external_name, (table, order_by) in GOLD_MODELS.items()
    }
    canonical_models = json.dumps(
        models,
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
        allow_nan=False,
    ).encode("utf-8")
    return {
        "gold_run_id": gold_run_id(airflow_run_id),
        "schema_version": GOLD_SCHEMA_VERSION,
        "generated_at": timestamp.astimezone(UTC).isoformat(),
        "source": "clickhouse",
        "content_sha256": hashlib.sha256(canonical_models).hexdigest(),
        "models": models,
    }


def deliver_gold_snapshot(
    snapshot: dict[str, Any],
    *,
    settings: Settings | None = None,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    """POST one snapshot to Java; retries are owned by the Airflow task."""
    resolved_settings = settings or get_settings()
    if not resolved_settings.java_gold_delivery_enabled:
        return {
            "status": "SKIPPED",
            "reason": "JAVA_GOLD_DELIVERY_ENABLED is false",
            "gold_run_id": snapshot["gold_run_id"],
        }
    if not resolved_settings.java_gold_base_url:
        raise GoldDeliveryError(
            "JAVA_GOLD_BASE_URL is required when Java Gold delivery is enabled"
        )

    encoded = json.dumps(
        snapshot,
        ensure_ascii=False,
        separators=(",", ":"),
        allow_nan=False,
    ).encode("utf-8")
    if len(encoded) > resolved_settings.java_gold_max_payload_bytes:
        raise GoldDeliveryError(
            "Gold snapshot payload exceeds JAVA_GOLD_MAX_PAYLOAD_BYTES: "
            f"{len(encoded)} > {resolved_settings.java_gold_max_payload_bytes}"
        )

    gold_id = str(snapshot["gold_run_id"])
    headers = {
        "Content-Type": "application/json",
        "Idempotency-Key": gold_id,
        "X-Gold-Run-Id": gold_id,
        "X-Content-SHA256": str(snapshot["content_sha256"]),
    }
    if resolved_settings.java_gold_api_key:
        headers["Authorization"] = f"Bearer {resolved_settings.java_gold_api_key}"

    url = f"{resolved_settings.java_gold_base_url.rstrip('/')}{GOLD_DELIVERY_PATH}"
    owns_client = client is None
    http_client = client or httpx.Client(timeout=resolved_settings.java_gold_timeout_seconds)
    try:
        response = http_client.post(url, content=encoded, headers=headers)
        response.raise_for_status()
    except httpx.HTTPError as error:
        raise GoldDeliveryError(f"Java Gold delivery failed: {error}") from error
    finally:
        if owns_client:
            http_client.close()

    return {
        "status": "DELIVERED",
        "gold_run_id": gold_id,
        "payload_bytes": len(encoded),
        "http_status": response.status_code,
        "model_row_counts": {
            name: model["row_count"] for name, model in snapshot["models"].items()
        },
    }


def export_and_deliver_gold(
    *,
    clickhouse: ClickHouseWriter,
    airflow_run_id: str,
    settings: Settings | None = None,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    snapshot = build_gold_snapshot(
        clickhouse=clickhouse,
        airflow_run_id=airflow_run_id,
    )
    return deliver_gold_snapshot(snapshot, settings=settings, client=client)
