# Java 내부 API 구현 요청 계약 (Core AI → Java 담당자 전달용)

작성일: 2026-08-03 · 작성: Core AI 담당 · 상태: **초안 (합의 대기)**

Java BE에 아직 없는 내부 엔드포인트 3개와, 이미 구현된 탐지 수신 경로의 계약
변경 1건(4장 `animalId`)을 한 번에 확정하기 위한 문서다.

| # | 엔드포인트 | 방향 | 상태 |
|---|---|---|---|
| 1 | `POST /internal/v1/core-ai/gold-snapshots` | Core AI → Java | Core AI 송신부 **구현 완료**, Java 수신부 없음 |
| 2 | `GET /internal/v1/corrections` | Core AI ← Java | Core AI 수신부 **구현 완료**, Java 제공부 없음 |
| 3 | `POST /internal/v1/core-ai/daily-reports` | Core AI → Java | **신규 제안** (LLM 일일 리포트, 양쪽 다 미구현) |
| 4 | 탐지 이벤트 계약 변경 (`animalId` 추가) | Core AI → Java | Core AI 송신부 **구현 완료**, Java DTO 필드·개체 매핑 필요 |

1·2번의 Core AI 쪽 코드는 `app/gold_delivery.py`, `app/corrections.py`가 정본이며,
아래 스키마는 그 코드에서 그대로 옮겼다. 3번만 협의로 바뀔 수 있다.

---

## 0. 공통 사항

- **인증**: 기존 `InternalApiKeyFilter` 그대로. `Authorization: Bearer {내부 API Key}`.
  키는 탐지 REST 백필과 같은 키를 공유한다 (Core AI 설정 `JAVA_GOLD_API_KEY`).
- **경로**: 전부 `/internal/v1` 아래. 유저 JWT 체계와 분리 (탐지 수신과 같은 이유).
- **시각**: 전부 ISO 8601 + 명시적 오프셋. Core AI는 UTC(`+00:00`)로 보낸다.
  `reportDate`·`observed_date` 같은 "일자" 필드만 예외로 날짜 문자열(`YYYY-MM-DD`,
  Asia/Seoul 기준 집계일)이다.
- **응답 봉투 없음**: 탐지 수신과 동일하게 `ApiResponse` 봉투를 씌우지 않는다.
- **멱등**: 세 엔드포인트 모두 재전송이 전제다 (Airflow 재시도). 같은 키의 재수신은
  덮어쓰기 또는 no-op이어야 하고, 409로 거절하면 재시도 루프에 갇힌다.

---

## 1. `POST /internal/v1/core-ai/gold-snapshots`

Airflow가 dbt build + 데이터 테스트 **성공 후에만** ClickHouse Gold 전체를 스냅샷으로
push한다. 실패한 빌드의 데이터는 절대 나가지 않는다. 하루 수 회, 최대 10MB.

상세 정본: `Java-Gold-스냅샷-연동-계약.md`, 테이블별 컬럼은 `Java-Gold-테이블-명세서.md`.

### 요청 헤더

| 헤더 | 값 |
|---|---|
| `Content-Type` | `application/json` |
| `Authorization` | `Bearer {키}` |
| `Idempotency-Key` | `gold_run_id`와 동일 |
| `X-Gold-Run-Id` | `gold-{uuid5}` — 같은 Airflow run의 재시도는 항상 같은 값 |
| `X-Content-SHA256` | `models` 정규화 JSON의 SHA-256 |

### 요청 본문 (schema_version = 4)

```json
{
  "gold_run_id": "gold-3f0e...",
  "schema_version": 4,
  "generated_at": "2026-08-03T09:00:00+00:00",
  "source": "clickhouse",
  "content_sha256": "ab12...",
  "models": {
    "daily_species_metrics":  { "row_count": 123, "columns": ["..."], "rows": [ { } ] },
    "daily_species_regions":  { "row_count": 0,   "columns": ["..."], "rows": [] },
    "robot_telemetry_minute": { },
    "robot_daily_operations": { },
    "robot_latest_status":    { },
    "robot_daily_activity":   { },
    "robot_mission_history":  { },
    "robot_fault_history":    { },
    "robot_operation_status": { }
  }
}
```

- `models`는 위 9개 키가 항상 전부 온다. 행이 없으면 `rows: []`.
- `rows`의 각 원소는 `columns` 이름을 키로 갖는 평면 객체다.

### Java 쪽 처리 규칙 (요청)

- **멱등 키는 `gold_run_id`**: 이미 반영한 run이면 no-op + 200.
- 스냅샷은 **전체 교체(replace)** 의미다. 이전 스냅샷과의 diff 계산은 필요 없다.
- 2xx면 Core AI는 성공으로 간주한다 (응답 본문은 자유, 파싱하지 않음).
  5xx/timeout이면 Airflow가 같은 `gold_run_id`로 재시도한다.

---

## 2. `GET /internal/v1/corrections`

사람 검수 결과(`species_corrected`)를 Core AI가 dbt build 직전에 당겨간다.
원본 `species`를 덮어쓰지 않고 따로 쌓는 현재 구조가 이 API의 전제라서, 저장은
이미 돼 있고 **내보내는 조회만 만들면 된다.**

### 요청

```
GET /internal/v1/corrections?since={cursor}&limit={1~2000}
Authorization: Bearer {키}
```

- `since`: 이전 응답의 `nextSince`를 그대로 되돌려준다. 최초 호출엔 없음.
  **inclusive**라 경계 중복이 와도 된다 (Core AI가 멱등 처리).
- `limit`: 기본 500.

### 응답

```json
{
  "items": [
    {
      "eventId": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
      "verificationStatus": "CORRECTED",
      "correctedSpecies": "water_deer",
      "verifiedAt": "2026-08-03T02:11:05+00:00"
    },
    {
      "eventId": "…",
      "verificationStatus": "FALSE_POSITIVE",
      "verifiedAt": "…"
    }
  ],
  "nextSince": "2026-08-03T02:11:05+00:00",
  "hasMore": false
}
```

- `verificationStatus`: `VERIFIED` | `CORRECTED` | `FALSE_POSITIVE`.
- `correctedSpecies`: `CORRECTED`일 때 필수 (영문 스네이크 종 코드).
- 같은 건이 여러 번 검수됐으면 **매 검수마다 한 항목**이어도 되고 최신만이어도 된다
  — Core AI는 (eventId, status, verifiedAt) 단위로 멱등 반영한다.
- 정렬: `verifiedAt` 오름차순. `nextSince`는 마지막 항목의 `verifiedAt`.

---

## 3. `POST /internal/v1/core-ai/daily-reports` — 신규 (LLM 확정)

Airflow가 **매일 08:30 KST**에 전일(Asia/Seoul 기준 완결된 하루) Gold 지표를 요약한
한국어 리포트를 1건 push한다. 프론트 "일일 리포트" 화면의 데이터 소스다.

- **모델 확정: `gpt-5.2`** (SSAFY GMS 프록시 경유 OpenAI Chat Completions).
- **수치는 LLM이 만들지 않는다.** 표·핵심 지표는 Core AI 코드가 Gold 쿼리 결과를
  템플릿에 직접 채우고, LLM은 요약 문장(`summary`)과 특이사항 해석 문단만 쓴다.
  숫자 할루시네이션이 구조적으로 불가능하게 한 설계라, Java·프론트는 본문 수치를
  신뢰해도 된다.

### 요청 본문 (schemaVersion = 1)

```json
{
  "reportId": "report-2026-08-03",
  "reportDate": "2026-08-03",
  "schemaVersion": 1,
  "generatedAt": "2026-08-04T00:30:00+00:00",
  "model": "gpt-5.2",
  "language": "ko",
  "title": "야생동물 관측 일일 리포트 — 2026-08-03 (일)",
  "summary": "총 17회 관측(전일 +6). 고라니 급증 3배, 로봇 장애 1건 복구 완료.",
  "body": "(아래 '본문 마크다운 형식'의 정형 마크다운 전문)",
  "highlights": [
    { "type": "SPECIES_SPIKE", "text": "고라니 탐지가 전일 대비 3배 증가" },
    { "type": "ROBOT_FAULT",   "text": "배터리 저전압 장애 1회 (14:02~14:31, 복구)" },
    { "type": "NEW_REGION",    "text": "남서 구역에서 담비 첫 관측" },
    { "type": "REID_READY",    "text": "삵: 개체 식별 분리도 확보 (마진 +0.290) — AUTO_REID 승격 검토 가능" }
  ]
}
```

### 본문 마크다운 형식 (정형 — 섹션 고정)

`body`는 항상 아래 6개 섹션을 이 순서로 갖는다. 프론트가 섹션 단위로 파싱하거나
그대로 렌더링해도 되도록 헤더 문구를 고정한다. 해당 없는 섹션은 "특이사항 없음"
한 줄로 채우되 섹션 자체는 생략하지 않는다.

```markdown
# 야생동물 관측 일일 리포트 — 2026-08-03 (일)

> 총 17회 관측(전일 +6). 고라니 급증 3배, 로봇 장애 1건 복구 완료.   ← LLM 생성 (2문장 이내)

## 오늘의 핵심
- 🔺 관측 **17회** (전일 11회, +55%)                                  ← 코드 주입
- 🦌 최다 종: **고라니 12회**
- 🤖 로봇 가동률 **92%** (JIRI-ROBOT-01)
- ⚠️ 장애 **1건** — 배터리 저전압, 복구 완료

## 종별 관측 현황
| 종 | 오늘 | 전일 | 7일 평균 | 추이 |                                  ← 코드 주입
|---|---:|---:|---:|---|
| 고라니 | 12 | 4 | 5.1 | ▲ 급증 |
| 멧돼지 | 3 | 5 | 4.2 | ▼ 감소 |

## 특이사항 분석
- 탐지의 60%가 05~07시에 집중 — 여명 활동 패턴과 일치한다.           ← LLM 생성
- 남서 격자(35.33, 127.73)에서 담비가 처음 관측됐다. 지속 관찰 필요.

## 로봇 운영
| 항목 | 값 |                                                        ← 코드 주입
|---|---|
| 가동 시간 | 11.2h |
| 임무 | 5건 완료 / 0건 실패 |
| 장애 | 1건 (14:02~14:31, 복구) |

## 데이터 품질
- 저품질 프레임 제외 2건 (LOW_IMAGE_QUALITY) / 검수 대기 1건          ← 코드 주입
- 트랙 파편화: 관측 17회를 트랙 38건으로 분할 (2.24배)
- 개체 식별 분리도 — 삵: 분리 확보 (양성 p10 0.91 / 음성 p90 0.62, 마진 +0.290)
- 개체 식별 분리도 — 고라니: 표본 부족 (양성 4쌍 / 음성 0쌍)

---
_생성: gpt-5.2 · 2026-08-04 00:30 KST · 데이터 기준: Gold v4, Asia/Seoul 일자_
```

- 굵기·이모지 등 표기 규칙까지 위 형식이 정본이다. LLM 생성 구간은
  blockquote 요약과 "특이사항 분석" 섹션 둘뿐이다.
- LLM 호출이 실패하면 그 두 구간을 "자동 분석을 생성하지 못했습니다"로 채워
  수치 리포트만이라도 정시에 push한다 (리포트 결손 < 지표 결손).

### 처리 규칙

- **멱등 키는 `reportId`** (= `report-{reportDate}`). 같은 날짜 재전송은 **덮어쓰기**
  — 리포트를 다시 생성하면 최신본이 유효하다.
- `body`는 마크다운, 최대 64KB.
- `highlights`는 카드 UI용 구조화 요약. `type` 어휘는 추후 확장 가능하므로
  Java는 모르는 `type`을 거절하지 말 것.
- 저장 테이블·조회 API(`GET /api/v1/reports?date=` 등)는 Java 재량.

### Core AI 쪽 구현 (참고 — 구현 완료)

`core_ai_daily_report` DAG(08:30 KST) → Gold 쿼리 → gpt-5.2 프로즈 생성 →
ClickHouse `gold_daily_reports` 보관 → 본 API로 push (`app/daily_report.py`).
수동 백필은 DAG conf `{"report_date": "YYYY-MM-DD"}`. GMS 키·모델은 환경 변수
(`GMS_API_KEY`, `DAILY_REPORT_LLM_MODEL`)로 관리하며 저장소에 커밋하지 않는다.

---

## 4. 탐지 이벤트 계약 변경 — `encounterId`·`animalId` 추가 (기존 SQS·REST 경로)

정본은 `CORE_AI_SYNC.md` 4.2 필드표(2026-08-03 갱신)다. 여기엔 Java 쪽 작업만 요약한다.

**서로 다른 두 개념이라 필드를 나눴다. 이 구분이 개체 수 통계의 정확성을 좌우한다.**

| 필드 | 뜻 | 신뢰 근거 | 언제 오나 |
|---|---|---|---|
| `encounterId` (string(36)) | **한 번의 방문** — 한 마리가 한 카메라에 나타난 한 번 | 시간 간격 + bbox 연속성. 임베딩 불필요 | 분석이 돌면 **항상** |
| `animalId` (string(64)) | **개체** — 다른 날에도 본 그놈 | 검증된 re-ID 임계값으로 판정된 경우만 | `identityStatus`가 `MATCHED`/`NEW`일 때만 |

- 같은 개체가 내일 다시 오면 **`encounterId`는 달라지고 `animalId`는 같다.**
- `animalId`는 **전송 시점의 canonical ID다**: 사람 검수로 개체가 병합됐으면 Core AI가
  merge map을 반영해 보내므로 Java는 받은 값을 그대로 쓰면 된다.
- 참고: `imageKey`(URL 아님)는 이미 Java DTO에 반영돼 있고 Core AI 송신부도 맞췄다.
  이 항목은 추가 작업 없음.

### 개체 수 카운트 — Core AI가 걸러서 보낸다

**`animalId`가 실려 오면 그대로 개체로 세도 된다.** Java 쪽에서 상태별로 거를 필요 없다.

Core AI 내부적으로는 모든 관측에 식별자가 붙지만, 그중 검증된 임계값으로 판정된
(`MATCHED`/`NEW`) 건만 내보낸다. 나머지 모드의 내부 ID는 encounter에서 기계적으로
파생된 값이라 **방문 ID를 다르게 쓴 것에 불과**해서, 보내면 개체 수가 방문 수로
부풀려진다. 방문 정보는 `encounterId`로 이미 가므로 빠지는 정보도 없다.

지금은 검증이 끝난 종이 없어 **`animalId`가 거의 오지 않는 것이 정상**이다. 종별
검증이 끝나는 대로 Core AI가 AUTO_REID로 승격하면 그 종부터 흘러들기 시작한다.
승격 근거는 매일 산출하는 분리도 지표(`gold_reid_separation_daily`, 일일 리포트
데이터 품질 절에도 노출)다.

**종별 정책** — 개체마다 생김새가 다른 종만 식별을 시도한다.

| 식별 시도 (검증 후 `animalId` 발급) | 식별 안 함 (`encounterId`만) |
|---|---|
| 삵(반점) · 반달가슴곰(가슴 반달무늬) · 담비(목·가슴 색) · 오소리(얼굴 줄무늬) | 고라니 · 노루 · 멧돼지 · 너구리 · 개 |

### Java 쪽 작업

1. `DetectionEventRequest`에 **`encounterId`·`animalId`** optional 필드 추가.
2. `animal_individuals` 매핑 (없으면 자동 생성 + `label` 채번, 예 "삵-1") 후
   `detections.individual_id` 채우기 — 조회·대시보드 표시는 이미 구현돼 있어 입력
   연결만 하면 된다.
3. **확인 요청**: SQS 리스너의 ObjectMapper가 모르는 필드를 무시하는지.
   무시한다면 Core AI가 Java 배포 전에 두 필드를 먼저 보내기 시작해도 안전하다.

---

## 5. 집계 규칙 — 두 DB가 같은 답을 내려면

같은 탐지 데이터가 ClickHouse(Core AI)와 MySQL(Java) 양쪽에 있다. **DB가 둘인 것
자체는 문제가 아니고, 무엇을 1건으로 셀지가 다르면 두 화면의 숫자가 갈린다.**

### 문제: MySQL 행 수 = 트랙 수 ≠ 관측 횟수

엣지 YOLO 트래커는 **한 마리를 여러 트랙으로 쪼갠다.** 계약대로 1트랙 = 1메시지라서,
고라니 한 마리가 한 번 지나가며 트랙 3개로 잘리면 `detections`에 **3행**이 쌓인다.
`COUNT(*)`로 세면 "탐지 3건"이 되지만 실제로는 **한 마리가 한 번** 온 것이다.

Core AI는 이걸 `encounter`(방문 = 한 마리가 한 카메라에 나타난 한 번)로 묶어서 푼다.
같은 방문의 트랙들은 **같은 `encounterId`를 갖고 온다.**

### 규칙 (이대로만 맞추면 Superset과 웹 대시보드가 일치한다)

| 세려는 것 | 세는 법 |
|---|---|
| **관측 횟수** (사람이 "몇 번 나타났나"로 이해하는 수) | `COUNT(DISTINCT encounter_id)` |
| 트랙 수 (트래커 파편화 진단용, 화면 노출 비권장) | `COUNT(*)` |
| **개체 수** | `COUNT(DISTINCT animal_id)` — 4장대로 `animalId`가 온 건만 |

- **Java 쪽 변경은 `encounter_id` 컬럼 하나 저장 + 집계 쿼리에 `DISTINCT` 추가가 전부다.**
  기존 통계 엔드포인트 구조를 바꿀 필요 없고, 계산 주체도 그대로 Java다.
- 일자 경계는 Core AI가 **encounter 시작 시각의 KST 일자** 기준으로 자른다. 자정을 걸친
  방문이 양쪽 날짜에 중복 계상되지 않게 하려면 Java도 `MIN(detected_at)` 기준으로
  묶는 것이 정확하다. 하루 몇 건 수준의 차이라 1차에선 무시해도 무방하다.

### Gold 스냅샷이 필요한 것 (Java가 자체 계산 불가)

MySQL에 원본이 없어 계산 자체가 안 되는 값들이다. 1장의 Gold 스냅샷으로 받는다.

- 지역 격자 분포(`daily_species_regions`), 로봇 운영·텔레메트리 Gold 전체
- 종별 개체 식별 준비도(`gold_reid_separation_daily`) 및 일일 리포트

### 왜 "Java 통계를 전부 Gold로 대체"를 제안하지 않는가

집계를 Core AI가 단독 소유하는 쪽이 이론적으로는 더 깔끔하다. 다만 Java에 이미 동작하는
통계 엔드포인트가 있고, 그걸 걷어내는 것은 **정확도 문제를 고치는 데 필요한 최소 변경이
아니다.** 위 규칙만 맞추면 두 DB가 같은 답을 내므로, 소유권을 옮기지 않고도 목적이
달성된다. 나중에 Gold 수신이 자리 잡으면 그때 옮겨도 늦지 않다.

---

## 6. 합의 필요 항목

1. 세 엔드포인트 경로·스키마 확정 (특히 3번은 전부 협의 가능)
2. corrections 페이지네이션: 위 `since`/`nextSince`/`hasMore` 방식 수용 여부
3. 리포트 노출 범위: 팀 단위 분리가 필요한가, 시스템 전역 1건인가
4. `species` 어휘 목록 공유 방식 (`TODO.md` B-8과 동일 건)
5. 활성화 순서: Java 배포 → Core AI가 `JAVA_GOLD_DELIVERY_ENABLED` /
   `SPRING_CORRECTIONS_PULL_ENABLED` 순차 활성화 (탐지 SQS처럼 스위치 방식)
6. `animalId` 매핑 정책(4장): 자동 생성 여부·label 채번 규칙은 Java 재량으로 확정
