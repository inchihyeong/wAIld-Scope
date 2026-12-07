import hashlib
import logging
import time
import uuid
from datetime import UTC, datetime

from app.clickhouse import ClickHouseWriter
from app.config import get_settings
from app.inference import InferenceImage, get_inference_provider
from app.reid import (
    InsufficientImageQuality,
    SpeciesVote,
    aggregate_encounter_species,
    aggregate_species,
    allocate_animal_id,
    collect_embeddings,
    create_identity,
    decide_identity,
    find_candidates,
    register_matched_embedding,
    shadow_decision,
    track_position,
)
from app.s3 import S3ImageLocator
from app.schemas import ObservationInput

logger = logging.getLogger(__name__)


def _analysis_run_id(event_id: uuid.UUID, attempt: int) -> int:
    """Create a deterministic ClickHouse UInt64 run ID without a sequence DB."""
    digest = hashlib.blake2b(f"{event_id}:{attempt}".encode(), digest_size=8).digest()
    return int.from_bytes(digest, byteorder="big", signed=False)


def _image_sources(payload: ObservationInput) -> list[InferenceImage]:
    settings = get_settings()
    locator = S3ImageLocator()
    sources: list[InferenceImage] = []
    for index, image in enumerate(payload.representative_images):
        source_url = (
            locator.s3_uri(image.s3_key)
            if settings.inference_provider == "mock"
            else locator.presigned_get_url(image.s3_key)
        )
        sources.append(
            InferenceImage(
                image_id=str(index),
                source_url=source_url,
                quality_score=image.quality_score,
                captured_at=image.captured_at.isoformat(),
            )
        )
    return sources


def _persist_silver_if_missing(clickhouse: ClickHouseWriter, result: dict, *, source: str) -> None:
    run_id = int(result["analysis_run_id"])
    if run_id not in clickhouse.existing_silver_run_ids([run_id]):
        clickhouse.write_silver_result(result, write_source=source)


def _store_shadow_embeddings(
    clickhouse: ClickHouseWriter,
    *,
    result,
    species: str,
    event_id: uuid.UUID,
    encounter_id: uuid.UUID,
    animal_id: str | None,
) -> None:
    """Persist the non-deciding models' vectors beside the one that decided.

    BioCLIP image features come out of the same forward pass as the species scores, so
    keeping them costs no extra GPU time. Storing them now is what makes it possible to
    re-score identities against a different model, or a combination of models, without
    re-running inference over the archive. It never influences the current decision.
    """
    if animal_id is None:
        return
    try:
        shadow = collect_embeddings(result.images, kind="bioclip")
    except InsufficientImageQuality:
        return
    if shadow is None:
        return
    try:
        clickhouse.append_reid_embeddings(
            animal_id=animal_id,
            species=species,
            event_id=event_id,
            encounter_id=encounter_id,
            embeddings=shadow,
            source="SHADOW",
        )
    except Exception:
        # A shadow vector is only ever used for later calibration, so losing one must
        # not fail an analysis that has already produced a usable result.
        logger.exception("Shadow embedding write failed for event %s", event_id)


def _build_result(
    *,
    clickhouse: ClickHouseWriter,
    event_id: uuid.UUID,
    analysis_run_id: int,
    payload: ObservationInput,
) -> dict:
    settings = get_settings()
    result = get_inference_provider().infer(
        event_id=str(event_id),
        images=_image_sources(payload),
        species_hint=settings.canonicalize_edge_species(payload.species_candidate),
    )
    # This track's own vote. It is recorded, but the decision below is made from the
    # whole encounter, because one track can be confidently wrong.
    track_species = aggregate_species(result.images)
    # Where this track entered and left the frame. Used to pick which encounter it
    # continues when timing alone leaves several plausible ones.
    position = track_position(payload.representative_images)
    encounter_id = clickhouse.assign_encounter(
        event_id=event_id,
        device_id=payload.device_id,
        first_seen_at=payload.first_seen_at,
        last_seen_at=payload.last_seen_at,
        position=position,
    )
    clickhouse.record_encounter_membership(
        event_id=event_id,
        encounter_id=encounter_id,
        device_id=payload.device_id,
        first_seen_at=payload.first_seen_at,
        last_seen_at=payload.last_seen_at,
        position=position,
        vote=SpeciesVote(
            species=track_species.species,
            confidence=track_species.confidence,
            quality=max(
                (image.quality_score for image in payload.representative_images), default=0.0
            ),
            frame_count=len(payload.representative_images),
        ),
    )
    species = aggregate_encounter_species(clickhouse.encounter_species_votes(encounter_id))
    identity_mode = settings.identity_mode_for(species.species)

    completed_at = datetime.now(UTC)
    output = {
        "analysis_run_id": analysis_run_id,
        "event_id": str(event_id),
        "completed_at": completed_at.isoformat(),
        "analysis_status": "REVIEW_REQUIRED",
        "species": species.species,
        "species_confidence": species.confidence,
        "species_status": species.status,
        "animal_id": None,
        "identity_status": "NOT_PROCESSED",
        "identity_similarity": None,
        # Overwritten once identity runs. Distinguishing an ambiguous vote from
        # unusable frames matters operationally: the first can be resolved by review,
        # the second only by a better capture.
        "failure_reason": species.reason or "SPECIES_UNCERTAIN",
        "species_model_version": result.species_model_version,
        "reid_model_version": result.reid_model_version,
        "species_taxonomy_version": result.species_taxonomy_version,
        "encounter_id": str(encounter_id),
        "track_species": track_species.species,
        "track_species_confidence": track_species.confidence,
        "identity_mode": identity_mode,
        "candidates": [],
    }
    if species.status != "CONFIRMED":
        return output

    try:
        embeddings = collect_embeddings(result.images, kind="reid")
    except InsufficientImageQuality:
        # Every frame was too blurry to identify an individual. The species result
        # still stands, so this run is finished; retrying would re-download the same
        # images and fail identically.
        output["failure_reason"] = "LOW_IMAGE_QUALITY"
        return output
    if embeddings is None:
        output["failure_reason"] = "NO_REID_EMBEDDING"
        return output

    if identity_mode == "ENCOUNTER_ONLY":
        # No gallery search at all: the encounter is the identity. Chosen for species
        # whose individuals carry no reliable visual signature.
        output["animal_id"] = allocate_animal_id(species.species, encounter_id)
        output["identity_status"] = "ENCOUNTER_ONLY"
        output["identity_similarity"] = None
        output["failure_reason"] = None
        output["analysis_status"] = "COMPLETED"
        _store_shadow_embeddings(
            clickhouse,
            result=result,
            species=species.species,
            event_id=event_id,
            encounter_id=encounter_id,
            animal_id=output["animal_id"],
        )
        return output

    candidates = find_candidates(
        clickhouse,
        species=species.species,
        embeddings=embeddings,
        event_id=event_id,
    )
    identity = decide_identity(candidates)
    output["candidates"] = [
        {"animal_id": candidate.animal_id, "similarity": candidate.similarity}
        for candidate in identity.candidates
    ]
    clickhouse.record_shadow_scores(
        event_id=event_id,
        encounter_id=encounter_id,
        species=species.species,
        embedding_model=embeddings.model,
        identity_mode=identity_mode,
        candidates=candidates,
        would_be_decision=shadow_decision(candidates),
    )

    if identity_mode == "AUTO_REID":
        output["identity_status"] = identity.status
        output["identity_similarity"] = identity.similarity
        output["failure_reason"] = identity.failure_reason
        animal_id = identity.animal_id
        if identity.status == "NEW":
            animal_id = create_identity(
                clickhouse,
                species=species.species,
                event_id=event_id,
                encounter_id=encounter_id,
                embeddings=embeddings,
            )
        elif identity.status == "MATCHED" and animal_id is not None:
            register_matched_embedding(
                clickhouse,
                animal_id=animal_id,
                species=species.species,
                event_id=event_id,
                encounter_id=encounter_id,
                embeddings=embeddings,
            )
        output["animal_id"] = animal_id
    else:
        # SHADOW and REVIEW_ONLY: the encounter gets its own identity and the score
        # against the existing gallery is recorded but never acted on. No species has a
        # validated threshold yet, so an automatic merge cannot be justified.
        animal_id = create_identity(
            clickhouse,
            species=species.species,
            event_id=event_id,
            encounter_id=encounter_id,
            embeddings=embeddings,
        )
        output["animal_id"] = animal_id
        output["identity_status"] = "ENCOUNTER_LINKED"
        output["identity_similarity"] = identity.similarity
        output["failure_reason"] = None
        if (
            identity_mode == "REVIEW_ONLY"
            and identity.status == "MATCHED"
            and identity.animal_id is not None
        ):
            try:
                clickhouse.queue_identity_merge(
                    source_animal_id=animal_id,
                    target_animal_id=identity.animal_id,
                    requested_by="core-worker-shadow",
                    reason=f"shadow similarity {identity.similarity:.4f} above threshold",
                    evidence_event_ids=[event_id],
                )
                output["failure_reason"] = "MERGE_REVIEW_QUEUED"
            except Exception:
                # The queue is an advisory review aid. The identity above is already
                # durable, so a failure here must not discard a completed analysis.
                logger.exception("Merge review enqueue failed for event %s", event_id)

    _store_shadow_embeddings(
        clickhouse,
        result=result,
        species=species.species,
        event_id=event_id,
        encounter_id=encounter_id,
        animal_id=output["animal_id"],
    )
    # In shadow modes the encounter identity is always settled, so the run is complete
    # even though the gallery comparison was deliberately not acted on.
    output["analysis_status"] = (
        "COMPLETED"
        if output["identity_status"] in {"MATCHED", "NEW", "ENCOUNTER_LINKED"}
        else "REVIEW_REQUIRED"
    )
    return output


def process_claim(clickhouse: ClickHouseWriter, claim: dict) -> None:
    settings = get_settings()
    event_id = claim["event_id"]
    attempt = int(claim["attempt"])
    run_id = (
        int(claim["previous_run_id"])
        if claim["previous_status"] == "PROCESSING" and int(claim["previous_run_id"]) > 0
        else _analysis_run_id(event_id, attempt)
    )
    clickhouse.append_job_event(
        event_id=event_id,
        status="PROCESSING",
        attempt=attempt,
        analysis_run_id=run_id,
        worker_id=settings.worker_id,
    )

    try:
        snapshot = clickhouse.get_run_snapshot(run_id)
        if snapshot is None:
            payload = clickhouse.get_observation_payload(event_id)
            if payload is None:
                raise ValueError("Bronze observation payload is missing")
            snapshot = _build_result(
                clickhouse=clickhouse,
                event_id=event_id,
                analysis_run_id=run_id,
                payload=payload,
            )
            clickhouse.write_run_snapshot(snapshot)
    except Exception as exc:
        logger.exception("Analysis failed for event %s", event_id)
        next_status = "FAILED" if attempt >= settings.max_analysis_attempts else "RETRY"
        if next_status == "FAILED":
            failed_snapshot = {
                "analysis_run_id": run_id,
                "event_id": str(event_id),
                "completed_at": datetime.now(UTC).isoformat(),
                "analysis_status": "FAILED",
                "species": None,
                "species_confidence": None,
                "species_status": None,
                "animal_id": None,
                "identity_status": "NOT_PROCESSED",
                "identity_similarity": None,
                "failure_reason": "MODEL_INFERENCE_ERROR",
                "species_model_version": None,
                "reid_model_version": None,
                "species_taxonomy_version": settings.species_taxonomy_version,
                "candidates": [],
            }
            clickhouse.write_run_snapshot(failed_snapshot)
        clickhouse.append_job_event(
            event_id=event_id,
            status=next_status,
            attempt=attempt,
            analysis_run_id=run_id,
            worker_id=settings.worker_id,
            detail=f"MODEL_INFERENCE_ERROR: {exc}",
        )
        return

    try:
        _persist_silver_if_missing(clickhouse, snapshot, source="ONLINE")
    except Exception:
        # Snapshot is the durable operational record; Airflow reconciliation will
        # replay it if the analytical Silver append is temporarily unavailable.
        logger.exception("ClickHouse Silver write failed for event %s", event_id)

    clickhouse.append_job_event(
        event_id=event_id,
        status="COMPLETED",
        attempt=attempt,
        analysis_run_id=run_id,
        worker_id=settings.worker_id,
    )


def _initialize_clickhouse(clickhouse: ClickHouseWriter) -> None:
    """Wait until ClickHouse is reachable and all Worker-owned tables exist."""
    settings = get_settings()
    retry_seconds = max(1.0, settings.worker_poll_seconds)
    while True:
        try:
            clickhouse.ensure_bronze_table()
            clickhouse.ensure_silver_table()
            clickhouse.ensure_operational_tables()
            clickhouse.ensure_reid_tables()
            return
        except Exception:
            logger.exception(
                "ClickHouse initialization failed; retrying in %.1f seconds",
                retry_seconds,
            )
            time.sleep(retry_seconds)


def run_forever() -> None:
    settings = get_settings()
    clickhouse = ClickHouseWriter()
    _initialize_clickhouse(clickhouse)
    while True:
        claim = clickhouse.claim_next_job(
            worker_id=settings.worker_id,
            lease_seconds=settings.worker_lease_seconds,
        )
        if claim is None:
            time.sleep(settings.worker_poll_seconds)
            continue
        process_claim(clickhouse, claim)


if __name__ == "__main__":
    logging.basicConfig(level=get_settings().log_level)
    run_forever()
