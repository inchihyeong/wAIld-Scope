import json
import uuid

import pytest
from botocore.exceptions import ClientError

from app.config import Settings
from app.sqs_consumer import (
    PermanentMessageError,
    build_observation_input,
    handle_image_analysis_message,
    handle_telemetry_message,
    poll_queue_once,
)

BUCKET = "waild-scope-image-354551173765-ap-northeast-2-an"
OBJECT_KEY = "events/2026/07/30/JIRI-CAM-01/evt-001.jpg"

# Exactly the keys image_collector/internal/app/server.go writes on PutObject.
COLLECTOR_METADATA = {
    "event-id": "evt-001",
    "device-id": "JIRI-CAM-01",
    "temperature-c": "18.4",
    "humidity-percent": "81.2",
    "detection-confidence": "0.803",
    "latitude": "35.3368670",
    "longitude": "127.7318100",
    "captured-at": "2026-07-30T13:20:00.123456789Z",
    "received-at": "2026-07-30T13:20:01.5Z",
}


def _settings(**overrides) -> Settings:
    values = {
        "sqs_consumer_enabled": True,
        "sqs_consumer_wait_seconds": 0,
        "image_analysis_queue_url": (
            "https://sqs.ap-northeast-2.amazonaws.com/354551173765/image-analysis-queue"
        ),
        "telemetry_queue_url": (
            "https://sqs.ap-northeast-2.amazonaws.com/354551173765/telemetry-queue"
        ),
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def _s3_event_body(*, bucket: str = BUCKET, key: str = OBJECT_KEY) -> str:
    return json.dumps(
        {
            "Records": [
                {
                    "eventName": "ObjectCreated:Put",
                    "eventTime": "2026-07-30T13:20:02.000Z",
                    "s3": {"bucket": {"name": bucket}, "object": {"key": key}},
                }
            ]
        }
    )


class FakeObservationClickHouse:
    def __init__(self) -> None:
        self.bronze: dict[uuid.UUID, object] = {}
        self.enqueued: list[uuid.UUID] = []

    def has_bronze_event(self, event_id: uuid.UUID) -> bool:
        return event_id in self.bronze

    def write_bronze_event(self, event_id: uuid.UUID, payload) -> None:
        self.bronze[event_id] = payload

    def ensure_job_enqueued(self, event_id: uuid.UUID) -> dict:
        self.enqueued.append(event_id)
        return {"status": "RECEIVED"}


class FakeTelemetryClickHouse:
    def __init__(self) -> None:
        self.payloads: dict[uuid.UUID, str] = {}
        self.batches: list[tuple] = []

    def get_robot_telemetry_payloads(self, telemetry_ids: list[uuid.UUID]) -> dict:
        return {
            telemetry_id: self.payloads[telemetry_id]
            for telemetry_id in telemetry_ids
            if telemetry_id in self.payloads
        }

    def write_robot_telemetry_batch(self, *, batch_id, device_id, samples) -> None:
        self.batches.append((batch_id, device_id, samples))
        for item in samples:
            self.payloads[item.telemetry_id] = item.payload_json


class FakeS3:
    def __init__(self, metadata: dict[str, str] | None = None, error: Exception | None = None):
        self.metadata = metadata if metadata is not None else dict(COLLECTOR_METADATA)
        self.error = error
        self.calls: list[tuple[str, str]] = []

    def head_object(self, *, Bucket: str, Key: str) -> dict:
        self.calls.append((Bucket, Key))
        if self.error is not None:
            raise self.error
        return {"Metadata": self.metadata}


class FakeSqs:
    def __init__(self, bodies: list[str]) -> None:
        self.pending = [
            {"MessageId": f"m-{index}", "ReceiptHandle": f"rh-{index}", "Body": body}
            for index, body in enumerate(bodies)
        ]
        self.deleted: list[str] = []

    def receive_message(self, **kwargs) -> dict:
        messages, self.pending = self.pending, []
        return {"Messages": messages} if messages else {}

    def delete_message(self, *, QueueUrl: str, ReceiptHandle: str) -> None:
        self.deleted.append(ReceiptHandle)


# ---------------------------------------------------------------------------
# build_observation_input
# ---------------------------------------------------------------------------


def test_build_observation_maps_collector_metadata() -> None:
    observation = build_observation_input(
        bucket=BUCKET, object_key=OBJECT_KEY, metadata=COLLECTOR_METADATA
    )

    # "evt-001" is not a UUID, so the id derives deterministically from the object.
    assert observation.event_id == uuid.uuid5(uuid.NAMESPACE_URL, f"s3://{BUCKET}/{OBJECT_KEY}")
    assert observation.device_id == "JIRI-CAM-01"
    assert observation.gps.latitude == pytest.approx(35.336867)
    assert observation.gps.longitude == pytest.approx(127.73181)
    assert observation.environment.temperature_c == pytest.approx(18.4)
    assert observation.environment.humidity_percent == pytest.approx(81.2)
    image = observation.representative_images[0]
    assert image.s3_key == OBJECT_KEY
    assert image.detection_confidence == pytest.approx(0.803)
    assert image.quality_score == 1.0  # no edge quality score on the S3 path
    # RFC3339Nano's nine fractional digits survive as microseconds.
    assert observation.first_seen_at.microsecond == 123456
    assert observation.first_seen_at.utcoffset() is not None
    assert observation.processing_status == "READY_FOR_CORE_AI"


def test_build_observation_uses_uuid_event_id_verbatim() -> None:
    supplied = "50d4f594-d6a0-5f47-a98e-4d09dd6e4866"
    metadata = {**COLLECTOR_METADATA, "event-id": supplied}
    observation = build_observation_input(
        bucket=BUCKET, object_key=OBJECT_KEY, metadata=metadata
    )
    assert observation.event_id == uuid.UUID(supplied)


def test_build_observation_falls_back_to_key_for_device_id() -> None:
    metadata = dict(COLLECTOR_METADATA)
    del metadata["device-id"]
    observation = build_observation_input(
        bucket=BUCKET, object_key=OBJECT_KEY, metadata=metadata
    )
    assert observation.device_id == "JIRI-CAM-01"


def test_build_observation_requires_gps() -> None:
    metadata = dict(COLLECTOR_METADATA)
    del metadata["latitude"]
    with pytest.raises(PermanentMessageError):
        build_observation_input(bucket=BUCKET, object_key=OBJECT_KEY, metadata=metadata)


def test_build_observation_keeps_null_environment() -> None:
    metadata = {**COLLECTOR_METADATA, "temperature-c": "NaN-ish-garbage"}
    del metadata["humidity-percent"]
    observation = build_observation_input(
        bucket=BUCKET, object_key=OBJECT_KEY, metadata=metadata
    )
    assert observation.environment.temperature_c is None
    assert observation.environment.humidity_percent is None


# ---------------------------------------------------------------------------
# handle_image_analysis_message
# ---------------------------------------------------------------------------


def test_image_message_ingests_and_is_idempotent() -> None:
    clickhouse = FakeObservationClickHouse()
    s3 = FakeS3()

    first = handle_image_analysis_message(
        _s3_event_body(), clickhouse=clickhouse, s3_client=s3
    )
    second = handle_image_analysis_message(
        _s3_event_body(), clickhouse=clickhouse, s3_client=s3
    )

    assert first == {"ingested": 1, "skipped": 0}
    assert second == {"ingested": 1, "skipped": 0}
    # Redelivery maps to the same event: one Bronze row, no second pending job row.
    assert len(clickhouse.bronze) == 1


def test_image_message_leaves_track_frames_to_the_track_observation() -> None:
    """A frame of an edge track must not become an observation of its own.

    The track is published as one POST /v1/observations carrying every frame
    (엣지-수집-이벤트-명세서 3장). Synthesising one here would turn a five-frame track
    into five one-frame observations, and because ingestion is first-write-wins and
    these notifications fire as each upload lands - before the batch finishes - the
    one-frame version would be the one that survives.
    """
    clickhouse = FakeObservationClickHouse()
    s3 = FakeS3(metadata={**COLLECTOR_METADATA, "track-id": "17"})

    result = handle_image_analysis_message(
        _s3_event_body(), clickhouse=clickhouse, s3_client=s3
    )

    assert result == {"ingested": 0, "skipped": 1}
    assert clickhouse.bronze == {}


def test_image_message_still_ingests_a_standalone_snapshot() -> None:
    """No track id means nobody else will publish it, so this path still must."""
    clickhouse = FakeObservationClickHouse()
    s3 = FakeS3()

    result = handle_image_analysis_message(
        _s3_event_body(), clickhouse=clickhouse, s3_client=s3
    )

    assert result == {"ingested": 1, "skipped": 0}
    assert len(clickhouse.bronze) == 1


def test_image_message_skips_test_event_and_non_created_records() -> None:
    clickhouse = FakeObservationClickHouse()
    s3 = FakeS3()

    test_event = json.dumps({"Service": "Amazon S3", "Event": "s3:TestEvent"})
    assert handle_image_analysis_message(
        test_event, clickhouse=clickhouse, s3_client=s3
    ) == {"ingested": 0, "skipped": 1}

    removed = json.dumps(
        {"Records": [{"eventName": "ObjectRemoved:Delete", "s3": {}}]}
    )
    assert handle_image_analysis_message(
        removed, clickhouse=clickhouse, s3_client=s3
    ) == {"ingested": 0, "skipped": 1}
    assert clickhouse.bronze == {}


def test_image_message_skips_objects_deleted_before_consumption() -> None:
    clickhouse = FakeObservationClickHouse()
    missing = ClientError({"Error": {"Code": "404"}}, "HeadObject")
    s3 = FakeS3(error=missing)

    summary = handle_image_analysis_message(
        _s3_event_body(), clickhouse=clickhouse, s3_client=s3
    )
    assert summary == {"ingested": 0, "skipped": 1}


def test_image_message_rejects_non_json_body() -> None:
    with pytest.raises(PermanentMessageError):
        handle_image_analysis_message(
            "not json", clickhouse=FakeObservationClickHouse(), s3_client=FakeS3()
        )


# ---------------------------------------------------------------------------
# handle_telemetry_message
# ---------------------------------------------------------------------------


def _telemetry_body(**sample_overrides) -> str:
    sample = {
        "sequence": 1,
        "captured_at": "2026-08-03T10:00:00+09:00",
        "power": {"battery_percent": 87.5},
    }
    sample.update(sample_overrides)
    return json.dumps({"device_id": "JIRI-ROBOT-01", "samples": [sample]})


def test_telemetry_message_ingests_batch() -> None:
    clickhouse = FakeTelemetryClickHouse()
    summary = handle_telemetry_message(_telemetry_body(), clickhouse=clickhouse)

    assert summary == {"accepted": 1, "duplicates": 0}
    assert len(clickhouse.batches) == 1

    # The same message again is a pure duplicate, not a conflict.
    again = handle_telemetry_message(_telemetry_body(), clickhouse=clickhouse)
    assert again == {"accepted": 0, "duplicates": 1}


def test_telemetry_message_rejects_contract_violations() -> None:
    clickhouse = FakeTelemetryClickHouse()
    with pytest.raises(PermanentMessageError):
        handle_telemetry_message("not json", clickhouse=clickhouse)
    with pytest.raises(PermanentMessageError):
        # captured_at without a timezone offset violates the schema.
        handle_telemetry_message(
            _telemetry_body(captured_at="2026-08-03T10:00:00"), clickhouse=clickhouse
        )


def test_telemetry_conflict_is_permanent() -> None:
    clickhouse = FakeTelemetryClickHouse()
    telemetry_id = str(uuid.uuid4())
    handle_telemetry_message(
        _telemetry_body(telemetry_id=telemetry_id), clickhouse=clickhouse
    )
    with pytest.raises(PermanentMessageError):
        handle_telemetry_message(
            _telemetry_body(telemetry_id=telemetry_id, sequence=99), clickhouse=clickhouse
        )


# ---------------------------------------------------------------------------
# poll_queue_once
# ---------------------------------------------------------------------------


def test_poll_deletes_processed_and_poison_messages() -> None:
    clickhouse = FakeObservationClickHouse()
    s3 = FakeS3()
    sqs = FakeSqs([_s3_event_body(), "poison: not json"])

    summary = poll_queue_once(
        sqs_client=sqs,
        queue_url="q",
        handler=lambda body: handle_image_analysis_message(
            body, clickhouse=clickhouse, s3_client=s3
        ),
        settings=_settings(),
    )

    assert summary == {"received": 2, "processed": 1, "poisoned": 1}
    assert sqs.deleted == ["rh-0", "rh-1"]
    assert len(clickhouse.bronze) == 1


def test_poll_keeps_message_on_transient_failure() -> None:
    clickhouse = FakeObservationClickHouse()
    transient = ClientError({"Error": {"Code": "InternalError"}}, "HeadObject")
    s3 = FakeS3(error=transient)
    sqs = FakeSqs([_s3_event_body()])

    with pytest.raises(ClientError):
        poll_queue_once(
            sqs_client=sqs,
            queue_url="q",
            handler=lambda body: handle_image_analysis_message(
                body, clickhouse=clickhouse, s3_client=s3
            ),
            settings=_settings(),
        )

    # Not deleted: SQS redelivers after the visibility timeout.
    assert sqs.deleted == []
    assert clickhouse.bronze == {}
