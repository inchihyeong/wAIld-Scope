from datetime import date

import pytest

from app.telemetry_demo_seed import generate_telemetry_demo_records


def test_generate_telemetry_demo_records_is_deterministic_and_varied() -> None:
    first = generate_telemetry_demo_records(
        start_date=date(2026, 7, 27),
        days=2,
        interval_minutes=60,
    )
    second = generate_telemetry_demo_records(
        start_date=date(2026, 7, 27),
        days=2,
        interval_minutes=60,
    )

    assert len(first) == 3 * 2 * 24
    assert [item.telemetry_id for item in first] == [item.telemetry_id for item in second]
    assert len({item.device_id for item in first}) == 3
    assert {item.sample.system.sensor_status for item in first} >= {
        "NORMAL",
        "WARNING",
        "CRITICAL",
    }
    assert any(item.sample.location is None for item in first)
    assert any(item.sample.location is not None for item in first)
    assert max(item.sample.orientation.slope_deg for item in first) >= 20


def test_generate_telemetry_demo_records_rejects_invalid_ranges() -> None:
    with pytest.raises(ValueError, match="days"):
        generate_telemetry_demo_records(start_date=date(2026, 7, 27), days=0)
    with pytest.raises(ValueError, match="interval_minutes"):
        generate_telemetry_demo_records(
            start_date=date(2026, 7, 27),
            interval_minutes=0,
        )
