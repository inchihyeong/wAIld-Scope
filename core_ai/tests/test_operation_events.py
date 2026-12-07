from uuid import UUID, uuid4

import pytest
from pydantic import ValidationError

from app.operation_events import (
    OperationEventConflictError,
    ingest_robot_operation_events,
)
from app.schemas import RobotOperationEventBatchInput


def _payload(
    event_id: UUID,
    *,
    occurred_at: str = "2026-07-28T22:30:00.123456+09:00",
    event_type: str = "MISSION_STARTED",
) -> RobotOperationEventBatchInput:
    return RobotOperationEventBatchInput.model_validate(
        {
            "device_id": "ROBOT_01",
            "events": [
                {
                    "event_id": str(event_id),
                    "occurred_at": occurred_at,
                    "event_type": event_type,
                    "mission_id": "8d8ac610-566d-5ef5-9c9b-2ab13d8f79f8",
                    "severity": "INFO",
                    "payload": {
                        "mission_type": "NIGHT_SURVEY",
                        "route_id": "ROUTE-01-03",
                        "planned_distance_m": 1900,
                    },
                }
            ],
        }
    )


class FakeClickHouse:
    def __init__(self) -> None:
        self.contents: dict[UUID, str] = {}
        self.writes: list[tuple[str, list]] = []

    def get_robot_operation_event_contents(self, ids: list[UUID]) -> dict[UUID, str]:
        return {item: self.contents[item] for item in ids if item in self.contents}

    def write_robot_operation_events(self, *, device_id: str, events: list) -> None:
        self.writes.append((device_id, events))
        self.contents.update({item.event.event_id: item.content for item in events})


def test_ingest_deduplicates_retried_batch() -> None:
    clickhouse = FakeClickHouse()
    payload = _payload(uuid4())

    first = ingest_robot_operation_events(clickhouse, payload)
    second = ingest_robot_operation_events(clickhouse, payload)

    assert first.accepted_count == 1
    assert first.duplicate_count == 0
    assert second.accepted_count == 0
    assert second.duplicate_count == 1
    assert len(clickhouse.writes) == 1


def test_ingest_is_idempotent_across_microsecond_precision() -> None:
    """Bronze keeps milliseconds, so sub-millisecond differences on a retry
    must not be treated as different content."""
    clickhouse = FakeClickHouse()
    event_id = uuid4()
    ingest_robot_operation_events(
        clickhouse, _payload(event_id, occurred_at="2026-07-28T22:30:00.123456+09:00")
    )
    retry = ingest_robot_operation_events(
        clickhouse, _payload(event_id, occurred_at="2026-07-28T22:30:00.123999+09:00")
    )

    assert retry.accepted_count == 0
    assert retry.duplicate_count == 1


def test_ingest_rejects_same_id_with_different_content() -> None:
    clickhouse = FakeClickHouse()
    event_id = uuid4()
    ingest_robot_operation_events(clickhouse, _payload(event_id))

    with pytest.raises(OperationEventConflictError, match="different content"):
        ingest_robot_operation_events(
            clickhouse, _payload(event_id, event_type="MISSION_COMPLETED")
        )


def test_ingest_rejects_conflict_inside_one_batch() -> None:
    event_id = uuid4()
    first = _payload(event_id)
    second = _payload(event_id, event_type="MISSION_FAILED")
    batch = first.model_copy(update={"events": [first.events[0], second.events[0]]})

    with pytest.raises(OperationEventConflictError, match="different content"):
        ingest_robot_operation_events(FakeClickHouse(), batch)


def test_event_requires_known_type_and_timezone() -> None:
    with pytest.raises(ValidationError):
        _payload(uuid4(), event_type="MISSION_EXPLODED")
    with pytest.raises(ValidationError):
        _payload(uuid4(), occurred_at="2026-07-28T22:30:00")
