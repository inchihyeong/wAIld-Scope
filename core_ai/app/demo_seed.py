"""Create deterministic Bronze and Silver rows for local BI demonstrations.

This command intentionally bypasses GPU inference. It seeds accepted observation
payloads and completed analysis results so dbt can exercise the real
Bronze -> Silver -> Gold lineage.

The dataset models a camera-trap network across Jirisan National Park
(roughly 35.28-35.37N, 127.53-127.79E): fixed cameras on ridges, valleys,
forests, and trailheads, two roving robots, and one urban contrast camera in
Seoul. Species mix, daily volume, and time-of-day follow each camera's habitat
and each species' activity rhythm, so the GPS grid Gold and daily species Gold
look like a real survey instead of a uniform lattice. Everything is derived
from blake2b hashes: same arguments always produce the same events.
"""

import argparse
import hashlib
import json
import math
import uuid
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta
from typing import Any

from app.clickhouse import ClickHouseWriter
from app.schemas import (
    BoundingBox,
    EnvironmentReading,
    Gps,
    ObservationInput,
    RepresentativeImage,
)
from app.telemetry_demo_seed import KST

DEMO_NAMESPACE = uuid.UUID("22d8d030-e03f-56e5-a4b2-514636e88fd6")


@dataclass(frozen=True)
class DemoCamera:
    device_id: str
    site: str
    latitude: float
    longitude: float
    habitat: str  # RIDGE | VALLEY | FOREST | TRAILHEAD | ROVING | URBAN
    activity: float  # relative daily event rate
    gps_jitter_deg: float


# Coordinates are demo approximations of well-known Jirisan locations.
CAMERAS = (
    DemoCamera("JIRI-CAM-01", "cheonwangbong", 35.3369, 127.7306, "RIDGE", 0.7, 0.0015),
    DemoCamera("JIRI-CAM-02", "nogodan", 35.2971, 127.5455, "RIDGE", 0.7, 0.0015),
    DemoCamera("JIRI-CAM-03", "banyabong", 35.3226, 127.5760, "RIDGE", 0.6, 0.0015),
    DemoCamera("JIRI-CAM-04", "seseok", 35.3266, 127.6812, "RIDGE", 0.8, 0.0015),
    DemoCamera("JIRI-CAM-05", "baemsagol", 35.3520, 127.6050, "VALLEY", 1.4, 0.0015),
    DemoCamera("JIRI-CAM-06", "piagol", 35.2880, 127.5730, "VALLEY", 1.3, 0.0015),
    DemoCamera("JIRI-CAM-07", "chilseon", 35.3550, 127.7150, "VALLEY", 1.2, 0.0015),
    DemoCamera("JIRI-CAM-08", "daewonsa", 35.3480, 127.7860, "VALLEY", 1.1, 0.0015),
    DemoCamera("JIRI-CAM-09", "baekmudong", 35.3640, 127.6790, "FOREST", 1.1, 0.0015),
    DemoCamera("JIRI-CAM-10", "uisin", 35.2790, 127.6350, "FOREST", 1.0, 0.0015),
    DemoCamera("JIRI-CAM-11", "seongsamjae", 35.3046, 127.5306, "TRAILHEAD", 0.9, 0.0020),
    DemoCamera("JIRI-CAM-12", "jungsanri", 35.3060, 127.7370, "TRAILHEAD", 0.9, 0.0020),
    DemoCamera("JIRI-ROBOT-01", "patrol-east", 35.3221, 127.7302, "ROVING", 0.5, 0.0200),
    DemoCamera("JIRI-ROBOT-02", "patrol-west", 35.3368, 127.7114, "ROVING", 0.5, 0.0200),
    DemoCamera("SEOUL-DEMO-01", "seoul-office", 37.5665, 126.9780, "URBAN", 0.1, 0.0020),
)


@dataclass(frozen=True)
class DemoSpecies:
    name: str
    # Relative sighting weight per habitat. Missing habitat means never seen there.
    habitat_weights: dict[str, float]
    rhythm: str  # NOCTURNAL | CREPUSCULAR | DIURNAL
    population: int  # size of the known-identity pool for MATCHED events
    match_rate: float  # chance an identified event matches a known individual
    base_confidence: float


SPECIES = (
    DemoSpecies(
        "water_deer",
        {"VALLEY": 5.0, "FOREST": 4.0, "TRAILHEAD": 3.0, "RIDGE": 1.0, "ROVING": 4.0},
        "CREPUSCULAR",
        population=40,
        match_rate=0.35,
        base_confidence=0.90,
    ),
    DemoSpecies(
        "wild_boar",
        {"FOREST": 5.0, "VALLEY": 4.0, "TRAILHEAD": 3.0, "RIDGE": 2.0, "ROVING": 4.0},
        "NOCTURNAL",
        population=25,
        match_rate=0.40,
        base_confidence=0.88,
    ),
    DemoSpecies(
        "asiatic_black_bear",
        {"RIDGE": 3.0, "FOREST": 3.0, "VALLEY": 1.0, "ROVING": 1.0},
        "CREPUSCULAR",
        population=8,
        match_rate=0.80,
        base_confidence=0.84,
    ),
    DemoSpecies(
        "leopard_cat",
        {"VALLEY": 3.0, "FOREST": 3.0, "RIDGE": 1.0, "TRAILHEAD": 1.0, "ROVING": 2.0},
        "NOCTURNAL",
        population=15,
        match_rate=0.55,
        base_confidence=0.82,
    ),
    DemoSpecies(
        "yellow_throated_marten",
        {"RIDGE": 3.0, "FOREST": 3.0, "VALLEY": 2.0, "ROVING": 2.0},
        "DIURNAL",
        population=12,
        match_rate=0.50,
        base_confidence=0.80,
    ),
    DemoSpecies(
        "eurasian_badger",
        {"FOREST": 3.0, "VALLEY": 2.0, "RIDGE": 1.0, "ROVING": 1.0},
        "NOCTURNAL",
        population=10,
        match_rate=0.45,
        base_confidence=0.78,
    ),
    DemoSpecies(
        "raccoon_dog",
        {"VALLEY": 3.0, "TRAILHEAD": 3.0, "FOREST": 2.0, "ROVING": 2.0, "URBAN": 1.0},
        "NOCTURNAL",
        population=30,
        match_rate=0.30,
        base_confidence=0.86,
    ),
    DemoSpecies(
        "siberian_roe_deer",
        {"RIDGE": 3.0, "FOREST": 3.0, "VALLEY": 2.0, "ROVING": 2.0},
        "CREPUSCULAR",
        population=20,
        match_rate=0.40,
        base_confidence=0.87,
    ),
    DemoSpecies(
        "korean_hare",
        {"RIDGE": 2.0, "FOREST": 2.0, "VALLEY": 1.0, "TRAILHEAD": 1.0, "ROVING": 1.0},
        "NOCTURNAL",
        population=35,
        match_rate=0.20,
        base_confidence=0.83,
    ),
    DemoSpecies(
        "dog",
        {"TRAILHEAD": 3.0, "URBAN": 5.0, "VALLEY": 0.5, "ROVING": 0.3},
        "DIURNAL",
        population=10,
        match_rate=0.25,
        base_confidence=0.93,
    ),
)

# Relative sighting weight per KST hour for each activity rhythm.
HOUR_WEIGHTS = {
    "NOCTURNAL": [
        5.0, 5.0, 5.0, 5.0, 4.0, 2.0, 1.0, 0.4, 0.3, 0.3, 0.3, 0.3,
        0.3, 0.3, 0.3, 0.3, 0.4, 1.0, 2.0, 3.0, 4.0, 5.0, 5.0, 5.0,
    ],
    "CREPUSCULAR": [
        2.0, 1.5, 1.5, 2.0, 4.0, 5.0, 5.0, 3.0, 1.0, 0.5, 0.5, 0.5,
        0.5, 0.5, 0.5, 1.0, 2.0, 4.0, 5.0, 5.0, 3.0, 2.0, 2.0, 2.0,
    ],
    "DIURNAL": [
        0.1, 0.1, 0.1, 0.1, 0.3, 1.0, 1.5, 2.5, 4.0, 4.0, 4.0, 4.0,
        4.0, 4.0, 4.0, 4.0, 4.0, 3.0, 1.5, 1.0, 0.3, 0.1, 0.1, 0.1,
    ],
}


@dataclass(frozen=True)
class DemoRecord:
    event_id: uuid.UUID
    analysis_run_id: int
    received_at: datetime
    written_at: datetime
    observation: ObservationInput
    analysis: dict


def _analysis_run_id(event_id: uuid.UUID) -> int:
    digest = hashlib.blake2b(f"demo:{event_id}".encode(), digest_size=8).digest()
    return int.from_bytes(digest, byteorder="big", signed=False)


def _hash_int(*parts: object) -> int:
    key = ":".join(str(part) for part in parts)
    digest = hashlib.blake2b(key.encode(), digest_size=8).digest()
    return int.from_bytes(digest, byteorder="big", signed=False)


def _hash_unit(*parts: object) -> float:
    """Deterministic stand-in for random.random(), uniform on [0, 1)."""
    return _hash_int(*parts) / 2**64


def _weighted_choice(weights: list[float], *seed_parts: object) -> int:
    total = sum(weights)
    threshold = _hash_unit(*seed_parts) * total
    cumulative = 0.0
    for index, weight in enumerate(weights):
        cumulative += weight
        if threshold < cumulative:
            return index
    return len(weights) - 1


def _pick_species(camera: DemoCamera, *seed_parts: object) -> DemoSpecies:
    weights = [item.habitat_weights.get(camera.habitat, 0.0) for item in SPECIES]
    return SPECIES[_weighted_choice(weights, "species", *seed_parts)]


def _pick_hour(species: DemoSpecies, *seed_parts: object) -> int:
    return _weighted_choice(HOUR_WEIGHTS[species.rhythm], "hour", *seed_parts)


def _animal_id(species: DemoSpecies, index: int) -> str:
    # Jirisan restoration bears carry KM-style management IDs.
    if species.name == "asiatic_black_bear":
        return f"KM-{51 + index:02d}"
    return f"{species.name.upper()}-{index + 1:03d}"


def _build_event(
    *,
    camera: DemoCamera,
    observed_date: date,
    slot: int,
) -> DemoRecord:
    seed = (camera.device_id, observed_date.isoformat(), slot)
    species = _pick_species(camera, *seed)
    event_id = uuid.uuid5(
        DEMO_NAMESPACE,
        f"{observed_date.isoformat()}:{slot}:{camera.device_id}:{species.name}",
    )
    run_id = _analysis_run_id(event_id)

    hour = _pick_hour(species, *seed)
    observed_at = datetime.combine(
        observed_date,
        time(hour=hour, minute=_hash_int("minute", *seed) % 60,
             second=_hash_int("second", *seed) % 60),
        tzinfo=KST,
    )
    duration_ms = 1_500 + _hash_int("duration", *seed) % 7_500
    last_seen_at = observed_at + timedelta(milliseconds=duration_ms)
    received_at = last_seen_at + timedelta(seconds=2 + _hash_int("recv", *seed) % 9)
    completed_at = last_seen_at + timedelta(seconds=45 + _hash_int("done", *seed) % 240)
    written_at = completed_at + timedelta(seconds=1)

    # GPS is contract-required: fixed cameras report installed coordinates,
    # roving robots the last valid fix (hence their wider jitter).
    jitter = camera.gps_jitter_deg
    gps = Gps(
        latitude=round(camera.latitude + (_hash_unit("lat", *seed) - 0.5) * 2 * jitter, 6),
        longitude=round(camera.longitude + (_hash_unit("lng", *seed) - 0.5) * 2 * jitter, 6),
    )

    species_confidence = round(
        min(0.99, max(0.55, species.base_confidence + (_hash_unit("conf", *seed) - 0.5) * 0.14)),
        3,
    )
    quality_score = round(0.60 + _hash_unit("quality", *seed) * 0.35, 3)
    frame_count = 48 + _hash_int("frames", *seed) % 140
    valid_frame_count = frame_count - _hash_int("invalid", *seed) % 14

    # Ambient sensor reading follows a diurnal curve: cool humid nights,
    # warm dry afternoons. The object is contract-required; a small slice
    # reports null values, imitating a failed sensor that must still not
    # drop the observation itself.
    day_phase = math.cos((hour - 13) / 24 * math.tau)
    if _hash_unit("env-broken", *seed) < 0.03:
        environment = EnvironmentReading(temperature_c=None, humidity_percent=None)
    else:
        environment = EnvironmentReading(
            temperature_c=round(23.0 + 5.5 * day_phase + (_hash_unit("temp", *seed) - 0.5) * 3, 1),
            humidity_percent=round(
                min(99.0, 70.0 - 13.0 * day_phase + (_hash_unit("humid", *seed) - 0.5) * 8), 1
            ),
        )

    # One detection box per track in the original frame; per-image jitter
    # imitates the detector following the animal between representative frames.
    box_width = 0.15 + _hash_unit("bw", *seed) * 0.35
    box_height = 0.15 + _hash_unit("bh", *seed) * 0.35
    center_x = 0.20 + _hash_unit("bx", *seed) * 0.60
    center_y = 0.30 + _hash_unit("by", *seed) * 0.45
    frame_width_px, frame_height_px = (
        (1280, 720) if camera.habitat == "ROVING" else (1920, 1080)
    )

    image_count = 1 + _hash_int("images", *seed) % 3
    images = []
    for image_index in range(image_count):
        drift_x = (_hash_unit("dx", image_index, *seed) - 0.5) * 0.06
        drift_y = (_hash_unit("dy", image_index, *seed) - 0.5) * 0.06
        x_min = min(max(center_x + drift_x - box_width / 2, 0.0), 1.0 - box_width)
        y_min = min(max(center_y + drift_y - box_height / 2, 0.0), 1.0 - box_height)
        images.append(
            RepresentativeImage(
                s3_key=(
                    "demo/medallion/"
                    f"date={observed_date.isoformat()}/device={camera.device_id}/"
                    f"{event_id}/{image_index + 1:02d}.jpg"
                ),
                file_name=f"{event_id}_{image_index + 1:02d}.jpg",
                captured_at=observed_at + timedelta(milliseconds=500 * image_index),
                detection_confidence=min(0.99, species_confidence + 0.02),
                quality_score=max(0.0, quality_score - image_index * 0.03),
                bbox=BoundingBox(
                    x_min=round(x_min, 4),
                    y_min=round(y_min, 4),
                    x_max=round(x_min + box_width, 4),
                    y_max=round(y_min + box_height, 4),
                ),
                frame_width_px=frame_width_px,
                frame_height_px=frame_height_px,
            )
        )

    observation = ObservationInput(
        event_id=event_id,
        device_id=camera.device_id,
        track_id=10_000 + _hash_int("track", *seed) % 90_000,
        species_candidate=species.name,
        species_confidence=max(0.0, species_confidence - 0.04),
        edge_taxonomy_version="wildlife-edge-demo-v1",
        first_seen_at=observed_at,
        last_seen_at=last_seen_at,
        duration_ms=duration_ms,
        frame_count=frame_count,
        valid_frame_count=valid_frame_count,
        gps=gps,
        environment=environment,
        representative_images=images,
        processing_status="READY_FOR_CORE_AI",
    )

    identity_roll = _hash_unit("identity", *seed)
    if identity_roll < 0.12:
        identity_status = "UNCERTAIN"
        identity_similarity = round(0.68 + _hash_unit("sim", *seed) * 0.14, 3)
        animal_id = ""
        analysis_status = "REVIEW_REQUIRED"
        failure_reason = "AMBIGUOUS_IDENTITY"
        identity_mode = "REVIEW_ONLY"
    elif _hash_unit("match", *seed) < species.match_rate:
        identity_status = "MATCHED"
        identity_similarity = round(0.86 + _hash_unit("sim", *seed) * 0.12, 3)
        animal_id = _animal_id(species, _hash_int("animal", *seed) % species.population)
        analysis_status = "COMPLETED"
        failure_reason = ""
        identity_mode = "AUTO_REID"
    else:
        identity_status = "NEW"
        identity_similarity = 0.0
        animal_id = f"{species.name.upper()}-DEMO-{observed_date:%m%d}-{slot:02d}"
        analysis_status = "COMPLETED"
        failure_reason = ""
        identity_mode = "AUTO_REID"

    analysis: dict[str, Any] = {
        "analysis_run_id": run_id,
        "event_id": str(event_id),
        "completed_at": completed_at.isoformat(),
        "analysis_status": analysis_status,
        "species": species.name,
        "species_confidence": species_confidence,
        "species_status": "CONFIRMED",
        "animal_id": animal_id,
        "identity_status": identity_status,
        "identity_similarity": identity_similarity,
        "failure_reason": failure_reason,
        "species_model_version": "bioclip25-demo-v1",
        "reid_model_version": "miewid-msv3-demo-v1",
        "species_taxonomy_version": "wildlife-core-demo-v1",
        "encounter_id": str(uuid.uuid5(DEMO_NAMESPACE, f"encounter:{event_id}")),
        "track_species": species.name,
        "track_species_confidence": round(max(0.0, species_confidence - 0.03), 3),
        "identity_mode": identity_mode,
    }
    return DemoRecord(
        event_id=event_id,
        analysis_run_id=run_id,
        received_at=received_at,
        written_at=written_at,
        observation=observation,
        analysis=analysis,
    )


def generate_demo_records(
    *,
    start_date: date,
    days: int = 45,
    events_per_day: int = 4,
) -> list[DemoRecord]:
    """Generate the Jirisan network dataset.

    events_per_day is the average per camera per day; each camera scales it by
    its habitat activity and a deterministic daily factor, so valleys are busy,
    ridges are quiet, and no two days look identical.
    """
    if days < 1:
        raise ValueError("days must be at least 1")
    if events_per_day < 1:
        raise ValueError("events_per_day must be at least 1")

    records: list[DemoRecord] = []
    for day_offset in range(days):
        observed_date = start_date + timedelta(days=day_offset)
        for camera in CAMERAS:
            day_factor = 0.6 + 0.8 * _hash_unit("day", camera.device_id, observed_date)
            expected = camera.activity * events_per_day * day_factor
            count = int(expected)
            if _hash_unit("extra", camera.device_id, observed_date) < expected - count:
                count += 1
            for slot in range(count):
                records.append(
                    _build_event(camera=camera, observed_date=observed_date, slot=slot)
                )
    records.sort(key=lambda record: (record.received_at, record.event_id))
    return records


def seed_demo_data(
    *,
    clickhouse: ClickHouseWriter,
    records: list[DemoRecord],
) -> dict[str, int]:
    clickhouse.ensure_bronze_table()
    clickhouse.ensure_silver_table()
    event_ids = [str(record.event_id) for record in records]
    run_ids = [record.analysis_run_id for record in records]

    existing_event_rows = clickhouse.client.query(
        """
        SELECT DISTINCT event_id
        FROM bronze_observation_events
        WHERE toString(event_id) IN {event_ids:Array(String)}
        """,
        parameters={"event_ids": event_ids},
    ).result_rows
    existing_event_ids = {str(row[0]) for row in existing_event_rows}
    existing_run_ids = clickhouse.existing_silver_run_ids(run_ids)

    bronze_records = [
        record for record in records if str(record.event_id) not in existing_event_ids
    ]
    if bronze_records:
        clickhouse.client.insert(
            "bronze_observation_events",
            [
                [
                    record.event_id,
                    record.received_at,
                    record.observation.device_id,
                    record.observation.track_id,
                    record.observation.processing_status,
                    [image.s3_key for image in record.observation.representative_images],
                    json.dumps(
                        record.observation.model_dump(mode="json"),
                        ensure_ascii=False,
                    ),
                ]
                for record in bronze_records
            ],
            column_names=[
                "event_id",
                "received_at",
                "device_id",
                "track_id",
                "processing_status",
                "s3_keys",
                "payload",
            ],
        )

    silver_records = [
        record for record in records if record.analysis_run_id not in existing_run_ids
    ]
    if silver_records:
        clickhouse.client.insert(
            "silver_analysis_results",
            [
                [
                    record.analysis_run_id,
                    record.event_id,
                    datetime.fromisoformat(record.analysis["completed_at"]),
                    record.analysis["analysis_status"],
                    record.analysis["species"],
                    record.analysis["species_confidence"],
                    record.analysis["species_status"],
                    record.analysis["animal_id"],
                    record.analysis["identity_status"],
                    record.analysis["identity_similarity"],
                    record.analysis["failure_reason"],
                    record.analysis["species_model_version"],
                    record.analysis["reid_model_version"],
                    record.analysis["species_taxonomy_version"],
                    record.written_at,
                    "DEMO_SEED",
                    uuid.UUID(record.analysis["encounter_id"]),
                    record.analysis["track_species"],
                    record.analysis["track_species_confidence"],
                    record.analysis["identity_mode"],
                ]
                for record in silver_records
            ],
            column_names=[
                "analysis_run_id",
                "event_id",
                "completed_at",
                "analysis_status",
                "species",
                "species_confidence",
                "species_status",
                "animal_id",
                "identity_status",
                "identity_similarity",
                "failure_reason",
                "species_model_version",
                "reid_model_version",
                "species_taxonomy_version",
                "written_at",
                "write_source",
                "encounter_id",
                "track_species",
                "track_species_confidence",
                "identity_mode",
            ],
        )

    return {
        "generated": len(records),
        "bronze_inserted": len(bronze_records),
        "bronze_already_present": len(records) - len(bronze_records),
        "silver_inserted": len(silver_records),
        "silver_already_present": len(records) - len(silver_records),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--start-date", type=date.fromisoformat, default=date(2026, 6, 15))
    parser.add_argument("--days", type=int, default=45)
    parser.add_argument("--events-per-day", type=int, default=4)
    args = parser.parse_args()

    records = generate_demo_records(
        start_date=args.start_date,
        days=args.days,
        events_per_day=args.events_per_day,
    )
    result = seed_demo_data(clickhouse=ClickHouseWriter(), records=records)
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
