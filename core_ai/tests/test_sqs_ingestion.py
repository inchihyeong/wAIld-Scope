import json
import uuid
from types import SimpleNamespace
from urllib.parse import quote_plus

import pytest

from app import sqs_ingestion


class _S3:
    def __init__(self, metadata: dict[str, str]) -> None:
        self.metadata = metadata
        self.calls: list[dict] = []

    def head_object(self, **kwargs):
        self.calls.append(kwargs)
        return {"Metadata": self.metadata}


class _Sqs:
    def __init__(self) -> None:
        self.deleted: list[dict] = []

    def delete_message(self, **kwargs) -> None:
        self.deleted.append(kwargs)


class _ClickHouse:
    pass


def _settings():
    return SimpleNamespace(
        s3_bucket="images-bucket",
        input_sqs_queue_url="https://sqs.example/input",
    )


def _metadata() -> dict[str, str]:
    return {
        "event-id": "50a9553b-9fb8-4fd6-bf3f-afaa620cf6e7",
        "device-id": "JIRI-CAM-01",
        "captured-at": "2026-08-03T12:30:00+09:00",
        "detection-confidence": "0.93",
        "latitude": "37.5665",
        "longitude": "126.9780",
        "temperature-c": "23.5",
        "humidity-percent": "61.2",
    }


def _record():
    key = "events/2026/08/03/JIRI-CAM-01/a photo.jpg"
    return {
        "eventName": "ObjectCreated:Put",
        "s3": {
            "bucket": {"name": "images-bucket"},
            "object": {"key": quote_plus(key)},
        },
    }


def test_observation_from_s3_metadata() -> None:
    s3 = _S3(_metadata())

    observation = sqs_ingestion.observation_from_record(
        _record(), s3_client=s3, settings=_settings()
    )

    assert observation.event_id == uuid.UUID(_metadata()["event-id"])
    assert observation.device_id == "JIRI-CAM-01"
    assert observation.track_id >= 0
    assert observation.frame_count == 1
    assert observation.representative_images[0].s3_key.endswith("a photo.jpg")
    assert observation.representative_images[0].quality_score == 1.0
    assert observation.gps.latitude == 37.5665
    assert s3.calls == [
        {
            "Bucket": "images-bucket",
            "Key": "events/2026/08/03/JIRI-CAM-01/a photo.jpg",
        }
    ]


def test_non_uuid_event_id_is_stable() -> None:
    metadata = _metadata()
    metadata["event-id"] = "test-event-123"
    s3 = _S3(metadata)

    first = sqs_ingestion.observation_from_record(
        _record(), s3_client=s3, settings=_settings()
    )
    second = sqs_ingestion.observation_from_record(
        _record(), s3_client=s3, settings=_settings()
    )

    assert first.event_id == second.event_id


def test_process_message_ingests_then_deletes(monkeypatch) -> None:
    sqs = _Sqs()
    s3 = _S3(_metadata())
    accepted = []

    def fake_ingest(*, clickhouse, payload):
        accepted.append(payload)
        return SimpleNamespace(
            event_id=payload.event_id,
            duplicate=False,
            analysis_status="PENDING",
        )

    monkeypatch.setattr(sqs_ingestion, "ingest_observation", fake_ingest)
    message = {
        "MessageId": "message-1",
        "ReceiptHandle": "receipt-1",
        "Body": json.dumps({"Records": [_record()]}),
    }

    count = sqs_ingestion.process_message(
        message,
        clickhouse=_ClickHouse(),
        sqs_client=sqs,
        s3_client=s3,
        settings=_settings(),
    )

    assert count == 1
    assert len(accepted) == 1
    assert sqs.deleted == [
        {"QueueUrl": "https://sqs.example/input", "ReceiptHandle": "receipt-1"}
    ]


def test_process_message_does_not_delete_on_ingestion_failure(monkeypatch) -> None:
    sqs = _Sqs()
    s3 = _S3(_metadata())

    def fail_ingest(*, clickhouse, payload):
        raise RuntimeError("ClickHouse unavailable")

    monkeypatch.setattr(sqs_ingestion, "ingest_observation", fail_ingest)
    message = {
        "MessageId": "message-1",
        "ReceiptHandle": "receipt-1",
        "Body": json.dumps({"Records": [_record()]}),
    }

    with pytest.raises(RuntimeError, match="ClickHouse unavailable"):
        sqs_ingestion.process_message(
            message,
            clickhouse=_ClickHouse(),
            sqs_client=sqs,
            s3_client=s3,
            settings=_settings(),
        )

    assert sqs.deleted == []


def test_s3_test_event_is_deleted_without_ingestion() -> None:
    sqs = _Sqs()
    message = {
        "MessageId": "test-event",
        "ReceiptHandle": "receipt-test",
        "Body": json.dumps({"Service": "Amazon S3", "Event": "s3:TestEvent"}),
    }

    count = sqs_ingestion.process_message(
        message,
        clickhouse=_ClickHouse(),
        sqs_client=sqs,
        s3_client=_S3(_metadata()),
        settings=_settings(),
    )

    assert count == 0
    assert sqs.deleted == [
        {"QueueUrl": "https://sqs.example/input", "ReceiptHandle": "receipt-test"}
    ]
