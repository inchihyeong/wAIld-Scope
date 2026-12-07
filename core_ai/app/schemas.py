import uuid
from datetime import datetime
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class Gps(BaseModel):
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)


class BoundingBox(BaseModel):
    """Detection box normalized to the original frame.

    Coordinates are fractions of frame width/height in [0, 1], so consumers can
    redraw the box on any rendition without knowing the sensor resolution.
    """

    model_config = ConfigDict(extra="forbid")

    x_min: float = Field(ge=0, le=1)
    y_min: float = Field(ge=0, le=1)
    x_max: float = Field(ge=0, le=1)
    y_max: float = Field(ge=0, le=1)

    @model_validator(mode="after")
    def validate_box(self) -> "BoundingBox":
        if self.x_max <= self.x_min or self.y_max <= self.y_min:
            raise ValueError("bounding box max coordinates must exceed min coordinates")
        return self


class EnvironmentReading(BaseModel):
    """Ambient sensor reading shared by camera observations and robot telemetry."""

    model_config = ConfigDict(extra="forbid")

    temperature_c: float | None = Field(default=None, ge=-50, le=100)
    humidity_percent: float | None = Field(default=None, ge=0, le=100)


class RepresentativeImage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    s3_key: str = Field(min_length=1, max_length=1024)
    file_name: str | None = Field(default=None, max_length=512)
    captured_at: datetime
    detection_confidence: float = Field(ge=0, le=1)
    quality_score: float = Field(ge=0, le=1)
    # Box of the detected animal in the ORIGINAL frame, not the crop.
    bbox: BoundingBox | None = None
    frame_width_px: int | None = Field(default=None, ge=1)
    frame_height_px: int | None = Field(default=None, ge=1)


class ObservationInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    event_id: uuid.UUID | None = None
    schema_version: int = Field(default=1, ge=1)
    device_id: str = Field(min_length=1, max_length=128)
    track_id: int = Field(ge=0)
    species_candidate: str | None = Field(default=None, max_length=128)
    species_confidence: float | None = Field(default=None, ge=0, le=1)
    edge_taxonomy_version: str | None = Field(default=None, min_length=1, max_length=128)
    first_seen_at: datetime
    last_seen_at: datetime
    duration_ms: int = Field(ge=0)
    frame_count: int = Field(ge=0)
    valid_frame_count: int = Field(ge=0)
    # Required: fixed cameras send their installed coordinates, roving robots
    # send the last valid fix. An observation without a location cannot feed
    # the region Gold products.
    gps: Gps
    # Required as an object; a failed sensor sends null values inside rather
    # than dropping the observation.
    environment: EnvironmentReading
    representative_images: list[RepresentativeImage] = Field(min_length=1, max_length=5)
    processing_status: Literal["READY_FOR_CORE_AI"]

    @model_validator(mode="after")
    def validate_times(self) -> "ObservationInput":
        times = [self.first_seen_at, self.last_seen_at]
        times.extend(image.captured_at for image in self.representative_images)
        if any(item.tzinfo is None or item.utcoffset() is None for item in times):
            raise ValueError(
                "all timestamps must include an ISO 8601 timezone offset, for example +09:00"
            )
        if self.last_seen_at < self.first_seen_at:
            raise ValueError("last_seen_at must be on or after first_seen_at")
        if self.valid_frame_count > self.frame_count:
            raise ValueError("valid_frame_count cannot exceed frame_count")
        return self


class IngestResponse(BaseModel):
    event_id: uuid.UUID
    analysis_status: str
    duplicate: bool


class Candidate(BaseModel):
    animal_id: str
    similarity: float


class ObservationResponse(BaseModel):
    event_id: uuid.UUID
    device_id: str
    track_id: int
    analysis_status: str
    species: str | None
    species_confidence: float | None
    species_status: str | None
    animal_id: str | None
    identity_status: str | None
    identity_similarity: float | None
    failure_reason: str | None
    candidates: list[Candidate] = []


class Vector3(BaseModel):
    model_config = ConfigDict(extra="forbid")

    x: float
    y: float
    z: float


class RobotLocation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    altitude_m: float | None = None
    accuracy_m: float | None = Field(default=None, ge=0)
    heading_deg: float | None = Field(default=None, ge=0, lt=360)


class RobotImu(BaseModel):
    model_config = ConfigDict(extra="forbid")

    acceleration_mps2: Vector3 | None = None
    angular_velocity_dps: Vector3 | None = None
    magnetic_field_ut: Vector3 | None = None


class RobotOrientation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    roll_deg: float | None = Field(default=None, ge=-180, le=180)
    pitch_deg: float | None = Field(default=None, ge=-90, le=90)
    yaw_deg: float | None = Field(default=None, ge=0, lt=360)
    slope_deg: float | None = Field(default=None, ge=0, le=90)


class RobotMotion(BaseModel):
    model_config = ConfigDict(extra="forbid")

    speed_mps: float | None = Field(default=None, ge=0)
    linear_acceleration_mps2: float | None = None
    distance_m: float | None = Field(default=None, ge=0)
    motion_state: Literal["STOPPED", "MOVING", "TURNING", "UNKNOWN"] = "UNKNOWN"


# Backward-compatible alias: robot telemetry and camera observations share the
# same ambient reading shape.
RobotEnvironment = EnvironmentReading


class RobotPower(BaseModel):
    model_config = ConfigDict(extra="forbid")

    battery_percent: float | None = Field(default=None, ge=0, le=100)
    battery_voltage: float | None = Field(default=None, ge=0)


class RobotSystem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    cpu_temperature_c: float | None = Field(default=None, ge=-40, le=150)
    signal_strength_dbm: float | None = Field(default=None, ge=-200, le=0)
    sensor_status: Literal["NORMAL", "WARNING", "CRITICAL", "UNKNOWN"] = "UNKNOWN"


class RobotTelemetrySample(BaseModel):
    model_config = ConfigDict(extra="forbid")

    telemetry_id: uuid.UUID | None = None
    sequence: int = Field(ge=0)
    captured_at: datetime
    location: RobotLocation | None = None
    imu: RobotImu | None = None
    orientation: RobotOrientation | None = None
    motion: RobotMotion | None = None
    environment: RobotEnvironment | None = None
    power: RobotPower | None = None
    system: RobotSystem | None = None

    @model_validator(mode="after")
    def validate_sample(self) -> "RobotTelemetrySample":
        if self.captured_at.tzinfo is None or self.captured_at.utcoffset() is None:
            raise ValueError("captured_at must include an ISO 8601 timezone offset")
        measurements = (
            self.location,
            self.imu,
            self.orientation,
            self.motion,
            self.environment,
            self.power,
            self.system,
        )
        if all(item is None for item in measurements):
            raise ValueError("at least one telemetry measurement group is required")
        return self


class RobotTelemetryBatchInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    batch_id: uuid.UUID | None = None
    schema_version: int = Field(default=1, ge=1)
    device_id: str = Field(min_length=1, max_length=128)
    samples: list[RobotTelemetrySample] = Field(min_length=1, max_length=300)


class RobotTelemetryIngestResponse(BaseModel):
    batch_id: uuid.UUID
    accepted_count: int
    duplicate_count: int


# Kept in sync with the dbt accepted_values tests on
# silver_robot_operation_events: a value outside these lists would be silently
# ignored by every countIf aggregate, so it must be rejected at ingestion.
RobotOperationEventType = Literal[
    "MISSION_STARTED",
    "MISSION_COMPLETED",
    "MISSION_FAILED",
    "COMMAND_SENT",
    "COMMAND_ACKED",
    "COMMAND_FAILED",
    "CHARGING_STARTED",
    "CHARGING_COMPLETED",
    "FAULT_RAISED",
    "FAULT_CLEARED",
    "EMERGENCY_STOP",
]
RobotOperationSeverity = Literal["INFO", "WARNING", "ERROR", "CRITICAL"]


class RobotOperationEventInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    # Required: the producer (for example a transactional outbox row) owns the
    # idempotency key so retries always resend the same event_id.
    event_id: uuid.UUID
    occurred_at: datetime
    event_type: RobotOperationEventType
    mission_id: uuid.UUID | None = None
    command_id: uuid.UUID | None = None
    severity: RobotOperationSeverity = "INFO"
    payload: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def validate_event(self) -> "RobotOperationEventInput":
        if self.occurred_at.tzinfo is None or self.occurred_at.utcoffset() is None:
            raise ValueError("occurred_at must include an ISO 8601 timezone offset")
        return self


class RobotOperationEventBatchInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    schema_version: int = Field(default=1, ge=1)
    device_id: str = Field(min_length=1, max_length=128)
    events: list[RobotOperationEventInput] = Field(min_length=1, max_length=500)


class RobotOperationEventIngestResponse(BaseModel):
    accepted_count: int
    duplicate_count: int
