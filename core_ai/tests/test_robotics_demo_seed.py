from collections import Counter
from datetime import date, timedelta

import pytest

from app.robotics_demo_seed import generate_robotics_demo_events


def test_robotics_demo_events_are_deterministic_and_cover_operations() -> None:
    first = generate_robotics_demo_events(start_date=date(2026, 7, 22), days=7)
    second = generate_robotics_demo_events(start_date=date(2026, 7, 22), days=7)
    counts = Counter(event.event_type for event in first)

    assert [event.event_id for event in first] == [event.event_id for event in second]
    assert len({event.device_id for event in first}) == 3
    assert counts["COMMAND_SENT"] == 43
    assert counts["MISSION_STARTED"] == counts["COMMAND_ACKED"]
    # Exactly one mission stays in flight on the final day.
    assert counts["MISSION_STARTED"] == (
        counts["MISSION_COMPLETED"] + counts["MISSION_FAILED"] + 1
    )
    # A failed start command never produces mission events.
    assert counts["COMMAND_SENT"] == (
        counts["COMMAND_ACKED"] + counts["COMMAND_FAILED"]
    )
    assert counts["MISSION_STARTED"] == (
        counts["COMMAND_SENT"] - counts["COMMAND_FAILED"]
    )
    assert counts["MISSION_COMPLETED"] > 0
    assert counts["MISSION_FAILED"] > 0
    assert counts["COMMAND_ACKED"] > 0
    assert counts["COMMAND_FAILED"] > 0
    assert counts["CHARGING_COMPLETED"] == 21
    assert counts["FAULT_RAISED"] > 0
    # Exactly one fault stays open on the final day.
    assert counts["FAULT_RAISED"] == counts["FAULT_CLEARED"] + 1
    assert counts["EMERGENCY_STOP"] > 0
    assert {"INFO", "WARNING", "ERROR", "CRITICAL"} <= {
        event.severity for event in first
    }
    # Demo events are generated on KST-native days to match the reporting day.
    assert all(
        event.occurred_at.utcoffset() == timedelta(hours=9) for event in first
    )


def test_robotics_demo_events_reject_invalid_days() -> None:
    with pytest.raises(ValueError, match="days"):
        generate_robotics_demo_events(start_date=date(2026, 7, 22), days=0)
