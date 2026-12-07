import uuid

from app.clickhouse import ClickHouseWriter
from app.schemas import IngestResponse, ObservationInput


def deterministic_event_id(payload: ObservationInput) -> uuid.UUID:
    identity = f"{payload.device_id}:{payload.track_id}:{payload.first_seen_at.isoformat()}"
    return uuid.uuid5(uuid.NAMESPACE_URL, identity)


def ingest_observation(
    *, clickhouse: ClickHouseWriter, payload: ObservationInput
) -> IngestResponse:
    """Durably accept an event using ClickHouse only.

    Bronze retains every delivery attempt for audit. The append-only job-event
    table is the idempotent operational state: a retry of the same ``event_id``
    never creates a second pending job.
    """
    event_id = payload.event_id or deterministic_event_id(payload)
    duplicate = clickhouse.has_bronze_event(event_id)
    if not duplicate:
        clickhouse.write_bronze_event(event_id, payload)

    job = clickhouse.ensure_job_enqueued(event_id)
    return IngestResponse(
        event_id=event_id,
        analysis_status=str(job["status"]),
        duplicate=duplicate,
    )
