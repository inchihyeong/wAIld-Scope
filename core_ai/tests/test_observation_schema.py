import pytest
from pydantic import ValidationError

from app.schemas import ObservationInput


def _payload(**overrides) -> dict:
    base = {
        "event_id": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
        "schema_version": 1,
        "device_id": "JIRI-CAM-01",
        "track_id": 86260,
        "species_candidate": "asiatic_black_bear",
        "species_confidence": 0.743,
        "edge_taxonomy_version": "wildlife-edge-demo-v1",
        "first_seen_at": "2026-06-15T07:49:56+09:00",
        "last_seen_at": "2026-06-15T07:49:57.761000+09:00",
        "duration_ms": 1761,
        "frame_count": 112,
        "valid_frame_count": 101,
        "gps": {"latitude": 35.336867, "longitude": 127.73181},
        "environment": {"temperature_c": 18.4, "humidity_percent": 81.2},
        "representative_images": [
            {
                "s3_key": (
                    "demo/medallion/date=2026-06-15/device=JIRI-CAM-01/"
                    "50d4f594-d6a0-5f47-a98e-4d09dd6e4866/01.jpg"
                ),
                "file_name": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866_01.jpg",
                "captured_at": "2026-06-15T07:49:56+09:00",
                "detection_confidence": 0.803,
                "quality_score": 0.778,
                "bbox": {"x_min": 0.31, "y_min": 0.42, "x_max": 0.58, "y_max": 0.77},
                "frame_width_px": 1920,
                "frame_height_px": 1080,
            }
        ],
        "processing_status": "READY_FOR_CORE_AI",
    }
    base.update(overrides)
    return base


def test_observation_accepts_bbox_and_environment() -> None:
    observation = ObservationInput.model_validate(_payload())
    image = observation.representative_images[0]
    assert image.bbox is not None
    assert image.bbox.x_max > image.bbox.x_min
    assert observation.environment is not None
    assert observation.environment.humidity_percent == 81.2


def test_observation_allows_missing_bbox_for_old_firmware() -> None:
    payload = _payload()
    for image in payload["representative_images"]:
        image.pop("bbox")
        image.pop("frame_width_px")
        image.pop("frame_height_px")

    observation = ObservationInput.model_validate(payload)
    assert observation.representative_images[0].bbox is None


def test_observation_requires_gps_and_environment() -> None:
    without_gps = _payload()
    without_gps.pop("gps")
    with pytest.raises(ValidationError):
        ObservationInput.model_validate(without_gps)

    without_environment = _payload()
    without_environment.pop("environment")
    with pytest.raises(ValidationError):
        ObservationInput.model_validate(without_environment)

    # A failed sensor reports null readings instead of dropping the object.
    broken_sensor = _payload(
        environment={"temperature_c": None, "humidity_percent": None}
    )
    observation = ObservationInput.model_validate(broken_sensor)
    assert observation.environment.temperature_c is None


def test_observation_rejects_inverted_bbox() -> None:
    payload = _payload()
    payload["representative_images"][0]["bbox"] = {
        "x_min": 0.6,
        "y_min": 0.4,
        "x_max": 0.3,
        "y_max": 0.8,
    }
    with pytest.raises(ValidationError, match="bounding box"):
        ObservationInput.model_validate(payload)


def test_observation_rejects_out_of_range_environment() -> None:
    payload = _payload(environment={"humidity_percent": 130.0})
    with pytest.raises(ValidationError):
        ObservationInput.model_validate(payload)
