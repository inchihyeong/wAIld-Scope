"""Consume S3 ObjectCreated notifications from SQS and enqueue Core AI jobs.

The image collector stores the image in S3 and adds observation fields as S3
user metadata. This consumer converts that object notification into the same
``ObservationInput`` used by the existing HTTP ingestion endpoint. The rest of
the pipeline (ClickHouse job queue -> Core Worker -> GPU -> detection sink) is
unchanged.
"""

import json
import logging
import time
import uuid
from datetime import datetime
from pathlib import PurePosixPath
from typing import Any
from urllib.parse import unquote_plus

import boto3
from pydantic import ValidationError

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings
from app.ingestion import ingest_observation
from app.schemas import EnvironmentReading, Gps, ObservationInput, RepresentativeImage

logger = logging.getLogger(__name__)


class SqsIngestionError(ValueError):
    """The queue message cannot be converted into a valid observation."""


def _required(metadata: dict[str, str], name: str) -> str:
    value = metadata.get(name)
    if value is None or not value.strip():
        raise SqsIngestionError(f"S3 object metadata {name!r} is required")
    return value.strip()


def _optional_float(metadata: dict[str, str], name: str) -> float | None:
    value = metadata.get(name)
    if value is None or not value.strip():
        return None
    try:
        return float(value)
    except ValueError as error:
        raise SqsIngestionError(f"S3 object metadata {name!r} must be a number") from error


def _required_float(metadata: dict[str, str], name: str) -> float:
    value = _required(metadata, name)
    try:
        return float(value)
    except ValueError as error:
        raise SqsIngestionError(f"S3 object metadata {name!r} must be a number") from error


def _parse_timestamp(value: str) -> datetime:
    normalized = value.strip()
    if normalized.endswith("Z"):
        normalized = f"{normalized[:-1]}+00:00"
    try:
        timestamp = datetime.fromisoformat(normalized)
    except ValueError as error:
        raise SqsIngestionError("captured-at must be a valid ISO 8601 timestamp") from error
    if timestamp.tzinfo is None or timestamp.utcoffset() is None:
        raise SqsIngestionError("captured-at must include an ISO 8601 timezone offset")
    return timestamp


def _event_uuid(raw_event_id: str) -> uuid.UUID:
    """Keep UUID event IDs and deterministically map legacy text IDs to UUIDs."""
    try:
        return uuid.UUID(raw_event_id)
    except ValueError:
        return uuid.uuid5(uuid.NAMESPACE_URL, f"waildscope:event:{raw_event_id}")


def _track_id(metadata: dict[str, str], event_id: uuid.UUID) -> int:
    raw = metadata.get("track-id")
    if raw is None or not raw.strip():
        # The current collector sends one representative image per event and has
        # no track ID. Use a stable non-negative Int64 instead of collapsing all
        # observations to track 0.
        return event_id.int & ((1 << 63) - 1)
    try:
        value = int(raw)
    except ValueError as error:
        raise SqsIngestionError("S3 object metadata 'track-id' must be an integer") from error
    if value < 0:
        raise SqsIngestionError("S3 object metadata 'track-id' must be non-negative")
    return value


def _quality_score(metadata: dict[str, str]) -> float:
    value = _optional_float(metadata, "quality-score")
    return 1.0 if value is None else value


def unwrap_message_body(body: str) -> dict[str, Any]:
    """Decode a direct S3 event or an SNS-wrapped S3 event."""
    try:
        payload = json.loads(body)
    except json.JSONDecodeError as error:
        raise SqsIngestionError("SQS message body is not valid JSON") from error
    if not isinstance(payload, dict):
        raise SqsIngestionError("SQS message body must be a JSON object")

    wrapped = payload.get("Message")
    if isinstance(wrapped, str):
        try:
            payload = json.loads(wrapped)
        except json.JSONDecodeError as error:
            raise SqsIngestionError("SNS Message is not valid JSON") from error
        if not isinstance(payload, dict):
            raise SqsIngestionError("SNS Message must contain a JSON object")
    return payload


def is_s3_test_event(payload: dict[str, Any]) -> bool:
    return payload.get("Event") == "s3:TestEvent"


def records_from_payload(payload: dict[str, Any]) -> list[dict[str, Any]]:
    records = payload.get("Records")
    if not isinstance(records, list) or not records:
        raise SqsIngestionError("SQS message does not contain any S3 Records")
    invalid = [record for record in records if not isinstance(record, dict)]
    if invalid:
        raise SqsIngestionError("every S3 record must be a JSON object")
    return records


def observation_from_record(
    record: dict[str, Any],
    *,
    s3_client,
    settings: Settings,
) -> ObservationInput:
    try:
        bucket = str(record["s3"]["bucket"]["name"])
        key = unquote_plus(str(record["s3"]["object"]["key"]))
    except (KeyError, TypeError) as error:
        raise SqsIngestionError("S3 record is missing bucket name or object key") from error

    if record.get("eventName") and not str(record["eventName"]).startswith("ObjectCreated:"):
        raise SqsIngestionError(f"unsupported S3 eventName: {record['eventName']}")
    if bucket != settings.s3_bucket:
        raise SqsIngestionError(
            f"S3 event bucket {bucket!r} does not match configured S3_BUCKET "
            f"{settings.s3_bucket!r}"
        )

    response = s3_client.head_object(Bucket=bucket, Key=key)
    metadata = {
        str(name).strip().lower(): str(value).strip()
        for name, value in (response.get("Metadata") or {}).items()
    }

    raw_event_id = _required(metadata, "event-id")
    event_id = _event_uuid(raw_event_id)
    captured_at = _parse_timestamp(_required(metadata, "captured-at"))
    detection_confidence = _required_float(metadata, "detection-confidence")

    try:
        return ObservationInput(
            event_id=event_id,
            device_id=_required(metadata, "device-id"),
            track_id=_track_id(metadata, event_id),
            species_candidate=metadata.get("species-candidate") or None,
            species_confidence=_optional_float(metadata, "species-confidence"),
            edge_taxonomy_version=metadata.get("edge-taxonomy-version") or None,
            first_seen_at=captured_at,
            last_seen_at=captured_at,
            duration_ms=0,
            frame_count=1,
            valid_frame_count=1,
            gps=Gps(
                latitude=_required_float(metadata, "latitude"),
                longitude=_required_float(metadata, "longitude"),
            ),
            environment=EnvironmentReading(
                temperature_c=_optional_float(metadata, "temperature-c"),
                humidity_percent=_optional_float(metadata, "humidity-percent"),
            ),
            representative_images=[
                RepresentativeImage(
                    s3_key=key,
                    file_name=PurePosixPath(key).name,
                    captured_at=captured_at,
                    detection_confidence=detection_confidence,
                    quality_score=_quality_score(metadata),
                )
            ],
            processing_status="READY_FOR_CORE_AI",
        )
    except ValidationError as error:
        raise SqsIngestionError(f"S3 metadata failed observation validation: {error}") from error


def process_message(
    message: dict[str, Any],
    *,
    clickhouse: ClickHouseWriter,
    sqs_client,
    s3_client,
    settings: Settings,
) -> int:
    """Durably register every record, then delete the SQS message.

    If any record fails, the message is intentionally not deleted. SQS will
    redeliver it after the visibility timeout and the queue redrive policy can
    eventually move it to the DLQ. Previously registered records are safe to
    replay because ingestion is idempotent by event ID.
    """
    body = message.get("Body")
    receipt_handle = message.get("ReceiptHandle")
    if not isinstance(body, str) or not isinstance(receipt_handle, str):
        raise SqsIngestionError("SQS message is missing Body or ReceiptHandle")

    payload = unwrap_message_body(body)
    if is_s3_test_event(payload):
        sqs_client.delete_message(
            QueueUrl=settings.input_sqs_queue_url,
            ReceiptHandle=receipt_handle,
        )
        logger.info("deleted S3 test event message %s", message.get("MessageId"))
        return 0

    accepted = 0
    for record in records_from_payload(payload):
        observation = observation_from_record(record, s3_client=s3_client, settings=settings)
        result = ingest_observation(clickhouse=clickhouse, payload=observation)
        accepted += 1
        logger.info(
            "SQS observation accepted: event_id=%s duplicate=%s status=%s key=%s",
            result.event_id,
            result.duplicate,
            result.analysis_status,
            observation.representative_images[0].s3_key,
        )

    sqs_client.delete_message(
        QueueUrl=settings.input_sqs_queue_url,
        ReceiptHandle=receipt_handle,
    )
    return accepted


def run_forever() -> None:
    settings = get_settings()
    if not settings.input_sqs_queue_url:
        raise RuntimeError("INPUT_SQS_QUEUE_URL is required for app.sqs_ingestion")

    clickhouse = ClickHouseWriter()
    sqs_client = boto3.client("sqs", region_name=settings.aws_region)
    s3_client = boto3.client("s3", region_name=settings.aws_region)

    logger.info(
        "starting SQS ingestion: queue=%s batch=%d wait=%ds bucket=%s",
        settings.input_sqs_queue_url,
        settings.input_sqs_batch_size,
        settings.input_sqs_wait_time_seconds,
        settings.s3_bucket,
    )
    while True:
        try:
            response = sqs_client.receive_message(
                QueueUrl=settings.input_sqs_queue_url,
                MaxNumberOfMessages=settings.input_sqs_batch_size,
                WaitTimeSeconds=settings.input_sqs_wait_time_seconds,
                MessageSystemAttributeNames=["ApproximateReceiveCount"],
            )
            messages = response.get("Messages") or []
            for message in messages:
                try:
                    process_message(
                        message,
                        clickhouse=clickhouse,
                        sqs_client=sqs_client,
                        s3_client=s3_client,
                        settings=settings,
                    )
                except Exception:
                    logger.exception(
                        "SQS ingestion failed; message left for retry: "
                        "message_id=%s receive_count=%s",
                        message.get("MessageId"),
                        (message.get("Attributes") or {}).get("ApproximateReceiveCount"),
                    )
        except Exception:
            logger.exception(
                "SQS receive failed; retrying in %.1f seconds",
                settings.input_sqs_error_backoff_seconds,
            )
            time.sleep(settings.input_sqs_error_backoff_seconds)


if __name__ == "__main__":
    logging.basicConfig(level=get_settings().log_level)
    run_forever()
