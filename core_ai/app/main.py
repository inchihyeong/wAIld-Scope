import logging
import uuid

from fastapi import FastAPI, HTTPException, status

from app.clickhouse import ClickHouseWriter
from app.ingestion import ingest_observation
from app.operation_events import (
    OperationEventConflictError,
    ingest_robot_operation_events,
)
from app.schemas import (
    Candidate,
    IngestResponse,
    ObservationInput,
    ObservationResponse,
    RobotOperationEventBatchInput,
    RobotOperationEventIngestResponse,
    RobotTelemetryBatchInput,
    RobotTelemetryIngestResponse,
)
from app.telemetry import TelemetryConflictError, ingest_robot_telemetry

clickhouse = ClickHouseWriter()
logger = logging.getLogger(__name__)

app = FastAPI(title="Wildlife Core AI", version="0.1.0")


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.post("/v1/observations", response_model=IngestResponse, status_code=status.HTTP_202_ACCEPTED)
def create_observation(payload: ObservationInput) -> IngestResponse:
    try:
        return ingest_observation(clickhouse=clickhouse, payload=payload)
    except Exception as exc:
        logger.exception("Observation ingestion failed")
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Observation could not be durably accepted. Retry with the same event_id.",
        ) from exc


@app.post(
    "/v1/robot-telemetry",
    response_model=RobotTelemetryIngestResponse,
    status_code=status.HTTP_202_ACCEPTED,
)
def create_robot_telemetry(payload: RobotTelemetryBatchInput) -> RobotTelemetryIngestResponse:
    try:
        return ingest_robot_telemetry(clickhouse=clickhouse, payload=payload)
    except TelemetryConflictError as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Robot telemetry ingestion failed")
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Robot telemetry could not be durably accepted. Retry the same batch.",
        ) from exc


@app.post(
    "/v1/robot-operation-events",
    response_model=RobotOperationEventIngestResponse,
    status_code=status.HTTP_202_ACCEPTED,
)
def create_robot_operation_events(
    payload: RobotOperationEventBatchInput,
) -> RobotOperationEventIngestResponse:
    try:
        return ingest_robot_operation_events(clickhouse=clickhouse, payload=payload)
    except OperationEventConflictError as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Robot operation event ingestion failed")
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Robot operation events could not be durably accepted. Retry the same batch.",
        ) from exc


@app.get("/v1/observations/{event_id}", response_model=ObservationResponse)
def get_observation(event_id: uuid.UUID) -> ObservationResponse:
    metadata = clickhouse.get_observation_metadata(event_id)
    if metadata is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Observation not found")
    device_id, track_id = metadata
    snapshot = clickhouse.latest_run_snapshot(event_id)
    if snapshot is None:
        job = clickhouse.latest_job(event_id)
        return ObservationResponse(
            event_id=event_id,
            device_id=device_id,
            track_id=track_id,
            analysis_status=str(job["status"]) if job else "RECEIVED",
            species=None,
            species_confidence=None,
            species_status=None,
            animal_id=None,
            identity_status=None,
            identity_similarity=None,
            failure_reason=None,
            candidates=[],
        )

    raw_animal_ids = [candidate["animal_id"] for candidate in snapshot.get("candidates", [])]
    if snapshot.get("animal_id"):
        raw_animal_ids.append(str(snapshot["animal_id"]))
    canonical_ids = clickhouse.resolve_canonical_animal_ids(raw_animal_ids)
    candidates: list[Candidate] = []
    seen_candidates: set[str] = set()
    for candidate in snapshot.get("candidates", []):
        canonical_id = canonical_ids[str(candidate["animal_id"])]
        if canonical_id in seen_candidates:
            continue
        seen_candidates.add(canonical_id)
        candidates.append(
            Candidate(animal_id=canonical_id, similarity=float(candidate["similarity"]))
        )

    animal_id = snapshot.get("animal_id")
    return ObservationResponse(
        event_id=event_id,
        device_id=device_id,
        track_id=track_id,
        analysis_status=str(snapshot["analysis_status"]),
        species=snapshot.get("species"),
        species_confidence=snapshot.get("species_confidence"),
        species_status=snapshot.get("species_status"),
        animal_id=canonical_ids.get(str(animal_id)) if animal_id else None,
        identity_status=snapshot.get("identity_status"),
        identity_similarity=snapshot.get("identity_similarity"),
        failure_reason=snapshot.get("failure_reason"),
        candidates=candidates,
    )
