import json
import uuid
from dataclasses import dataclass

from app.schemas import (
    RobotTelemetryBatchInput,
    RobotTelemetryIngestResponse,
    RobotTelemetrySample,
)

TELEMETRY_NAMESPACE = uuid.UUID("7d9a4248-c00e-4c19-ab43-1966129b7f1b")
BATCH_NAMESPACE = uuid.UUID("9ef2bf5e-e72b-41a0-822c-9a3021246538")


class TelemetryConflictError(ValueError):
    """Raised when an idempotency key is reused with different content."""


@dataclass(frozen=True)
class ResolvedTelemetrySample:
    telemetry_id: uuid.UUID
    sample: RobotTelemetrySample
    payload_json: str


def canonical_telemetry_payload(sample: RobotTelemetrySample) -> str:
    return json.dumps(
        sample.model_dump(mode="json"),
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    )


def _resolve_sample(device_id: str, sample: RobotTelemetrySample) -> ResolvedTelemetrySample:
    telemetry_id = sample.telemetry_id or uuid.uuid5(
        TELEMETRY_NAMESPACE,
        f"{device_id}:{sample.sequence}:{sample.captured_at.isoformat()}",
    )
    resolved = sample.model_copy(update={"telemetry_id": telemetry_id})
    return ResolvedTelemetrySample(
        telemetry_id=telemetry_id,
        sample=resolved,
        payload_json=canonical_telemetry_payload(resolved),
    )


def _resolve_batch_id(
    payload: RobotTelemetryBatchInput,
    samples: list[ResolvedTelemetrySample],
) -> uuid.UUID:
    if payload.batch_id is not None:
        return payload.batch_id
    return uuid.uuid5(
        BATCH_NAMESPACE,
        f"{payload.device_id}:{','.join(str(item.telemetry_id) for item in samples)}",
    )


def ingest_robot_telemetry(
    clickhouse,
    payload: RobotTelemetryBatchInput,
) -> RobotTelemetryIngestResponse:
    resolved = [_resolve_sample(payload.device_id, sample) for sample in payload.samples]
    batch_id = _resolve_batch_id(payload, resolved)

    unique: dict[uuid.UUID, ResolvedTelemetrySample] = {}
    duplicate_count = 0
    for item in resolved:
        previous = unique.get(item.telemetry_id)
        if previous is not None:
            if previous.payload_json != item.payload_json:
                raise TelemetryConflictError(
                    f"telemetry_id {item.telemetry_id} was reused with different content"
                )
            duplicate_count += 1
            continue
        unique[item.telemetry_id] = item

    existing = clickhouse.get_robot_telemetry_payloads(list(unique))
    pending: list[ResolvedTelemetrySample] = []
    for telemetry_id, item in unique.items():
        existing_payload = existing.get(telemetry_id)
        if existing_payload is None:
            pending.append(item)
            continue
        if existing_payload != item.payload_json:
            raise TelemetryConflictError(
                f"telemetry_id {telemetry_id} already exists with different content"
            )
        duplicate_count += 1

    if pending:
        clickhouse.write_robot_telemetry_batch(
            batch_id=batch_id,
            device_id=payload.device_id,
            samples=pending,
        )

    return RobotTelemetryIngestResponse(
        batch_id=batch_id,
        accepted_count=len(pending),
        duplicate_count=duplicate_count,
    )
