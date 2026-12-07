"""Create deterministic robot telemetry Bronze rows for local demonstrations."""

import argparse
import json
import math
import uuid
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta, timezone

from app.clickhouse import ClickHouseWriter
from app.schemas import RobotTelemetrySample
from app.telemetry import canonical_telemetry_payload

# The reporting day of every daily Gold model is Asia/Seoul, so demo data is
# generated on KST-native days. KST has no DST, so a fixed offset is exact and
# avoids a tzdata dependency. Storage stays UTC; only generation shifts.
KST = timezone(timedelta(hours=9), "KST")

TELEMETRY_DEMO_NAMESPACE = uuid.UUID("6e4752b8-73df-5e36-a9d6-1f30b74cfbcf")
DEMO_ROBOTS = (
    ("JIRI-ROBOT-01", 35.3221, 127.7302, 142.0),
    ("JIRI-ROBOT-02", 35.3368, 127.7114, 167.0),
    ("SEOUL-DEMO-ROBOT-01", 37.5665, 126.9780, 38.0),
)


@dataclass(frozen=True)
class TelemetryDemoRecord:
    telemetry_id: uuid.UUID
    batch_id: uuid.UUID
    received_at: datetime
    device_id: str
    sample: RobotTelemetrySample
    payload_json: str


def generate_telemetry_demo_records(
    *,
    start_date: date,
    days: int = 7,
    interval_minutes: int = 30,
) -> list[TelemetryDemoRecord]:
    if days < 1:
        raise ValueError("days must be at least 1")
    if interval_minutes < 1 or interval_minutes > 1440:
        raise ValueError("interval_minutes must be between 1 and 1440")

    minute_offsets = list(range(0, 1440, interval_minutes))
    records: list[TelemetryDemoRecord] = []
    for device_index, (device_id, base_lat, base_lng, base_altitude) in enumerate(
        DEMO_ROBOTS
    ):
        odometer_m = 12_000.0 + device_index * 4_000
        for day_offset in range(days):
            observed_date = start_date + timedelta(days=day_offset)
            batch_id = uuid.uuid5(
                TELEMETRY_DEMO_NAMESPACE,
                f"batch:{device_id}:{observed_date.isoformat()}",
            )
            for slot, minute_offset in enumerate(minute_offsets):
                sequence = day_offset * len(minute_offsets) + slot
                captured_at = datetime.combine(observed_date, time(), tzinfo=KST) + timedelta(
                    minutes=minute_offset
                )
                hour = captured_at.hour + captured_at.minute / 60
                phase = (sequence + device_index * 5) / 7
                is_operating = 6 <= hour <= 20 and sequence % 9 != 0
                is_turning = is_operating and sequence % 7 == 0
                speed_mps = (
                    round(0.65 + abs(math.sin(phase)) * 1.35, 3)
                    if is_operating
                    else 0.0
                )
                linear_acceleration = (
                    4.2
                    if sequence % 53 == 0
                    else round(math.sin(phase * 1.7) * 0.85, 3)
                )
                odometer_m += speed_mps * interval_minutes * 60

                slope_deg = (
                    22.0
                    if sequence % 47 == 0
                    else round(2.0 + abs(math.sin(phase * 0.8)) * 10.0, 3)
                )
                roll_deg = round(math.sin(phase * 0.9) * min(slope_deg, 14), 3)
                pitch_deg = round(math.cos(phase * 0.8) * min(slope_deg, 12), 3)
                yaw_deg = round((sequence * 17.5 + device_index * 41) % 360, 3)

                location = None
                if sequence % 19 != 0:
                    location = {
                        "latitude": round(
                            base_lat + math.sin(phase) * 0.004 + day_offset * 0.0001,
                            6,
                        ),
                        "longitude": round(
                            base_lng + math.cos(phase) * 0.004 - day_offset * 0.0001,
                            6,
                        ),
                        "altitude_m": round(
                            base_altitude + math.sin(phase * 0.8) * 18,
                            2,
                        ),
                        "accuracy_m": round(1.2 + (sequence % 6) * 0.4, 2),
                        "heading_deg": yaw_deg,
                    }

                temperature_c = round(
                    20.0 + device_index * 1.2 + math.sin((hour - 7) / 24 * math.tau) * 8,
                    2,
                )
                humidity_percent = round(
                    67.0 - math.sin((hour - 7) / 24 * math.tau) * 18 + device_index,
                    2,
                )
                battery_percent = round(
                    max(12.0, 98.0 - (minute_offset / 1440) * 74 - device_index * 2),
                    2,
                )
                cpu_temperature_c = round(46 + speed_mps * 7 + (sequence % 5), 2)
                if sequence % 173 == 0:
                    sensor_status = "CRITICAL"
                elif battery_percent < 28 or slope_deg >= 20 or sequence % 61 == 0:
                    sensor_status = "WARNING"
                else:
                    sensor_status = "NORMAL"

                telemetry_id = uuid.uuid5(
                    TELEMETRY_DEMO_NAMESPACE,
                    f"sample:{device_id}:{captured_at.isoformat()}",
                )
                sample = RobotTelemetrySample.model_validate(
                    {
                        "telemetry_id": telemetry_id,
                        "sequence": sequence,
                        "captured_at": captured_at,
                        "location": location,
                        "imu": {
                            "acceleration_mps2": {
                                "x": linear_acceleration,
                                "y": round(math.cos(phase) * 0.4, 3),
                                "z": round(9.81 + math.sin(phase) * 0.12, 3),
                            },
                            "angular_velocity_dps": {
                                "x": round(math.sin(phase) * 2.4, 3),
                                "y": round(math.cos(phase) * 2.1, 3),
                                "z": 14.0 if is_turning else round(speed_mps * 1.8, 3),
                            },
                            "magnetic_field_ut": {
                                "x": round(29 + math.sin(phase) * 5, 3),
                                "y": round(5 + math.cos(phase) * 4, 3),
                                "z": round(-39 + math.sin(phase * 0.4) * 3, 3),
                            },
                        },
                        "orientation": {
                            "roll_deg": roll_deg,
                            "pitch_deg": pitch_deg,
                            "yaw_deg": yaw_deg,
                            "slope_deg": slope_deg,
                        },
                        "motion": {
                            "speed_mps": speed_mps,
                            "linear_acceleration_mps2": linear_acceleration,
                            "distance_m": round(odometer_m, 2),
                            "motion_state": (
                                "TURNING"
                                if is_turning
                                else "MOVING"
                                if is_operating
                                else "STOPPED"
                            ),
                        },
                        "environment": {
                            "temperature_c": temperature_c,
                            "humidity_percent": humidity_percent,
                        },
                        "power": {
                            "battery_percent": battery_percent,
                            "battery_voltage": round(20.5 + battery_percent * 0.045, 2),
                        },
                        "system": {
                            "cpu_temperature_c": cpu_temperature_c,
                            "signal_strength_dbm": float(-52 - sequence % 35),
                            "sensor_status": sensor_status,
                        },
                    }
                )
                records.append(
                    TelemetryDemoRecord(
                        telemetry_id=telemetry_id,
                        batch_id=batch_id,
                        received_at=captured_at + timedelta(seconds=5),
                        device_id=device_id,
                        sample=sample,
                        payload_json=canonical_telemetry_payload(sample),
                    )
                )
    return records


def seed_telemetry_demo_data(
    *,
    clickhouse: ClickHouseWriter,
    records: list[TelemetryDemoRecord],
) -> dict[str, int]:
    clickhouse.ensure_robot_telemetry_table()
    telemetry_ids = [str(record.telemetry_id) for record in records]
    existing_rows = clickhouse.client.query(
        """
        SELECT DISTINCT toString(telemetry_id)
        FROM bronze_robot_telemetry_events
        WHERE toString(telemetry_id) IN {telemetry_ids:Array(String)}
        """,
        parameters={"telemetry_ids": telemetry_ids},
    ).result_rows
    existing_ids = {str(row[0]) for row in existing_rows}
    pending = [record for record in records if str(record.telemetry_id) not in existing_ids]
    if pending:
        clickhouse.client.insert(
            "bronze_robot_telemetry_events",
            [
                [
                    record.telemetry_id,
                    record.batch_id,
                    record.received_at,
                    record.device_id,
                    record.sample.captured_at,
                    record.sample.sequence,
                    record.payload_json,
                ]
                for record in pending
            ],
            column_names=[
                "telemetry_id",
                "batch_id",
                "received_at",
                "device_id",
                "captured_at",
                "sequence",
                "payload",
            ],
        )
    return {
        "generated": len(records),
        "bronze_inserted": len(pending),
        "bronze_already_present": len(records) - len(pending),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--start-date", type=date.fromisoformat, default=date(2026, 7, 22))
    parser.add_argument("--days", type=int, default=7)
    parser.add_argument("--interval-minutes", type=int, default=30)
    args = parser.parse_args()

    records = generate_telemetry_demo_records(
        start_date=args.start_date,
        days=args.days,
        interval_minutes=args.interval_minutes,
    )
    result = seed_telemetry_demo_data(clickhouse=ClickHouseWriter(), records=records)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
