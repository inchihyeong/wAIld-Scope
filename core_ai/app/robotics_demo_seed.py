"""Create deterministic robot mission, command, charging, and fault demo events."""

import argparse
import json
import uuid
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta
from typing import Any

from app.clickhouse import ClickHouseWriter
from app.telemetry_demo_seed import DEMO_ROBOTS, KST

ROBOTICS_DEMO_NAMESPACE = uuid.UUID("2b9c6174-5ba8-589b-8e36-88743214d8f1")


@dataclass(frozen=True)
class RobotOperationDemoEvent:
    event_id: uuid.UUID
    occurred_at: datetime
    received_at: datetime
    device_id: str
    event_type: str
    mission_id: uuid.UUID | None
    command_id: uuid.UUID | None
    severity: str
    payload: dict[str, Any]

    @property
    def payload_json(self) -> str:
        return json.dumps(
            self.payload,
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        )


def _id(kind: str, *parts: object) -> uuid.UUID:
    value = ":".join(str(part) for part in parts)
    return uuid.uuid5(ROBOTICS_DEMO_NAMESPACE, f"{kind}:{value}")


def _event(
    *,
    device_id: str,
    event_type: str,
    occurred_at: datetime,
    mission_id: uuid.UUID | None = None,
    command_id: uuid.UUID | None = None,
    severity: str = "INFO",
    payload: dict[str, Any] | None = None,
) -> RobotOperationDemoEvent:
    event_id = _id(
        "event",
        device_id,
        occurred_at.isoformat(),
        event_type,
        mission_id or "",
        command_id or "",
    )
    return RobotOperationDemoEvent(
        event_id=event_id,
        occurred_at=occurred_at,
        received_at=occurred_at + timedelta(seconds=2 + event_id.int % 5),
        device_id=device_id,
        event_type=event_type,
        mission_id=mission_id,
        command_id=command_id,
        severity=severity,
        payload=payload or {},
    )


def generate_robotics_demo_events(
    *,
    start_date: date,
    days: int = 7,
) -> list[RobotOperationDemoEvent]:
    if days < 1:
        raise ValueError("days must be at least 1")

    events: list[RobotOperationDemoEvent] = []
    mission_types = ("PATROL", "WILDLIFE_SURVEY")
    command_types = ("START_AUTONOMOUS_MISSION", "START_SURVEY_ROUTE")
    for device_index, (device_id, _, _, _) in enumerate(DEMO_ROBOTS):
        for day_offset in range(days):
            observed_date = start_date + timedelta(days=day_offset)
            day_start = datetime.combine(observed_date, time(), tzinfo=KST)

            for mission_slot, start_hour in enumerate((7, 13)):
                mission_id = _id("mission", device_id, observed_date, mission_slot)
                command_id = _id("command", device_id, observed_date, mission_slot)
                mission_started_at = day_start + timedelta(hours=start_hour)
                command_sent_at = mission_started_at - timedelta(minutes=1)
                command_failed = (day_offset * 3 + device_index + mission_slot) % 17 == 0
                mission_failed = (
                    day_offset + device_index * 2 + mission_slot
                ) % 11 == 0
                duration_seconds = 3_900 + (
                    day_offset * 137 + device_index * 251 + mission_slot * 311
                ) % 2_400
                planned_distance_m = 2_800 + mission_slot * 1_250 + device_index * 180
                actual_distance_m = round(
                    planned_distance_m * (0.42 if mission_failed else 0.96),
                    1,
                )
                latency_ms = 85 + (
                    day_offset * 19 + device_index * 31 + mission_slot * 47
                ) % 420

                common_payload = {
                    "mission_type": mission_types[mission_slot],
                    "route_id": f"ROUTE-{device_index + 1:02d}-{mission_slot + 1:02d}",
                    "planned_distance_m": planned_distance_m,
                }
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="COMMAND_SENT",
                        occurred_at=command_sent_at,
                        mission_id=mission_id,
                        command_id=command_id,
                        payload={
                            **common_payload,
                            "command_type": command_types[mission_slot],
                        },
                    )
                )
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="COMMAND_FAILED" if command_failed else "COMMAND_ACKED",
                        occurred_at=command_sent_at + timedelta(milliseconds=latency_ms),
                        mission_id=mission_id,
                        command_id=command_id,
                        severity="ERROR" if command_failed else "INFO",
                        payload={
                            **common_payload,
                            "command_type": command_types[mission_slot],
                            "latency_ms": latency_ms,
                            "failure_code": "CONTROL_TIMEOUT" if command_failed else None,
                        },
                    )
                )
                # A robot never starts a mission whose start command timed out,
                # so a failed command produces no mission events at all.
                if command_failed:
                    continue
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="MISSION_STARTED",
                        occurred_at=mission_started_at,
                        mission_id=mission_id,
                        command_id=command_id,
                        payload=common_payload,
                    )
                )
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="MISSION_FAILED" if mission_failed else "MISSION_COMPLETED",
                        occurred_at=mission_started_at
                        + timedelta(seconds=duration_seconds),
                        mission_id=mission_id,
                        command_id=command_id,
                        severity="ERROR" if mission_failed else "INFO",
                        payload={
                            **common_payload,
                            "actual_distance_m": actual_distance_m,
                            "duration_seconds": duration_seconds,
                            "failure_code": "ROUTE_BLOCKED" if mission_failed else None,
                        },
                    )
                )

            charging_started_at = day_start + timedelta(hours=20, minutes=30)
            charging_id = _id("charging", device_id, observed_date)
            battery_start = 17 + (day_offset + device_index) % 9
            battery_end = 91 + (day_offset + device_index) % 7
            charging_duration_seconds = 5_100 + (day_offset + device_index) % 600
            events.append(
                _event(
                    device_id=device_id,
                    event_type="CHARGING_STARTED",
                    occurred_at=charging_started_at,
                    command_id=charging_id,
                    payload={"battery_start_percent": battery_start},
                )
            )
            events.append(
                _event(
                    device_id=device_id,
                    event_type="CHARGING_COMPLETED",
                    occurred_at=charging_started_at
                    + timedelta(seconds=charging_duration_seconds),
                    command_id=charging_id,
                    payload={
                        "battery_start_percent": battery_start,
                        "battery_end_percent": battery_end,
                        "duration_seconds": charging_duration_seconds,
                    },
                )
            )

            if (day_offset + device_index) % 4 == 0:
                fault_id = _id("fault", device_id, observed_date)
                fault_started_at = day_start + timedelta(hours=10, minutes=15)
                critical = (day_offset + device_index) % 8 == 0
                fault_payload = {
                    "fault_id": str(fault_id),
                    "fault_code": "MOTOR_OVERCURRENT" if critical else "GPS_DEGRADED",
                    "fault_component": "DRIVE_MOTOR" if critical else "GNSS",
                    "message": (
                        "drive motor current exceeded limit"
                        if critical
                        else "GNSS accuracy exceeded warning threshold"
                    ),
                }
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="FAULT_RAISED",
                        occurred_at=fault_started_at,
                        severity="CRITICAL" if critical else "WARNING",
                        payload=fault_payload,
                    )
                )
                if critical:
                    events.append(
                        _event(
                            device_id=device_id,
                            event_type="EMERGENCY_STOP",
                            occurred_at=fault_started_at + timedelta(seconds=3),
                            severity="CRITICAL",
                            payload=fault_payload,
                        )
                    )
                events.append(
                    _event(
                        device_id=device_id,
                        event_type="FAULT_CLEARED",
                        occurred_at=fault_started_at
                        + timedelta(minutes=18 if critical else 7),
                        payload={**fault_payload, "resolved": True},
                    )
                )

    # Deterministic open tail on the final day: one in-flight mission and one
    # uncleared fault. Live logs always contain unfinished work, so the demo
    # keeps the in-progress surfaces (gold_robot_operation_status, fault
    # history is_open) populated and proves the pipeline accepts open states.
    last_date = start_date + timedelta(days=days - 1)
    last_day_start = datetime.combine(last_date, time(), tzinfo=KST)

    night_device_id = DEMO_ROBOTS[0][0]
    night_mission_id = _id("mission", night_device_id, last_date, "night-open")
    night_command_id = _id("command", night_device_id, last_date, "night-open")
    night_payload = {
        "mission_type": "NIGHT_SURVEY",
        "route_id": "ROUTE-01-03",
        "planned_distance_m": 1_900,
    }
    night_command_sent_at = last_day_start + timedelta(hours=22, minutes=29)
    events.append(
        _event(
            device_id=night_device_id,
            event_type="COMMAND_SENT",
            occurred_at=night_command_sent_at,
            mission_id=night_mission_id,
            command_id=night_command_id,
            payload={**night_payload, "command_type": "START_SURVEY_ROUTE"},
        )
    )
    events.append(
        _event(
            device_id=night_device_id,
            event_type="COMMAND_ACKED",
            occurred_at=night_command_sent_at + timedelta(milliseconds=142),
            mission_id=night_mission_id,
            command_id=night_command_id,
            payload={
                **night_payload,
                "command_type": "START_SURVEY_ROUTE",
                "latency_ms": 142,
                "failure_code": None,
            },
        )
    )
    events.append(
        _event(
            device_id=night_device_id,
            event_type="MISSION_STARTED",
            occurred_at=last_day_start + timedelta(hours=22, minutes=30),
            mission_id=night_mission_id,
            command_id=night_command_id,
            payload=night_payload,
        )
    )

    open_fault_device_id = DEMO_ROBOTS[1][0]
    open_fault_id = _id("fault", open_fault_device_id, last_date, "open")
    events.append(
        _event(
            device_id=open_fault_device_id,
            event_type="FAULT_RAISED",
            occurred_at=last_day_start + timedelta(hours=22, minutes=40),
            severity="WARNING",
            payload={
                "fault_id": str(open_fault_id),
                "fault_code": "IMU_DRIFT",
                "fault_component": "IMU",
                "message": "IMU yaw drift exceeded warning threshold",
            },
        )
    )

    return sorted(events, key=lambda item: (item.occurred_at, item.device_id, item.event_id))


def seed_robotics_demo_data(
    *,
    clickhouse: ClickHouseWriter,
    events: list[RobotOperationDemoEvent],
) -> dict[str, int]:
    clickhouse.ensure_robot_operation_events_table()
    event_ids = [str(event.event_id) for event in events]
    existing_rows = clickhouse.client.query(
        """
        SELECT DISTINCT toString(event_id)
        FROM bronze_robot_operation_events
        WHERE toString(event_id) IN {event_ids:Array(String)}
        """,
        parameters={"event_ids": event_ids},
    ).result_rows
    existing_ids = {str(row[0]) for row in existing_rows}
    pending = [event for event in events if str(event.event_id) not in existing_ids]
    if pending:
        clickhouse.client.insert(
            "bronze_robot_operation_events",
            [
                [
                    event.event_id,
                    event.occurred_at,
                    event.received_at,
                    event.device_id,
                    event.event_type,
                    event.mission_id,
                    event.command_id,
                    event.severity,
                    event.payload_json,
                ]
                for event in pending
            ],
            column_names=[
                "event_id",
                "occurred_at",
                "received_at",
                "device_id",
                "event_type",
                "mission_id",
                "command_id",
                "severity",
                "payload",
            ],
        )
    return {
        "generated": len(events),
        "bronze_inserted": len(pending),
        "bronze_already_present": len(events) - len(pending),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--start-date", type=date.fromisoformat, default=date(2026, 7, 22))
    parser.add_argument("--days", type=int, default=7)
    args = parser.parse_args()
    events = generate_robotics_demo_events(start_date=args.start_date, days=args.days)
    result = seed_robotics_demo_data(clickhouse=ClickHouseWriter(), events=events)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
