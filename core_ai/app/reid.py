import math
import uuid
from collections.abc import Iterable
from dataclasses import dataclass

from app.clickhouse import ClickHouseWriter
from app.config import get_settings
from app.inference import ImageInference
from app.schemas import RepresentativeImage


class InsufficientImageQuality(ValueError):
    """No representative image is sharp enough to contribute a Re-ID embedding.

    This is a property of the observation, not a fault: the species result is still
    valid and must be kept. Callers therefore record it as a completed analysis with
    no identity rather than retrying the inference.
    """


@dataclass(frozen=True)
class SpeciesDecision:
    species: str
    confidence: float
    status: str
    reason: str | None = None


@dataclass(frozen=True)
class SpeciesVote:
    """One event's contribution to its encounter's species decision."""

    species: str
    confidence: float
    quality: float
    frame_count: int


@dataclass(frozen=True)
class TrackPosition:
    """Where a track entered and left the frame, in frame-normalized coordinates.

    Taken from the first and last representative image, which is an approximation:
    representative images are a sample of at most five out of the whole track, so the
    last one can precede last_seen_at by a noticeable margin. Good enough to tell two
    concurrent animals apart, not precise enough to be a motion model.
    """

    entry_x: float
    entry_y: float
    exit_x: float
    exit_y: float


@dataclass(frozen=True)
class ObservationEmbeddings:
    """Per-frame vectors for one model, with everything needed to store them."""

    vectors: list[list[float]]
    quality: float
    model: str
    dimension: int
    preprocess_version: str


@dataclass(frozen=True)
class IdentityCandidate:
    animal_id: str
    similarity: float


@dataclass(frozen=True)
class IdentityDecision:
    status: str
    animal_id: str | None
    similarity: float | None
    failure_reason: str | None
    candidates: list[IdentityCandidate]


# Prefix for a generated animal_id. Purely to make an id readable to a human
# scanning ClickHouse or the merge queue - uniqueness comes from the encounter
# hash that follows it. Every BIOCLIP_SPECIES_LABELS_JSON value needs an entry:
# a missing one silently falls back to ANIMAL, which hides the species exactly
# where someone is trying to read it. water_deer and roe_deer are kept apart
# even though both are deer, because they sit in different identity modes.
SPECIES_CODES = {
    "asiatic_black_bear": "BEAR",
    "badger": "BADGER",
    "dog": "DOG",
    "leopard_cat": "LEOPARD_CAT",
    "raccoon_dog": "RACCOON_DOG",
    "roe_deer": "ROE_DEER",
    "water_deer": "WATER_DEER",
    "wild_boar": "BOAR",
    "yellow_throated_marten": "MARTEN",
}


def normalize(vector: Iterable[float]) -> list[float]:
    values = list(vector)
    norm = math.sqrt(sum(value * value for value in values))
    if norm == 0:
        raise ValueError("Embedding cannot be the zero vector")
    return [value / norm for value in values]


def aggregate_species(images: Iterable[ImageInference]) -> SpeciesDecision:
    settings = get_settings()
    images = list(images)
    if not images:
        return SpeciesDecision("unknown_animal", 0.0, "UNCERTAIN")

    # Checked before the weighted vote, because that vote divides by the sum of the
    # weights: quality only ever decides how frames rank against each other and
    # provides no protection once every frame is unusable. A blurry frame still gets
    # a confident label, so it must be excluded on quality alone rather than on
    # confidence. The species is reported as unknown so a wrong label cannot reach the
    # Gold species breakdown, which groups on species without reading species_status.
    if max(image.quality_score for image in images) < settings.min_species_quality:
        return SpeciesDecision("unknown_animal", 0.0, "UNCERTAIN", "LOW_IMAGE_QUALITY")

    scores: dict[str, float] = {}
    denominator = 0.0
    for image in images:
        weight = max(image.quality_score, 0.01)
        denominator += weight
        for prediction in image.predictions:
            scores[prediction.species] = (
                scores.get(prediction.species, 0.0) + prediction.confidence * weight
            )

    species, score = max(scores.items(), key=lambda item: item[1])
    confidence = score / denominator
    # A non-animal label winning means the detector fired on a rock or a branch. The
    # species is reported as unknown so the false detection cannot reach the Gold
    # species breakdown, which groups on species without reading species_status.
    #
    # This is a comparison against the other labels, not against a fixed threshold,
    # so it keeps working when the candidate set changes. An absolute cut-off would
    # not: adding labels rescales every confidence, because the scores are a softmax
    # over the candidate set.
    if species in settings.non_animal_species:
        return SpeciesDecision("unknown_animal", confidence, "UNCERTAIN", "NOT_AN_ANIMAL")
    if confidence >= settings.species_confirmation_threshold:
        return SpeciesDecision(species, confidence, "CONFIRMED")
    return SpeciesDecision(species, confidence, "UNCERTAIN", "AMBIGUOUS_SPECIES_VOTE")


def collect_embeddings(
    images: Iterable[ImageInference], *, kind: str = "reid"
) -> ObservationEmbeddings | None:
    """Gather one vector per usable frame, deliberately without averaging them.

    The previous implementation collapsed the frames into a single quality-weighted
    mean vector. An animal photographed from several angles averages into a vector
    resembling none of them, while the gallery side compares frame by frame, so only
    the query side lost information. Frames are kept separate and combined at scoring
    time instead.

    Returns ``None`` when the requested model produced nothing, which is how an older
    GPU service without BioCLIP embeddings is handled.
    """
    settings = get_settings()
    usable = [image for image in images if image.quality_score >= settings.min_embedding_quality]
    if not usable:
        raise InsufficientImageQuality("No image meets the minimum embedding quality")

    selected = [
        image.reid_embedding if kind == "reid" else image.bioclip_embedding for image in usable
    ]
    if any(embedding is None for embedding in selected):
        return None

    models = {embedding.model for embedding in selected}
    preprocess_versions = {embedding.preprocess_version for embedding in selected}
    dimensions = {embedding.dimension for embedding in selected}
    # Mixing these within one observation would produce vectors that are not mutually
    # comparable yet share an animal_id.
    if len(models) != 1 or len(preprocess_versions) != 1 or len(dimensions) != 1:
        raise ValueError(
            f"{kind} embeddings disagree on model, dimension, or preprocessing: "
            f"models={sorted(models)} dimensions={sorted(dimensions)} "
            f"preprocess={sorted(preprocess_versions)}"
        )
    dimension = dimensions.pop()
    # BioCLIP's width is pinned because it is one fixed model; the Re-ID width is not,
    # because it follows whichever backend the GPU service loads. The agreement check
    # above is what keeps an observation internally comparable.
    if kind != "reid" and dimension != settings.bioclip_embedding_dimension:
        raise ValueError(
            f"{kind} embedding dimension {dimension} does not match "
            f"{settings.bioclip_embedding_dimension}"
        )

    qualities = [image.quality_score for image in usable]
    return ObservationEmbeddings(
        vectors=[normalize(embedding.vector) for embedding in selected],
        quality=sum(qualities) / len(qualities),
        model=models.pop(),
        dimension=dimension,
        preprocess_version=preprocess_versions.pop(),
    )


def track_position(images: Iterable[RepresentativeImage]) -> TrackPosition | None:
    """Box centres of the earliest and latest representative image that carries one.

    Returns None when the firmware sends no bbox, which the encounter assignment
    treats as "no spatial evidence" rather than as a position at the origin.
    """
    located = sorted(
        (image for image in images if image.bbox is not None),
        key=lambda image: image.captured_at,
    )
    if not located:
        return None

    def centre(image: RepresentativeImage) -> tuple[float, float]:
        box = image.bbox
        assert box is not None
        return (box.x_min + box.x_max) / 2, (box.y_min + box.y_max) / 2

    entry_x, entry_y = centre(located[0])
    exit_x, exit_y = centre(located[-1])
    return TrackPosition(entry_x=entry_x, entry_y=entry_y, exit_x=exit_x, exit_y=exit_y)


def aggregate_encounter_species(votes: Iterable[SpeciesVote]) -> SpeciesDecision:
    """Decide a species from every event in an encounter, not from one track alone.

    An edge tracker splits one animal into several tracks, and a single track can be
    confidently wrong: BioCLIP 2.5 called one water deer track wild_boar at 0.937
    while the other seven frames of the same animal read water_deer above 0.99.
    Pooling the encounter lets the majority of frames outvote that track.
    """
    settings = get_settings()
    votes = [vote for vote in votes if vote.species and vote.species != "unknown_animal"]
    if not votes:
        return SpeciesDecision("unknown_animal", 0.0, "UNCERTAIN", "LOW_IMAGE_QUALITY")

    scores: dict[str, float] = {}
    denominator = 0.0
    for vote in votes:
        weight = max(vote.quality, 0.01) * max(vote.frame_count, 1)
        denominator += weight
        scores[vote.species] = scores.get(vote.species, 0.0) + vote.confidence * weight

    species, score = max(scores.items(), key=lambda item: item[1])
    confidence = score / denominator
    # Per-event decisions already turn a non-animal win into unknown_animal, which the
    # filter above drops, so this only fires if a raw label reaches here. Kept because
    # letting one through would put a rock in the species breakdown.
    if species in settings.non_animal_species:
        return SpeciesDecision("unknown_animal", confidence, "UNCERTAIN", "NOT_AN_ANIMAL")
    if confidence >= settings.species_confirmation_threshold:
        return SpeciesDecision(species, confidence, "CONFIRMED")
    return SpeciesDecision(species, confidence, "UNCERTAIN", "AMBIGUOUS_SPECIES_VOTE")


def find_candidates(
    clickhouse: ClickHouseWriter,
    *,
    species: str,
    embeddings: ObservationEmbeddings,
    event_id: uuid.UUID,
) -> list[IdentityCandidate]:
    return clickhouse.find_reid_candidates(
        species=species,
        embeddings=embeddings.vectors,
        model_version=embeddings.model,
        preprocess_version=embeddings.preprocess_version,
        exclude_event_id=event_id,
    )


def decide_identity(candidates: list[IdentityCandidate]) -> IdentityDecision:
    settings = get_settings()
    if not candidates:
        return IdentityDecision("NEW", None, None, None, [])

    first = candidates[0]
    second_similarity = candidates[1].similarity if len(candidates) > 1 else 0.0
    margin = first.similarity - second_similarity
    if (
        first.similarity >= settings.match_similarity_threshold
        and margin >= settings.min_candidate_margin
    ):
        return IdentityDecision("MATCHED", first.animal_id, first.similarity, None, candidates)
    if first.similarity < settings.new_similarity_threshold:
        return IdentityDecision("NEW", None, first.similarity, None, candidates)
    return IdentityDecision(
        "UNCERTAIN",
        None,
        first.similarity,
        "LOW_MARGIN_BETWEEN_CANDIDATES"
        if margin < settings.min_candidate_margin
        else "AMBIGUOUS_SIMILARITY",
        candidates,
    )


def allocate_animal_id(species: str, encounter_id: uuid.UUID) -> str:
    code = SPECIES_CODES.get(species, "ANIMAL")
    # Keyed on the encounter rather than the event, so the several tracks an edge
    # tracker cut from one animal share one identity without needing a merge. Stable
    # across retries and PROVISIONAL until evidence promotes it.
    return f"{code}_{encounter_id.hex[:12].upper()}"


def create_identity(
    clickhouse: ClickHouseWriter,
    *,
    species: str,
    event_id: uuid.UUID,
    encounter_id: uuid.UUID,
    embeddings: ObservationEmbeddings,
) -> str:
    animal_id = allocate_animal_id(species, encounter_id)
    clickhouse.create_reid_identity(
        animal_id=animal_id,
        species=species,
        event_id=event_id,
        encounter_id=encounter_id,
        embeddings=embeddings,
    )
    return animal_id


def register_matched_embedding(
    clickhouse: ClickHouseWriter,
    *,
    animal_id: str,
    species: str,
    event_id: uuid.UUID,
    encounter_id: uuid.UUID,
    embeddings: ObservationEmbeddings,
) -> None:
    clickhouse.append_matched_reid_embedding(
        animal_id=animal_id,
        species=species,
        event_id=event_id,
        encounter_id=encounter_id,
        embeddings=embeddings,
    )


def shadow_decision(candidates: list[IdentityCandidate]) -> str:
    """What the threshold policy would have decided, without acting on it.

    Recorded so a threshold can be calibrated from real traffic before any species is
    allowed to merge automatically.
    """
    return decide_identity(candidates).status
