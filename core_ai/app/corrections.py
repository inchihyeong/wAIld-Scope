"""Pull human verification results from Spring and replay them into Silver.

Implements path (3) of docs/CORE_AI_SYNC.md: Spring exposes corrections at
GET /internal/v1/corrections and Airflow pulls them before each dbt build, so
the next Gold snapshot already reflects what a human decided.

How each verdict lands in Silver (append-only, write_source=HUMAN_CORRECTION):

- CORRECTED       new analysis row with the human species; Gold's
                  argMax(completed_at) then prefers it over the AI row.
- FALSE_POSITIVE  new row with analysis_status=FALSE_POSITIVE, so the event
                  drops out of species KPIs but stays queryable as a negative
                  sample.
- VERIFIED        no Silver change (the AI row is already right); counted so
                  the pull is observable.

The cursor rule mirrors the contract: since is inclusive, duplicates are
expected, and the deterministic analysis_run_id per (event, verdict,
verified_at) makes re-applying them a no-op.
"""

import hashlib
import logging
from typing import Any

import httpx

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings

logger = logging.getLogger(__name__)

CORRECTIONS_PATH = "/internal/v1/corrections"
SYNC_NAME = "spring_corrections"


class CorrectionsPullError(RuntimeError):
    """Raised when corrections cannot be fetched or applied safely."""


def _correction_run_id(event_id: str, status: str, verified_at: str) -> int:
    digest = hashlib.blake2b(
        f"correction:{event_id}:{status}:{verified_at}".encode(), digest_size=8
    ).digest()
    return int.from_bytes(digest, byteorder="big", signed=False)


def fetch_corrections_page(
    *,
    settings: Settings,
    since: str | None,
    client: httpx.Client,
) -> dict[str, Any]:
    if not settings.java_gold_base_url:
        raise CorrectionsPullError(
            "JAVA_GOLD_BASE_URL is required when corrections pull is enabled"
        )
    headers = {}
    if settings.java_gold_api_key:
        headers["Authorization"] = f"Bearer {settings.java_gold_api_key}"
    params: dict[str, Any] = {"limit": settings.spring_corrections_page_limit}
    if since:
        params["since"] = since
    url = f"{settings.java_gold_base_url.rstrip('/')}{CORRECTIONS_PATH}"
    try:
        response = client.get(url, params=params, headers=headers)
        response.raise_for_status()
    except httpx.HTTPError as error:
        raise CorrectionsPullError(f"corrections GET failed: {error}") from error
    return response.json()


def apply_corrections(
    *,
    clickhouse: ClickHouseWriter,
    items: list[dict[str, Any]],
) -> dict[str, int]:
    applied = {"corrected": 0, "false_positive": 0, "verified": 0, "duplicate": 0, "unknown": 0}
    actionable = [
        item
        for item in items
        if item.get("verificationStatus") in ("CORRECTED", "FALSE_POSITIVE")
    ]
    run_ids = [
        _correction_run_id(
            str(item["eventId"]),
            str(item["verificationStatus"]),
            str(item["verifiedAt"]),
        )
        for item in actionable
    ]
    existing = clickhouse.existing_silver_run_ids(run_ids)
    latest = clickhouse.latest_silver_results(
        [str(item["eventId"]) for item in actionable]
    )

    for item in items:
        status = item.get("verificationStatus")
        if status == "VERIFIED":
            applied["verified"] += 1
            continue
        if status not in ("CORRECTED", "FALSE_POSITIVE"):
            applied["unknown"] += 1
            logger.warning("unknown verificationStatus %s for %s", status, item.get("eventId"))
            continue

        event_id = str(item["eventId"])
        run_id = _correction_run_id(event_id, str(status), str(item["verifiedAt"]))
        if run_id in existing:
            applied["duplicate"] += 1
            continue

        base = latest.get(event_id, {})
        result: dict[str, Any] = {
            "analysis_run_id": run_id,
            "event_id": event_id,
            # verifiedAt as completed_at puts the human row last in Gold's
            # argMax(completed_at, written_at) ordering.
            "completed_at": str(item["verifiedAt"]),
            **base,
        }
        if status == "CORRECTED":
            corrected = item.get("correctedSpecies")
            if not corrected:
                applied["unknown"] += 1
                logger.warning("CORRECTED without correctedSpecies for %s; skipped", event_id)
                continue
            result["analysis_status"] = "COMPLETED"
            result["species"] = str(corrected)
            result["species_confidence"] = 1.0
            result["species_status"] = "CONFIRMED"
            result["failure_reason"] = ""
            applied["corrected"] += 1
        else:
            result["analysis_status"] = "FALSE_POSITIVE"
            result["failure_reason"] = "HUMAN_FALSE_POSITIVE"
            applied["false_positive"] += 1

        clickhouse.write_silver_result(result, write_source="HUMAN_CORRECTION")
        existing.add(run_id)

    return applied


def pull_and_apply_corrections(
    *,
    clickhouse: ClickHouseWriter,
    settings: Settings | None = None,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    """Drain the corrections feed from the stored cursor. Airflow entry point."""
    resolved = settings or get_settings()
    if not resolved.spring_corrections_pull_enabled:
        return {"status": "SKIPPED", "reason": "SPRING_CORRECTIONS_PULL_ENABLED is false"}

    since = clickhouse.get_sync_cursor(SYNC_NAME)
    totals = {"corrected": 0, "false_positive": 0, "verified": 0, "duplicate": 0, "unknown": 0}
    pages = 0

    owns_client = client is None
    http_client = client or httpx.Client(timeout=resolved.java_gold_timeout_seconds)
    try:
        while True:
            page = fetch_corrections_page(
                settings=resolved, since=since, client=http_client
            )
            items = page.get("items", [])
            if items:
                applied = apply_corrections(clickhouse=clickhouse, items=items)
                for key, value in applied.items():
                    totals[key] += value
            pages += 1
            next_since = page.get("nextSince")
            if next_since:
                since = str(next_since)
                clickhouse.set_sync_cursor(SYNC_NAME, since)
            if not page.get("hasMore"):
                break
    finally:
        if owns_client:
            http_client.close()

    return {"status": "PULLED", "pages": pages, "cursor": since, **totals}
