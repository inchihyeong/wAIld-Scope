import uuid
from datetime import datetime

import pytest

from app.config import get_settings
from app.inference import EmbeddingVector, ImageInference, SpeciesPrediction
from app.reid import (
    IdentityCandidate,
    InsufficientImageQuality,
    SpeciesVote,
    aggregate_encounter_species,
    aggregate_species,
    allocate_animal_id,
    collect_embeddings,
    decide_identity,
    track_position,
)
from app.schemas import BoundingBox, RepresentativeImage

# Any width works now that collect_embeddings only requires the frames of one
# observation to agree with each other. Kept as a name so the intent is visible:
# these fixtures are not asserting a particular model's width.
REID_DIMENSION = 1536
TEST_EMBEDDING = [1.0] + [0.0] * (REID_DIMENSION - 1)
SECOND_EMBEDDING = [0.0, 1.0] + [0.0] * (REID_DIMENSION - 2)


def image(
    species: str,
    confidence: float,
    embedding: list[float],
    quality: float = 0.9,
    *,
    image_id: str = "0",
) -> ImageInference:
    return ImageInference(
        image_id=image_id,
        quality_score=quality,
        predictions=[SpeciesPrediction(species=species, confidence=confidence)],
        embedding=embedding,
        reid_embedding=EmbeddingVector(
            model="test-reid-model",
            dimension=len(embedding),
            preprocess_version="raw-rgb-v1",
            vector=embedding,
        ),
    )


def test_species_result_is_quality_weighted():
    decision = aggregate_species(
        [
            image("dog", 0.9, TEST_EMBEDDING, 0.9),
            image("dog", 0.85, TEST_EMBEDDING, 0.8),
        ]
    )
    assert decision.species == "dog"
    assert decision.status == "CONFIRMED"


def test_a_non_animal_label_winning_reports_unknown_rather_than_a_species():
    """A rock must not reach the species breakdown as the nearest-looking animal.

    Gold groups on species without reading species_status, so reporting the runner-up
    species with UNCERTAIN would still count the false detection as wildlife.
    """
    decision = aggregate_species([image("rock", 0.91, TEST_EMBEDDING, 0.9)])

    assert decision.species == "unknown_animal"
    assert decision.status == "UNCERTAIN"
    assert decision.reason == "NOT_AN_ANIMAL"


def test_a_real_species_outvotes_a_non_animal_label_on_other_frames():
    """One frame landing on the background must not discard the whole observation.

    It does cost confidence: the vote divides by the summed weight of every frame, so
    a frame whose score went to another label dilutes the winner. That is the existing
    behaviour for any disagreeing frame, not something the non-animal labels
    introduced - here 0.95 and 0.93 at quality 0.9 come out as 0.769 once a
    quality-0.4 leaf_litter frame joins the denominator, which lands under
    SPECIES_CONFIRMATION_THRESHOLD. What matters is that the species survives as
    leopard_cat rather than being replaced by unknown_animal or by the litter label.
    """
    decision = aggregate_species(
        [
            image("leopard_cat", 0.95, TEST_EMBEDDING, 0.9, image_id="0"),
            image("leopard_cat", 0.93, TEST_EMBEDDING, 0.9, image_id="1"),
            image("leaf_litter", 0.60, TEST_EMBEDDING, 0.4, image_id="2"),
        ]
    )

    assert decision.species == "leopard_cat"
    assert decision.reason != "NOT_AN_ANIMAL"


def test_non_animal_check_does_not_depend_on_the_confirmation_threshold():
    """The rule is "did a non-animal label win", not "is confidence below a number".

    Adding labels rescales every confidence, because the scores are a softmax over the
    candidate set. A rock scoring high enough to clear SPECIES_CONFIRMATION_THRESHOLD
    must still be rejected.
    """
    settings = get_settings()
    high = min(0.99, settings.species_confirmation_threshold + 0.15)

    decision = aggregate_species([image("bare_ground", high, TEST_EMBEDDING, 0.95)])

    assert decision.species == "unknown_animal"
    assert decision.reason == "NOT_AN_ANIMAL"


def test_encounter_vote_rejects_a_non_animal_label_that_reaches_it():
    decision = aggregate_encounter_species(
        [SpeciesVote(species="tree_branch", confidence=0.9, quality=0.9, frame_count=3)]
    )

    assert decision.species == "unknown_animal"
    assert decision.reason == "NOT_AN_ANIMAL"


def test_frames_are_kept_separate_rather_than_averaged():
    """Distinct viewpoints must survive into the gallery as distinct vectors.

    Averaging them produced a vector resembling neither, while the gallery side always
    compared frame by frame, so only the query lost information.
    """
    embeddings = collect_embeddings(
        [
            image("dog", 0.9, TEST_EMBEDDING, image_id="0"),
            image("dog", 0.9, SECOND_EMBEDDING, image_id="1"),
        ]
    )
    assert embeddings is not None
    assert len(embeddings.vectors) == 2
    assert embeddings.vectors[0] != embeddings.vectors[1]
    for vector in embeddings.vectors:
        assert sum(value * value for value in vector) == 1.0
    assert embeddings.quality == 0.9
    assert embeddings.model == "test-reid-model"
    assert embeddings.dimension == REID_DIMENSION
    assert embeddings.preprocess_version == "raw-rgb-v1"


def test_missing_model_embedding_is_reported_rather_than_guessed():
    """A GPU service without BioCLIP vectors must not silently fall back to MiewID."""
    assert collect_embeddings([image("dog", 0.9, TEST_EMBEDDING)], kind="bioclip") is None


def test_unreadable_frame_cannot_confirm_a_species():
    """The measured TRACK0014 failure: a blurry water deer scored wild_boar at 0.937.

    Species confidence cannot detect this, and the quality weighting inside the vote
    is relative so it cancels when every frame is bad. Without an absolute quality
    floor this observation is recorded as a CONFIRMED wild_boar.
    """
    decision = aggregate_species(
        [image("wild_boar", 0.937275, TEST_EMBEDDING, quality=0.05)]
    )
    assert decision.status == "UNCERTAIN"
    assert decision.reason == "LOW_IMAGE_QUALITY"
    # A wrong label must not reach Gold, which groups on species without reading
    # species_status.
    assert decision.species == "unknown_animal"


def test_readable_frame_still_confirms_its_species():
    decision = aggregate_species([image("water_deer", 0.99, TEST_EMBEDDING, quality=0.9)])
    assert decision.species == "water_deer"
    assert decision.status == "CONFIRMED"
    assert decision.reason is None


def test_all_frames_below_quality_bar_is_not_an_inference_error():
    """Edge sharpness filtering can leave every frame unusable for Re-ID.

    That must stay distinguishable from a model failure, because the worker retries
    inference errors but must not retry an observation that will never improve.
    """
    with pytest.raises(InsufficientImageQuality):
        collect_embeddings([image("dog", 0.9, TEST_EMBEDDING, quality=0.1)])


def test_ambiguous_identity_is_not_auto_matched():
    decision = decide_identity(
        [IdentityCandidate("DOG_001", 0.89), IdentityCandidate("DOG_002", 0.84)]
    )
    assert decision.status == "UNCERTAIN"


def test_encounter_outvotes_a_confidently_wrong_track():
    """The TRACK0014 case at encounter scope.

    One track called a water deer wild_boar at 0.937 while seven frames of the same
    animal read water_deer above 0.99. Pooling the encounter must let the majority win,
    which is why the species decision is not made per track.
    """
    decision = aggregate_encounter_species(
        [
            SpeciesVote("water_deer", 0.99, 0.9, frame_count=7),
            SpeciesVote("wild_boar", 0.937, 0.9, frame_count=1),
        ]
    )
    assert decision.species == "water_deer"
    assert decision.status == "CONFIRMED"


def test_encounter_with_no_readable_track_stays_unknown():
    decision = aggregate_encounter_species(
        [SpeciesVote("unknown_animal", 0.0, 0.05, frame_count=1)]
    )
    assert decision.species == "unknown_animal"
    assert decision.status == "UNCERTAIN"
    assert decision.reason == "LOW_IMAGE_QUALITY"


def _representative(captured_at: str, box: tuple[float, float, float, float] | None):
    return RepresentativeImage(
        s3_key=f"crop_{captured_at}.jpg",
        captured_at=datetime.fromisoformat(captured_at),
        detection_confidence=0.9,
        quality_score=0.9,
        bbox=None
        if box is None
        else BoundingBox(x_min=box[0], y_min=box[1], x_max=box[2], y_max=box[3]),
    )


def test_track_position_uses_earliest_and_latest_box():
    """Entry and exit come from capture order, not from the order the list arrives in."""
    position = track_position(
        [
            _representative("2026-07-28T17:16:06+09:00", (0.60, 0.20, 0.80, 0.40)),
            _representative("2026-07-28T17:16:04+09:00", (0.10, 0.20, 0.30, 0.40)),
        ]
    )
    assert position is not None
    assert position.entry_x == pytest.approx(0.20)
    assert position.exit_x == pytest.approx(0.70)


def test_track_without_any_box_has_no_position():
    """Older firmware sends no bbox, which must not be read as a box at the origin."""
    assert track_position([_representative("2026-07-28T17:16:04+09:00", None)]) is None


def test_track_position_ignores_frames_missing_a_box():
    position = track_position(
        [
            _representative("2026-07-28T17:16:04+09:00", None),
            _representative("2026-07-28T17:16:05+09:00", (0.40, 0.40, 0.60, 0.60)),
        ]
    )
    assert position is not None
    assert position.entry_x == pytest.approx(0.50)
    assert position.exit_x == pytest.approx(0.50)


# Mirrors gpu_service BIOCLIP_SPECIES_LABELS_JSON. Kept here so adding a label
# there without a code mapping fails loudly instead of emitting ANIMAL_ ids.
BIOCLIP_SPECIES_LABELS = [
    "dog",
    "asiatic_black_bear",
    "wild_boar",
    "water_deer",
    "roe_deer",
    "raccoon_dog",
    "leopard_cat",
    "badger",
    "yellow_throated_marten",
]


def test_every_species_gets_its_own_readable_code():
    encounter = uuid.UUID("11111111-2222-3333-4444-555555555555")
    ids = {label: allocate_animal_id(label, encounter) for label in BIOCLIP_SPECIES_LABELS}

    unmapped = sorted(label for label, value in ids.items() if value.startswith("ANIMAL_"))
    assert not unmapped, f"missing SPECIES_CODES entries: {unmapped}"
    # Same encounter, so the hash is identical and only the prefix can differ.
    # water_deer and roe_deer both mapped to DEER once, which hid the species in
    # exactly the place an id is read by eye.
    assert len(set(ids.values())) == len(BIOCLIP_SPECIES_LABELS)


def test_animal_id_is_shared_by_every_track_of_one_encounter():
    """Two tracks of one encounter must not become two individuals."""
    encounter = uuid.UUID("11111111-2222-3333-4444-555555555555")
    assert allocate_animal_id("water_deer", encounter) == allocate_animal_id(
        "water_deer", encounter
    )
    other = uuid.UUID("99999999-8888-7777-6666-555555555555")
    assert allocate_animal_id("water_deer", encounter) != allocate_animal_id(
        "water_deer", other
    )


def test_gate_rejected_frame_is_reported_as_not_an_animal():
    """The GPU sends not_animal when its gate rejects, and nothing else.

    No species or Re-ID model runs on a rejected frame, so it arrives with no vectors
    at all. What must still happen is the species decision: measured on the false
    detections that reached the dashboard, BioCLIP called a printed ID badge
    asiatic_black_bear at 0.95 and a mesh bag yellow_throated_marten at 0.94 - both
    above SPECIES_CONFIRMATION_THRESHOLD, so both were recorded as CONFIRMED
    observations of endangered species.
    """
    rejected = ImageInference(
        image_id="0",
        quality_score=0.9,
        predictions=[SpeciesPrediction(species="not_animal", confidence=0.9998)],
    )

    decision = aggregate_species([rejected])

    assert decision.species == "unknown_animal"
    assert decision.reason == "NOT_AN_ANIMAL"


def test_a_frame_without_vectors_does_not_break_embedding_collection():
    """collect_embeddings must not raise on a gate-rejected frame."""
    rejected = ImageInference(
        image_id="0",
        quality_score=0.9,
        predictions=[SpeciesPrediction(species="not_animal", confidence=0.99)],
    )

    assert collect_embeddings([rejected]) is None
