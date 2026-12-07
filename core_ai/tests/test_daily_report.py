import json
from datetime import UTC, datetime

import httpx
import pytest

from app.config import Settings
from app.daily_report import (
    LLM_FALLBACK_TEXT,
    build_highlights,
    build_report_payload,
    deliver_report,
    generate_llm_sections,
    render_report_body,
    run_daily_report,
)

GENERATED_AT = datetime(2026, 8, 3, 23, 30, tzinfo=UTC)  # 2026-08-04 08:30 KST


def _settings(**overrides) -> Settings:
    values = {
        "daily_report_enabled": True,
        "gms_api_key": "test-gms-key",
        "java_gold_base_url": "http://spring.internal:8080",
        "java_gold_api_key": "secret",
    }
    values.update(overrides)
    return Settings(_env_file=None, **values)


def _data(**overrides) -> dict:
    data = {
        "report_date": "2026-08-03",
        "species_today": {"water_deer": 12, "wild_boar": 3, "yellow_throated_marten": 1},
        "species_prev": {"water_deer": 4, "wild_boar": 5},
        "species_week_avg": {"water_deer": 5.1, "wild_boar": 4.2},
        "total_today": 16,
        "total_prev": 9,
        "robots": [
            {
                "device_id": "JIRI-ROBOT-01",
                "uptime_hours": 11.2,
                "uptime_percent": 92.0,
                "mission_completed": 5,
                "mission_failed": 0,
                "fault_count": 1,
                "emergency_stop_count": 0,
                "distance_m": 3400.0,
            }
        ],
        "faults": [
            {
                "device_id": "JIRI-ROBOT-01",
                "severity": "WARNING",
                "fault_component": "battery",
                "fault_message": "저전압",
                "raised_at_local": "14:02",
                "cleared_at_local": "14:31",
                "duration_minutes": 29.0,
                "is_open": False,
            }
        ],
        "quality_by_status": {"FAILED": 2},
        "unknown_animal_count": 1,
        "encounter_total": 16,
        "track_total": 36,
        "tracks_per_encounter": 2.25,
        "reid_separation": [
            {
                "species": "leopard_cat",
                "readiness": "SEPARATED",
                "separation_margin": 0.29,
                "positive_p10": 0.91,
                "negative_p90": 0.62,
                "positive_pair_count": 42,
                "negative_pair_count": 31,
            },
            {
                "species": "water_deer",
                "readiness": "INSUFFICIENT_DATA",
                "separation_margin": None,
                "positive_p10": None,
                "negative_p90": None,
                "positive_pair_count": 4,
                "negative_pair_count": 0,
            },
        ],
    }
    data.update(overrides)
    return data


LLM_SECTIONS = {
    "summary": "총 16건 탐지로 전일 대비 크게 늘었다. 고라니 급증이 두드러진다.",
    "analysis": ["고라니 탐지가 7일 평균 대비 2.4배로 급증했다."],
    "llm_ok": True,
}


# ---------------------------------------------------------------------------
# Rendering
# ---------------------------------------------------------------------------


def test_render_body_has_fixed_sections_in_order() -> None:
    body = render_report_body(
        _data(), LLM_SECTIONS, settings=_settings(), generated_at=GENERATED_AT
    )

    positions = [
        body.index("# 야생동물 관측 일일 리포트 — 2026-08-03 (월)"),
        body.index("> 총 16건 탐지로"),
        body.index("## 오늘의 핵심"),
        body.index("## 종별 관측 현황"),
        body.index("## 특이사항 분석"),
        body.index("## 로봇 운영"),
        body.index("## 데이터 품질"),
    ]
    assert positions == sorted(positions)
    # Numbers are code-injected, Korean species names applied, KST footer stamped.
    # Visits, not tracks: the headline counts animals that turned up.
    assert "관측 **16회** (전일 9회, +78%)" in body
    assert "트랙 파편화: 관측 16회를 트랙 36건으로 분할 (2.25배)" in body
    assert "| 고라니 | 12 | 4 | 5.1 | ▲ 급증 |" in body
    assert "| 담비 | 1 | 0 | 0.0 | 🆕 첫 관측 |" in body
    assert "JIRI-ROBOT-01 가동률 **92%**" in body
    assert "battery: 저전압 (14:02~14:31 복구)" in body
    assert "FAILED 2건 / 미확인 동물 1건" in body
    # Separation is reported per species: a usable threshold vs not enough pairs.
    assert "개체 식별 분리도 — 삵: 분리 확보 (양성 p10 0.91 / 음성 p90 0.62, 마진 +0.290)" in body
    assert "개체 식별 분리도 — 고라니: 표본 부족 (양성 4쌍 / 음성 0쌍)" in body
    assert "_생성: gpt-5.2 · 2026-08-04 08:30 KST" in body


def test_render_body_empty_day_keeps_sections() -> None:
    empty = _data(
        species_today={},
        species_prev={},
        species_week_avg={},
        total_today=0,
        total_prev=0,
        robots=[],
        faults=[],
        quality_by_status={},
        unknown_animal_count=0,
        reid_separation=[],
        encounter_total=0,
        track_total=0,
        tracks_per_encounter=None,
    )
    body = render_report_body(
        empty,
        {"summary": LLM_FALLBACK_TEXT, "analysis": [LLM_FALLBACK_TEXT]},
        settings=_settings(),
        generated_at=GENERATED_AT,
    )
    assert "## 종별 관측 현황\n관측 기록 없음" in body
    assert "## 로봇 운영\n특이사항 없음" in body
    assert "## 데이터 품질\n- 특이사항 없음" in body


def test_highlights_are_deterministic_and_capped() -> None:
    highlights = build_highlights(_data())
    types = [item["type"] for item in highlights]
    assert types[0] == "SPECIES_TOP"
    assert "SPECIES_SPIKE" in types  # 12 vs 5.1 avg
    assert "NEW_SPECIES" in types  # marten: no prior week, no prior day
    assert "REID_READY" in types  # leopard_cat cleared the separation gate
    assert len(highlights) <= 5

    # Only a SEPARATED species is surfaced as promotable; INSUFFICIENT_DATA is not.
    reid_texts = [item["text"] for item in highlights if item["type"] == "REID_READY"]
    assert len(reid_texts) == 1
    assert "삵" in reid_texts[0]


# ---------------------------------------------------------------------------
# LLM sections
# ---------------------------------------------------------------------------


def _llm_client(handler) -> httpx.Client:
    return httpx.Client(transport=httpx.MockTransport(handler))


def test_generate_llm_sections_parses_response() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.headers["Authorization"] == "Bearer test-gms-key"
        sent = json.loads(request.content)
        assert sent["model"] == "gpt-5.2"
        assert sent["messages"][0]["role"] == "developer"
        content = json.dumps(
            {"summary": "요약이다.", "analysis": ["분석 하나.", "분석 둘."]},
            ensure_ascii=False,
        )
        return httpx.Response(
            200, json={"choices": [{"message": {"content": f"```json\n{content}\n```"}}]}
        )

    sections = generate_llm_sections(_data(), settings=_settings(), client=_llm_client(handler))
    assert sections == {
        "summary": "요약이다.",
        "analysis": ["분석 하나.", "분석 둘."],
        "llm_ok": True,
    }


@pytest.mark.parametrize(
    "handler",
    [
        lambda request: httpx.Response(500, text="boom"),
        lambda request: httpx.Response(
            200, json={"choices": [{"message": {"content": "not json"}}]}
        ),
    ],
)
def test_generate_llm_sections_falls_back(handler) -> None:
    sections = generate_llm_sections(_data(), settings=_settings(), client=_llm_client(handler))
    assert sections["llm_ok"] is False
    assert sections["summary"] == LLM_FALLBACK_TEXT


def test_generate_llm_sections_without_key_falls_back() -> None:
    sections = generate_llm_sections(_data(), settings=_settings(gms_api_key=None))
    assert sections["llm_ok"] is False


# ---------------------------------------------------------------------------
# Payload and delivery
# ---------------------------------------------------------------------------


def test_build_report_payload_matches_contract() -> None:
    payload = build_report_payload(
        _data(), LLM_SECTIONS, settings=_settings(), generated_at=GENERATED_AT
    )
    assert payload["reportId"] == "report-2026-08-03"
    assert payload["reportDate"] == "2026-08-03"
    assert payload["schemaVersion"] == 1
    assert payload["model"] == "gpt-5.2"
    assert payload["language"] == "ko"
    assert payload["generatedAt"] == "2026-08-03T23:30:00+00:00"
    assert payload["summary"] == LLM_SECTIONS["summary"]
    assert payload["body"].startswith("# 야생동물 관측 일일 리포트")
    assert all({"type", "text"} <= set(item) for item in payload["highlights"])


def test_deliver_report_skips_when_disabled() -> None:
    payload = build_report_payload(
        _data(), LLM_SECTIONS, settings=_settings(), generated_at=GENERATED_AT
    )
    result = deliver_report(payload, settings=_settings())
    assert result["status"] == "SKIPPED"


def test_deliver_report_posts_with_idempotency_key() -> None:
    payload = build_report_payload(
        _data(), LLM_SECTIONS, settings=_settings(), generated_at=GENERATED_AT
    )
    seen: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["url"] = str(request.url)
        seen["idempotency"] = request.headers["Idempotency-Key"]
        seen["auth"] = request.headers["Authorization"]
        return httpx.Response(200, json={"ok": True})

    result = deliver_report(
        payload,
        settings=_settings(daily_report_delivery_enabled=True),
        client=_llm_client(handler),
    )
    assert result["status"] == "DELIVERED"
    assert seen["url"].endswith("/internal/v1/core-ai/daily-reports")
    assert seen["idempotency"] == "report-2026-08-03"
    assert seen["auth"] == "Bearer secret"


# ---------------------------------------------------------------------------
# run_daily_report end to end (fake ClickHouse, fake LLM, delivery off)
# ---------------------------------------------------------------------------


class _Result:
    def __init__(self, rows: list) -> None:
        self.result_rows = rows


class FakeClient:
    """Routes each Gold query by table name; records DDL and inserts."""

    def __init__(self) -> None:
        self.commands: list[str] = []
        self.inserts: list[tuple] = []

    def query(self, sql: str, parameters: dict | None = None) -> _Result:
        parameters = parameters or {}
        # Only the analysis-failure counts still come from track grain.
        if "gold_daily_species_metrics" in sql:
            return _Result([["FAILED", 2]])
        if "gold_daily_encounter_metrics" in sql and "GROUP BY species" in sql:
            start = parameters["start"]
            if start == parameters["end"] and start.isoformat() == "2026-08-03":
                return _Result([["water_deer", 12], ["wild_boar", 3]])
            if start == parameters["end"]:
                return _Result([["water_deer", 4]])
            return _Result([["water_deer", 36], ["wild_boar", 28]])
        if "gold_daily_encounter_metrics" in sql:
            return _Result([[15, 34]])
        if "gold_robot_telemetry_minute" in sql:
            return _Result([["JIRI-ROBOT-01", 672]])
        if "gold_robot_daily_activity" in sql:
            return _Result([["JIRI-ROBOT-01", 5, 0, 1, 0, 3400.0]])
        if "gold_reid_separation_daily" in sql:
            return _Result([["leopard_cat", "SEPARATED", 0.29, 0.91, 0.62, 42, 31]])
        if "gold_robot_fault_history" in sql:
            return _Result(
                [
                    [
                        "JIRI-ROBOT-01",
                        "WARNING",
                        "battery",
                        "저전압",
                        datetime(2026, 8, 3, 5, 2),
                        datetime(2026, 8, 3, 5, 31),
                        29.0,
                        False,
                    ]
                ]
            )
        raise AssertionError(f"unexpected query: {sql}")

    def command(self, sql: str) -> None:
        self.commands.append(sql)

    def insert(self, table: str, rows: list, column_names: list[str]) -> None:
        self.inserts.append((table, rows, column_names))


class FakeClickHouse:
    def __init__(self) -> None:
        self.client = FakeClient()


def test_run_daily_report_end_to_end() -> None:
    clickhouse = FakeClickHouse()

    def llm_handler(request: httpx.Request) -> httpx.Response:
        content = json.dumps({"summary": "요약.", "analysis": ["분석."]}, ensure_ascii=False)
        return httpx.Response(200, json={"choices": [{"message": {"content": content}}]})

    summary = run_daily_report(
        clickhouse=clickhouse,
        report_date="2026-08-03",
        settings=_settings(),
        llm_client=_llm_client(llm_handler),
    )

    assert summary["status"] == "GENERATED"
    assert summary["report_id"] == "report-2026-08-03"
    assert summary["llm_ok"] is True
    assert summary["delivery"]["status"] == "SKIPPED"  # Java endpoint not live yet

    assert any("gold_daily_reports" in command for command in clickhouse.client.commands)
    table, rows, columns = clickhouse.client.inserts[0]
    assert table == "gold_daily_reports"
    stored = dict(zip(columns, rows[0]))
    assert stored["report_id"] == "report-2026-08-03"
    assert stored["llm_ok"] is True
    # 672 uptime minutes → 11.2h / 47%; fault times land in KST (05:02 UTC → 14:02).
    assert "11.2h" in stored["body"]
    assert "14:02~14:31 복구" in stored["body"]


def test_run_daily_report_disabled_skips() -> None:
    summary = run_daily_report(
        clickhouse=FakeClickHouse(), settings=_settings(daily_report_enabled=False)
    )
    assert summary == {"status": "SKIPPED", "reason": "DAILY_REPORT_ENABLED is false"}
