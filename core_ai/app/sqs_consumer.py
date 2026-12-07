"""Consume the inbound SQS queues into the idempotent ingestion paths.

Two queues feed Core AI:

- IMAGE_ANALYSIS_QUEUE_URL delivers S3 ObjectCreated notifications for images
  the edge uploaded through the image collector. The object's S3 metadata
  (event-id, device-id, captured-at, GPS, sensors - see
  image_collector/internal/app/server.go) becomes an ObservationInput, ingested
  through the same path as POST /v1/observations.
- TELEMETRY_QUEUE_URL delivers robot telemetry. A message body is exactly the
  POST /v1/robot-telemetry batch JSON, so both transports share one contract.

Delivery is at-least-once, and both ingestion paths are idempotent
(deterministic event_id / telemetry_id), so redelivery is always safe. A
message is deleted only after every record in it was durably accepted - except
poison messages (malformed JSON, contract violations), which are logged with
their full body and then deleted: redelivery cannot fix them, and left in
place they would recirculate until queue retention expires.
"""

import json
import logging
import os
import re
import threading
import time
import uuid
from collections.abc import Callable, Mapping
from datetime import datetime
from pathlib import PurePosixPath
from typing import Any
from urllib.parse import unquote_plus

from botocore.exceptions import ClientError
from pydantic import ValidationError

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings
from app.ingestion import ingest_observation
from app.schemas import (
    EnvironmentReading,
    Gps,
    ObservationInput,
    RepresentativeImage,
    RobotTelemetryBatchInput,
)
from app.telemetry import TelemetryConflictError, ingest_robot_telemetry

logger = logging.getLogger(__name__)

# Queue-side errors a retry cannot fix; the process dies loudly instead of
# spinning, and the container restart policy surfaces the misconfiguration.
FATAL_SQS_ERROR_CODES = {
    "AccessDenied",
    "AccessDeniedException",
    "InvalidAddress",
    "AWS.SimpleQueueService.NonExistentQueue",
}
MISSING_OBJECT_ERROR_CODES = {"404", "NoSuchKey", "NotFound"}

_FRACTIONAL_SECONDS = re.compile(r"\.(\d+)")


class PermanentMessageError(ValueError):
    """The message can never be accepted; it is logged in full and deleted."""


# S3 object metadata naming the edge track an image belongs to. Its presence means
# the image is one frame of a track whose observation is published as a whole, so
# this path must not also synthesise a single-image observation for it.
TRACK_METADATA_KEYS = ("track-id", "trackId")


def _parse_timestamp(value: str) -> datetime:
    """RFC 3339 with any fractional precision.

    Go's RFC3339Nano emits nine fractional digits and fromisoformat accepts at
    most six, so the fraction is truncated (a sub-microsecond loss).
    """
    text = value.strip().replace("Z", "+00:00").replace("z", "+00:00")
    match = _FRACTIONAL_SECONDS.search(text)
    if match and len(match.group(1)) > 6:
        start, end = match.span(1)
        text = text[:start] + match.group(1)[:6] + text[end:]
    return datetime.fromisoformat(text)


def _normalized_metadata(metadata: Mapping[str, str]) -> dict[str, str]:
    """S3 lowercases user metadata keys; strip separators so both spellings match."""
    return {
        key.lower().replace("_", "").replace("-", ""): value for key, value in metadata.items()
    }


def _pick(metadata: Mapping[str, str], *names: str) -> str | None:
    for name in names:
        value = metadata.get(name.lower().replace("_", "").replace("-", ""))
        if value not in (None, ""):
            return value
    return None


def _required_float(metadata: Mapping[str, str], *names: str) -> float:
    raw = _pick(metadata, *names)
    if raw is None:
        raise PermanentMessageError(f"object metadata is missing required field {names[0]!r}")
    try:
        return float(raw)
    except ValueError as error:
        raise PermanentMessageError(
            f"metadata field {names[0]!r} is not a number: {raw!r}"
        ) from error


def _optional_float(metadata: Mapping[str, str], *names: str) -> float | None:
    """A failed sensor must not drop the observation: unusable values become null."""
    raw = _pick(metadata, *names)
    if raw is None:
        return None
    try:
        return float(raw)
    except ValueError:
        logger.warning("ignoring non-numeric metadata field %r: %r", names[0], raw)
        return None


def _device_id_from_key(object_key: str) -> str | None:
    """Collector keys look like events/YYYY/MM/DD/{deviceId}/{filename}."""
    parts = PurePosixPath(object_key).parts
    if len(parts) >= 6 and parts[0] == "events":
        return parts[4]
    return None


def build_observation_input(
    *, bucket: str, object_key: str, metadata: Mapping[str, str]
) -> ObservationInput:
    """Map one uploaded object's S3 metadata to the observation contract.

    For a standalone snapshot only. A frame belonging to an edge track is filtered
    out before this by TRACK_METADATA_KEYS, because a track's observation carries
    every one of its frames and is published as a whole.
    """
    meta = _normalized_metadata(metadata)

    captured_raw = _pick(meta, "captured-at", "capturedAt")
    if captured_raw is None:
        raise PermanentMessageError("object metadata is missing required field 'captured-at'")
    try:
        captured_at = _parse_timestamp(captured_raw)
    except ValueError as error:
        raise PermanentMessageError(f"captured-at is not RFC 3339: {captured_raw!r}") from error

    event_raw = _pick(meta, "event-id", "eventId")
    event_id: uuid.UUID | None = None
    if event_raw is not None:
        try:
            event_id = uuid.UUID(event_raw)
        except ValueError:
            event_id = None
    if event_id is None:
        # Collector event ids are free-form strings ("test-event-1785..."), so
        # derive a stable UUID from the object address: a redelivered S3 event
        # always maps back to the same observation.
        event_id = uuid.uuid5(uuid.NAMESPACE_URL, f"s3://{bucket}/{object_key}")

    device_id = _pick(meta, "device-id", "deviceId") or _device_id_from_key(object_key)
    if device_id is None:
        raise PermanentMessageError(
            f"neither metadata nor key {object_key!r} carries a device id"
        )

    try:
        return ObservationInput(
            event_id=event_id,
            device_id=device_id,
            # The S3 path carries single snapshots, not edge tracks; encounter
            # grouping downstream works from device + time instead.
            track_id=0,
            first_seen_at=captured_at,
            last_seen_at=captured_at,
            duration_ms=0,
            frame_count=1,
            valid_frame_count=1,
            gps=Gps(
                latitude=_required_float(meta, "latitude", "lat"),
                longitude=_required_float(meta, "longitude", "lng", "lon"),
            ),
            environment=EnvironmentReading(
                temperature_c=_optional_float(meta, "temperature-c", "temperature"),
                humidity_percent=_optional_float(meta, "humidity-percent", "humidity"),
            ),
            representative_images=[
                RepresentativeImage(
                    s3_key=object_key,
                    file_name=PurePosixPath(object_key).name,
                    captured_at=captured_at,
                    detection_confidence=_required_float(
                        meta, "detection-confidence", "detectionConfidence"
                    ),
                    # The S3 upload path carries no edge quality score. 1.0
                    # disables the quality floors rather than fabricating a
                    # gate value; an explicit quality-score metadata field wins.
                    quality_score=_optional_float(meta, "quality-score", "qualityScore") or 1.0,
                )
            ],
            processing_status="READY_FOR_CORE_AI",
        )
    except ValidationError as error:
        raise PermanentMessageError(
            f"s3://{bucket}/{object_key} cannot satisfy the observation contract: {error}"
        ) from error


def handle_image_analysis_message(
    body: str, *, clickhouse: ClickHouseWriter, s3_client: Any
) -> dict[str, int]:
    """Ingest every ObjectCreated record in one S3 notification message."""
    try:
        payload = json.loads(body)
    except json.JSONDecodeError as error:
        raise PermanentMessageError(f"message body is not JSON: {error}") from error
    if not isinstance(payload, dict):
        raise PermanentMessageError("message body is not a JSON object")
    if payload.get("Event") == "s3:TestEvent":
        # S3 sends one when the bucket notification is first configured.
        return {"ingested": 0, "skipped": 1}

    records = payload.get("Records")
    if not isinstance(records, list) or not records:
        raise PermanentMessageError("message body has no Records array")

    ingested = 0
    skipped = 0
    for record in records:
        if not str(record.get("eventName", "")).startswith("ObjectCreated"):
            skipped += 1
            continue
        try:
            bucket = record["s3"]["bucket"]["name"]
            object_key = unquote_plus(record["s3"]["object"]["key"])
        except (KeyError, TypeError) as error:
            raise PermanentMessageError(f"malformed S3 record: {error!r}") from error

        try:
            head = s3_client.head_object(Bucket=bucket, Key=object_key)
        except ClientError as error:
            code = error.response.get("Error", {}).get("Code", "")
            if code in MISSING_OBJECT_ERROR_CODES:
                # Deleted between notification and consumption; nothing to ingest.
                logger.warning("s3://%s/%s no longer exists; skipped", bucket, object_key)
                skipped += 1
                continue
            raise  # transient: the message stays visible and is redelivered

        metadata = head.get("Metadata") or {}
        track_id = _pick(_normalized_metadata(metadata), *TRACK_METADATA_KEYS)
        if track_id is not None:
            # One frame of an edge track. The observation for the whole track is
            # published as a single POST /v1/observations carrying every frame
            # (엣지-수집-이벤트-명세서 3장), so synthesising one here would turn a
            # five-frame track into five one-frame observations - and, because
            # ingestion is first-write-wins and these notifications arrive before
            # the upload batch finishes, the degraded version would win.
            logger.info(
                "s3://%s/%s belongs to track %s; its observation is published "
                "separately, so no snapshot observation is created",
                bucket,
                object_key,
                track_id,
            )
            skipped += 1
            continue

        observation = build_observation_input(
            bucket=bucket, object_key=object_key, metadata=metadata
        )
        response = ingest_observation(clickhouse=clickhouse, payload=observation)
        ingested += 1
        logger.info(
            "observation %s ingested from s3://%s/%s (duplicate=%s)",
            response.event_id,
            bucket,
            object_key,
            response.duplicate,
        )
    return {"ingested": ingested, "skipped": skipped}


def handle_telemetry_message(body: str, *, clickhouse: ClickHouseWriter) -> dict[str, int]:
    """Ingest one robot-telemetry batch message."""
    try:
        payload = RobotTelemetryBatchInput.model_validate_json(body)
    except ValidationError as error:
        raise PermanentMessageError(f"telemetry batch failed validation: {error}") from error
    try:
        response = ingest_robot_telemetry(clickhouse, payload)
    except TelemetryConflictError as error:
        # The producer reused a telemetry_id with different content; resending
        # the identical message can only conflict again.
        raise PermanentMessageError(str(error)) from error
    logger.info(
        "telemetry batch %s: accepted=%d duplicates=%d",
        response.batch_id,
        response.accepted_count,
        response.duplicate_count,
    )
    return {"accepted": response.accepted_count, "duplicates": response.duplicate_count}


def poll_queue_once(
    *,
    sqs_client: Any,
    queue_url: str,
    handler: Callable[[str], dict],
    settings: Settings,
) -> dict[str, int]:
    """Receive one batch and run the handler per message.

    A message is deleted after the handler succeeds, or after a
    PermanentMessageError (logged with the full body - that log line is the
    only audit trail a dropped poison message leaves). Any other exception
    propagates with the message left visible, so SQS redelivers it.
    """
    response = sqs_client.receive_message(
        QueueUrl=queue_url,
        MaxNumberOfMessages=settings.sqs_consumer_max_messages,
        WaitTimeSeconds=settings.sqs_consumer_wait_seconds,
        VisibilityTimeout=settings.sqs_consumer_visibility_timeout_seconds,
    )
    messages = response.get("Messages") or []
    processed = 0
    poisoned = 0
    for message in messages:
        try:
            handler(message.get("Body") or "")
        except PermanentMessageError as error:
            logger.error(
                "dropping poison message %s: %s; body=%r",
                message.get("MessageId"),
                error,
                message.get("Body"),
            )
            poisoned += 1
        else:
            processed += 1
        sqs_client.delete_message(QueueUrl=queue_url, ReceiptHandle=message["ReceiptHandle"])
    return {"received": len(messages), "processed": processed, "poisoned": poisoned}


def consume_forever(
    *,
    queue_name: str,
    queue_url: str,
    handler: Callable[[str], dict],
    settings: Settings,
    sqs_client: Any,
) -> None:
    backoff_seconds = 1.0
    while True:
        try:
            summary = poll_queue_once(
                sqs_client=sqs_client, queue_url=queue_url, handler=handler, settings=settings
            )
            if summary["received"]:
                logger.info("%s: %s", queue_name, summary)
            backoff_seconds = 1.0
        except ClientError as error:
            if error.response.get("Error", {}).get("Code", "") in FATAL_SQS_ERROR_CODES:
                raise
            logger.warning("%s: %s; retrying in %.0fs", queue_name, error, backoff_seconds)
            time.sleep(backoff_seconds)
            backoff_seconds = min(backoff_seconds * 2, 300)
        except Exception as error:  # noqa: BLE001 - survive ClickHouse/network outages
            logger.warning("%s: %s; retrying in %.0fs", queue_name, error, backoff_seconds)
            time.sleep(backoff_seconds)
            backoff_seconds = min(backoff_seconds * 2, 300)


def _run_image_analysis_consumer(settings: Settings) -> None:
    import boto3

    # One ClickHouse connection per thread: clickhouse-connect clients are not
    # safe to share across concurrent queries.
    clickhouse = ClickHouseWriter()
    s3_client = boto3.client("s3", region_name=settings.aws_region)
    sqs_client = boto3.client("sqs", region_name=settings.aws_region)

    def handler(body: str) -> dict:
        return handle_image_analysis_message(body, clickhouse=clickhouse, s3_client=s3_client)

    assert settings.image_analysis_queue_url is not None
    consume_forever(
        queue_name="image-analysis",
        queue_url=settings.image_analysis_queue_url,
        handler=handler,
        settings=settings,
        sqs_client=sqs_client,
    )


def _run_telemetry_consumer(settings: Settings) -> None:
    import boto3

    clickhouse = ClickHouseWriter()
    sqs_client = boto3.client("sqs", region_name=settings.aws_region)

    def handler(body: str) -> dict:
        return handle_telemetry_message(body, clickhouse=clickhouse)

    assert settings.telemetry_queue_url is not None
    consume_forever(
        queue_name="robot-telemetry",
        queue_url=settings.telemetry_queue_url,
        handler=handler,
        settings=settings,
        sqs_client=sqs_client,
    )


def _thread_main(target: Callable[[Settings], None], settings: Settings) -> None:
    try:
        target(settings)
    except BaseException:
        # Fail the whole process: a half-dead consumer that looks healthy to
        # Docker would silently stop draining one of the queues.
        logger.exception("consumer thread died; exiting for container restart")
        os._exit(1)


def main() -> None:
    settings = get_settings()
    logging.basicConfig(level=settings.log_level)
    if not settings.sqs_consumer_enabled:
        logger.info("SQS_CONSUMER_ENABLED is false; consumer is idle")
        while True:
            time.sleep(60)

    targets: list[tuple[str, Callable[[Settings], None]]] = []
    if settings.image_analysis_queue_url:
        targets.append(("image-analysis", _run_image_analysis_consumer))
    if settings.telemetry_queue_url:
        targets.append(("robot-telemetry", _run_telemetry_consumer))
    if not targets:
        raise SystemExit(
            "SQS_CONSUMER_ENABLED is true but neither IMAGE_ANALYSIS_QUEUE_URL "
            "nor TELEMETRY_QUEUE_URL is configured"
        )

    threads = [
        threading.Thread(target=_thread_main, args=(target, settings), name=name)
        for name, target in targets
    ]
    for thread in threads:
        thread.start()
    logger.info("consuming: %s", ", ".join(name for name, _ in targets))
    for thread in threads:
        thread.join()


if __name__ == "__main__":
    main()
