import json
from datetime import datetime

import httpx
import pytest

from app.config import Settings
from app.detection_sink import (
    DetectionSinkError,
    DetectionSinkRetryableError,
    build_detection_event,
    is_not_an_animal,
    post_detections,
    process_once,
    publish_detections_sqs,
)


def _settings(**overrides) -> Settings:
    values = {
        "detection_sink_enabled": True,
        "java_gold_base_url": "http://spring.internal:8080",
        "java_gold_api_key": "secret",
        "detection_sqs_queue_url": (
            "https://sqs.ap-northeast-2.amazonaws.com/123456789012/waildscope-detections"
        ),
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


class FakeSqs:
    def __init__(self, fail_ids: set[str] | None = None) -> None:
        self.calls: list[dict] = []
        self.fail_ids = fail_ids or set()

    def send_message_batch(self, *, QueueUrl: str, Entries: list[dict]) -> dict:
        self.calls.append({"queue_url": QueueUrl, "entries": Entries})
        failed = [
            {"Id": entry["Id"], "Code": "InternalError", "Message": "boom"}
            for entry in Entries
            if entry["Id"] in self.fail_ids
        ]
        return {"Failed": failed} if failed else {}


def _row(**overrides) -> dict:
    payload = {
        "first_seen_at": "2026-06-15T07:49:56+09:00",
        "duration_ms": 1761,
        "gps": {"latitude": 35.336867, "longitude": 127.73181},
        "environment": {"temperature_c": 18.4, "humidity_percent": 81.2},
        "representative_images": [
            {
                "s3_key": "observations/a/01.jpg",
                "detection_confidence": 0.71,
                "quality_score": 0.62,
                "frame_width_px": 1920,
                "frame_height_px": 1080,
            },
            {
                "s3_key": "observations/a/02.jpg",
                "detection_confidence": 0.803,
                "quality_score": 0.91,
                "frame_width_px": 1920,
                "frame_height_px": 1080,
            },
        ],
    }
    row = {
        "event_id": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
        "written_at_ms": 1_781_000_000_123,
        "completed_at": datetime(2026, 6, 15, 7, 50, 12),
        "analysis_status": "COMPLETED",
        "species": "asiatic_black_bear",
        "species_confidence": 0.74321,
        "failure_reason": "",
        "identity_status": "NEW",
        "animal_id": "",
        "encounter_id": "7f2b1c44-9a01-4d3e-8b55-2c6d7e8f9a0b",
        "received_at": datetime(2026, 6, 15, 7, 49, 58),
        "device_id": "JIRI-CAM-01",
        "payload": json.dumps(payload),
    }
    row.update(overrides)
    return row


def test_build_detection_event_maps_contract_fields() -> None:
    event = build_detection_event(row=_row())

    assert event is not None
    assert event["eventId"] == "50d4f594-d6a0-5f47-a98e-4d09dd6e4866"
    assert event["deviceId"] == "JIRI-CAM-01"
    assert event["confidence"] == 0.7432

    # The highest quality_score image wins; the raw S3 key travels and Java
    # presigns at query time (the bucket blocks public reads).
    assert event["imageKey"] == "observations/a/02.jpg"
    assert "imageUrl" not in event
    assert event["detectionConfidence"] == 0.803
    assert event["imageWidth"] == 1920
    assert event["detectedAt"] == "2026-06-15T07:49:56+09:00"
    assert event["durationMs"] == 1761
    # Naive ClickHouse datetimes are stamped UTC with an explicit offset.
    assert event["analyzedAt"] == "2026-06-15T07:50:12+00:00"
    assert event["ingestedAt"] == "2026-06-15T07:49:58+00:00"
    assert event["temperature"] == 18.4
    assert event["identityStatus"] == "NEW"


def test_build_detection_event_keeps_null_sensor_fields() -> None:
    payload = json.loads(_row()["payload"])
    payload["environment"] = {"temperature_c": None, "humidity_percent": None}
    event = build_detection_event(row=_row(payload=json.dumps(payload)))

    assert event is not None
    assert event["temperature"] is None
    assert event["humidity"] is None


def test_build_detection_event_includes_animal_id_only_when_present() -> None:
    without_identity = build_detection_event(row=_row(animal_id=""))
    assert without_identity is not None
    assert "animalId" not in without_identity
    # The visit is known even when the individual is not.
    assert without_identity["encounterId"] == "7f2b1c44-9a01-4d3e-8b55-2c6d7e8f9a0b"

    with_identity = build_detection_event(row=_row(animal_id="LEOPARD_CAT_3F0E9A1B2C4D"))
    assert with_identity is not None
    assert with_identity["animalId"] == "LEOPARD_CAT_3F0E9A1B2C4D"


@pytest.mark.parametrize(
    "identity_status", ["ENCOUNTER_LINKED", "ENCOUNTER_ONLY", "UNCERTAIN", "NOT_PROCESSED"]
)
def test_build_detection_event_withholds_encounter_derived_identity(identity_status) -> None:
    # These statuses still carry an animal_id internally, but it is derived from
    # the encounter, so sending it would make the backend count visits as
    # individuals. The visit itself still travels.
    event = build_detection_event(
        row=_row(animal_id="WATER_DEER_3F0E9A1B2C4D", identity_status=identity_status)
    )
    assert event is not None
    assert "animalId" not in event
    assert event["encounterId"] == "7f2b1c44-9a01-4d3e-8b55-2c6d7e8f9a0b"
    assert event["identityStatus"] == identity_status


def test_build_detection_event_omits_legacy_zero_encounter_id() -> None:
    # Silver rows predating encounter grouping default to the zero UUID, which
    # would otherwise travel as if it were a real visit shared by every one.
    legacy = build_detection_event(
        row=_row(encounter_id="00000000-0000-0000-0000-000000000000")
    )
    assert legacy is not None
    assert "encounterId" not in legacy


def test_build_detection_event_skips_rows_missing_required_fields() -> None:
    assert build_detection_event(row=_row(species="")) is None

    no_gps = json.loads(_row()["payload"])
    no_gps.pop("gps")
    assert build_detection_event(row=_row(payload=json.dumps(no_gps))) is None

    no_images = json.loads(_row()["payload"])
    no_images["representative_images"] = []
    assert build_detection_event(row=_row(payload=json.dumps(no_images))) is None


class FakeClickHouse:
    def __init__(self, canonical: dict[str, str] | None = None) -> None:
        self.cursors: dict[str, str] = {}
        self.canonical = canonical or {}
        self.resolve_calls: list[list[str]] = []

    def get_sync_cursor(self, sync_name: str) -> str | None:
        return self.cursors.get(sync_name)

    def set_sync_cursor(self, sync_name: str, cursor: str) -> None:
        self.cursors[sync_name] = cursor

    def resolve_canonical_animal_ids(self, animal_ids: list[str]) -> dict[str, str]:
        self.resolve_calls.append(list(animal_ids))
        return {
            animal_id: self.canonical.get(animal_id, animal_id)
            for animal_id in set(animal_ids)
        }


def test_publish_sqs_sends_one_flat_message_per_event_in_chunks_of_ten() -> None:
    events = [{"eventId": f"event-{index}", "species": "water_deer"} for index in range(25)]
    sqs = FakeSqs()

    publish_detections_sqs(events, settings=_settings(), sqs_client=sqs)

    assert [len(call["entries"]) for call in sqs.calls] == [10, 10, 5]
    first_body = json.loads(sqs.calls[0]["entries"][0]["MessageBody"])
    # Flat object, no {"events": [...]} envelope (contract 4.1).
    assert first_body == {"eventId": "event-0", "species": "water_deer"}


def test_publish_sqs_partial_failure_is_retryable() -> None:
    events = [{"eventId": f"event-{index}"} for index in range(3)]
    sqs = FakeSqs(fail_ids={"1"})

    with pytest.raises(DetectionSinkRetryableError, match="rejected 1 of 3"):
        publish_detections_sqs(events, settings=_settings(), sqs_client=sqs)


def test_publish_sqs_requires_queue_url() -> None:
    with pytest.raises(DetectionSinkError, match="DETECTION_SQS_QUEUE_URL"):
        publish_detections_sqs(
            [{"eventId": "x"}],
            settings=_settings(detection_sqs_queue_url=None),
            sqs_client=FakeSqs(),
        )


def test_process_once_sqs_transport_advances_cursor(monkeypatch) -> None:
    rows = [_row(written_at_ms=1_781_000_000_300)]
    monkeypatch.setattr(
        "app.detection_sink.fetch_pending_rows", lambda *args, **kwargs: rows
    )
    clickhouse = FakeClickHouse()
    sqs = FakeSqs()

    summary = process_once(clickhouse=clickhouse, settings=_settings(), sqs_client=sqs)

    assert summary["sent"] == 1
    assert summary["accepted"] == 1
    assert len(sqs.calls) == 1
    assert clickhouse.cursors["spring_detections"] == "1781000000300"
    # No identities in the batch: the merge map is not consulted at all.
    assert clickhouse.resolve_calls == []


def test_process_once_sends_canonical_identity_after_merge(monkeypatch) -> None:
    rows = [_row(animal_id="LEOPARD_CAT_3F0E9A1B2C4D", identity_status="MATCHED")]
    monkeypatch.setattr(
        "app.detection_sink.fetch_pending_rows", lambda *args, **kwargs: rows
    )
    # A human merged this identity into another after the Silver row was written.
    clickhouse = FakeClickHouse(
        canonical={"LEOPARD_CAT_3F0E9A1B2C4D": "LEOPARD_CAT_A0B1C2D3E4F5"}
    )
    sqs = FakeSqs()

    summary = process_once(clickhouse=clickhouse, settings=_settings(), sqs_client=sqs)

    assert summary["sent"] == 1
    body = json.loads(sqs.calls[0]["entries"][0]["MessageBody"])
    assert body["animalId"] == "LEOPARD_CAT_A0B1C2D3E4F5"
    assert body["identityStatus"] == "MATCHED"
    assert clickhouse.resolve_calls == [["LEOPARD_CAT_3F0E9A1B2C4D"]]


def test_process_once_sends_latest_row_per_event_and_advances_cursor(monkeypatch) -> None:
    captured: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["body"] = json.loads(request.content)
        captured["auth"] = request.headers.get("authorization")
        events = captured["body"]["events"]
        return httpx.Response(
            200,
            json={
                "accepted": len(events),
                "rejected": 0,
                "results": [
                    {"eventId": event["eventId"], "status": "CREATED"} for event in events
                ],
            },
        )

    rows = [
        _row(written_at_ms=1_781_000_000_100, species="dog"),
        # Re-analysis of the same event: only this later row must travel.
        _row(written_at_ms=1_781_000_000_200),
        _row(
            event_id="9a11c3de-4ff1-5a02-8b7e-1c2d3e4f5a6b",
            written_at_ms=1_781_000_000_150,
        ),
    ]
    monkeypatch.setattr(
        "app.detection_sink.fetch_pending_rows", lambda *args, **kwargs: rows
    )

    clickhouse = FakeClickHouse()
    with httpx.Client(transport=httpx.MockTransport(handler)) as client:
        summary = process_once(
            clickhouse=clickhouse,
            settings=_settings(detection_sink_transport="rest"),
            client=client,
        )

    sent_ids = [event["eventId"] for event in captured["body"]["events"]]
    assert len(sent_ids) == 2
    assert captured["auth"] == "Bearer secret"
    species_sent = {
        event["eventId"]: event["species"] for event in captured["body"]["events"]
    }
    assert species_sent["50d4f594-d6a0-5f47-a98e-4d09dd6e4866"] == "asiatic_black_bear"
    assert summary["accepted"] == 2
    assert clickhouse.cursors["spring_detections"] == "1781000000200"


def test_post_detections_separates_retryable_from_fatal() -> None:
    def server_error(request: httpx.Request) -> httpx.Response:
        return httpx.Response(503)

    with httpx.Client(transport=httpx.MockTransport(server_error)) as client:
        with pytest.raises(DetectionSinkRetryableError):
            post_detections([{"eventId": "x"}], settings=_settings(), client=client)

    def contract_error(request: httpx.Request) -> httpx.Response:
        return httpx.Response(422, json={"detail": "bad payload"})

    with httpx.Client(transport=httpx.MockTransport(contract_error)) as client:
        with pytest.raises(DetectionSinkError):
            post_detections([{"eventId": "x"}], settings=_settings(), client=client)


def test_non_animal_detections_are_withheld_from_the_backend() -> None:
    """A rock must not leave Core AI as a wildlife observation.

    The backend counts one event as one animal observation and its statistics filter
    only on verification_status, so a forwarded false detection stays in the species
    breakdown until a human deletes it (CORE_AI_SYNC.md 2.1).
    """
    assert is_not_an_animal(_row(species="unknown_animal", failure_reason="NOT_AN_ANIMAL"))


def test_gate_rejections_are_withheld_even_when_the_reason_was_overwritten() -> None:
    """The reason does not survive an encounter made only of gate rejections.

    aggregate_encounter_species drops every unknown_animal vote, and an encounter left
    with none returns LOW_IMAGE_QUALITY, erasing NOT_AN_ANIMAL. Matching on the reason
    alone therefore leaks: on 2026-08-06 an ivy photo reached the dashboard as
    "unknown_animal, 0% confidence" while NOT_AN_ANIMAL appeared zero times that day.

    Zero confidence is what separates it - no label was decided at all.
    """
    assert is_not_an_animal(
        _row(
            species="unknown_animal",
            species_confidence=0.0,
            failure_reason="LOW_IMAGE_QUALITY",
        )
    )


def test_unreadable_frames_are_still_forwarded() -> None:
    """LOW_IMAGE_QUALITY is a real animal whose species could not be read.

    unknown_animal is a value the backend and the daily report already use as a
    data-quality signal, so withholding it would hide a genuine observation. This holds
    as long as a confidence survived: it is the zero above, not the reason, that marks
    a frame nothing could be decided about.
    """
    assert not is_not_an_animal(
        _row(
            species="unknown_animal",
            species_confidence=0.31,
            failure_reason="LOW_IMAGE_QUALITY",
        )
    )


def test_confirmed_detections_are_forwarded() -> None:
    assert not is_not_an_animal(_row())
