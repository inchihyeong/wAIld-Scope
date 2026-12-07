"""Build, store, and deliver the daily LLM report.

Contract: docs/Java-내부-API-구현-요청-계약.md section 3. The report body is a
fixed six-section markdown document. Every number is computed here from the
Gold tables; the LLM (gpt-5.2 through the SSAFY GMS proxy) writes only two
prose spans - the one-line blockquote summary and the "특이사항 분석" bullets -
so a hallucinated figure is structurally impossible and a failed LLM call
degrades to a metrics-only report instead of blocking the pipeline.

Airflow runs run_daily_report once per day after the hourly ELT has rebuilt
Gold. Same report_date reruns overwrite: the report id is derived from the
date, ClickHouse storage is a ReplacingMergeTree, and Java upserts on reportId.
"""

import json
import logging
import re
from datetime import UTC, date, datetime, timedelta
from typing import Any
from zoneinfo import ZoneInfo

import httpx

from app.clickhouse import ClickHouseWriter
from app.config import Settings, get_settings

logger = logging.getLogger(__name__)

REPORT_SCHEMA_VERSION = 1
REPORT_DELIVERY_PATH = "/internal/v1/core-ai/daily-reports"
REPORT_BODY_MAX_BYTES = 64 * 1024
LLM_FALLBACK_TEXT = "자동 분석을 생성하지 못했습니다."
WEEKDAY_KO = ["월", "화", "수", "목", "금", "토", "일"]

# Canonical species codes → 한국어 표기. An unmapped code renders as-is, so a
# taxonomy addition never breaks the report.
SPECIES_KO = {
    "asiatic_black_bear": "반달가슴곰",
    "badger": "오소리",
    "dog": "개",
    "leopard_cat": "삵",
    "raccoon_dog": "너구리",
    "roe_deer": "노루",
    "water_deer": "고라니",
    "wild_boar": "멧돼지",
    "yellow_throated_marten": "담비",
    "unknown_animal": "미확인 동물",
}

_JSON_FENCE = re.compile(r"^```(?:json)?\s*|\s*```$")

# gold_reid_separation_daily.readiness → 사람이 읽는 표기.
READINESS_KO = {
    "SEPARATED": "분리 확보",
    "MARGINAL": "경계",
    "OVERLAPPING": "구분 불가",
    "INSUFFICIENT_DATA": "표본 부족",
}


class DailyReportError(RuntimeError):
    """Raised when the report cannot be built or delivered safely."""


def species_ko(code: str) -> str:
    return SPECIES_KO.get(code, code)


# ---------------------------------------------------------------------------
# Gold queries - the only data source for every number in the report
# ---------------------------------------------------------------------------


def _species_counts(clickhouse: ClickHouseWriter, day_start: date, day_end: date) -> dict[str, int]:
    """Visits per species, not tracks.

    An edge tracker cuts one animal into several tracks, so counting observation
    events answers "how many tracks" - and a reader of a wildlife report assumes
    "how many animals turned up". Encounter grain answers that question.
    """
    result = clickhouse.client.query(
        """
        SELECT species, toInt64(sum(encounter_count))
        FROM gold_daily_encounter_metrics
        WHERE observed_date BETWEEN {start:Date} AND {end:Date}
          AND species_status = 'CONFIRMED'
        GROUP BY species
        ORDER BY 2 DESC, species ASC
        """,
        parameters={"start": day_start, "end": day_end},
    )
    return {str(row[0]): int(row[1]) for row in result.result_rows}


def gather_report_data(
    clickhouse: ClickHouseWriter, *, report_date: date, settings: Settings
) -> dict[str, Any]:
    """Read the Gold tables into a plain dict the renderer and LLM both consume."""
    timezone = settings.reporting_timezone
    previous_date = report_date - timedelta(days=1)
    week_start = report_date - timedelta(days=7)

    species_today = _species_counts(clickhouse, report_date, report_date)
    species_prev = _species_counts(clickhouse, previous_date, previous_date)
    week_totals = _species_counts(clickhouse, week_start, previous_date)
    species_week_avg = {code: count / 7.0 for code, count in week_totals.items()}

    # How much the edge tracker fragmented one animal into several tracks. The
    # counts above are visits; this is the only place the raw track count is
    # worth showing, because a rising ratio is a tracker problem, not wildlife.
    fragmentation_rows = clickhouse.client.query(
        """
        SELECT toInt64(sum(encounter_count)), toInt64(sum(track_count))
        FROM gold_daily_encounter_metrics
        WHERE observed_date = {day:Date}
        """,
        parameters={"day": report_date},
    )
    encounter_total, track_total = (
        (int(fragmentation_rows.result_rows[0][0]), int(fragmentation_rows.result_rows[0][1]))
        if fragmentation_rows.result_rows
        else (0, 0)
    )

    quality_rows = clickhouse.client.query(
        """
        SELECT analysis_status, toInt64(sum(observation_count))
        FROM gold_daily_species_metrics
        WHERE observed_date = {day:Date} AND analysis_status != 'COMPLETED'
        GROUP BY analysis_status
        ORDER BY analysis_status
        """,
        parameters={"day": report_date},
    )

    uptime_rows = clickhouse.client.query(
        """
        SELECT device_id, toInt64(count())
        FROM gold_robot_telemetry_minute
        WHERE toDate(observed_minute, {tz:String}) = {day:Date}
        GROUP BY device_id
        """,
        parameters={"day": report_date, "tz": timezone},
    )
    uptime_minutes = {str(row[0]): int(row[1]) for row in uptime_rows.result_rows}

    activity_rows = clickhouse.client.query(
        """
        SELECT device_id,
               toInt64(mission_completed_count),
               toInt64(mission_failed_count),
               toInt64(fault_raised_count),
               toInt64(emergency_stop_count),
               toFloat64(coalesce(completed_mission_distance_m, 0))
        FROM gold_robot_daily_activity
        WHERE observed_date = {day:Date}
        ORDER BY device_id
        """,
        parameters={"day": report_date},
    )
    robots = []
    devices = sorted(
        {str(row[0]) for row in activity_rows.result_rows} | set(uptime_minutes)
    )
    activity = {str(row[0]): row for row in activity_rows.result_rows}
    for device_id in devices:
        row = activity.get(device_id)
        minutes = uptime_minutes.get(device_id, 0)
        robots.append(
            {
                "device_id": device_id,
                "uptime_hours": round(minutes / 60.0, 1),
                "uptime_percent": round(minutes / 1440.0 * 100.0, 1),
                "mission_completed": int(row[1]) if row else 0,
                "mission_failed": int(row[2]) if row else 0,
                "fault_count": int(row[3]) if row else 0,
                "emergency_stop_count": int(row[4]) if row else 0,
                "distance_m": float(row[5]) if row else 0.0,
            }
        )

    fault_rows = clickhouse.client.query(
        """
        SELECT device_id, severity, fault_component, fault_message,
               raised_at, cleared_at, duration_minutes, is_open
        FROM gold_robot_fault_history
        WHERE toDate(raised_at, {tz:String}) = {day:Date}
        ORDER BY raised_at
        """,
        parameters={"day": report_date, "tz": timezone},
    )
    zone = ZoneInfo(timezone)

    def _kst_hhmm(value: Any) -> str | None:
        if value is None:
            return None
        stamped = value.replace(tzinfo=UTC) if value.tzinfo is None else value
        return stamped.astimezone(zone).strftime("%H:%M")

    faults = [
        {
            "device_id": str(row[0]),
            "severity": str(row[1]),
            "fault_component": str(row[2]),
            "fault_message": str(row[3]),
            "raised_at_local": _kst_hhmm(row[4]),
            "cleared_at_local": _kst_hhmm(row[5]),
            "duration_minutes": round(float(row[6]), 1) if row[6] is not None else None,
            "is_open": bool(row[7]),
        }
        for row in fault_rows.result_rows
    ]

    # Whether individuals of a species are separable by embedding at all. This
    # is what gates moving a species from SHADOW to AUTO_REID, so it belongs in
    # front of an operator daily rather than in a one-off calibration run.
    separation_rows = clickhouse.client.query(
        """
        SELECT species, readiness, separation_margin,
               positive_similarity_p10, negative_similarity_p90,
               toInt64(positive_pair_count), toInt64(negative_pair_count)
        FROM gold_reid_separation_daily
        WHERE observed_date = {day:Date}
        ORDER BY species
        """,
        parameters={"day": report_date},
    )
    reid_separation = [
        {
            "species": str(row[0]),
            "readiness": str(row[1]),
            "separation_margin": round(float(row[2]), 3) if row[2] is not None else None,
            "positive_p10": round(float(row[3]), 3) if row[3] is not None else None,
            "negative_p90": round(float(row[4]), 3) if row[4] is not None else None,
            "positive_pair_count": int(row[5]),
            "negative_pair_count": int(row[6]),
        }
        for row in separation_rows.result_rows
    ]

    return {
        "report_date": report_date.isoformat(),
        "reid_separation": reid_separation,
        "species_today": species_today,
        "species_prev": species_prev,
        "species_week_avg": species_week_avg,
        "total_today": sum(species_today.values()),
        "total_prev": sum(species_prev.values()),
        "robots": robots,
        "faults": faults,
        "quality_by_status": {str(row[0]): int(row[1]) for row in quality_rows.result_rows},
        "unknown_animal_count": species_today.get("unknown_animal", 0),
        "encounter_total": encounter_total,
        "track_total": track_total,
        "tracks_per_encounter": (
            round(track_total / encounter_total, 2) if encounter_total else None
        ),
    }


# ---------------------------------------------------------------------------
# Rendering - fixed sections, numbers injected by code
# ---------------------------------------------------------------------------


def _trend_label(today: int, week_avg: float) -> str:
    if week_avg <= 0:
        return "🆕 첫 관측" if today > 0 else "—"
    ratio = today / week_avg
    if ratio >= 2.0:
        return "▲ 급증"
    if ratio > 1.15:
        return "▲ 증가"
    if ratio < 0.85:
        return "▼ 감소"
    return "— 유지"


def _delta_text(today: int, prev: int) -> str:
    if prev == 0:
        return f"전일 {prev}회"
    percent = (today - prev) / prev * 100.0
    return f"전일 {prev}회, {'+' if percent >= 0 else ''}{percent:.0f}%"


def render_report_body(
    data: dict[str, Any],
    llm_sections: dict[str, Any],
    *,
    settings: Settings,
    generated_at: datetime,
) -> str:
    report_date = date.fromisoformat(data["report_date"])
    weekday = WEEKDAY_KO[report_date.weekday()]
    zone = ZoneInfo(settings.reporting_timezone)
    lines: list[str] = []

    lines.append(f"# 야생동물 관측 일일 리포트 — {report_date.isoformat()} ({weekday})")
    lines.append("")
    lines.append(f"> {llm_sections['summary']}")
    lines.append("")

    lines.append("## 오늘의 핵심")
    total, prev = data["total_today"], data["total_prev"]
    # Visits, not tracks: one animal cut into three tracks is one appearance.
    lines.append(f"- 🔺 관측 **{total}회** ({_delta_text(total, prev)})")
    top = next(iter(data["species_today"].items()), None)
    if top:
        lines.append(f"- 🦌 최다 종: **{species_ko(top[0])} {top[1]}회**")
    for robot in data["robots"]:
        lines.append(
            f"- 🤖 {robot['device_id']} 가동률 **{robot['uptime_percent']:.0f}%**"
            f" ({robot['uptime_hours']}h)"
        )
    open_faults = [fault for fault in data["faults"] if fault["is_open"]]
    if data["faults"]:
        state = f"미해결 {len(open_faults)}건" if open_faults else "전건 복구 완료"
        lines.append(f"- ⚠️ 장애 **{len(data['faults'])}건** — {state}")
    if total == 0 and not data["robots"] and not data["faults"]:
        lines.append("- 특이사항 없음")
    lines.append("")

    lines.append("## 종별 관측 현황")
    if data["species_today"]:
        lines.append("| 종 | 오늘 | 전일 | 7일 평균 | 추이 |")
        lines.append("|---|---:|---:|---:|---|")
        for code, count in data["species_today"].items():
            prev_count = data["species_prev"].get(code, 0)
            week_avg = data["species_week_avg"].get(code, 0.0)
            lines.append(
                f"| {species_ko(code)} | {count} | {prev_count} | {week_avg:.1f} "
                f"| {_trend_label(count, week_avg)} |"
            )
    else:
        lines.append("관측 기록 없음")
    lines.append("")

    lines.append("## 특이사항 분석")
    for item in llm_sections["analysis"]:
        lines.append(f"- {item}")
    lines.append("")

    lines.append("## 로봇 운영")
    if data["robots"]:
        lines.append("| 로봇 | 가동 | 임무 | 이동 거리 | 장애 | E-stop |")
        lines.append("|---|---|---|---:|---:|---:|")
        for robot in data["robots"]:
            lines.append(
                f"| {robot['device_id']} "
                f"| {robot['uptime_hours']}h ({robot['uptime_percent']:.0f}%) "
                f"| {robot['mission_completed']}건 완료 / {robot['mission_failed']}건 실패 "
                f"| {robot['distance_m'] / 1000.0:.1f}km "
                f"| {robot['fault_count']} | {robot['emergency_stop_count']} |"
            )
    else:
        lines.append("특이사항 없음 (로봇 운영 기록 없음)")
    for fault in data["faults"]:
        window = fault["raised_at_local"] or "?"
        if fault["is_open"]:
            window += "~ (미해결)"
        elif fault["cleared_at_local"]:
            window += f"~{fault['cleared_at_local']} 복구"
        lines.append(
            f"- ⚠️ [{fault['severity']}] {fault['device_id']} {fault['fault_component']}:"
            f" {fault['fault_message']} ({window})"
        )
    lines.append("")

    lines.append("## 데이터 품질")
    quality_parts = [
        f"{status} {count}건" for status, count in data["quality_by_status"].items()
    ]
    if data["unknown_animal_count"]:
        quality_parts.append(f"미확인 동물 {data['unknown_animal_count']}건")
    lines.append("- " + (" / ".join(quality_parts) if quality_parts else "특이사항 없음"))
    ratio = data.get("tracks_per_encounter")
    if ratio is not None and ratio > 1.05:
        lines.append(
            f"- 트랙 파편화: 관측 {data['encounter_total']}회를"
            f" 트랙 {data['track_total']}건으로 분할 ({ratio}배)"
        )
    for row in data.get("reid_separation") or []:
        label = READINESS_KO.get(row["readiness"], row["readiness"])
        if row["separation_margin"] is None:
            detail = (
                f"양성 {row['positive_pair_count']}쌍 / 음성 {row['negative_pair_count']}쌍"
            )
        else:
            detail = (
                f"양성 p10 {row['positive_p10']} / 음성 p90 {row['negative_p90']},"
                f" 마진 {row['separation_margin']:+.3f}"
            )
        lines.append(f"- 개체 식별 분리도 — {species_ko(row['species'])}: {label} ({detail})")
    lines.append("")

    local_generated = generated_at.astimezone(zone).strftime("%Y-%m-%d %H:%M")
    lines.append("---")
    lines.append(
        f"_생성: {settings.daily_report_llm_model} · {local_generated} KST ·"
        f" 데이터 기준: Gold v4, {settings.reporting_timezone} 일자_"
    )
    return "\n".join(lines)


def build_highlights(data: dict[str, Any]) -> list[dict[str, str]]:
    """Deterministic card summaries - never LLM output, so always trustworthy."""
    highlights: list[dict[str, str]] = []
    top = next(iter(data["species_today"].items()), None)
    if top:
        highlights.append(
            {"type": "SPECIES_TOP", "text": f"{species_ko(top[0])} {top[1]}회 최다 관측"}
        )
    else:
        highlights.append({"type": "NO_DETECTION", "text": "당일 관측 기록 없음"})
    for code, count in data["species_today"].items():
        week_avg = data["species_week_avg"].get(code, 0.0)
        if count >= 3 and week_avg > 0 and count / week_avg >= 2.0:
            highlights.append(
                {
                    "type": "SPECIES_SPIKE",
                    "text": f"{species_ko(code)} 탐지가 7일 평균 대비 {count / week_avg:.1f}배",
                }
            )
        if count >= 1 and week_avg == 0.0 and data["species_prev"].get(code, 0) == 0:
            highlights.append(
                {"type": "NEW_SPECIES", "text": f"{species_ko(code)} 최근 7일 내 첫 관측"}
            )
    for row in data.get("reid_separation") or []:
        if row["readiness"] == "SEPARATED":
            highlights.append(
                {
                    "type": "REID_READY",
                    "text": (
                        f"{species_ko(row['species'])}: 개체 식별 분리도 확보"
                        f" (마진 {row['separation_margin']:+.3f}) — AUTO_REID 승격 검토 가능"
                    ),
                }
            )
    for fault in data["faults"][:2]:
        window = fault["raised_at_local"] or "?"
        if fault["is_open"]:
            text = f"{fault['device_id']} {fault['fault_component']} 장애 ({window}~, 미해결)"
        else:
            text = (
                f"{fault['device_id']} {fault['fault_component']} 장애"
                f" ({window}~{fault['cleared_at_local']}, 복구)"
            )
        highlights.append({"type": "ROBOT_FAULT", "text": text})
    return highlights[:5]


# ---------------------------------------------------------------------------
# LLM - prose only, with a fallback that keeps the report shipping
# ---------------------------------------------------------------------------

LLM_DEVELOPER_PROMPT = """당신은 야생동물 관측 시스템의 일일 리포트 분석가다. 한국어로 답한다.

규칙:
- 제공된 JSON 수치만 근거로 쓴다. 새로운 숫자를 만들어내지 않는다.
- summary: 리포트 맨 위 blockquote에 들어갈 요약. 2문장 이내, 핵심만.
- analysis: "특이사항 분석" 섹션의 불릿 2~5개. 수치의 의미·패턴·주의점을 해석한다.
  단순 수치 나열(표에 이미 있음)은 금지. 데이터가 비어 있으면 "특이사항 없음" 한 개만.
- 반드시 아래 JSON 형식으로만 응답한다:
  {"summary": "...", "analysis": ["...", "..."]}"""


def generate_llm_sections(
    data: dict[str, Any],
    *,
    settings: Settings,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    """Ask gpt-5.2 for the two prose spans. Any failure returns the fallback."""
    fallback = {"summary": LLM_FALLBACK_TEXT, "analysis": [LLM_FALLBACK_TEXT], "llm_ok": False}
    if not settings.gms_api_key:
        logger.warning("GMS_API_KEY is not set; using the metrics-only fallback")
        return fallback

    owns_client = client is None
    http_client = client or httpx.Client(timeout=settings.daily_report_llm_timeout_seconds)
    try:
        response = http_client.post(
            f"{settings.gms_openai_base_url.rstrip('/')}/chat/completions",
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {settings.gms_api_key}",
            },
            json={
                "model": settings.daily_report_llm_model,
                "messages": [
                    {"role": "developer", "content": LLM_DEVELOPER_PROMPT},
                    {
                        "role": "user",
                        "content": json.dumps(data, ensure_ascii=False, sort_keys=True),
                    },
                ],
            },
        )
        response.raise_for_status()
        content = response.json()["choices"][0]["message"]["content"]
        parsed = json.loads(_JSON_FENCE.sub("", content.strip()))
        summary = str(parsed["summary"]).strip()
        analysis = [str(item).strip() for item in parsed["analysis"] if str(item).strip()]
        if not summary or not analysis:
            raise ValueError("LLM returned empty summary or analysis")
        return {"summary": summary, "analysis": analysis[:5], "llm_ok": True}
    except Exception as error:  # noqa: BLE001 - the report must ship without the LLM
        logger.warning("LLM section generation failed (%s); using fallback", error)
        return fallback
    finally:
        if owns_client:
            http_client.close()


# ---------------------------------------------------------------------------
# Storage and delivery
# ---------------------------------------------------------------------------


def build_report_payload(
    data: dict[str, Any],
    llm_sections: dict[str, Any],
    *,
    settings: Settings,
    generated_at: datetime | None = None,
) -> dict[str, Any]:
    timestamp = generated_at or datetime.now(UTC)
    report_date = date.fromisoformat(data["report_date"])
    weekday = WEEKDAY_KO[report_date.weekday()]
    body = render_report_body(data, llm_sections, settings=settings, generated_at=timestamp)
    if len(body.encode("utf-8")) > REPORT_BODY_MAX_BYTES:
        raise DailyReportError(
            f"report body exceeds {REPORT_BODY_MAX_BYTES} bytes; check the Gold inputs"
        )
    return {
        "reportId": f"report-{data['report_date']}",
        "reportDate": data["report_date"],
        "schemaVersion": REPORT_SCHEMA_VERSION,
        "generatedAt": timestamp.astimezone(UTC).isoformat(),
        "model": settings.daily_report_llm_model,
        "language": "ko",
        "title": f"야생동물 관측 일일 리포트 — {data['report_date']} ({weekday})",
        "summary": llm_sections["summary"],
        "body": body,
        "highlights": build_highlights(data),
    }


def store_report(
    clickhouse: ClickHouseWriter, payload: dict[str, Any], *, llm_ok: bool
) -> None:
    """Keep every generated report; ReplacingMergeTree keeps the newest per date."""
    clickhouse.client.command(
        """
        CREATE TABLE IF NOT EXISTS gold_daily_reports (
            report_date Date,
            report_id String,
            schema_version UInt32,
            generated_at DateTime64(3, 'UTC'),
            model String,
            title String,
            summary String,
            body String,
            highlights String,
            llm_ok Bool
        ) ENGINE = ReplacingMergeTree(generated_at)
        ORDER BY report_date
        """
    )
    clickhouse.client.insert(
        "gold_daily_reports",
        [
            [
                date.fromisoformat(payload["reportDate"]),
                payload["reportId"],
                payload["schemaVersion"],
                datetime.fromisoformat(payload["generatedAt"]),
                payload["model"],
                payload["title"],
                payload["summary"],
                payload["body"],
                json.dumps(payload["highlights"], ensure_ascii=False),
                llm_ok,
            ]
        ],
        column_names=[
            "report_date",
            "report_id",
            "schema_version",
            "generated_at",
            "model",
            "title",
            "summary",
            "body",
            "highlights",
            "llm_ok",
        ],
    )


def deliver_report(
    payload: dict[str, Any],
    *,
    settings: Settings,
    client: httpx.Client | None = None,
) -> dict[str, Any]:
    if not settings.daily_report_delivery_enabled:
        return {
            "status": "SKIPPED",
            "reason": "DAILY_REPORT_DELIVERY_ENABLED is false",
            "report_id": payload["reportId"],
        }
    if not settings.java_gold_base_url:
        raise DailyReportError(
            "JAVA_GOLD_BASE_URL is required when daily report delivery is enabled"
        )

    headers = {
        "Content-Type": "application/json",
        "Idempotency-Key": payload["reportId"],
    }
    if settings.java_gold_api_key:
        headers["Authorization"] = f"Bearer {settings.java_gold_api_key}"
    url = f"{settings.java_gold_base_url.rstrip('/')}{REPORT_DELIVERY_PATH}"

    owns_client = client is None
    http_client = client or httpx.Client(timeout=settings.java_gold_timeout_seconds)
    try:
        response = http_client.post(url, json=payload, headers=headers)
        response.raise_for_status()
    except httpx.HTTPError as error:
        raise DailyReportError(f"daily report delivery failed: {error}") from error
    finally:
        if owns_client:
            http_client.close()

    return {
        "status": "DELIVERED",
        "report_id": payload["reportId"],
        "http_status": response.status_code,
    }


def run_daily_report(
    *,
    clickhouse: ClickHouseWriter,
    report_date: date | str | None = None,
    settings: Settings | None = None,
    llm_client: httpx.Client | None = None,
    delivery_client: httpx.Client | None = None,
) -> dict[str, Any]:
    """Airflow entry point: gather → LLM → render → store → deliver."""
    resolved = settings or get_settings()
    if not resolved.daily_report_enabled:
        return {"status": "SKIPPED", "reason": "DAILY_REPORT_ENABLED is false"}

    if report_date is None:
        # The report covers the last complete local day.
        zone = ZoneInfo(resolved.reporting_timezone)
        resolved_date = datetime.now(zone).date() - timedelta(days=1)
    elif isinstance(report_date, str):
        resolved_date = date.fromisoformat(report_date)
    else:
        resolved_date = report_date

    data = gather_report_data(clickhouse, report_date=resolved_date, settings=resolved)
    llm_sections = generate_llm_sections(data, settings=resolved, client=llm_client)
    payload = build_report_payload(data, llm_sections, settings=resolved)
    store_report(clickhouse, payload, llm_ok=bool(llm_sections.get("llm_ok")))
    delivery = deliver_report(payload, settings=resolved, client=delivery_client)

    return {
        "status": "GENERATED",
        "report_id": payload["reportId"],
        "report_date": payload["reportDate"],
        "llm_ok": bool(llm_sections.get("llm_ok")),
        "body_bytes": len(payload["body"].encode("utf-8")),
        "delivery": delivery,
    }
