# Core AI Gold 연동 — 신규 화면 기능 API 요청

> **대상**: `java_backend/` 담당자 (참고 공유: 프론트팀 작업 목록)
>
> **작성 배경**: Core AI 팀이 전달한 4개 계약 문서(`Java-Gold-스냅샷-연동-계약.md`,
> `Java-Gold-테이블-명세서.md`, `Spring-연동-Core-AI-구현-노트.md`,
> `Java-내부-API-구현-요청-계약.md`)를 검토해, Gold 스냅샷 / 일일 리포트 /
> `encounterId`·`animalId` 데이터를 프론트 화면에 반영하려면 어떤 공개 API
> (`/api/v1/...`)가 새로 필요한지 정리한 문서입니다.
>
> Core AI ↔ Java 간 내부 계약(`/internal/v1/...`)은 이미 Core AI 쪽 구현이
> 끝나 있고, **Java의 내부 수신부 + 그 데이터를 프론트에 내려줄 공개 API**가
> 아직 없는 상태입니다. 이 문서는 그중 **공개 API 쪽**만 다룹니다. 응답
> 봉투·에러 코드는 `docs/API_SPEC.md` 0.1~0.2를 그대로 따릅니다.
>
> **2026-08-05 갱신**: 백엔드가 `FRONTEND_HANDOFF_20260805.md`로 실제 구현
> 스펙을 회신했습니다. 이 문서(2·3장)는 **요청 초안**이고, 실제와 다른
> 부분이 있습니다 — 최종 기준은 5장과 `FRONTEND_HANDOFF_20260805.md`
> 원문입니다. 프론트 코드는 이미 5장 기준으로 맞춰뒀습니다.

---

## 0. 왜 이 작업을 하는가 — 연구자용 서비스 고도화 요약

Core AI 4개 계약 문서를 근거로, 연구자에게 제공할 업데이트 항목을 한 줄씩
정리하면 다음과 같습니다. 아래 각 항목이 2장(API)·3장(프론트 작업)과
1:1로 대응됩니다.

**통계/집계**
- 관측 수·개체 수·트랙 수를 분리 제공해 "몇 번 나타났나"와 "몇 마리인가"를 정확히 구분
- 신뢰도·유사도 평균을 sum/count 기반으로 재계산해 통계 왜곡 제거
- 검수(정정/오탐/확인) 결과 반영 비율을 공개해 데이터 신뢰도를 수치로 제공

**공간 분석**
- GPS 0.01도 격자 기반 종별 관측 밀도 히트맵 제공

**개체 식별**
- `encounterId`(방문)와 `animalId`(개체)를 분리 도입해 개체 수 통계의 정확도 확보
- 종별 개체식별 준비도(표본 충분성·분리 마진)를 공개해 "왜 이 종은 개체 수가 없는지" 투명하게 설명

**로봇 운영 데이터**
- 로봇 실시간 상태(위치·배터리·현재 임무·미해제 장애) 대시보드 제공
- 임무 성공률·명령 성공률 등 운영 KPI 제공 (단, 진행 중 임무는 분모 제외)
- 임무 이력·장애 이력(MTTR 포함) 조회 기능 제공
- 분단위 텔레메트리(속도·경사·배터리·CPU온도) 시계열 제공

**일일 리포트 (신규)**
- 매일 자동 생성되는 한국어 일일 리포트 제공 (수치는 코드 산출, 요약문만 LLM 생성 → 수치 할루시네이션 없음)
- 급증 종·로봇 장애·신규 관측 구역·개체식별 승격 후보 등 특이사항 하이라이트 카드 제공
- 저품질 프레임 제외 건수·트랙 파편화율 등 데이터 품질 지표를 리포트에 공개

---

## 1. 선행 조건 (백엔드 착수 전 확인)

1. Gold 스냅샷 수신부(`POST /internal/v1/core-ai/gold-snapshots`)와 MySQL
   projection 테이블(`web_daily_species_summary` 등 9종)이 먼저 구현돼야
   아래 조회 API들이 의미가 있습니다. 스키마는
   `Java-Gold-테이블-명세서.md` 2~11절 기준.
2. `encounterId`/`animalId`는 기존 탐지 수신 경로(SQS/REST) DTO 변경
   건입니다. 리스너 ObjectMapper가 모르는 필드를 무시하는지 먼저 확인
   필요 (계약 원문 4장 3번) — 확인되면 Core AI가 Java 배포 전에 필드를
   먼저 보내기 시작해도 안전합니다.
3. 개체 수 재집계(`DISTINCT encounter_id` / `DISTINCT animal_id`)는 새
   테이블이 아니라 **기존 `detections` 테이블에 `encounter_id` 컬럼
   추가 + 집계 쿼리 수정**만으로 됩니다 (계약 원문 5장).
4. 일일 리포트는 저장 테이블·조회 API 설계가 전적으로 Java 재량입니다
   (정해진 스펙 없음) — 아래 4장은 프론트가 필요로 하는 최소 형태로
   제안한 것입니다.
5. **`robots/{robotUid}/...` 경로의 `robotUid`가 Gold `device_id`와 같은 값인지
   확인 필요.** 기존 로봇 API(`GET /api/v1/robots` 등)는 전부 `robotUid`를
   쓰는데, Gold 테이블 명세서는 `device_id`로 부릅니다. 같은 값을 가리키는
   다른 이름이면 문제없지만, JETSON에 별도 device id가 있다면 프론트
   `robot.ts`의 경로 파라미터를 다시 맞춰야 합니다.

---

## 2. 요청 API 목록

### 2.1 Stats 페이지 (`pages/Stats.tsx`, `api/stats.ts`)

**`GET /api/v1/stats/observation-counts?from=&to=&groupBy=day`** 🔴

관측 수(`encounterId` distinct) / 개체 수(`animalId` distinct) / 트랙 수
(`COUNT(*)`)를 분리해서 반환. 지금 트랙 수를 관측 수처럼 쓰고 있다면
숫자가 부풀려져 있을 가능성이 있어 우선순위 높음.

```json
{
  "trackCount": 320, "observationCount": 128, "individualCount": 9,
  "items": [
    { "date": "2026-08-03", "trackCount": 41, "observationCount": 17, "individualCount": 3 }
  ]
}
```

`items`는 프론트가 지금 당장은 쓰지 않지만(합계 3개 카드만 표시), 나중에 추이
차트를 붙일 걸 감안해 응답에 유지 요청. 최상위 `trackCount`/`observationCount`/
`individualCount`는 조회 기간 전체 합계입니다 — 프론트가 매번 `items`를 다시
합산하지 않도록 서버가 미리 계산해서 내려주세요.

**`GET /api/v1/stats/species-summary?from=&to=&groupBy=species|date|device`** 🔴

Gold `daily_species_metrics` 기반, 신뢰도는 `SUM/NULLIF(SUM,0)`으로
백엔드가 재집계해서 내려줌 (`average_*` 단순 평균 금지 — Gold 계약 6절).

```json
{ "items": [
  { "date": "2026-08-03", "species": "water_deer", "analysisStatus": "COMPLETED",
    "identityStatus": "NEW", "observationCount": 3,
    "averageSpeciesConfidence": 0.91, "matchedCount": 0, "newCount": 3, "uncertainCount": 0 }
] }
```

**`GET /api/v1/stats/verification-summary?from=&to=`** 🟡

검수율 도넛용 — `CORRECTED`/`FALSE_POSITIVE`/`VERIFIED` 건수 + 검수 대기 건수.

---

### 2.2 DetectionMap 페이지 (`pages/DetectionMap.tsx`, `api/map.ts`)

**`GET /api/v1/map/species-grid?date=&species=&deviceId=`** 🟡

0.01도 GPS 격자 단위 밀도. MySQL 원본엔 격자 집계가 없어 Gold
(`daily_species_regions`) 없이는 계산 자체가 불가.

```json
{ "items": [
  { "latitudeGrid": 35.32, "longitudeGrid": 127.73, "species": "water_deer",
    "observationCount": 3, "identifiedObservationCount": 3 }
] }
```

---

### 2.3 Individuals 페이지 (`pages/Individuals.tsx`, `api/individuals.ts`)

**`GET /api/v1/species/reid-readiness`** 🟢

종별 개체식별 준비 상태 (표본 부족 안내용). 삵·반달가슴곰·담비·오소리
외 종은 항상 `INSUFFICIENT_SAMPLE`.

```json
{ "items": [
  { "species": "leopard_cat", "status": "READY", "positiveMargin": 0.29 },
  { "species": "water_deer", "status": "INSUFFICIENT_SAMPLE", "positiveMargin": null }
] }
```

> 개체 등록/목록/CRUD 자체는 `docs/INDIVIDUALS_HANDOFF.md`가 이미 다루고
> 있으므로 중복 요청하지 않음. 여기서는 `animalId` 자동 매핑이 걸리는
> **어떤 종에서 오는지 안내**만 추가.

---

### 2.4 RobotManage 페이지 (`pages/RobotManage.tsx`, `api/robot.ts`)

**`GET /api/v1/robots/status?teamId=`** 🔴

로봇별 현재 상태(위치·배터리·현재 임무·충전 여부·미해제 장애 수).
Gold `robot_latest_status` + `robot_operation_status` 병합. 기존
`GET /api/v1/robots?teamId=`와 같은 팀 스코프 규약(쿼리 파라미터)을 맞췄습니다.

```json
{ "items": [
  { "robotUid": "robot-001", "lastSeenAt": "2026-08-05T01:00:00+00:00",
    "motionState": "MOVING", "sensorStatus": "NORMAL",
    "isOnMission": true, "currentMissionType": "PATROL", "currentMissionStartedAt": "...",
    "isCharging": false, "chargingStartedAt": null,
    "openFaultCount": 0, "latestOpenFaultSeverity": null, "latestOpenFaultCode": null }
] }
```

**`GET /api/v1/robots/{deviceId}/daily-activity?from=&to=`** 🟡

가동률·임무 성공률·명령 성공률 추이. **분모는 종료 이벤트만**
(진행 중 임무 제외 — 테이블 명세서 8절, 안 지키면 성공률 왜곡됨).

**`GET /api/v1/robots/{deviceId}/missions?status=&from=&to=`** 🟡

임무 이력(계획거리 vs 실주행거리, 실패 코드), 페이지네이션.

**`GET /api/v1/robots/{deviceId}/faults?openOnly=`** 🟡

장애 이력 + 미해제 장애 배지용.

**`GET /api/v1/robots/{deviceId}/telemetry?from=&to=`** 🟢

분단위 속도·경사·배터리·CPU온도. 기간 제한 필요(예: 최대 24h) —
분 단위라 장기간 조회 시 응답이 커짐.

---

### 2.5 DetectionFeed / DetectionModal (`pages/DetectionFeed.tsx`, `components/DetectionModal.tsx`, `api/detection.ts`)

**기존 `GET /detections`, `GET /detections/{id}` 응답에 필드 추가** 🔴

`encounterId`(항상 옴), `animalId`(nullable), `individualLabel`(nullable)
세 필드 추가. 새 엔드포인트 아님 — 기존 응답 확장.

---

### 2.6 일일 리포트 — 신규 페이지

**`GET /api/v1/reports/daily?date=YYYY-MM-DD`** 🔴

```json
{ "reportId": "report-2026-08-03", "reportDate": "2026-08-03",
  "title": "야생동물 관측 일일 리포트 — 2026-08-03 (일)",
  "summary": "총 17회 관측(전일 +6)...",
  "body": "(마크다운 전문)",
  "highlights": [ { "type": "SPECIES_SPIKE", "text": "고라니 탐지가 전일 대비 3배 증가" } ] }
```

**`GET /api/v1/reports/daily/list?from=&to=&limit=`** 🟢 (목록/캘린더용)

응답은 `{items: [...]}` (페이징 없는 목록 규약, `docs/API_SPEC.md` 0.1). 단건 조회와
경로를 분리한 이유는 응답 모양이 다르기 때문 — 같은 경로에 파라미터로
단건/목록을 나누면 응답 타입이 갈려 클라이언트 쪽 분기가 지저분해짐.

> `highlights[].type` 어휘는 Core AI 쪽에서 계속 늘어날 수 있음
> (계약 원문 3장). 백엔드는 모르는 `type`도 그대로 통과시켜야 하고,
> 프론트도 알 수 없는 type을 기본 카드로 렌더링하도록 방어적으로 구현.

---

## 3. 프론트엔드에서 우리가 만들 작업

> 백엔드 API가 하나씩 열리는 대로 순서대로 붙일 수 있게 화면별로 나눴습니다.

### Stats
- ✅ `stats.ts`에 `getObservationCounts()` 추가 — 트랙/관측/개체 3중 카운트 응답 받기(합계 필드 포함, 위 2.1 예시 참고).
- ✅ `Stats.tsx`에 "집계 정확도 — 트랙 · 관측 · 개체" 패널 추가. 기존 "총 감지 건수" KPI(=트랙 수 기준 그대로 유지)는 건드리지 않고 **새 패널로 병기**했습니다 — 기존 지표의 의미를 조용히 바꾸면 CSV 내보내기 등 다른 곳과 숫자가 안 맞아 보일 수 있어서, 백엔드 값이 들어오면 그때 재검토합니다.
- ✅ `stats.ts`에 `getSpeciesSummary()` + `groupSpeciesSummaryBySpecies()`(count 가중 평균으로 종 단위 재집계) 추가.
- ✅ `Stats.tsx`에 "종별 상세 지표" 표 추가 — 종별 관측 수, 재집계된 평균 신뢰도(`averageSpeciesConfidence`), MATCHED/NEW/UNCERTAIN 분해.
- ✅ 백엔드 API가 아직 없어 두 섹션 다 "Gold 연동" 배지 + "백엔드 연동 대기 중" 안내로 표시되도록 처리(다른 통계 실패로 전체 페이지가 에러로 안 보이게 독립 상태로 분리).
- ⬜ (보류) 검수율 정정 유형별 분해는 기존 "검수율"/"검수 진행 현황" 위젯이 이미 CORRECTED/FALSE_POSITIVE/VERIFIED/UNVERIFIED로 분해해서 제공 중이라 **추가 작업 불필요**로 판단, 별도 `getVerificationSummary()`는 만들지 않았습니다. 필요해지면 재검토.

### DetectionMap
- `map.ts`에 `getSpeciesGrid()` 추가.
- `DetectionMap.tsx`에 격자 밀도 히트맵 오버레이 레이어 추가 (종 필터·날짜 필터 연동).

### Individuals
- `species.ts`(또는 신규 `reid.ts`)에 `getReidReadiness()` 추가.
- `Individuals.tsx`에 "이 종은 아직 개체 식별 준비 중(표본 부족)" 안내 배지 추가 — 개체 수 0인 종에 대한 문의 방지용.

### RobotManage
- ✅ `robot.ts`에 `getRobotStatuses(teamId)`, `getRobotDailyActivity(robotUid, range)`, `getRobotMissions(robotUid, query)`, `getRobotFaults(robotUid, query)` 추가.
- ✅ `RobotManage.tsx` 사이드바 로봇 목록에 주행 상태·충전 중·미해제 장애 배지 추가(팀 전체 1회 조회 `getRobotStatuses`).
- ✅ 선택된 로봇에 새 패널 4개 추가: "운영 현황"(주행/센서 상태·현재 임무·충전·미해제 장애), "임무·명령 KPI"(오늘/최근 7일 토글, 성공률은 종료 이벤트만 분모로 — 테이블 명세서 8절), "임무 이력"(최근 5건), "장애 이력"(최근 5건 + 미해제 배지).
- ✅ 백엔드 API 없어도 각 패널이 "Gold 연동" 배지 + "백엔드 연동 대기 중" 안내로 독립적으로 표시(다른 패널에 영향 없음).
- ⚠️ **확인 필요**: 위 4개 엔드포인트 경로에 쓴 `{robotUid}`가 Gold 테이블의 `device_id`와 같은 값이라고 가정하고 만들었습니다. 다르면(예: JETSON의 별도 device id) 경로 파라미터를 바꿔야 합니다 — 1장 선행 조건에도 추가해뒀습니다.
- ⬜ (보류, 🟢 낮은 우선순위) `getRobotTelemetry()` 및 분단위 속도·경사·배터리·CPU온도 라인차트는 만들지 않았습니다. 기간 제한(예: 최대 24h)과 차트 라이브러리 선택이 필요해 범위가 커서, 위 4개보다 먼저 처리하는 게 낫다고 판단했습니다.

### DetectionFeed / DetectionModal
- `detection.ts` 응답 타입에 `encounterId`, `animalId`, `individualLabel` 필드 추가.
- `DetectionFeed.tsx`에서 같은 `encounterId`인 탐지를 한 방문으로 묶어서 표시.
- `DetectionModal.tsx`에 `individualLabel`이 있으면 개체 라벨 뱃지 표시.

### 일일 리포트 (신규)
- ✅ `api/reports.ts` 신규 생성 — `getDailyReport(teamId, date)`, `getDailyReports(query)`.
- ✅ `components/MarkdownBody.tsx` 신규 생성 — `body` 고정 6섹션 마크다운 전용 경량 렌더러
  (별도 라이브러리 없이 직접 구현: 헤더·blockquote·목록·표·굵게·구분선·캡션 지원).
- ✅ `pages/DailyReport.tsx`, `DailyReport.css` 신규 생성 — 날짜 이동(전날/다음날/date input),
  `highlights` 카드 렌더링(타입별 아이콘 매핑 + 알 수 없는 타입 기본 카드 처리), 리포트
  없음/로딩/에러 상태 처리.
- ✅ `App.tsx`에 `/reports` 라우트, `SideNavBar.tsx`에 "일일 리포트" 메뉴 + 아이콘
  (`assets/home/nav-report-icon.svg`) 추가.
- ⬜ 백엔드 API 붙기 전까지는 항상 "리포트 없음" 상태로 보임 — 정상. `GET
  /api/v1/reports/daily`가 열리면 자동으로 데이터가 채워짐(추가 프론트 작업 불필요).
- ⬜ (선택, 보류) 홈 대시보드에 오늘자 `highlights` 요약 위젯 노출, 리포트 목록/캘린더 뷰.

---

## 4. 우선순위 요약

| 우선순위 | 백엔드 API | 프론트 작업 |
|---|---|---|
| 🔴 높음 | observation-counts, species-summary, robots/status, reports/daily(단건), detections 필드 확장 | Stats KPI 카드, 탐지 응답 필드 반영, 일일 리포트 페이지 신규 |
| 🟡 중간 | verification-summary, species-grid, daily-activity, missions, faults | 검수율 분해, 지도 히트맵, 로봇 KPI/이력 |
| 🟢 낮음 | reid-readiness, telemetry, reports/daily(목록) | 개체 안내 배지, 텔레메트리 차트, 리포트 목록 |

---

## 5. 2026-08-05 백엔드 회신 반영 — `FRONTEND_HANDOFF_20260805.md`

백엔드가 이 문서 2·3장 기준으로 7개 Gold 조회 API + 리포트 2개를 실제로 열었고,
**요청서와 다르게 만든 부분 5개**를 회신했습니다. 프론트 코드(`api/stats.ts`,
`api/robot.ts`, `api/reports.ts`, `Stats.tsx`, `RobotManage.tsx`,
`DailyReport.tsx`)를 전부 이 회신 기준으로 다시 맞췄습니다.

### 5.1 이 문서와 실제가 다른 지점 (요청 초안 → 확정)

| # | 이 문서(2장, 초안) | 실제 확정 | 반영 상태 |
|---|---|---|---|
| 1 | `/robots/{deviceId}/...` | `/robots/{robotUid}/...` | ✅ 애초에 `robotUid`로 만들어서 문제없었음 |
| 2 | `{ items: [...] }` | `{ snapshot: {...} \| null, items: [...] }` | ✅ 반영 — `snapshot: null`을 "연동 전"으로, 요청 실패와 분리해서 표시 |
| 3 | `from=&to=` (ISO 시각) | **`YYYY-MM-DD`(KST 집계일, 양끝 포함)** | ✅ 반영 — `utils/period.ts`에 `toKstDateOnly()` 추가, Gold 계열 호출 전부 변환 |
| 4 | `groupBy=species\|date\|device` | 같음, **기본값 `species`** | ✅ 반영 — groupBy 생략, 서버가 이미 종 단위로 묶어 줘서 클라이언트 재집계(`groupSpeciesSummaryBySpecies`) 삭제 |
| 5 | 리포트 `?date=`/`?from=&to=` | 단건 `/reports/daily/{date}`(경로), 목록 `/reports/daily`(쿼리) | ✅ 반영 |

추가로 **로봇 상태 필드 이름이 예상과 달랐습니다** — `isOnMission`→`onMission`,
`isCharging`→`charging`, 장애의 `isOpen`→`open`, `openFaultCount`가 `0`이 아니라
`null`(모름)일 수 있음. 전부 반영했습니다.

### 5.2 새로 알게 돼서 고친 것 (요청서에 없던 내용)

- **`GET /stats/summary`에 이미 `trackCount`가 있었습니다.** Stats "집계 정확도"
  패널의 트랙 수·관측 수는 더 이상 (아직 없는) `observation-counts`를 기다릴
  필요가 없어서, 기존 summary 응답을 그대로 씁니다 — **지금 바로 실제 값이
  뜹니다.** 개체 수만 계속 전용 API 대기 중.
- **스냅샷 최신성 표시** — `robot_status`/`species-summary` 둘 다 "데이터
  기준: {generatedAt}" 문구를 추가하고, 24시간 이상 안 바뀌면 경고를 띄우도록
  했습니다(백엔드 요청사항, "파이프라인이 멈춰도 화면은 안 깨진다"의 유일한
  신호).
- **`missionSuccessRate`/`commandSuccessRate`는 원래도 서버 값을 그대로 썼어서**
  (분자/분모를 프론트에서 계산한 적 없음) 이 부분은 처음부터 안전했습니다.
  `null`일 때 "0%"가 아니라 "종료된 임무/명령 없음"으로 문구만 고쳤습니다.
- **가동 시간**(`firstSampleAt`~`lastSampleAt`)은 서버가 계산해 주지 않아
  프론트에서 직접 뺄셈하도록 `formatUptime()` 추가.
- **임무 이력이 페이징 응답**(`page/size/totalElements/...`)인 걸 몰랐어서
  `limit`으로 부르던 걸 `size`로 바꿨습니다. 장애 이력은 페이징이 아니라
  `openOnly`만 있고, 클라이언트에서 앞 5건만 자릅니다.

### 5.3 아직 반영 안 한 것 — 다음 작업

- **`detections` 응답의 `encounterId`/`animalId`/`individualLabel`은 이미 서버가
  주고 있습니다**(08-04부터). `api/detection.ts`에 `encounterId`·`animalId`
  필드를 아직 추가하지 않았고, `DetectionFeed.tsx`에서 같은 `encounterId`를
  한 방문으로 묶어 보여주는 것도 안 했습니다 — **다음으로 이어서 할 작업 1순위**
  (백엔드 대기 없이 바로 가능).
- `map/species-grid`(DetectionMap 히트맵)는 이번 라운드에서 손대지 않았습니다.

### 5.4 백엔드가 물어본 것(문서 8장) — 팀 확인 필요

1. `groupBy` 기본값 `species` 유지해도 되는지 — 프론트는 이 값을 그대로 쓰도록
   맞췄으니 **문제없다고 답하면 됩니다.**
2. 리포트 목록 `limit` 기본 30 — 목록 화면을 아직 안 만들어서 보류.
3. 마크다운 렌더러 — **이미 있습니다**(`components/MarkdownBody.tsx`, GFM
   표 지원하는 자체 경량 렌더러). 라이브러리 도입 필요 없다고 답하면 됩니다.
4. `snapshot.generatedAt` 노출 위치 — Stats "종별 상세 지표" 패널과 RobotManage
   "운영 현황" 패널에 노출했다고 답하면 됩니다.

### 5.5 2026-08-05 — `master` 머지 후 실제 소스로 재검증

백엔드 커밋이 `origin/master`에 머지된 걸 확인하고 이 브랜치에 받아온 뒤
(`git merge origin/master`), `FRONTEND_HANDOFF_20260805.md` 문서가 아니라
**실제 Java DTO·컨트롤러 코드**(`java_backend/.../domain/gold/`,
`.../domain/report/`)를 직접 읽어 한 번 더 대조했습니다. 문서와 실제가 100%
같았고, **문서에 없던 불일치를 하나 더 찾았습니다**:

- **`GET /robots/{robotUid}/daily-activity`는 단일 합계 객체가 아니라
  `{snapshot, items: RobotDailyActivityRow[]}` — 기간 내 날짜 수만큼 하루 한 행씩
  오는 목록**입니다(`RobotDailyActivityRow.java`, `GoldRobotController.java` 확인).
  `api/robot.ts`를 고쳐서 `getRobotDailyActivity()`는 이제 목록을 그대로 반환하고,
  새로 추가한 `aggregateDailyActivity()`가 화면에 필요한 기간 합계로 합칩니다 —
  성공률은 하루치 rate를 평균 내지 않고 **count를 먼저 합산한 뒤 다시 나눠서**
  계산합니다(Gold 신뢰도 SUM/COUNT 재집계와 같은 원칙).
- `RobotDailyActivityRow`에 문서에 없던 필드가 더 있었습니다
  (`averageCommandLatencyMs`, `completedMissionDistanceM`, `sampleCount`,
  `odometerDeltaM`, `averageSpeedMps`, `maximumSpeedMps`, `minimumBatteryPercent`,
  `maximumCpuTemperatureC`) — 타입에는 추가했고, 화면엔 필요한 것만 노출했습니다.
- `RobotMissionRow`에 `routeId` 필드가 있었는데 빠뜨렸었습니다 — 추가.

나머지(응답 봉투 `{snapshot, items}`/`GoldPageResponse`, 필드명, 쿼리 파라미터,
경로)는 실제 코드와 프론트가 전부 일치했습니다.

> 참고: 실제 Spring 서버는 아직 안 띄워봤습니다(OAuth·AWS IoT·LiveKit 시크릿이
> 필요해서 이 환경에서 바로 구동은 어려움) — 여기까지는 **소스 코드 대조**이지,
> 살아있는 백엔드로 돌려본 E2E 검증은 아닙니다. 로컬에 자격증명이 있는 환경에서
> 한 번 실행해 확인해보는 걸 권합니다.
