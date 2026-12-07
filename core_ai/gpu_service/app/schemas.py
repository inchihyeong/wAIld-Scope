from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import AnyHttpUrl, BaseModel, Field, field_validator, model_validator

InferenceTask = Literal["species_classification", "reid_embedding"]


class InferenceImageRequest(BaseModel):
    image_id: str = Field(min_length=1, max_length=100)
    s3_url: AnyHttpUrl
    quality_score: float = Field(ge=0, le=1)
    captured_at: datetime

    @field_validator("captured_at")
    @classmethod
    def require_timezone(cls, value: datetime) -> datetime:
        if value.tzinfo is None or value.utcoffset() is None:
            raise ValueError("captured_at must include a timezone offset")
        return value


class ObservationInferenceRequest(BaseModel):
    event_id: UUID
    species_hint: str | None = Field(default=None, max_length=100)
    tasks: list[InferenceTask] = Field(min_length=2, max_length=2)
    images: list[InferenceImageRequest] = Field(min_length=1, max_length=20)

    @field_validator("tasks")
    @classmethod
    def require_both_tasks(cls, value: list[InferenceTask]) -> list[InferenceTask]:
        if set(value) != {"species_classification", "reid_embedding"} or len(value) != 2:
            raise ValueError(
                "tasks must contain species_classification and reid_embedding exactly once"
            )
        return value

    @field_validator("images")
    @classmethod
    def unique_image_ids(cls, value: list[InferenceImageRequest]) -> list[InferenceImageRequest]:
        ids = [image.image_id for image in value]
        if len(set(ids)) != len(ids):
            raise ValueError("image_id values must be unique within one request")
        return value


class SpeciesPrediction(BaseModel):
    species: str
    confidence: float = Field(ge=0, le=1)


class EmbeddingVector(BaseModel):
    """One model's image embedding plus everything needed to compare it later.

    Vectors from different models, dimensions, or preprocessing pipelines live in
    different spaces, so a stored vector is meaningless without these three fields.
    """

    model: str = Field(min_length=1, max_length=200)
    dimension: int = Field(ge=1)
    preprocess_version: str = Field(min_length=1, max_length=64)
    vector: list[float] = Field(min_length=1)

    @model_validator(mode="after")
    def dimension_matches_vector(self) -> "EmbeddingVector":
        if len(self.vector) != self.dimension:
            raise ValueError("embedding dimension does not match the vector length")
        return self


class ImageInferenceResponse(BaseModel):
    image_id: str
    quality_score: float = Field(ge=0, le=1)
    predictions: list[SpeciesPrediction] = Field(min_length=1)
    # Unqualified Re-ID vector kept for clients written against the original
    # contract. New clients should read reid_embedding instead.
    #
    # Null when the animal gate rejected the frame: no species or Re-ID model runs
    # on it, so there is nothing to report. Core AI reads the non-animal species
    # prediction and never looks for a vector on such a frame.
    embedding: list[float] | None = None
    reid_embedding: EmbeddingVector | None = None
    # Absent when BIOCLIP_EMBEDDING_ENABLED is false.
    bioclip_embedding: EmbeddingVector | None = None


class ObservationInferenceResponse(BaseModel):
    species_model_version: str
    reid_model_version: str
    species_taxonomy_version: str
    images: list[ImageInferenceResponse]


class HealthResponse(BaseModel):
    status: Literal["ready", "not_loaded", "failed"]
    model_mode: str
    device: str
    cuda_available: bool
    embedding_dimension: int
    species_model_version: str
    reid_model_version: str
    species_taxonomy_version: str
    bioclip_embedding_enabled: bool
    bioclip_embedding_dimension: int
    embedding_preprocess_version: str
    detail: str | None = None
