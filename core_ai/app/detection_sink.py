"""Push per-event detection results to Spring.

Implements path (1) of docs/CORE_AI_SYNC.md v0.9. The primary transport is the
SQS queue: one flat camelCase JSON per message, so the queue can judge
redelivery and DLQ per event. POST /internal/v1/detections stays available as
the manual-backfill fallback (DETECTION_SINK_TRANSPORT=rest).

The loop reads Silver rows past a durable cursor, so anything unsent is caught
up automatically on the next successful batch, and at-least-once delivery is
safe because Spring upserts on eventId.
"""

import json
import logging
import time
from datetime import UTC, datetime
from typing import Any

import httpx

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings

logger = logging.getLogger(__name__)

DETECTIONS_PATH = "/internal/v1/detections"
SYNC_NAME = "spring_detections"
# SendMessageBatch accepts at most ten entries per call; each entry is still
# one independent queue message, so the one-event-per-message contract holds.
SQS_BATCH_LIMIT = 10
# Silver rows written before encounter grouping existed carry this default.
ZERO_UUID = "00000000-0000-0000-0000-000000000000"
# Only these statuses mean "this is individual X, and we have seen it before".
# Every other status still carries an animal_id, but that id is derived from the
# encounter, so it is a visit under another name: sending it would make the
# backend's individual count equal to the visit count. The visit already travels
# as encounterId, so nothing is lost by withholding it.
CONFIRMED_IDENTITY_STATUSES = frozenset({"MATCHED", "NEW"})
# Queue-side errors that a retry cannot fix.
FATAL_SQS_ERROR_CODES = {
    "AccessDenied",
    "AccessDeniedException",
    "InvalidAddress",
    "AWS.SimpleQueueService.NonExistentQueue",
}


class DetectionSinkError(RuntimeError):
    """Raised on contract-level failures that a retry cannot fix."""


class DetectionSinkRetryableError(RuntimeError):
    """Raised on transient failures; the loop retries the same cursor."""


def _as_utc(value: datetime) -> datetime:
    return value.replace(tzinfo=UTC) if value.tzinfo is None else value.astimezone(UTC)


def _select_representative_image(images: list[dict]) -> dict | None:
    """The contract sends exactly one image: the highest quality_score wins."""
    usable = [image for image in images if image.get("s3_key")]
    if not usable:
        return None
    return max(usable, key=lambda image: image.get("quality_score") or 0.0)


def is_not_an_animal(row: dict[str, Any]) -> bool:
    """Whether the classifier put this detection on a non-animal label.

    The backend's whole aggregation rests on "one event is one animal observation"
    (CORE_AI_SYNC.md 2.1), and its statistics filter only on verification_status, not
    on analysis_status. So a rock forwarded as an observation counts as wildlife until
    a human deletes it - which is not something anyone can do during a live demo.

    Reading NOT_AN_ANIMAL alone leaks, because the reason does not survive the encounter
    stage. A gate-rejected frame becomes unknown_animal + NOT_AN_ANIMAL per event, but
    aggregate_encounter_species drops every unknown_animal vote on its first line, and an
    encounter left with no votes returns LOW_IMAGE_QUALITY instead (reid.py). When an
    encounter holds nothing but gate rejections the original reason is gone. Measured
    2026-08-06: an ivy photo reached the dashboard as "unknown_animal, 0% confidence" and
    NOT_AN_ANIMAL appeared zero times that day.

    So an unknown_animal at exactly zero confidence is withheld too. That pair means no
    label was decided at all, which leaves nothing to send. It also withholds a genuinely
    unreadable frame - the case the paragraph below argues for keeping - but such a row
    carries no species either, so nothing a reviewer could act on is lost.

    LOW_IMAGE_QUALITY is otherwise NOT covered here. An unreadable frame is still a real
    animal the edge detector saw; unknown_animal is a value the backend and the daily
    report already treat as a data-quality signal, so dropping it would hide a genuine
    observation.

    This is a stopgap. The fix belongs in aggregate_encounter_species, which has to tell
    "every vote was a non-animal" apart from "no frame was usable" and keep the reason.
    That needs a reason field on SpeciesVote, plus both construction sites and the query
    that feeds them.
    """
    if row.get("failure_reason") == "NOT_AN_ANIMAL":
        return True
    return (
        row.get("species") == "unknown_animal"
        and float(row.get("species_confidence") or 0.0) == 0.0
    )


def build_detection_event(
    *,
    row: dict[str, Any],
) -> dict[str, Any] | None:
    """Map one Silver row + its Bronze payload to a contract event.

    Returns None when the row cannot satisfy the contract's required fields
    (no species, no GPS, no image); the caller logs and skips it.
    """
    if not row["species"]:
        return None
    payload = json.loads(row["payload"]) if row["payload"] else {}
    gps = payload.get("gps") or {}
    if gps.get("latitude") is None or gps.get("longitude") is None:
        return None
    image = _select_representative_image(payload.get("representative_images") or [])
    if image is None:
        return None

    environment = payload.get("environment") or {}
    event: dict[str, Any] = {
        "eventId": row["event_id"],
        "deviceId": row["device_id"],
        "species": row["species"],
        "confidence": round(float(row["species_confidence"]), 4),
        "analysisStatus": row["analysis_status"],
        "detectionConfidence": image.get("detection_confidence"),
        "lat": gps["latitude"],
        "lng": gps["longitude"],
        # The contract wants these keys present even when the sensor failed.
        "temperature": environment.get("temperature_c"),
        "humidity": environment.get("humidity_percent"),
        # The S3 object key, not a URL: the bucket blocks public reads, so Java
        # signs a presigned URL at query time after checking team access.
        "imageKey": image["s3_key"],
        "imageWidth": image.get("frame_width_px"),
        "imageHeight": image.get("frame_height_px"),
        "detectedAt": payload.get("first_seen_at"),
        "durationMs": payload.get("duration_ms"),
        "analyzedAt": _as_utc(row["completed_at"]).isoformat(),
        "ingestedAt": _as_utc(row["received_at"]).isoformat(),
    }
    if row["identity_status"]:
        event["identityStatus"] = row["identity_status"]
    # The visit this observation belongs to. Unlike animalId this is always
    # available once analysis ran - it comes from time and bbox continuity, not
    # from the embedding gallery - so it stays useful for the species and the
    # frames that re-ID cannot resolve.
    if row.get("encounter_id") and row["encounter_id"] != ZERO_UUID:
        event["encounterId"] = row["encounter_id"]
    # The caller has already resolved merges, so this is the canonical identity.
    if row["identity_status"] in CONFIRMED_IDENTITY_STATUSES and row.get("animal_id"):
        event["animalId"] = row["animal_id"]
    if event["detectedAt"] is None:
        return None
    return event


def fetch_pending_rows(
    clickhouse: ClickHouseWriter,
    *,
    cursor_ms: int,
    limit: int,
) -> list[dict[str, Any]]:
    """Silver rows at or past the cursor, joined with their Bronze payload.

    The cursor is inclusive: rows sharing the cursor millisecond are re-sent
    rather than risked. Spring's upsert absorbs the duplicates (contract 4.6).
    HUMAN_CORRECTION rows never go back out - corrections came from Spring,
    and the original/correction layers must not be conflated (contract 5.2).
    """
    result = clickhouse.client.query(
        """
        SELECT
            toString(analysis.event_id),
            toUnixTimestamp64Milli(analysis.written_at),
            analysis.completed_at,
            analysis.analysis_status,
            analysis.species,
            analysis.species_confidence,
            analysis.failure_reason,
            analysis.identity_status,
            analysis.animal_id,
            toString(analysis.encounter_id),
            bronze.first_received_at,
            bronze.first_device_id,
            bronze.first_payload
        FROM silver_analysis_results AS analysis
        INNER JOIN (
            -- Aliases must not reuse source column names: ClickHouse substitutes
            -- same-name aliases into later aggregates and reports
            -- ILLEGAL_AGGREGATION.
            SELECT
                event_id,
                min(received_at) AS first_received_at,
                argMin(device_id, received_at) AS first_device_id,
                argMin(payload, received_at) AS first_payload
            FROM bronze_observation_events
            GROUP BY event_id
        ) AS bronze USING (event_id)
        WHERE toUnixTimestamp64Milli(analysis.written_at) > {cursor_ms:Int64}
          AND analysis.analysis_run_id != 0
          AND analysis.write_source != 'HUMAN_CORRECTION'
        ORDER BY analysis.written_at ASC
        LIMIT {limit:Int64}
        """,
        parameters={"cursor_ms": cursor_ms, "limit": limit},
    )
    return [
        {
            "event_id": str(row[0]),
            "written_at_ms": int(row[1]),
            "completed_at": row[2],
            "analysis_status": str(row[3]),
            "species": str(row[4]),
            "species_confidence": float(row[5]),
            "failure_reason": str(row[6]),
            "identity_status": str(row[7]),
            "animal_id": str(row[8]),
            "encounter_id": str(row[9]),
            "received_at": row[10],
            "device_id": str(row[11]),
            "payload": str(row[12]),
        }
        for row in result.result_rows
    ]


def post_detections(
    events: list[dict[str, Any]],
    *,
    settings: Settings,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    if not settings.java_gold_base_url:
        raise DetectionSinkError(
            "JAVA_GOLD_BASE_URL is required when the detection sink is enabled"
        )
    headers = {"Content-Type": "application/json"}
    if settings.java_gold_api_key:
        headers["Authorization"] = f"Bearer {settings.java_gold_api_key}"
    url = f"{settings.java_gold_base_url.rstrip('/')}{DETECTIONS_PATH}"

    owns_client = client is None
    http_client = client or httpx.Client(timeout=settings.java_gold_timeout_seconds)
    try:
        response = http_client.post(url, json={"events": events}, headers=headers)
    except httpx.HTTPError as error:
        raise DetectionSinkRetryableError(f"detections POST failed: {error}") from error
    finally:
        if owns_client:
            http_client.close()

    if response.status_code in (429,) or response.status_code >= 500:
        raise DetectionSinkRetryableError(
            f"detections POST returned {response.status_code}; will retry"
        )
    if response.status_code != 200:
        # 400/401/403/413/422: retrying cannot fix a contract or key problem.
        raise DetectionSinkError(
            f"detections POST returned {response.status_code}: {response.text[:500]}"
        )
    return response.json()


def publish_detections_sqs(
    events: list[dict[str, Any]],
    *,
    settings: Settings,
    sqs_client=None,
) -> None:
    """Send each event as its own queue message (contract 4.1: no array envelope)."""
    if not settings.detection_sqs_queue_url:
        raise DetectionSinkError(
            "DETECTION_SQS_QUEUE_URL is required when the sink transport is sqs"
        )
    if sqs_client is None:
        import boto3

        sqs_client = boto3.client("sqs", region_name=settings.aws_region)

    from botocore.exceptions import BotoCoreError, ClientError

    for start in range(0, len(events), SQS_BATCH_LIMIT):
        chunk = events[start : start + SQS_BATCH_LIMIT]
        entries = [
            {
                "Id": str(index),
                "MessageBody": json.dumps(event, ensure_ascii=False),
            }
            for index, event in enumerate(chunk)
        ]
        try:
            response = sqs_client.send_message_batch(
                QueueUrl=settings.detection_sqs_queue_url, Entries=entries
            )
        except ClientError as error:
            code = error.response.get("Error", {}).get("Code", "")
            if code in FATAL_SQS_ERROR_CODES:
                raise DetectionSinkError(f"SQS SendMessageBatch failed: {code}") from error
            raise DetectionSinkRetryableError(
                f"SQS SendMessageBatch failed: {code or error}"
            ) from error
        except BotoCoreError as error:
            raise DetectionSinkRetryableError(f"SQS SendMessageBatch failed: {error}") from error

        failed = response.get("Failed") or []
        if failed:
            # Nothing is marked delivered, so the whole batch is retried from
            # the same cursor. Duplicates are safe: standard queues are
            # at-least-once anyway, and Spring upserts on eventId.
            raise DetectionSinkRetryableError(
                f"SQS rejected {len(failed)} of {len(entries)} messages; "
                f"first: {failed[0].get('Code')} {failed[0].get('Message')}"
            )


def process_once(
    *,
    clickhouse: ClickHouseWriter,
    settings: Settings | None = None,
    client: httpx.Client | None = None,
    sqs_client=None,
) -> dict[str, Any]:
    """Send one batch past the cursor. Returns a summary for logging/tests."""
    resolved = settings or get_settings()
    cursor_raw = clickhouse.get_sync_cursor(SYNC_NAME)
    cursor_ms = int(cursor_raw) if cursor_raw else 0

    rows = fetch_pending_rows(
        clickhouse, cursor_ms=cursor_ms, limit=resolved.detection_sink_batch_size
    )
    if not rows:
        return {"sent": 0, "skipped": 0, "not_animal": 0, "cursor_ms": cursor_ms}

    # A re-analysis of the same event inside one batch: only the latest row
    # needs to travel; Spring would overwrite in order anyway.
    latest_by_event: dict[str, dict[str, Any]] = {}
    for row in rows:
        latest_by_event[row["event_id"]] = row

    # Human review can merge identities after the Silver row was written, so the
    # stored animal_id is replayed through the merge map at send time. Java then
    # always receives the identity that Core AI currently considers canonical.
    sendable = [
        row
        for row in latest_by_event.values()
        if row.get("animal_id") and row["identity_status"] in CONFIRMED_IDENTITY_STATUSES
    ]
    if sendable:
        canonical_ids = clickhouse.resolve_canonical_animal_ids(
            [row["animal_id"] for row in sendable]
        )
        for row in sendable:
            row["animal_id"] = canonical_ids.get(row["animal_id"], row["animal_id"])

    events: list[dict[str, Any]] = []
    skipped = 0
    not_animal = 0
    for row in latest_by_event.values():
        # Counted and logged rather than dropped silently. Contract 7.1-1c asks for
        # this: without the count, "no detections today" cannot be told apart from a
        # broken camera. The row itself stays in ClickHouse either way.
        if is_not_an_animal(row):
            not_animal += 1
            logger.info(
                "detection %s classified as non-animal (%s); not forwarded",
                row["event_id"],
                row["species"],
            )
            continue
        event = build_detection_event(row=row)
        if event is None:
            skipped += 1
            logger.warning(
                "detection %s cannot satisfy the contract (missing species/gps/image); skipped",
                row["event_id"],
            )
            continue
        events.append(event)

    response: dict[str, Any] = {"accepted": 0, "rejected": 0}
    if events:
        if resolved.detection_sink_transport == "sqs":
            publish_detections_sqs(events, settings=resolved, sqs_client=sqs_client)
            # SQS is asynchronous: per-event verdicts surface in the backend
            # logs and the DLQ, not in this response (contract 4.5).
            response = {"accepted": len(events), "rejected": 0}
        elif resolved.detection_sink_transport == "rest":
            response = post_detections(events, settings=resolved, client=client)
            for item in response.get("results", []):
                if item.get("status") == "REJECTED":
                    logger.error(
                        "detection %s rejected by Spring: %s", item.get("eventId"), item
                    )
        else:
            raise DetectionSinkError(
                "DETECTION_SINK_TRANSPORT must be 'sqs' or 'rest', got "
                f"{resolved.detection_sink_transport!r}"
            )

    new_cursor_ms = max(row["written_at_ms"] for row in rows)
    if len(rows) >= resolved.detection_sink_batch_size and new_cursor_ms == cursor_ms:
        # A full batch stuck on one millisecond: step past it instead of looping.
        new_cursor_ms += 1
    clickhouse.set_sync_cursor(SYNC_NAME, str(new_cursor_ms))

    return {
        "sent": len(events),
        "skipped": skipped,
        # Separate from "skipped": a non-animal was correctly withheld, a skip means
        # the row could not satisfy the contract. Conflating them would hide either
        # a rising false-detection rate or a real data defect behind the other.
        "not_animal": not_animal,
        "accepted": response.get("accepted", 0),
        "rejected": response.get("rejected", 0),
        "cursor_ms": new_cursor_ms,
    }


def main() -> None:
    logging.basicConfig(level=get_settings().log_level)
    settings = get_settings()
    if not settings.detection_sink_enabled:
        logger.info("DETECTION_SINK_ENABLED is false; sink is idle")
        while True:
            time.sleep(60)

    clickhouse = ClickHouseWriter()
    backoff_seconds = 1.0
    while True:
        try:
            summary = process_once(clickhouse=clickhouse, settings=settings)
            if summary["sent"]:
                logger.info("detections sent: %s", summary)
            backoff_seconds = 1.0
            time.sleep(settings.detection_sink_poll_seconds)
        except DetectionSinkRetryableError as error:
            logger.warning("%s; retrying in %.0fs", error, backoff_seconds)
            time.sleep(backoff_seconds)
            backoff_seconds = min(backoff_seconds * 2, 300)


if __name__ == "__main__":
    main()
