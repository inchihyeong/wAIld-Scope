from datetime import datetime
from uuid import UUID, uuid4

import pytest
from pydantic import ValidationError

from app.schemas import RobotTelemetryBatchInput
from app.telemetry import TelemetryConflictError, ingest_robot_telemetry


def _payload(telemetry_id: UUID | None = None) -> RobotTelemetryBatchInput:
    return RobotTelemetryBatchInput.model_validate(
        {
            "device_id": "ROBOT_01",
            "samples": [
                {
                    "telemetry_id": str(telemetry_id) if telemetry_id else None,
                    "sequence": 42,
                    "captured_at": "2026-07-28T14:32:10.235+09:00",
                    "location": {
                        "latitude": 35.3221,
                        "longitude": 127.7302,
                        "accuracy_m": 1.8,
                    },
                    "imu": {
                        "acceleration_mps2": {"x": 0.1, "y": -0.2, "z": 9.8},
                        "angular_velocity_dps": {"x": 0.2, "y": 0.1, "z": 1.4},
                        "magnetic_field_ut": {"x": 31.2, "y": 4.5, "z": -38.1},
                    },
                    "orientation": {
                        "roll_deg": 1.2,
                        "pitch_deg": -2.4,
                        "yaw_deg": 87.1,
                        "slope_deg": 2.7,
                    },
                    "motion": {
                        "speed_mps": 1.4,
                        "linear_acceleration_mps2": 0.3,
                        "distance_m": 1042.7,
                        "motion_state": "MOVING",
                    },
                    "environment": {
                        "temperature_c": 27.4,
                        "humidity_percent": 68.2,
                    },
                    "power": {"battery_percent": 76.5, "battery_voltage": 23.8},
                    "system": {
                        "cpu_temperature_c": 54.2,
                        "signal_strength_dbm": -67,
                        "sensor_status": "NORMAL",
                    },
                }
            ],
        }
    )


class FakeClickHouse:
    def __init__(self) -> None:
        self.payloads: dict[UUID, str] = {}
        self.writes: list[tuple[UUID, str, list]] = []

    def get_robot_telemetry_payloads(self, ids: list[UUID]) -> dict[UUID, str]:
        return {item: self.payloads[item] for item in ids if item in self.payloads}

    def write_robot_telemetry_batch(self, batch_id: UUID, device_id: str, samples: list) -> None:
        self.writes.append((batch_id, device_id, samples))
        self.payloads.update({item.telemetry_id: item.payload_json for item in samples})


def test_ingest_generates_stable_ids_and_deduplicates_retry() -> None:
    clickhouse = FakeClickHouse()
    payload = _payload()

    first = ingest_robot_telemetry(clickhouse, payload)
    second = ingest_robot_telemetry(clickhouse, payload)

    assert first.batch_id == second.batch_id
    assert first.accepted_count == 1
    assert first.duplicate_count == 0
    assert second.accepted_count == 0
    assert second.duplicate_count == 1
    assert len(clickhouse.writes) == 1


def test_ingest_rejects_same_id_with_different_content() -> None:
    telemetry_id = uuid4()
    clickhouse = FakeClickHouse()
    first = _payload(telemetry_id)
    ingest_robot_telemetry(clickhouse, first)

    changed = first.model_copy(
        update={
            "samples": [
                first.samples[0].model_copy(
                    update={"captured_at": datetime.fromisoformat("2026-07-28T14:33:10+09:00")}
                )
            ]
        }
    )
    with pytest.raises(TelemetryConflictError, match="different content"):
        ingest_robot_telemetry(clickhouse, changed)


def test_sample_requires_timezone_and_measurements() -> None:
    with pytest.raises(ValidationError):
        RobotTelemetryBatchInput.model_validate(
            {
                "device_id": "ROBOT_01",
                "samples": [{"sequence": 1, "captured_at": "2026-07-28T14:32:10"}],
            }
        )
