"""Idempotent ingestion for robot operation events.

Mirrors the telemetry path: the producer owns the ``event_id`` idempotency
key, resending the same event is a counted no-op, and reusing an ``event_id``
with different content is rejected with a conflict so silent divergence can
never reach Bronze.
"""

import json
import uuid
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Any

from app.schemas import (
    RobotOperationEventBatchInput,
    RobotOperationEventIngestResponse,
    RobotOperationEventInput,
)


class OperationEventConflictError(ValueError):
    """Raised when an event_id is reused with different content."""


@dataclass(frozen=True)
class ResolvedOperationEvent:
    event: RobotOperationEventInput
    content: str
    payload_json: str


def _truncate_to_millisecond(value: datetime) -> datetime:
    """Bronze stores DateTime64(3); canonical content must match that grain."""
    return value.replace(microsecond=(value.microsecond // 1000) * 1000)


def canonical_operation_event_content(
    *,
    device_id: str,
    event_id: uuid.UUID,
    occurred_at_ms: int,
    event_type: str,
    mission_id: uuid.UUID | None,
    command_id: uuid.UUID | None,
    severity: str,
    payload: dict[str, Any],
) -> str:
    return json.dumps(
        {
            "device_id": device_id,
            "event_id": str(event_id),
            "occurred_at_ms": occurred_at_ms,
            "event_type": event_type,
            "mission_id": str(mission_id) if mission_id else None,
            "command_id": str(command_id) if command_id else None,
            "severity": severity,
            "payload": payload,
        },
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    )


def _resolve_event(
    device_id: str, event: RobotOperationEventInput
) -> ResolvedOperationEvent:
    occurred_at = _truncate_to_millisecond(event.occurred_at.astimezone(UTC))
    resolved = event.model_copy(update={"occurred_at": occurred_at})
    content = canonical_operation_event_content(
        device_id=device_id,
        event_id=resolved.event_id,
        occurred_at_ms=int(occurred_at.timestamp() * 1000),
        event_type=resolved.event_type,
        mission_id=resolved.mission_id,
        command_id=resolved.command_id,
        severity=resolved.severity,
        payload=resolved.payload,
    )
    payload_json = json.dumps(
        resolved.payload,
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    )
    return ResolvedOperationEvent(
        event=resolved, content=content, payload_json=payload_json
    )


def ingest_robot_operation_events(
    clickhouse,
    payload: RobotOperationEventBatchInput,
) -> RobotOperationEventIngestResponse:
    resolved = [_resolve_event(payload.device_id, event) for event in payload.events]

    unique: dict[uuid.UUID, ResolvedOperationEvent] = {}
    duplicate_count = 0
    for item in resolved:
        previous = unique.get(item.event.event_id)
        if previous is not None:
            if previous.content != item.content:
                raise OperationEventConflictError(
                    f"event_id {item.event.event_id} was reused with different content"
                )
            duplicate_count += 1
            continue
        unique[item.event.event_id] = item

    existing = clickhouse.get_robot_operation_event_contents(list(unique))
    pending: list[ResolvedOperationEvent] = []
    for event_id, item in unique.items():
        existing_content = existing.get(event_id)
        if existing_content is None:
            pending.append(item)
            continue
        if existing_content != item.content:
            raise OperationEventConflictError(
                f"event_id {event_id} already exists with different content"
            )
        duplicate_count += 1

    if pending:
        clickhouse.write_robot_operation_events(
            device_id=payload.device_id,
            events=pending,
        )

    return RobotOperationEventIngestResponse(
        accepted_count=len(pending),
        duplicate_count=duplicate_count,
    )
