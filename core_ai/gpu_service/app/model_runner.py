import hashlib
import logging
import math
import threading
from collections.abc import Sequence
from dataclasses import dataclass

from PIL import Image

from app.config import Settings
from app.image_loader import PresignedImageLoader
from app.schemas import (
    EmbeddingVector,
    ImageInferenceResponse,
    ObservationInferenceRequest,
    ObservationInferenceResponse,
    SpeciesPrediction,
)

logger = logging.getLogger(__name__)


class ModelLoadError(RuntimeError):
    """A configured production model or CUDA device could not be made ready."""


def _normalize(values: list[float]) -> list[float]:
    norm = math.sqrt(sum(value * value for value in values))
    if norm == 0:
        raise ValueError("zero-norm embedding returned by model")
    return [value / norm for value in values]


def _hash_embedding(source: str, dimension: int) -> list[float]:
    values: list[float] = []
    seed = source.encode("utf-8")
    counter = 0
    while len(values) < dimension:
        digest = hashlib.sha256(seed + counter.to_bytes(4, "big")).digest()
        values.extend((byte / 127.5) - 1.0 for byte in digest)
        counter += 1
    return _normalize(values[:dimension])


@dataclass(frozen=True)
class BatchResult:
    probabilities: list[list[float]]
    reid_embeddings: list[list[float]]
    species_embeddings: list[list[float]]


class AnimalGate:
    """General CLIP answering only "is this an animal at all".

    BioCLIP cannot answer it. Its scores are a softmax over the candidate set and its
    text encoder is trained on taxonomic names, so every label is read as "which
    organism is this" - adding non-animal labels was measured and only caught the
    colour-distinct cases. A general CLIP has an object/animal axis instead.

    The verdict is the SUMMED probability of the animal prompts, not the single best
    label: on the measured rejects no individual prompt described them well, but every
    animal prompt scored low, and that is the signal.
    """

    def __init__(self, settings: Settings, device: str) -> None:
        import open_clip
        import torch

        self.settings = settings
        self.device = device
        self.torch = torch
        self.model, _, self.preprocess = open_clip.create_model_and_transforms(
            settings.animal_gate_model, pretrained=settings.animal_gate_pretrained
        )
        self.model = self.model.to(device).eval()
        tokenizer = open_clip.get_tokenizer(settings.animal_gate_model)

        self.animal_prompts = settings.animal_gate_animal_prompts
        prompts = list(self.animal_prompts) + list(settings.animal_gate_reject_prompts)
        with torch.inference_mode():
            features = self.model.encode_text(tokenizer(prompts).to(device))
            # Cached once: the prompts never change at runtime, so per-request work is
            # one image encode plus a matrix multiply.
            self.text_features = features / features.norm(dim=-1, keepdim=True)

    def animal_scores(self, images: Sequence[Image.Image]) -> list[float]:
        """Per image, the probability mass on the animal prompts."""
        batch = self.torch.stack([self.preprocess(image) for image in images]).to(self.device)
        with self.torch.inference_mode():
            features = self.model.encode_image(batch)
            features = features / features.norm(dim=-1, keepdim=True)
            probabilities = (100.0 * features @ self.text_features.T).softmax(dim=-1)
        animal_count = len(self.animal_prompts)
        return [float(sum(row[:animal_count])) for row in probabilities.cpu().tolist()]


class BioClipClassifier:
    """Configured BioCLIP custom-label classifier for the Core-AI species taxonomy.

    ``pybioclip`` builds the official BioCLIP text representation, including its
    prompt ensemble.  This is deliberately not the old single handcrafted
    OpenCLIP prompt implementation: the latter produced unreliable scores for
    our camera-crop validation images.
    """

    def __init__(self, settings: Settings, device: str) -> None:
        from bioclip.predict import CustomLabelsClassifier

        self.settings = settings
        self.device = device
        # Species plus the non-animal labels. The non-animal ones exist so a false
        # detection has somewhere for its probability to go instead of inflating the
        # nearest species; Core AI reads a win by one of them as unknown_animal.
        self.labels = settings.classifier_labels
        # API labels are canonical snake_case values, while the foundation model
        # receives natural-language labels. Keep this mapping local so all
        # downstream Core-AI data remains backward-compatible.
        self._model_labels = tuple(label.replace("_", " ") for label in self.labels)
        self.classifier = CustomLabelsClassifier(
            cls_ary=list(self._model_labels),
            model_str=settings.bioclip_model_id,
            device=device,
        )
        if tuple(self.classifier.classes) != self._model_labels:
            raise ValueError("BioCLIP class order does not match the configured taxonomy")

    def encode(
        self, images: Sequence[Image.Image]
    ) -> tuple[list[list[float]], list[list[float]]]:
        """Return per-image (species probabilities, L2-normalised image embedding).

        ``CustomLabelsClassifier.predict`` would re-encode every image to derive the
        same probabilities, so both outputs are taken from one batched image-encode
        pass. The probabilities are identical: this is exactly the arithmetic
        ``predict`` performs internally.
        """
        features = self.classifier.create_image_features(list(images), normalize=True)
        probabilities = self.classifier.create_probabilities(
            features, self.classifier.txt_embeddings
        )
        rows = probabilities.detach().float().cpu().tolist()
        vectors = features.detach().float().cpu().tolist()
        for row in rows:
            if len(row) != len(self.labels):
                raise ValueError("BioCLIP did not return scores for the configured taxonomy")
        for vector in vectors:
            if len(vector) != self.settings.gpu_bioclip_embedding_dimension:
                raise ValueError(
                    "BioCLIP embedding dimension does not match "
                    "GPU_BIOCLIP_EMBEDDING_DIMENSION: expected "
                    f"{self.settings.gpu_bioclip_embedding_dimension}, got {len(vector)}"
                )
        return rows, vectors


def _check_reid_dimension(vectors: list[list[float]], expected: int, model: str) -> None:
    """A wrong-width vector must fail here, not silently poison the gallery."""
    for vector in vectors:
        if len(vector) != expected:
            raise ValueError(
                f"{model} embedding dimension does not match "
                f"GPU_REID_EMBEDDING_DIMENSION: expected {expected}, got {len(vector)}"
            )


class MegaDescriptorEmbedder:
    """MegaDescriptor-L-384 feature extractor (timm), the default Re-ID backend.

    Preprocessing comes from the checkpoint's own pretrained_cfg rather than being
    hard-coded, because input size and normalisation differ across the family
    (L-384 is 384px, the 2025 variants are 288/336/518px).

    Licensed CC BY-NC-4.0. Non-commercial only - see Settings.reid_backend.
    """

    def __init__(self, settings: Settings, device: str) -> None:
        import timm
        import torch

        self.settings = settings
        self.device = device
        self.torch = torch
        self.model = (
            timm.create_model(settings.megadescriptor_model_id, pretrained=True, num_classes=0)
            .to(device)
            .eval()
        )
        data_config = timm.data.resolve_model_data_config(self.model)
        self.preprocess = timm.data.create_transform(**data_config, is_training=False)

    def embeddings(self, images: Sequence[Image.Image]) -> list[list[float]]:
        batch = self.torch.stack([self.preprocess(image) for image in images]).to(self.device)
        with self.torch.inference_mode():
            output = self.model(batch)
            output = self.torch.nn.functional.normalize(output, p=2, dim=1)
            vectors = output.float().cpu().tolist()
        _check_reid_dimension(
            vectors, self.settings.gpu_reid_embedding_dimension, "MegaDescriptor"
        )
        return vectors


class MiewIdEmbedder:
    """MiewID-msv2/msv3 feature extractor with the preprocessing in its model card."""

    def __init__(self, settings: Settings, device: str) -> None:
        import torch
        import torchvision.transforms as transforms
        from transformers import AutoModel

        self.settings = settings
        self.device = device
        self.torch = torch
        self.model = AutoModel.from_pretrained(
            settings.miewid_model_id,
            revision=settings.miewid_model_revision,
            trust_remote_code=True,
        ).to(device).eval()
        self.preprocess = transforms.Compose(
            [
                transforms.Resize((440, 440)),
                transforms.ToTensor(),
                transforms.Normalize(
                    mean=[0.485, 0.456, 0.406],
                    std=[0.229, 0.224, 0.225],
                ),
            ]
        )

    def embeddings(self, images: Sequence[Image.Image]) -> list[list[float]]:
        batch = self.torch.stack([self.preprocess(image) for image in images]).to(self.device)
        with self.torch.inference_mode():
            output = self.model(batch)
            if not isinstance(output, self.torch.Tensor):
                raise ValueError("MiewID model returned an unsupported output type")
            output = self.torch.nn.functional.normalize(output, p=2, dim=1)
            vectors = output.float().cpu().tolist()
        _check_reid_dimension(vectors, self.settings.gpu_reid_embedding_dimension, "MiewID")
        return vectors


class InferenceEngine:
    """Serialises GPU work while keeping the service stateless and horizontally scalable."""

    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.image_loader = PresignedImageLoader(settings)
        self._lock = threading.Lock()
        self._species_model: BioClipClassifier | None = None
        self._reid_model: MegaDescriptorEmbedder | MiewIdEmbedder | None = None
        self._animal_gate: AnimalGate | None = None
        self._load_error: str | None = None
        self._device = "mock" if settings.model_mode == "mock" else settings.gpu_device

    @property
    def ready(self) -> bool:
        return self.settings.model_mode == "mock" or (
            self._species_model is not None and self._reid_model is not None
        )

    @property
    def device(self) -> str:
        return self._device

    @property
    def load_error(self) -> str | None:
        return self._load_error

    def warmup(self) -> None:
        self._ensure_models()

    def _ensure_models(self) -> None:
        if self.settings.model_mode == "mock":
            return
        if self.ready:
            return
        with self._lock:
            if self.ready:
                return
            try:
                import torch

                if self.settings.gpu_require_cuda and not torch.cuda.is_available():
                    raise ModelLoadError("CUDA is required but torch.cuda.is_available() is false")
                if self.settings.gpu_device.startswith("cuda") and not torch.cuda.is_available():
                    raise ModelLoadError(
                        "GPU_DEVICE=cuda requested but no CUDA device is available"
                    )
                self._species_model = BioClipClassifier(self.settings, self.settings.gpu_device)
                if self.settings.reid_backend == "miewid":
                    self._reid_model = MiewIdEmbedder(self.settings, self.settings.gpu_device)
                else:
                    self._reid_model = MegaDescriptorEmbedder(
                        self.settings, self.settings.gpu_device
                    )
                if self.settings.animal_gate_enabled:
                    self._animal_gate = AnimalGate(self.settings, self.settings.gpu_device)
                self._device = self.settings.gpu_device
                self._load_error = None
                logger.info(
                    "BioCLIP, %s (%s) and animal gate (%s) loaded on %s",
                    self.settings.reid_backend,
                    self.settings.reid_model_version,
                    self.settings.animal_gate_model
                    if self.settings.animal_gate_enabled
                    else "disabled",
                    self._device,
                )
            except Exception as error:
                self._species_model = None
                self._reid_model = None
                self._animal_gate = None
                self._load_error = str(error)
                raise ModelLoadError("unable to load GPU inference models") from error

    def infer(self, request: ObservationInferenceRequest) -> ObservationInferenceResponse:
        if len(request.images) > self.settings.max_images_per_request:
            raise ValueError(
                f"requests may contain at most {self.settings.max_images_per_request} images"
            )
        if self.settings.model_mode == "mock":
            return self._mock_infer(request)

        self._ensure_models()
        images = [self.image_loader.load(str(item.s3_url)) for item in request.images]
        # A single process owns one CUDA context. Serial GPU execution keeps VRAM use
        # predictable; add containers for throughput instead of Uvicorn workers.
        with self._lock:
            assert self._species_model is not None
            assert self._reid_model is not None
            gate_scores = (
                self._animal_gate.animal_scores(images)
                if self._animal_gate is not None
                else [1.0] * len(images)
            )
            # Species classification and Re-ID run only on what passed. The gate is the
            # cheapest model in the service and the Re-ID backend the most expensive
            # (99ms per image), so rejecting first is where the saving is.
            keep = [
                index
                for index, score in enumerate(gate_scores)
                if score >= self.settings.animal_gate_threshold
            ]
            results: dict[int, tuple[list[float], list[float], list[float]]] = {}
            if keep:
                kept = [images[index] for index in keep]
                probabilities, species_embeddings = self._species_model.encode(kept)
                reid_embeddings = self._reid_model.embeddings(kept)
                results = dict(
                    zip(
                        keep,
                        zip(probabilities, reid_embeddings, species_embeddings, strict=True),
                        strict=True,
                    )
                )
        if len(keep) < len(images):
            logger.info(
                "animal gate rejected %d of %d frames (threshold %.2f)",
                len(images) - len(keep),
                len(images),
                self.settings.animal_gate_threshold,
            )

        responses = []
        for index, (item, gate_score) in enumerate(zip(request.images, gate_scores, strict=True)):
            found = results.get(index)
            if found is None:
                # Rejected: no vectors exist for this frame, and none are needed. The
                # non-animal species is what Core AI acts on.
                responses.append(
                    ImageInferenceResponse(
                        image_id=item.image_id,
                        quality_score=item.quality_score,
                        predictions=self._rejected_prediction(gate_score),
                    )
                )
                continue
            probabilities, reid_embedding, species_embedding = found
            responses.append(
                ImageInferenceResponse(
                    image_id=item.image_id,
                    quality_score=item.quality_score,
                    predictions=self._top_predictions(probabilities),
                    embedding=reid_embedding,
                    reid_embedding=self._reid_embedding(
                        reid_embedding, self.settings.reid_model_version
                    ),
                    bioclip_embedding=self._bioclip_embedding(
                        species_embedding, self.settings.bioclip_model_version
                    ),
                )
            )
        return ObservationInferenceResponse(
            species_model_version=self.settings.bioclip_model_version,
            reid_model_version=self.settings.reid_model_version,
            species_taxonomy_version=self.settings.species_taxonomy_version,
            images=responses,
        )

    def _reid_embedding(self, vector: list[float], model_version: str) -> EmbeddingVector:
        return EmbeddingVector(
            model=model_version,
            dimension=len(vector),
            preprocess_version=self.settings.embedding_preprocess_version,
            vector=vector,
        )

    def _bioclip_embedding(
        self, vector: list[float], model_version: str
    ) -> EmbeddingVector | None:
        if not self.settings.bioclip_embedding_enabled:
            return None
        return EmbeddingVector(
            model=model_version,
            dimension=len(vector),
            preprocess_version=self.settings.embedding_preprocess_version,
            vector=vector,
        )

    def _rejected_prediction(self, gate_score: float) -> list[SpeciesPrediction]:
        """The only prediction a gate-rejected frame carries.

        Reported as a species rather than a separate flag so Core AI needs no new
        branch: the label is listed in NON_ANIMAL_SPECIES_LABELS_JSON, and its existing
        handling - unknown_animal + NOT_AN_ANIMAL, withheld by detection_sink - takes
        over. No species classifier ran on this frame, so there is no runner-up to
        report; the confidence is the gate's own certainty that it is not an animal.
        """
        return [
            SpeciesPrediction(
                species=self.settings.animal_gate_reject_label,
                confidence=float(1.0 - gate_score),
            )
        ]

    def _top_predictions(self, probabilities: Sequence[float]) -> list[SpeciesPrediction]:
        ranked = sorted(enumerate(probabilities), key=lambda item: item[1], reverse=True)[:3]
        return [
            SpeciesPrediction(
                species=self.settings.classifier_labels[index], confidence=float(confidence)
            )
            for index, confidence in ranked
        ]

    def _mock_infer(self, request: ObservationInferenceRequest) -> ObservationInferenceResponse:
        default_species = (
            request.species_hint
            if request.species_hint in self.settings.species_labels
            else self.settings.species_labels[0]
        )
        responses = []
        for item in request.images:
            predictions = [SpeciesPrediction(species=default_species, confidence=0.93)]
            for species in self.settings.species_labels:
                if species != default_species:
                    predictions.append(SpeciesPrediction(species=species, confidence=0.04))
                    break
            reid_vector = _hash_embedding(
                str(item.s3_url), self.settings.gpu_reid_embedding_dimension
            )
            bioclip_vector = _hash_embedding(
                f"bioclip:{item.s3_url}", self.settings.gpu_bioclip_embedding_dimension
            )
            responses.append(
                ImageInferenceResponse(
                    image_id=item.image_id,
                    quality_score=item.quality_score,
                    predictions=predictions,
                    embedding=reid_vector,
                    reid_embedding=self._reid_embedding(reid_vector, "mock_miewid_v1"),
                    bioclip_embedding=self._bioclip_embedding(bioclip_vector, "mock_species_v1"),
                )
            )
        return ObservationInferenceResponse(
            species_model_version="mock_species_v1",
            reid_model_version="mock_miewid_v1",
            species_taxonomy_version=self.settings.species_taxonomy_version,
            images=responses,
        )
