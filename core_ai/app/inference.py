import hashlib
import math
from collections.abc import Sequence
from dataclasses import dataclass

import httpx
from pydantic import BaseModel, Field, model_validator

from app.config import get_settings


class SpeciesPrediction(BaseModel):
    species: str
    confidence: float = Field(ge=0, le=1)


class EmbeddingVector(BaseModel):
    """One model's vector plus what is needed to compare it to a stored one.

    Vectors from different models, dimensions, or preprocessing occupy different
    spaces, so these fields travel with the vector and are persisted beside it.
    """

    model: str
    dimension: int = Field(ge=1)
    preprocess_version: str
    vector: list[float] = Field(min_length=1)


class ImageInference(BaseModel):
    image_id: str
    quality_score: float = Field(ge=0, le=1)
    predictions: list[SpeciesPrediction]
    # The original unqualified Re-ID field. Kept so a GPU service predating the
    # qualified fields still parses. Null when the animal gate rejected the frame.
    embedding: list[float] | None = None
    reid_embedding: EmbeddingVector | None = None
    bioclip_embedding: EmbeddingVector | None = None


class InferenceResponse(BaseModel):
    species_model_version: str
    reid_model_version: str
    species_taxonomy_version: str
    images: list[ImageInference]

    @model_validator(mode="after")
    def backfill_reid_embedding(self) -> "InferenceResponse":
        """Give every image a qualified reid_embedding so callers need one path.

        An older GPU service returns only the bare ``embedding`` list. Describing it
        here, from the response-level model version, keeps that detail out of the
        matching and persistence code.
        """
        for image in self.images:
            if image.reid_embedding is None and image.embedding is not None:
                image.reid_embedding = EmbeddingVector(
                    model=self.reid_model_version,
                    dimension=len(image.embedding),
                    preprocess_version=get_settings().embedding_preprocess_version,
                    vector=image.embedding,
                )
        return self


@dataclass(frozen=True)
class InferenceImage:
    image_id: str
    source_url: str
    quality_score: float
    captured_at: str


class InferenceProvider:
    def infer(
        self, *, event_id: str, images: Sequence[InferenceImage], species_hint: str | None
    ) -> InferenceResponse:
        raise NotImplementedError


def _normalized_hash_embedding(source: str, dimension: int) -> list[float]:
    values: list[float] = []
    seed = source.encode("utf-8")
    counter = 0
    while len(values) < dimension:
        digest = hashlib.sha256(seed + counter.to_bytes(4, "big")).digest()
        values.extend((byte / 127.5) - 1.0 for byte in digest)
        counter += 1
    values = values[:dimension]
    norm = math.sqrt(sum(value * value for value in values))
    return [value / norm for value in values]


# Mock vectors only have to be self-consistent and stable across runs; nothing
# compares them to a real model's output. MegaDescriptor's width is used so a mock
# run looks like the default deployment.
MOCK_REID_DIMENSION = 1536


class MockInferenceProvider(InferenceProvider):
    def __init__(self) -> None:
        self.settings = get_settings()

    def infer(
        self, *, event_id: str, images: Sequence[InferenceImage], species_hint: str | None
    ) -> InferenceResponse:
        species = species_hint or "dog"
        results = [
            ImageInference(
                image_id=image.image_id,
                quality_score=image.quality_score,
                predictions=[
                    SpeciesPrediction(species=species, confidence=0.93),
                    SpeciesPrediction(species="unknown_animal", confidence=0.04),
                ],
                embedding=_normalized_hash_embedding(
                    image.source_url, MOCK_REID_DIMENSION
                ),
                # Present so shadow scoring has a second model to record in mock runs.
                bioclip_embedding=EmbeddingVector(
                    model="mock_species_v1",
                    dimension=self.settings.bioclip_embedding_dimension,
                    preprocess_version=self.settings.embedding_preprocess_version,
                    vector=_normalized_hash_embedding(
                        f"bioclip:{image.source_url}",
                        self.settings.bioclip_embedding_dimension,
                    ),
                ),
            )
            for image in images
        ]
        return InferenceResponse(
            species_model_version="mock_species_v1",
            reid_model_version="mock_reid_v1",
            species_taxonomy_version=self.settings.species_taxonomy_version,
            images=results,
        )


class HttpInferenceProvider(InferenceProvider):
    def __init__(self) -> None:
        self.settings = get_settings()
        if not self.settings.external_gpu_base_url:
            raise ValueError("EXTERNAL_GPU_BASE_URL is required when INFERENCE_PROVIDER=http")

    def infer(
        self, *, event_id: str, images: Sequence[InferenceImage], species_hint: str | None
    ) -> InferenceResponse:
        headers = {}
        if self.settings.external_gpu_api_key:
            headers["Authorization"] = f"Bearer {self.settings.external_gpu_api_key}"
        payload = {
            "event_id": event_id,
            "species_hint": species_hint,
            "tasks": ["species_classification", "reid_embedding"],
            "images": [
                {
                    "image_id": image.image_id,
                    "s3_url": image.source_url,
                    "quality_score": image.quality_score,
                    "captured_at": image.captured_at,
                }
                for image in images
            ],
        }
        endpoint = f"{self.settings.external_gpu_base_url.rstrip('/')}/v1/infer/observation"
        with httpx.Client(timeout=self.settings.external_gpu_timeout_seconds) as client:
            response = client.post(endpoint, json=payload, headers=headers)
            response.raise_for_status()
        result = InferenceResponse.model_validate(response.json())
        if result.species_taxonomy_version != self.settings.species_taxonomy_version:
            actual_version = result.species_taxonomy_version
            expected_version = self.settings.species_taxonomy_version
            raise ValueError(
                "GPU taxonomy version does not match SPECIES_TAXONOMY_VERSION "
                f"({actual_version!r} != {expected_version!r})"
            )
        expected_model = self.settings.reid_expected_model
        if expected_model and result.reid_model_version != expected_model:
            raise ValueError(
                "GPU Re-ID model does not match REID_EXPECTED_MODEL "
                f"({result.reid_model_version!r} != {expected_model!r})"
            )
        for image in result.images:
            # A vector whose stated dimension disagrees with its length would be
            # stored under a model key it does not belong to, silently poisoning the
            # gallery, so reject it at the boundary.
            for embedding in (image.reid_embedding, image.bioclip_embedding):
                if embedding is not None and len(embedding.vector) != embedding.dimension:
                    raise ValueError(
                        f"GPU embedding for model {embedding.model!r} states dimension "
                        f"{embedding.dimension} but carries {len(embedding.vector)} values"
                    )
            if (
                image.bioclip_embedding is not None
                and image.bioclip_embedding.dimension
                != self.settings.bioclip_embedding_dimension
            ):
                raise ValueError(
                    "GPU BioCLIP embedding dimension does not match "
                    "BIOCLIP_EMBEDDING_DIMENSION"
                )
        return result


def get_inference_provider() -> InferenceProvider:
    provider = get_settings().inference_provider.lower()
    if provider == "mock":
        return MockInferenceProvider()
    if provider == "http":
        return HttpInferenceProvider()
    raise ValueError(f"Unsupported INFERENCE_PROVIDER: {provider}")
