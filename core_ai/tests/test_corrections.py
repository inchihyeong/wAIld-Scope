import json

import httpx

from app.config import Settings
from app.corrections import apply_corrections, pull_and_apply_corrections


def _settings(**overrides) -> Settings:
    values = {
        "spring_corrections_pull_enabled": True,
        "java_gold_base_url": "http://spring.internal:8080",
        "java_gold_api_key": "secret",
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


class FakeClickHouse:
    def __init__(self) -> None:
        self.cursors: dict[str, str] = {}
        self.silver_writes: list[tuple[dict, str]] = []
        self.known_run_ids: set[int] = set()

    def get_sync_cursor(self, sync_name: str) -> str | None:
        return self.cursors.get(sync_name)

    def set_sync_cursor(self, sync_name: str, cursor: str) -> None:
        self.cursors[sync_name] = cursor

    def existing_silver_run_ids(self, run_ids: list[int]) -> set[int]:
        return {run_id for run_id in run_ids if run_id in self.known_run_ids}

    def latest_silver_results(self, event_ids: list[str]) -> dict[str, dict]:
        return {
            event_id: {
                "species": "dog",
                "species_confidence": 0.91,
                "species_status": "CONFIRMED",
                "animal_id": "",
                "identity_status": "NEW",
                "identity_similarity": 0.0,
                "species_model_version": "bioclip25-demo-v1",
                "reid_model_version": "miewid-msv3-demo-v1",
                "species_taxonomy_version": "wildlife-core-demo-v1",
                "encounter_id": "8d8ac610-566d-5ef5-9c9b-2ab13d8f79f8",
                "track_species": "dog",
                "track_species_confidence": 0.88,
                "identity_mode": "AUTO_REID",
            }
            for event_id in event_ids
        }

    def write_silver_result(self, result: dict, *, write_source: str = "ONLINE") -> None:
        self.silver_writes.append((result, write_source))
        self.known_run_ids.add(int(result["analysis_run_id"]))


def _items() -> list[dict]:
    return [
        {
            "eventId": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
            "verificationStatus": "CORRECTED",
            "originalSpecies": "dog",
            "correctedSpecies": "water_deer",
            "verifiedAt": "2026-07-29T04:12:00Z",
            "verifiedBy": 7,
        },
        {
            "eventId": "9a11c3de-4ff1-5a02-8b7e-1c2d3e4f5a6b",
            "verificationStatus": "FALSE_POSITIVE",
            "originalSpecies": "water_deer",
            "correctedSpecies": None,
            "verifiedAt": "2026-07-29T04:15:00Z",
            "verifiedBy": 12,
        },
        {
            "eventId": "1b7e4a2c-8d3f-5e91-a4c6-0f8b2d1e3a57",
            "verificationStatus": "VERIFIED",
            "originalSpecies": "wild_boar",
            "correctedSpecies": None,
            "verifiedAt": "2026-07-29T04:18:00Z",
            "verifiedBy": 7,
        },
    ]


def test_apply_corrections_writes_human_layer_rows() -> None:
    clickhouse = FakeClickHouse()
    applied = apply_corrections(clickhouse=clickhouse, items=_items())

    assert applied == {
        "corrected": 1,
        "false_positive": 1,
        "verified": 1,
        "duplicate": 0,
        "unknown": 0,
    }
    assert len(clickhouse.silver_writes) == 2

    corrected, source = clickhouse.silver_writes[0]
    assert source == "HUMAN_CORRECTION"
    assert corrected["species"] == "water_deer"
    assert corrected["analysis_status"] == "COMPLETED"
    assert corrected["completed_at"] == "2026-07-29T04:12:00Z"
    # Identity fields carry over from the latest AI row.
    assert corrected["identity_status"] == "NEW"

    false_positive, _ = clickhouse.silver_writes[1]
    assert false_positive["analysis_status"] == "FALSE_POSITIVE"
    assert false_positive["failure_reason"] == "HUMAN_FALSE_POSITIVE"


def test_apply_corrections_is_idempotent_on_replay() -> None:
    clickhouse = FakeClickHouse()
    apply_corrections(clickhouse=clickhouse, items=_items())
    replay = apply_corrections(clickhouse=clickhouse, items=_items())

    assert replay["duplicate"] == 2
    assert replay["corrected"] == 0
    assert replay["false_positive"] == 0
    assert len(clickhouse.silver_writes) == 2


def test_pull_walks_pages_and_stores_cursor() -> None:
    pages = [
        {
            "items": _items()[:1],
            "nextSince": "2026-07-29T04:12:00Z",
            "hasMore": True,
        },
        {
            "items": _items()[1:],
            "nextSince": "2026-07-29T04:18:00Z",
            "hasMore": False,
        },
    ]
    calls: list[str | None] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(request.url.params.get("since"))
        return httpx.Response(200, json=pages[len(calls) - 1])

    clickhouse = FakeClickHouse()
    with httpx.Client(transport=httpx.MockTransport(handler)) as client:
        summary = pull_and_apply_corrections(
            clickhouse=clickhouse, settings=_settings(), client=client
        )

    assert summary["status"] == "PULLED"
    assert summary["pages"] == 2
    assert summary["corrected"] == 1
    assert summary["false_positive"] == 1
    assert calls == [None, "2026-07-29T04:12:00Z"]
    assert clickhouse.cursors["spring_corrections"] == "2026-07-29T04:18:00Z"


def test_pull_skips_when_disabled() -> None:
    summary = pull_and_apply_corrections(
        clickhouse=FakeClickHouse(),
        settings=_settings(spring_corrections_pull_enabled=False),
    )
    assert summary["status"] == "SKIPPED"


def test_correction_payload_round_trips_json() -> None:
    # The Silver write path serializes through ClickHouse types; make sure the
    # dict we build contains only JSON-safe primitives.
    clickhouse = FakeClickHouse()
    apply_corrections(clickhouse=clickhouse, items=_items())
    for result, _ in clickhouse.silver_writes:
        json.dumps(result)
