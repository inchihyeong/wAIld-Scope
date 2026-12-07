import uuid
from datetime import date, timedelta

import pytest

from app.demo_seed import generate_demo_records


def test_generate_demo_records_is_deterministic_and_varied() -> None:
    first = generate_demo_records(start_date=date(2026, 7, 1), days=10)
    second = generate_demo_records(start_date=date(2026, 7, 1), days=10)

    assert [record.event_id for record in first] == [record.event_id for record in second]
    # Fifteen cameras averaging ~4 events/day yield a few hundred events.
    assert 300 <= len(first) <= 800
    assert len({record.observation.device_id for record in first}) >= 12
    assert len({record.analysis["species"] for record in first}) >= 8
    assert {record.analysis["identity_status"] for record in first} == {
        "MATCHED",
        "NEW",
        "UNCERTAIN",
    }
    # GPS and environment are contract-required on every observation. Sensor
    # failure appears as null readings inside environment, never as a missing
    # object.
    assert all(record.observation.gps is not None for record in first)
    assert all(record.observation.environment is not None for record in first)
    assert any(
        record.observation.environment.humidity_percent is None for record in first
    )
    assert any(
        record.observation.environment.humidity_percent is not None for record in first
    )


def test_records_cluster_around_jirisan_with_kst_times() -> None:
    records = generate_demo_records(start_date=date(2026, 7, 1), days=10)

    located = [record for record in records if record.observation.gps is not None]
    jirisan = [
        record
        for record in located
        if 35.20 <= record.observation.gps.latitude <= 35.45
        and 127.40 <= record.observation.gps.longitude <= 127.90
    ]
    # The Seoul contrast camera contributes only a sliver of the volume.
    assert len(jirisan) / len(located) >= 0.90
    assert all(
        record.observation.first_seen_at.utcoffset() == timedelta(hours=9)
        for record in records
    )


def test_records_fill_encounter_columns_and_bear_ids() -> None:
    records = generate_demo_records(start_date=date(2026, 7, 1), days=10)

    for record in records:
        uuid.UUID(record.analysis["encounter_id"])
        assert record.analysis["track_species"] == record.analysis["species"]
        assert record.analysis["identity_mode"] in {"AUTO_REID", "REVIEW_ONLY"}

    bear_matches = [
        record.analysis["animal_id"]
        for record in records
        if record.analysis["species"] == "asiatic_black_bear"
        and record.analysis["identity_status"] == "MATCHED"
    ]
    assert bear_matches
    assert all(animal_id.startswith("KM-") for animal_id in bear_matches)


def test_generate_demo_records_rejects_empty_ranges() -> None:
    with pytest.raises(ValueError, match="days"):
        generate_demo_records(start_date=date(2026, 7, 1), days=0)
    with pytest.raises(ValueError, match="events_per_day"):
        generate_demo_records(
            start_date=date(2026, 7, 1),
            events_per_day=0,
        )
