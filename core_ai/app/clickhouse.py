import hashlib
import json
import math
import uuid
from datetime import UTC, datetime
from typing import TYPE_CHECKING

import clickhouse_connect

from app.config import get_settings
from app.schemas import ObservationInput

if TYPE_CHECKING:
    from app.operation_events import ResolvedOperationEvent
    from app.reid import (
        IdentityCandidate,
        ObservationEmbeddings,
        SpeciesVote,
        TrackPosition,
    )
    from app.telemetry import ResolvedTelemetrySample


class ClickHouseWriter:
    def __init__(self) -> None:
        self.settings = get_settings()
        self._client = None

    @property
    def client(self):
        if self._client is None:
            self._client = clickhouse_connect.get_client(
                host=self.settings.clickhouse_host,
                port=self.settings.clickhouse_port,
                username=self.settings.clickhouse_username,
                password=self.settings.clickhouse_password,
                database=self.settings.clickhouse_database,
                secure=self.settings.clickhouse_secure,
            )
        return self._client

    def ensure_bronze_table(self) -> None:
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS bronze_observation_events (
                event_id UUID,
                received_at DateTime64(3, 'UTC'),
                device_id String,
                track_id Int64,
                processing_status LowCardinality(String),
                s3_keys Array(String),
                payload String
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(received_at)
            ORDER BY (toDate(received_at), device_id, event_id)
            """
        )

    def write_bronze_event(self, event_id: uuid.UUID, payload: ObservationInput) -> None:
        self.ensure_bronze_table()
        self.client.insert(
            "bronze_observation_events",
            [
                [
                    event_id,
                    datetime.now(UTC),
                    payload.device_id,
                    payload.track_id,
                    payload.processing_status,
                    [image.s3_key for image in payload.representative_images],
                    json.dumps(payload.model_dump(mode="json"), ensure_ascii=False),
                ]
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

    def ensure_robot_telemetry_table(self) -> None:
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS bronze_robot_telemetry_events (
                telemetry_id UUID,
                batch_id UUID,
                received_at DateTime64(3, 'UTC'),
                device_id String,
                captured_at DateTime64(3, 'UTC'),
                sequence UInt64,
                payload String
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(received_at)
            ORDER BY (toDate(received_at), device_id, captured_at, telemetry_id)
            """
        )

    def get_robot_telemetry_payloads(
        self,
        telemetry_ids: list[uuid.UUID],
    ) -> dict[uuid.UUID, str]:
        if not telemetry_ids:
            return {}
        self.ensure_robot_telemetry_table()
        result = self.client.query(
            """
            SELECT toString(telemetry_id), argMax(payload, received_at)
            FROM bronze_robot_telemetry_events
            WHERE toString(telemetry_id) IN {telemetry_ids:Array(String)}
            GROUP BY telemetry_id
            """,
            parameters={"telemetry_ids": [str(item) for item in telemetry_ids]},
        )
        return {uuid.UUID(str(row[0])): str(row[1]) for row in result.result_rows}

    def write_robot_telemetry_batch(
        self,
        batch_id: uuid.UUID,
        device_id: str,
        samples: list["ResolvedTelemetrySample"],
    ) -> None:
        self.ensure_robot_telemetry_table()
        received_at = datetime.now(UTC)
        self.client.insert(
            "bronze_robot_telemetry_events",
            [
                [
                    item.telemetry_id,
                    batch_id,
                    received_at,
                    device_id,
                    item.sample.captured_at.astimezone(UTC),
                    item.sample.sequence,
                    item.payload_json,
                ]
                for item in samples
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

    def ensure_robot_operation_events_table(self) -> None:
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS bronze_robot_operation_events (
                event_id UUID,
                occurred_at DateTime64(3, 'UTC'),
                received_at DateTime64(3, 'UTC'),
                device_id String,
                event_type LowCardinality(String),
                mission_id Nullable(UUID),
                command_id Nullable(UUID),
                severity LowCardinality(String),
                payload String
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(occurred_at)
            ORDER BY (toDate(occurred_at), device_id, occurred_at, event_id)
            """
        )

    def get_robot_operation_event_contents(
        self,
        event_ids: list[uuid.UUID],
    ) -> dict[uuid.UUID, str]:
        """Rebuild each stored event's canonical content for idempotency checks.

        Uses the first accepted row per event_id (argMin over received_at),
        matching how silver_robot_operation_events deduplicates.
        """
        from app.operation_events import canonical_operation_event_content

        if not event_ids:
            return {}
        self.ensure_robot_operation_events_table()
        result = self.client.query(
            """
            SELECT
                toString(event_id),
                argMin(toUnixTimestamp64Milli(occurred_at), received_at),
                argMin(device_id, received_at),
                argMin(event_type, received_at),
                argMin(toString(mission_id), received_at),
                argMin(toString(command_id), received_at),
                argMin(severity, received_at),
                argMin(payload, received_at)
            FROM bronze_robot_operation_events
            WHERE toString(event_id) IN {event_ids:Array(String)}
            GROUP BY event_id
            """,
            parameters={"event_ids": [str(item) for item in event_ids]},
        )
        contents: dict[uuid.UUID, str] = {}
        for row in result.result_rows:
            event_id = uuid.UUID(str(row[0]))
            contents[event_id] = canonical_operation_event_content(
                device_id=str(row[2]),
                event_id=event_id,
                occurred_at_ms=int(row[1]),
                event_type=str(row[3]),
                mission_id=uuid.UUID(str(row[4])) if row[4] else None,
                command_id=uuid.UUID(str(row[5])) if row[5] else None,
                severity=str(row[6]),
                payload=json.loads(str(row[7])) if row[7] else {},
            )
        return contents

    def write_robot_operation_events(
        self,
        *,
        device_id: str,
        events: list["ResolvedOperationEvent"],
    ) -> None:
        self.ensure_robot_operation_events_table()
        received_at = datetime.now(UTC)
        self.client.insert(
            "bronze_robot_operation_events",
            [
                [
                    item.event.event_id,
                    item.event.occurred_at,
                    received_at,
                    device_id,
                    item.event.event_type,
                    item.event.mission_id,
                    item.event.command_id,
                    item.event.severity,
                    item.payload_json,
                ]
                for item in events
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

    def ensure_silver_table(self) -> None:
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS silver_analysis_results (
                analysis_run_id UInt64,
                event_id UUID,
                completed_at DateTime64(3, 'UTC'),
                analysis_status LowCardinality(String),
                species LowCardinality(String),
                species_confidence Float32,
                species_status LowCardinality(String),
                animal_id String,
                identity_status LowCardinality(String),
                identity_similarity Float32,
                failure_reason String,
                species_model_version String,
                reid_model_version String,
                species_taxonomy_version String,
                written_at DateTime64(3, 'UTC'),
                write_source LowCardinality(String)
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(completed_at)
            ORDER BY (analysis_run_id, written_at)
            """
        )
        # Existing demo volumes have the original Silver schema. Additive columns
        # preserve those rows while assigning legacy rows analysis_run_id=0.
        for statement in (
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS analysis_run_id UInt64 DEFAULT 0"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS species_taxonomy_version String DEFAULT ''"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS written_at DateTime64(3, 'UTC') DEFAULT now64(3)"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS write_source "
                "LowCardinality(String) DEFAULT 'LEGACY'"
            ),
            # The encounter an event was grouped into, plus the track's own species
            # vote before encounter pooling. Keeping both makes it possible to audit
            # how often pooling overrode a single track.
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS encounter_id UUID "
                "DEFAULT toUUID('00000000-0000-0000-0000-000000000000')"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS track_species LowCardinality(String) DEFAULT ''"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS track_species_confidence Float32 DEFAULT 0"
            ),
            (
                "ALTER TABLE silver_analysis_results "
                "ADD COLUMN IF NOT EXISTS identity_mode LowCardinality(String) DEFAULT ''"
            ),
        ):
            self.client.command(statement)

    def write_silver_result(self, result: dict, *, write_source: str = "ONLINE") -> None:
        self.ensure_silver_table()
        completed_at = result["completed_at"]
        if isinstance(completed_at, str):
            completed_at = datetime.fromisoformat(completed_at)
        event_id = result["event_id"]
        if isinstance(event_id, str):
            event_id = uuid.UUID(event_id)
        self.client.insert(
            "silver_analysis_results",
            [
                [
                    int(result["analysis_run_id"]),
                    event_id,
                    completed_at,
                    result["analysis_status"],
                    result.get("species") or "",
                    result.get("species_confidence") or 0.0,
                    result.get("species_status") or "",
                    result.get("animal_id") or "",
                    result.get("identity_status") or "",
                    result.get("identity_similarity") or 0.0,
                    result.get("failure_reason") or "",
                    result.get("species_model_version") or "",
                    result.get("reid_model_version") or "",
                    result.get("species_taxonomy_version") or "",
                    datetime.now(UTC),
                    write_source,
                    uuid.UUID(str(result["encounter_id"]))
                    if result.get("encounter_id")
                    else uuid.UUID(int=0),
                    result.get("track_species") or "",
                    result.get("track_species_confidence") or 0.0,
                    result.get("identity_mode") or "",
                ]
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

    def ensure_sync_state_table(self) -> None:
        """Durable cursors for Spring sync loops (detections push, corrections pull)."""
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS core_ai_sync_state (
                sync_name LowCardinality(String),
                cursor String,
                updated_at DateTime64(3, 'UTC')
            ) ENGINE = ReplacingMergeTree(updated_at)
            ORDER BY sync_name
            """
        )

    def get_sync_cursor(self, sync_name: str) -> str | None:
        self.ensure_sync_state_table()
        rows = self.client.query(
            """
            SELECT argMax(cursor, updated_at)
            FROM core_ai_sync_state
            WHERE sync_name = {sync_name:String}
            GROUP BY sync_name
            """,
            parameters={"sync_name": sync_name},
        ).result_rows
        return str(rows[0][0]) if rows else None

    def set_sync_cursor(self, sync_name: str, cursor: str) -> None:
        self.ensure_sync_state_table()
        self.client.insert(
            "core_ai_sync_state",
            [[sync_name, cursor, datetime.now(UTC)]],
            column_names=["sync_name", "cursor", "updated_at"],
        )

    def latest_silver_results(self, event_ids: list[str]) -> dict[str, dict]:
        """Latest analysis row per event, mirroring the Gold argMax semantics."""
        if not event_ids:
            return {}
        self.ensure_silver_table()
        result = self.client.query(
            """
            SELECT
                toString(event_id),
                argMax(species, tuple(completed_at, written_at)),
                argMax(species_confidence, tuple(completed_at, written_at)),
                argMax(species_status, tuple(completed_at, written_at)),
                argMax(animal_id, tuple(completed_at, written_at)),
                argMax(identity_status, tuple(completed_at, written_at)),
                argMax(identity_similarity, tuple(completed_at, written_at)),
                argMax(species_model_version, tuple(completed_at, written_at)),
                argMax(reid_model_version, tuple(completed_at, written_at)),
                argMax(species_taxonomy_version, tuple(completed_at, written_at)),
                argMax(toString(encounter_id), tuple(completed_at, written_at)),
                argMax(track_species, tuple(completed_at, written_at)),
                argMax(track_species_confidence, tuple(completed_at, written_at)),
                argMax(identity_mode, tuple(completed_at, written_at))
            FROM silver_analysis_results
            WHERE toString(event_id) IN {event_ids:Array(String)}
              AND analysis_run_id != 0
            GROUP BY event_id
            """,
            parameters={"event_ids": event_ids},
        )
        rows: dict[str, dict] = {}
        for row in result.result_rows:
            rows[str(row[0])] = {
                "species": str(row[1]),
                "species_confidence": float(row[2]),
                "species_status": str(row[3]),
                "animal_id": str(row[4]),
                "identity_status": str(row[5]),
                "identity_similarity": float(row[6]),
                "species_model_version": str(row[7]),
                "reid_model_version": str(row[8]),
                "species_taxonomy_version": str(row[9]),
                "encounter_id": str(row[10]),
                "track_species": str(row[11]),
                "track_species_confidence": float(row[12]),
                "identity_mode": str(row[13]),
            }
        return rows

    def existing_silver_run_ids(self, analysis_run_ids: list[int]) -> set[int]:
        """Return runs that already have at least one durable Silver row.

        Silver is append-only, so replay attempts are distinguishable by
        ``analysis_run_id`` and ``write_source`` even if an operator deliberately
        replays a historical run.
        """
        if not analysis_run_ids:
            return set()
        self.ensure_silver_table()
        rows = self.client.query(
            """
            SELECT DISTINCT analysis_run_id
            FROM silver_analysis_results
            WHERE analysis_run_id IN {analysis_run_ids:Array(UInt64)}
            """,
            parameters={"analysis_run_ids": analysis_run_ids},
        ).result_rows
        return {int(row[0]) for row in rows}

    def ensure_operational_tables(self) -> None:
        """Create ClickHouse-only operational state for ingestion and workers.

        The tables are append-only. The latest row for an event is selected with
        ``argMax(..., recorded_at)``; this keeps retry and recovery history
        available without depending on a mutable serving database.
        """
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS core_ai_analysis_job_events (
                event_id UUID,
                status LowCardinality(String),
                attempt UInt16,
                analysis_run_id UInt64,
                event_sequence UInt64,
                worker_id String,
                detail String,
                recorded_at DateTime64(3, 'UTC')
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(recorded_at)
            ORDER BY (event_id, event_sequence, recorded_at)
            """
        )
        self.client.command(
            """
            ALTER TABLE core_ai_analysis_job_events
            ADD COLUMN IF NOT EXISTS event_sequence UInt64 DEFAULT 0
            """
        )
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS core_ai_analysis_run_snapshots (
                analysis_run_id UInt64,
                event_id UUID,
                completed_at DateTime64(3, 'UTC'),
                result_payload String,
                written_at DateTime64(3, 'UTC')
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(completed_at)
            ORDER BY (analysis_run_id, written_at)
            """
        )

    def has_bronze_event(self, event_id: uuid.UUID) -> bool:
        self.ensure_bronze_table()
        rows = self.client.query(
            """
            SELECT count()
            FROM bronze_observation_events
            WHERE event_id = {event_id:UUID}
            """,
            parameters={"event_id": event_id},
        ).result_rows
        return bool(rows and rows[0][0])

    def get_observation_payload(self, event_id: uuid.UUID) -> ObservationInput | None:
        self.ensure_bronze_table()
        rows = self.client.query(
            """
            SELECT payload
            FROM bronze_observation_events
            WHERE event_id = {event_id:UUID}
            ORDER BY received_at ASC
            LIMIT 1
            """,
            parameters={"event_id": event_id},
        ).result_rows
        if not rows:
            return None
        return ObservationInput.model_validate_json(str(rows[0][0]))

    def get_observation_metadata(self, event_id: uuid.UUID) -> tuple[str, int] | None:
        self.ensure_bronze_table()
        rows = self.client.query(
            """
            SELECT device_id, track_id
            FROM bronze_observation_events
            WHERE event_id = {event_id:UUID}
            ORDER BY received_at ASC
            LIMIT 1
            """,
            parameters={"event_id": event_id},
        ).result_rows
        if not rows:
            return None
        return str(rows[0][0]), int(rows[0][1])

    def latest_job(self, event_id: uuid.UUID) -> dict | None:
        self.ensure_operational_tables()
        rows = self.client.query(
            """
            SELECT
                argMax(status, tuple(event_sequence, recorded_at)) AS status,
                argMax(attempt, tuple(event_sequence, recorded_at)) AS attempt,
                argMax(analysis_run_id, tuple(event_sequence, recorded_at)) AS analysis_run_id,
                argMax(detail, tuple(event_sequence, recorded_at)) AS detail,
                argMax(recorded_at, tuple(event_sequence, recorded_at)) AS updated_at
            FROM core_ai_analysis_job_events
            WHERE event_id = {event_id:UUID}
            """,
            parameters={"event_id": event_id},
        ).result_rows
        if not rows or not rows[0][0]:
            return None
        status, attempt, analysis_run_id, detail, updated_at = rows[0]
        return {
            "event_id": event_id,
            "status": str(status),
            "attempt": int(attempt),
            "analysis_run_id": int(analysis_run_id),
            "detail": str(detail),
            "updated_at": updated_at,
        }

    def append_job_event(
        self,
        *,
        event_id: uuid.UUID,
        status: str,
        attempt: int,
        analysis_run_id: int = 0,
        worker_id: str = "",
        detail: str = "",
    ) -> None:
        self.ensure_operational_tables()
        stage = {
            "PENDING": 0,
            "PROCESSING": 1,
            "RETRY": 2,
            "COMPLETED": 3,
            "FAILED": 3,
        }.get(status, 9)
        event_sequence = attempt * 10 + stage
        self.client.insert(
            "core_ai_analysis_job_events",
            [
                [
                    event_id,
                    status,
                    attempt,
                    analysis_run_id,
                    event_sequence,
                    worker_id,
                    detail,
                    datetime.now(UTC),
                ]
            ],
            column_names=[
                "event_id",
                "status",
                "attempt",
                "analysis_run_id",
                "event_sequence",
                "worker_id",
                "detail",
                "recorded_at",
            ],
        )

    def ensure_job_enqueued(self, event_id: uuid.UUID) -> dict:
        job = self.latest_job(event_id)
        if job is None:
            self.append_job_event(event_id=event_id, status="PENDING", attempt=0)
            return {"status": "RECEIVED", "attempt": 0, "analysis_run_id": 0}
        return job

    def claim_next_job(self, *, worker_id: str, lease_seconds: int) -> dict | None:
        """Claim one job for the single Core worker.

        ClickHouse has no row lock/transaction primitive. v0 deliberately runs
        one Core worker, so append-only claim history plus a lease is sufficient.
        Horizontal scaling must first introduce a keyed broker/consumer group.
        """
        self.ensure_operational_tables()
        rows = self.client.query(
            """
            SELECT event_id, status, attempt, analysis_run_id
            FROM (
                SELECT
                    event_id,
                    argMax(status, tuple(event_sequence, recorded_at)) AS status,
                    argMax(attempt, tuple(event_sequence, recorded_at)) AS attempt,
                    argMax(analysis_run_id, tuple(event_sequence, recorded_at)) AS analysis_run_id,
                    argMax(recorded_at, tuple(event_sequence, recorded_at)) AS updated_at
                FROM core_ai_analysis_job_events
                GROUP BY event_id
            )
            WHERE status IN ('PENDING', 'RETRY')
               OR (
                   status = 'PROCESSING'
                   AND updated_at <
                       now64(3) - toIntervalSecond({lease_seconds:UInt32})
               )
            ORDER BY updated_at ASC
            LIMIT 1
            """,
            parameters={"lease_seconds": lease_seconds},
        ).result_rows
        if not rows:
            return None
        event_id, status, attempt, previous_run_id = rows[0]
        next_attempt = int(attempt) if status == "PROCESSING" else int(attempt) + 1
        return {
            "event_id": event_id if isinstance(event_id, uuid.UUID) else uuid.UUID(str(event_id)),
            "previous_status": str(status),
            "attempt": next_attempt,
            "previous_run_id": int(previous_run_id),
            "worker_id": worker_id,
        }

    def write_run_snapshot(self, result: dict) -> None:
        self.ensure_operational_tables()
        completed_at = result["completed_at"]
        if isinstance(completed_at, str):
            completed_at = datetime.fromisoformat(completed_at)
        event_id = result["event_id"]
        if isinstance(event_id, str):
            event_id = uuid.UUID(event_id)
        self.client.insert(
            "core_ai_analysis_run_snapshots",
            [
                [
                    int(result["analysis_run_id"]),
                    event_id,
                    completed_at,
                    json.dumps(result, ensure_ascii=False),
                    datetime.now(UTC),
                ]
            ],
            column_names=[
                "analysis_run_id",
                "event_id",
                "completed_at",
                "result_payload",
                "written_at",
            ],
        )

    def get_run_snapshot(self, analysis_run_id: int) -> dict | None:
        self.ensure_operational_tables()
        rows = self.client.query(
            """
            SELECT result_payload
            FROM core_ai_analysis_run_snapshots
            WHERE analysis_run_id = {analysis_run_id:UInt64}
            ORDER BY written_at DESC
            LIMIT 1
            """,
            parameters={"analysis_run_id": analysis_run_id},
        ).result_rows
        return json.loads(str(rows[0][0])) if rows else None

    def latest_run_snapshot(self, event_id: uuid.UUID) -> dict | None:
        self.ensure_operational_tables()
        rows = self.client.query(
            """
            SELECT result_payload
            FROM core_ai_analysis_run_snapshots
            WHERE event_id = {event_id:UUID}
            ORDER BY completed_at DESC, written_at DESC
            LIMIT 1
            """,
            parameters={"event_id": event_id},
        ).result_rows
        return json.loads(str(rows[0][0])) if rows else None

    def pending_run_snapshots(self, *, batch_size: int) -> list[dict]:
        self.ensure_operational_tables()
        self.ensure_silver_table()
        rows = self.client.query(
            """
            SELECT argMax(result_payload, written_at) AS result_payload
            FROM core_ai_analysis_run_snapshots
            WHERE analysis_run_id NOT IN (
                SELECT analysis_run_id
                FROM silver_analysis_results
                WHERE analysis_run_id != 0
            )
            GROUP BY analysis_run_id
            ORDER BY max(written_at) ASC
            LIMIT {batch_size:UInt64}
            """,
            parameters={"batch_size": batch_size},
        ).result_rows
        return [json.loads(str(row[0])) for row in rows]

    def ensure_reid_tables(self) -> None:
        """Create the append-only identity gallery used for Core AI vector search."""
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS reid_identities (
                animal_id String,
                species LowCardinality(String),
                created_from_event_id UUID,
                created_at DateTime64(3, 'UTC'),
                status LowCardinality(String)
            ) ENGINE = MergeTree
            PARTITION BY species
            ORDER BY (species, animal_id, created_at)
            """
        )
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS reid_identity_merge_queue (
                request_id UUID,
                source_animal_id String,
                target_animal_id String,
                species LowCardinality(String),
                requested_at DateTime64(3, 'UTC'),
                updated_at DateTime64(3, 'UTC'),
                requested_by String,
                reason String,
                evidence_event_ids Array(UUID),
                status LowCardinality(String),
                merge_batch_id Nullable(UUID)
            ) ENGINE = MergeTree
            PARTITION BY species
            ORDER BY (species, request_id, updated_at)
            """
        )
        for statement in (
            (
                "ALTER TABLE reid_identity_merge_queue "
                "ADD COLUMN IF NOT EXISTS updated_at "
                "DateTime64(3, 'UTC') DEFAULT now64(3)"
            ),
            (
                "ALTER TABLE reid_identity_merge_queue "
                "ADD COLUMN IF NOT EXISTS merge_batch_id Nullable(UUID)"
            ),
        ):
            self.client.command(statement)
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS reid_identity_merge_events (
                merge_batch_id UUID,
                source_animal_id String,
                target_animal_id String,
                species LowCardinality(String),
                merged_at DateTime64(3, 'UTC'),
                merged_by String,
                reason String,
                evidence_event_ids Array(UUID)
            ) ENGINE = MergeTree
            PARTITION BY species
            ORDER BY (species, source_animal_id, merged_at, merge_batch_id)
            """
        )
        # Supersedes reid_identity_embeddings, which hard-coded a 2152-length check and
        # so could not hold BioCLIP's 1024-dimensional vectors, and stored one merged
        # vector per event rather than one per frame. The old table is left untouched
        # rather than migrated: its rows came from MiewID msv2, which is no longer the
        # configured model, and cross-model similarity is meaningless.
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS reid_embeddings (
                event_id UUID,
                encounter_id UUID,
                animal_id String,
                species LowCardinality(String),
                embedding_model LowCardinality(String),
                embedding_dimension UInt32,
                preprocess_version LowCardinality(String),
                frame_index UInt16,
                embedding Array(Float32),
                embedding_quality Float32,
                observed_at DateTime64(3, 'UTC'),
                source LowCardinality(String),
                CONSTRAINT dimension_matches_vector
                    CHECK length(embedding) = embedding_dimension
            ) ENGINE = MergeTree
            PARTITION BY (species, embedding_model)
            ORDER BY (species, embedding_model, preprocess_version, animal_id, observed_at)
            """
        )
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS core_ai_observation_encounters (
                event_id UUID,
                encounter_id UUID,
                device_id String,
                first_seen_at DateTime64(3, 'UTC'),
                last_seen_at DateTime64(3, 'UTC'),
                species LowCardinality(String),
                species_confidence Float32,
                species_quality Float32,
                frame_count UInt32,
                assigned_at DateTime64(3, 'UTC'),
                entry_x Float32,
                entry_y Float32,
                exit_x Float32,
                exit_y Float32,
                has_position UInt8
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(first_seen_at)
            ORDER BY (device_id, encounter_id, first_seen_at, event_id)
            """
        )
        # Additive so a deployment that already created the table keeps its rows.
        # has_position separates "no box sent" from a box that really sits at 0,0.
        for statement in (
            "ALTER TABLE core_ai_observation_encounters ADD COLUMN IF NOT EXISTS entry_x Float32",
            "ALTER TABLE core_ai_observation_encounters ADD COLUMN IF NOT EXISTS entry_y Float32",
            "ALTER TABLE core_ai_observation_encounters ADD COLUMN IF NOT EXISTS exit_x Float32",
            "ALTER TABLE core_ai_observation_encounters ADD COLUMN IF NOT EXISTS exit_y Float32",
            (
                "ALTER TABLE core_ai_observation_encounters "
                "ADD COLUMN IF NOT EXISTS has_position UInt8 DEFAULT 0"
            ),
        ):
            self.client.command(statement)
        # Identity scores are recorded for every observation even when no species is
        # allowed to merge, so a threshold can be calibrated from real traffic.
        self.client.command(
            """
            CREATE TABLE IF NOT EXISTS reid_shadow_scores (
                event_id UUID,
                encounter_id UUID,
                species LowCardinality(String),
                embedding_model LowCardinality(String),
                identity_mode LowCardinality(String),
                candidate_animal_id String,
                candidate_rank UInt8,
                similarity Float32,
                would_be_decision LowCardinality(String),
                recorded_at DateTime64(3, 'UTC')
            ) ENGINE = MergeTree
            PARTITION BY toYYYYMM(recorded_at)
            ORDER BY (species, embedding_model, event_id, candidate_rank)
            """
        )

    def find_reid_candidates(
        self,
        *,
        species: str,
        embeddings: list[list[float]],
        model_version: str,
        preprocess_version: str,
        exclude_event_id: uuid.UUID,
        limit: int = 3,
    ) -> list["IdentityCandidate"]:
        from app.reid import IdentityCandidate

        self.ensure_reid_tables()
        if not embeddings:
            raise ValueError("at least one query embedding is required")
        top_k = self.settings.reid_top_k_frames
        # Both sides are L2 normalized, so 1 - squared-L2/2 is cosine similarity.
        # Every query frame is compared with every stored frame of an identity, and the
        # identity's score is the mean of the best `top_k` of those pairs. A plain max()
        # would let one lucky frame decide, and a mean over all pairs would be dragged
        # down by the viewpoints that genuinely do not correspond.
        rows = self.client.query(
            """
            WITH {embeddings:Array(Array(Float32))} AS query_frames
            SELECT
                animal_id,
                arrayAvg(
                    arraySlice(arrayReverseSort(groupArray(pair_similarity)), 1, {top_k:UInt64})
                ) AS similarity
            FROM (
                SELECT
                    if(
                        aliases.source_animal_id = '',
                        embeddings.animal_id,
                        aliases.target_animal_id
                    ) AS animal_id,
                    1 - pow(L2Distance(embeddings.embedding, arrayJoin(query_frames)), 2) / 2
                        AS pair_similarity
                FROM reid_embeddings AS embeddings
                LEFT JOIN (
                    SELECT
                        source_animal_id,
                        argMax(target_animal_id, merged_at) AS target_animal_id
                    FROM reid_identity_merge_events
                    GROUP BY source_animal_id
                ) AS aliases ON embeddings.animal_id = aliases.source_animal_id
                WHERE embeddings.species = {species:String}
                  AND embeddings.embedding_model = {model_version:String}
                  AND embeddings.preprocess_version = {preprocess_version:String}
                  AND embeddings.event_id != {exclude_event_id:UUID}
            )
            GROUP BY animal_id
            ORDER BY similarity DESC
            LIMIT {limit:UInt64}
            """,
            parameters={
                "embeddings": embeddings,
                "species": species,
                "model_version": model_version,
                "preprocess_version": preprocess_version,
                "exclude_event_id": exclude_event_id,
                "top_k": top_k,
                "limit": limit,
            },
        ).result_rows
        return [IdentityCandidate(animal_id=str(row[0]), similarity=float(row[1])) for row in rows]

    def create_reid_identity(
        self,
        *,
        animal_id: str,
        species: str,
        event_id: uuid.UUID,
        encounter_id: uuid.UUID,
        embeddings: "ObservationEmbeddings",
    ) -> None:
        self.ensure_reid_tables()
        now = datetime.now(UTC)
        # An encounter's later tracks reuse its animal_id, so the identity row may
        # already exist. reid_identities is append-only and read with argMax, which
        # makes a duplicate harmless, but skipping it keeps the history readable.
        if not self._identity_exists(animal_id):
            self.client.insert(
                "reid_identities",
                [[animal_id, species, event_id, now, "PROVISIONAL"]],
                column_names=[
                    "animal_id",
                    "species",
                    "created_from_event_id",
                    "created_at",
                    "status",
                ],
            )
        self.append_reid_embeddings(
            animal_id=animal_id,
            species=species,
            event_id=event_id,
            encounter_id=encounter_id,
            embeddings=embeddings,
            source="NEW",
        )

    def append_matched_reid_embedding(
        self,
        *,
        animal_id: str,
        species: str,
        event_id: uuid.UUID,
        encounter_id: uuid.UUID,
        embeddings: "ObservationEmbeddings",
    ) -> None:
        self.ensure_reid_tables()
        self.append_reid_embeddings(
            animal_id=animal_id,
            species=species,
            event_id=event_id,
            encounter_id=encounter_id,
            embeddings=embeddings,
            source="MATCHED",
        )

    def _identity_exists(self, animal_id: str) -> bool:
        rows = self.client.query(
            """
            SELECT count()
            FROM reid_identities
            WHERE animal_id = {animal_id:String}
            """,
            parameters={"animal_id": animal_id},
        ).result_rows
        return bool(rows and rows[0][0])

    def append_reid_embeddings(
        self,
        *,
        animal_id: str,
        species: str,
        event_id: uuid.UUID,
        encounter_id: uuid.UUID,
        embeddings: "ObservationEmbeddings",
        source: str,
    ) -> None:
        """Store one row per frame, keeping each viewpoint separately searchable."""
        self.ensure_reid_tables()
        observed_at = datetime.now(UTC)
        self.client.insert(
            "reid_embeddings",
            [
                [
                    event_id,
                    encounter_id,
                    animal_id,
                    species,
                    embeddings.model,
                    embeddings.dimension,
                    embeddings.preprocess_version,
                    frame_index,
                    vector,
                    embeddings.quality,
                    observed_at,
                    source,
                ]
                for frame_index, vector in enumerate(embeddings.vectors)
            ],
            column_names=[
                "event_id",
                "encounter_id",
                "animal_id",
                "species",
                "embedding_model",
                "embedding_dimension",
                "preprocess_version",
                "frame_index",
                "embedding",
                "embedding_quality",
                "observed_at",
                "source",
            ],
        )

    def assign_encounter(
        self,
        *,
        event_id: uuid.UUID,
        device_id: str,
        first_seen_at: datetime,
        last_seen_at: datetime,
        position: "TrackPosition | None" = None,
    ) -> uuid.UUID:
        """Group tracks from one device that are adjacent in time into one encounter.

        An edge tracker cuts a single animal into several tracks, so the track is the
        wrong unit for deciding either a species or an individual. Grouping uses timing
        and the detection box, never an embedding, so it is independent of whichever
        model is configured.

        Idempotent: a retried event keeps the encounter it was already assigned.
        """
        self.ensure_reid_tables()
        # A plain projection, not argMin: a bare aggregate returns one row holding the
        # type's default even when nothing matched, which would hand every event the
        # nil UUID and therefore one shared identity.
        existing = self.client.query(
            """
            SELECT toString(encounter_id)
            FROM core_ai_observation_encounters
            WHERE event_id = {event_id:UUID}
            ORDER BY assigned_at ASC
            LIMIT 1
            """,
            parameters={"event_id": event_id},
        ).result_rows
        if existing and existing[0][0]:
            return uuid.UUID(str(existing[0][0]))

        gap = self.settings.encounter_max_gap_seconds
        # Tracks that overlap in time are different animals, because one animal cannot
        # be in two places at once. A camera holding three animals emits three
        # concurrent tracks, so overlap is the one thing timing alone settles for
        # certain, and it must exclude rather than group. Only tracks that are strictly
        # sequential, and close enough to be the same visit, may be joined.
        #
        # An encounter's span is the union of its members, so a candidate is compared
        # against the whole visit rather than one arbitrary track within it.
        candidates = self.client.query(
            """
            WITH per_event AS (
                SELECT
                    event_id,
                    argMax(encounter_id, assigned_at) AS encounter_id,
                    argMax(first_seen_at, assigned_at) AS first_seen_at,
                    argMax(last_seen_at, assigned_at) AS last_seen_at,
                    argMax(exit_x, assigned_at) AS exit_x,
                    argMax(exit_y, assigned_at) AS exit_y,
                    argMax(has_position, assigned_at) AS has_position
                FROM core_ai_observation_encounters
                WHERE device_id = {device_id:String}
                GROUP BY event_id
            )
            SELECT toString(encounter_id), exit_x, exit_y, has_position
            FROM (
                SELECT
                    encounter_id,
                    min(first_seen_at) AS started_at,
                    max(last_seen_at) AS ended_at,
                    -- Position of the member that ended last, i.e. where this
                    -- encounter was last seen.
                    argMax(exit_x, last_seen_at) AS exit_x,
                    argMax(exit_y, last_seen_at) AS exit_y,
                    argMax(has_position, last_seen_at) AS has_position
                FROM per_event
                GROUP BY encounter_id
            )
            WHERE (
                    {first_seen_at:DateTime64(3, 'UTC')} >= ended_at
                    OR {last_seen_at:DateTime64(3, 'UTC')} <= started_at
                  )
              AND {first_seen_at:DateTime64(3, 'UTC')}
                  <= ended_at + toIntervalMillisecond({gap_ms:UInt64})
              AND {last_seen_at:DateTime64(3, 'UTC')}
                  >= started_at - toIntervalMillisecond({gap_ms:UInt64})
            ORDER BY abs(
                dateDiff('millisecond', ended_at, {first_seen_at:DateTime64(3, 'UTC')})
            )
            LIMIT 8
            """,
            parameters={
                "device_id": device_id,
                "first_seen_at": first_seen_at.astimezone(UTC),
                "last_seen_at": last_seen_at.astimezone(UTC),
                "gap_ms": int(gap * 1000),
            },
        ).result_rows
        chosen = self._choose_encounter(candidates, position)
        if chosen is not None:
            return chosen
        # Derived from the event rather than random, so a crash between this call and
        # the insert cannot produce two encounters for one event.
        digest = hashlib.blake2b(f"encounter:{event_id}".encode(), digest_size=16).digest()
        return uuid.UUID(bytes=digest)

    def _choose_encounter(
        self, candidates: list, position: "TrackPosition | None"
    ) -> uuid.UUID | None:
        """Pick which sequential encounter this track continues, or None to split.

        One candidate is an unambiguous continuation. With several, timing has said all
        it can, and the detection box decides: an animal reappears near where it was
        last seen. The nearest candidate has to beat the runner-up by a margin, because
        two animals close together give near-equal distances and guessing between them
        is exactly the error worth avoiding.

        Splitting is the recoverable outcome. The merge queue can join two encounters
        once there is visual evidence, but a wrongly merged identity has already lost
        the fact that they were distinct.
        """
        usable = [row for row in candidates if row[0]]
        if not usable:
            return None
        if len(usable) == 1:
            return uuid.UUID(str(usable[0][0]))
        if position is None:
            return None

        # A candidate whose own firmware sent no box cannot be compared on distance.
        located = [row for row in usable if int(row[3]) == 1]
        if not located:
            return None
        ranked = sorted(
            (
                (
                    math.dist((position.entry_x, position.entry_y), (float(row[1]), float(row[2]))),
                    str(row[0]),
                )
                for row in located
            ),
            key=lambda item: item[0],
        )
        # Every candidate must be rankable, otherwise the true continuation might be one
        # of the boxless ones and the nearest located candidate is a false winner.
        if len(located) != len(usable):
            return None
        nearest_distance, nearest_id = ranked[0]
        runner_up_distance = ranked[1][0]
        if runner_up_distance - nearest_distance < self.settings.encounter_bbox_min_margin:
            return None
        return uuid.UUID(nearest_id)

    def record_encounter_membership(
        self,
        *,
        event_id: uuid.UUID,
        encounter_id: uuid.UUID,
        device_id: str,
        first_seen_at: datetime,
        last_seen_at: datetime,
        vote: "SpeciesVote",
        position: "TrackPosition | None" = None,
    ) -> None:
        self.ensure_reid_tables()
        self.client.insert(
            "core_ai_observation_encounters",
            [
                [
                    event_id,
                    encounter_id,
                    device_id,
                    first_seen_at.astimezone(UTC),
                    last_seen_at.astimezone(UTC),
                    vote.species,
                    vote.confidence,
                    vote.quality,
                    vote.frame_count,
                    datetime.now(UTC),
                    position.entry_x if position else 0.0,
                    position.entry_y if position else 0.0,
                    position.exit_x if position else 0.0,
                    position.exit_y if position else 0.0,
                    1 if position else 0,
                ]
            ],
            column_names=[
                "event_id",
                "encounter_id",
                "device_id",
                "first_seen_at",
                "last_seen_at",
                "species",
                "species_confidence",
                "species_quality",
                "frame_count",
                "assigned_at",
                "entry_x",
                "entry_y",
                "exit_x",
                "exit_y",
                "has_position",
            ],
        )

    def encounter_species_votes(self, encounter_id: uuid.UUID) -> list["SpeciesVote"]:
        """Every event's species vote for an encounter, latest row per event."""
        from app.reid import SpeciesVote

        self.ensure_reid_tables()
        rows = self.client.query(
            """
            SELECT
                argMax(species, assigned_at) AS species,
                argMax(species_confidence, assigned_at) AS species_confidence,
                argMax(species_quality, assigned_at) AS species_quality,
                argMax(frame_count, assigned_at) AS frame_count
            FROM core_ai_observation_encounters
            WHERE encounter_id = {encounter_id:UUID}
            GROUP BY event_id
            """,
            parameters={"encounter_id": encounter_id},
        ).result_rows
        return [
            SpeciesVote(
                species=str(row[0]),
                confidence=float(row[1]),
                quality=float(row[2]),
                frame_count=int(row[3]),
            )
            for row in rows
        ]

    def record_shadow_scores(
        self,
        *,
        event_id: uuid.UUID,
        encounter_id: uuid.UUID,
        species: str,
        embedding_model: str,
        identity_mode: str,
        candidates: list["IdentityCandidate"],
        would_be_decision: str,
    ) -> None:
        self.ensure_reid_tables()
        if not candidates:
            return
        recorded_at = datetime.now(UTC)
        self.client.insert(
            "reid_shadow_scores",
            [
                [
                    event_id,
                    encounter_id,
                    species,
                    embedding_model,
                    identity_mode,
                    candidate.animal_id,
                    rank,
                    candidate.similarity,
                    would_be_decision,
                    recorded_at,
                ]
                for rank, candidate in enumerate(candidates, start=1)
            ],
            column_names=[
                "event_id",
                "encounter_id",
                "species",
                "embedding_model",
                "identity_mode",
                "candidate_animal_id",
                "candidate_rank",
                "similarity",
                "would_be_decision",
                "recorded_at",
            ],
        )

    def _identity_species(self, animal_id: str) -> str:
        rows = self.client.query(
            """
            SELECT species
            FROM reid_identities
            WHERE animal_id = {animal_id:String}
            ORDER BY created_at DESC
            LIMIT 1
            """,
            parameters={"animal_id": animal_id},
        ).result_rows
        if not rows:
            raise ValueError(f"Unknown animal_id: {animal_id}")
        return str(rows[0][0])

    def _latest_merge_map(self) -> dict[str, str]:
        rows = self.client.query(
            """
            SELECT source_animal_id, argMax(target_animal_id, merged_at)
            FROM reid_identity_merge_events
            GROUP BY source_animal_id
            """
        ).result_rows
        return {str(source): str(target) for source, target in rows}

    def resolve_canonical_animal_ids(self, animal_ids: list[str]) -> dict[str, str]:
        """Resolve stored/provisional IDs through the latest append-only merge map."""
        if not animal_ids:
            return {}
        self.ensure_reid_tables()
        merge_map = self._latest_merge_map()
        return {
            animal_id: self._resolve_alias(animal_id, merge_map) for animal_id in set(animal_ids)
        }

    @staticmethod
    def _resolve_alias(animal_id: str, merge_map: dict[str, str]) -> str:
        current = animal_id
        visited: set[str] = set()
        while current in merge_map:
            if current in visited:
                raise ValueError(f"Identity merge cycle detected for {animal_id}")
            visited.add(current)
            current = merge_map[current]
        return current

    def queue_identity_merge(
        self,
        *,
        source_animal_id: str,
        target_animal_id: str,
        requested_by: str,
        reason: str,
        evidence_event_ids: list[uuid.UUID] | None = None,
    ) -> uuid.UUID:
        """Append a human-review merge request without changing canonical identity."""
        self.ensure_reid_tables()
        source_species = self._identity_species(source_animal_id)
        target_species = self._identity_species(target_animal_id)
        if source_species != target_species:
            raise ValueError("Identity merges are allowed only within the same species")
        request_id = uuid.uuid4()
        self.client.insert(
            "reid_identity_merge_queue",
            [
                [
                    request_id,
                    source_animal_id,
                    target_animal_id,
                    source_species,
                    datetime.now(UTC),
                    datetime.now(UTC),
                    requested_by,
                    reason,
                    evidence_event_ids or [],
                    "PENDING",
                    None,
                ]
            ],
            column_names=[
                "request_id",
                "source_animal_id",
                "target_animal_id",
                "species",
                "requested_at",
                "updated_at",
                "requested_by",
                "reason",
                "evidence_event_ids",
                "status",
                "merge_batch_id",
            ],
        )
        return request_id

    def merge_identities(
        self,
        *,
        source_animal_id: str,
        target_animal_id: str,
        merged_by: str,
        reason: str,
        evidence_event_ids: list[uuid.UUID] | None = None,
        queue_request_id: uuid.UUID | None = None,
    ) -> uuid.UUID:
        """Append an auditable merge and flatten existing aliases to one canonical ID."""
        self.ensure_reid_tables()
        source_species = self._identity_species(source_animal_id)
        target_species = self._identity_species(target_animal_id)
        if source_species != target_species:
            raise ValueError("Identity merges are allowed only within the same species")

        merge_map = self._latest_merge_map()
        canonical_source = self._resolve_alias(source_animal_id, merge_map)
        canonical_target = self._resolve_alias(target_animal_id, merge_map)
        if canonical_source == canonical_target:
            raise ValueError("Source and target already resolve to the same animal_id")

        aliases_to_flatten = {canonical_source}
        changed = True
        while changed:
            changed = False
            for alias, target in merge_map.items():
                if target in aliases_to_flatten and alias not in aliases_to_flatten:
                    aliases_to_flatten.add(alias)
                    changed = True

        merge_batch_id = uuid.uuid4()
        merged_at = datetime.now(UTC)
        rows = []
        for alias in sorted(aliases_to_flatten):
            rows.append(
                [
                    merge_batch_id,
                    alias,
                    canonical_target,
                    source_species,
                    merged_at,
                    merged_by,
                    reason if alias == canonical_source else "ALIAS_PROPAGATION",
                    evidence_event_ids or [],
                ]
            )
        self.client.insert(
            "reid_identity_merge_events",
            rows,
            column_names=[
                "merge_batch_id",
                "source_animal_id",
                "target_animal_id",
                "species",
                "merged_at",
                "merged_by",
                "reason",
                "evidence_event_ids",
            ],
        )
        if queue_request_id is not None:
            self.client.insert(
                "reid_identity_merge_queue",
                [
                    [
                        queue_request_id,
                        source_animal_id,
                        target_animal_id,
                        source_species,
                        merged_at,
                        merged_at,
                        merged_by,
                        reason,
                        evidence_event_ids or [],
                        "MERGED",
                        merge_batch_id,
                    ]
                ],
                column_names=[
                    "request_id",
                    "source_animal_id",
                    "target_animal_id",
                    "species",
                    "requested_at",
                    "updated_at",
                    "requested_by",
                    "reason",
                    "evidence_event_ids",
                    "status",
                    "merge_batch_id",
                ],
            )
        return merge_batch_id
