# CLAUDE.md
AI가 들어간 waildscope가 맞다
원격 로봇 주행 제어 + AI 동물 감지 시스템.
**React 웹**에서 실시간 영상을 보며 로봇을 원격 조종하고, 로봇에 탑재된 AI가 동물을 감지해 백엔드로 전송한다.
LTE(외부망) 환경에서 동작해야 한다.

> 이 문서 작성자 관점: **Spring 백엔드 담당**. 백엔드 책임 위주로 상세하게 기술하고,
> 다른 팀 영역은 인터페이스(계약) 수준으로만 정의한다.

> **다대(多臺) 확장 전제**: 현재 구현은 로봇 1대지만, 여러 대를 관리하는 구조로 설계한다.
> 모든 명령/상태/감지 데이터는 `robotUid`를 항상 포함하고, MQTT 토픽에도 로봇 UID를 넣는다.
> 지금 값이 하나뿐이어도 필드·구조는 다대 기준으로 만들어 나중에 스키마를 엎지 않는다.

> **클라이언트는 React 웹이다.** 모바일 네이티브 앱이 아니다(`TODO.md` 결정 0).
> httpOnly 쿠키 인증이 성립하는 근거가 이것이다. 이 문서에서 "앱"은 React 웹 프론트를 뜻한다.

---

## 시스템 개요

로봇에는 컴퓨팅 유닛이 두 개 탑재된다:
- **라즈베리파이 (Pi 5, 1대)**: 주행 제어 + **외부 전송 창구**
- **젯슨 나노**: **카메라 탑재.** 촬영 + YOLO 동물 감지 추론

> ★ **카메라는 라파가 아니라 젯슨에 달려 있다.**
> 젯슨이 찍고 추론한 뒤 이미지를 **라파에 넘기고, 밖으로 내보내는 건 라파가 전부 한다.**
> (예전 문서의 "라파 CSI 카메라 겸용"·"Pi 4" 는 폐기됐다 — 2026-07-30 정정)

데이터 경로는 크게 세 갈래이며 서로 분리한다:
1. **조종 경로**: 웹 ↔ **LiveKit DataChannel** ↔ 라파 → 모터. **서버를 안 거친다** (2026-07-31 전환)
2. **영상 경로**: 젯슨/라파 → **LiveKit Cloud** → 웹. 서버는 입장 토큰만 발급한다
3. **AI 감지 경로**: 젯슨 촬영·YOLO → **라파가 전송** → 수집 서버 → 코어 AI → **SQS** → Spring → DB

```
[React 웹]
   │
   ├── 조종·영상: LiveKit Cloud ◄──────────────► [Pi 5 / 젯슨] ──► 모터
   │        ▲                                        ▲
   │        │ 입장 토큰만 발급                        Watchdog(★ 유일한 안전장치)
   │   [Spring Backend]
   │        │
   │        └── MQTT(AWS IoT Core) ──► stream START/STOP · estop
   │
   └── AI 감지: [젯슨나노 카메라+YOLO] ──► [Pi 5 전송] ──► [수집 서버] ──► [코어 AI]
                   (촬영·동물 유무)        (외부 창구)      (S3 업로드)    (종 분류)
                                                                              │
                                                            [Spring Backend] ◄┘
                                                              (SQS 수신·저장) ← 내 담당
```

> ★ **서버는 조종 명령 경로에 없다.** 그림에서 웹→로봇 화살표가 서버를 지나지 않는 게 핵심이다.
> 이것 때문에 안전 계층 2번이 사라졌다 (아래 "안전 규칙" 참조).

---

## Spring Backend 책임 (내 담당 / 이 저장소)

초기엔 3개(인증/제어/감지저장)로 봤지만 설계가 진행되며 **10개**로 늘었다.

| # | 도메인 | 상태 |
|---|---|---|
| 1 | 인증 / 회원 | **구현완료** (4개) |
| 2 | 팀 · 초대 · 코드 가입신청 | **구현완료** (21개) |
| 3 | 로봇 · 장치 관리 | **구현완료** |
| 4 | 감지 수신 · 조회 · 통계 · 검수 | **구현완료** (2026-07-30) |
| 5 | 영상 세션 (LiveKit 토큰 + 시청자 수) | **구현완료** (2026-07-31) |
| 6 | 개체 식별(re-ID) | **구현완료** (2026-08-03, 5개) — 지금은 **사람이 손으로** 붙인다 |
| 7 | Core AI 피드백 pull (`/internal/v1/corrections`) | **구현완료** (2026-08-03) |
| 8 | 종 마스터 조회 · **한글명 등록·수정** | **구현완료** (2026-08-04) |
| 9 | Core AI Gold 스냅샷 **수신 + 조회** | **구현완료** (수신 2026-08-04 · 조회 7개 2026-08-05) |
| 10 | Core AI 일일 리포트 수신 + 조회 | **구현완료** (2026-08-05, 3개) — 🟡 **팀 구분 없음**(전역 1건) |

> ★ **`encounterId`·`animalId` 는 구현완료다** (2026-08-04).
> 엣지 트래커가 한 마리를 여러 트랙으로 쪼개는데 `COUNT(*)` 로 세고 있어서
> **관측 수가 2.24배 부풀려져 있었다.** 집계를 `COUNT(DISTINCT encounter_id)` 로 바꿨다.
> ⚠️ **`COUNT(DISTINCT)` 는 NULL 을 통째로 무시한다** — 컬럼이 생기기 전 행이 전부 NULL 이라
> 그냥 세면 화면이 0 이 된다. 반드시 `COUNT(DISTINCT COALESCE(encounter_id, id))` 로 쓸 것.
> **행을 세는 자리(목록 total·CSV·검수 큐·개체 미지정)는 `COUNT(*)` 그대로 둔다.**

> 엔드포인트 총계는 `API_SPEC.md` 9장이 정본이나 **그 장의 상단 표는 아직 낡았다**
> (폐기된 WebSocket 조종이 실려 있다). 하단 감지·통계 표가 최신이다.

### 1. 인증 / 회원 — 구현완료
- **Google OAuth 2.0** 기반 소셜 로그인 (앱이 구글 SDK로 받은 ID Token을 서버가 검증)
- Access Token은 응답 body(30분), **Refresh Token은 httpOnly 쿠키**(14일, rotation)
- 응답 봉투는 `{success, data, error:{code, message}}` — **`error.code` 상수명이 곧 프론트 계약**이다
- 모든 시각은 **UTC ISO-8601 초 단위 + `Z`** (`API_SPEC.md` 0.2b). 서버는 KST를 만들지 않는다
- **없는 경로는 404 `ENDPOINT_NOT_FOUND`, 메서드 불일치는 405 `METHOD_NOT_ALLOWED`** (2026-07-31).
  전엔 catch-all 이 `NoResourceFoundException` 을 삼켜 **500** 이 나갔다 — 프론트가 오타와 장애를 구분 못 했다

### 2. 팀 · 초대 · 가입신청 — 구현완료
- **팀(연구팀) 모델**: 유저는 팀에 속하고(N:N), 팀이 로봇을 소유. 로봇 접근 권한은 팀 소속으로 판단
- **롤 3단계: `OWNER` / `MANAGER` / `MEMBER`**
  - **OWNER는 팀당 정확히 1명** — DB 유니크 제약(`uk_team_owner`)으로 강제
  - 권한 변경 = **소유권 양도**. 요청자는 자동으로 MANAGER로 강등된다
  - MANAGER는 초대·팀수정·MEMBER 제거·로봇 등록/삭제. 권한 변경만 OWNER 전용
- 팀 합류 경로가 **두 개**다: 이메일 초대(관리자가 지목) / 초대 코드 가입신청(코드 아는 사람이 신청 → 관리자 승인)
- 상세 권한표는 `API_SPEC.md` 0.3이 정본

### 3. 로봇 · 장치 관리 — 구현완료 (`TODO.md` A-16 · A-22)
- 등록·조회·수정·삭제(소프트) + 조종 강제 회수 + 장치 조회 + 장치 LiveKit 토큰
- **조회는 팀원 전부, 등록·수정·삭제는 OWNER · MANAGER** (`REQUIRE_MANAGER`).
  단 **조종 강제 회수(7.4)만 OWNER 전용** — 비상구라 최종 책임자 1명에게 둔다
- `robotUid`는 **서버가 자동 생성**한다 (사람이 입력하면 중복·오타로 MQTT 토픽이 충돌).
  채번은 **삭제된 로봇도 세서** 번호를 재사용하지 않는다 — 옛 로봇의 감지 이력이 새 로봇 것으로 보이면 안 된다
- ★ **`deviceId` 는 반대로 사람이 넣는다.** 값을 정하는 쪽이 우리가 아니라
  **상류(Core AI)** 다 — 감지 페이로드로 그 문자열이 오고 S3 객체 키에도 박혀 있다.
  - ★ **2026-08-04 부터 등록 필수(`@NotBlank`)이고 등록 후 변경 불가**다. 이 값 하나가
    **LiveKit 룸 이름 · identity · MQTT 토픽 키 · 감지 매핑 · AWS IoT 인증**을 전부 결정한다.
    비면 아무것도 안 되고, 바꾸면 로봇이 **옛 토픽을 구독한 채** 남아 START 도 estop 도 못 받는다.
    셋 다 **에러가 안 나고 "안 된다" 로만 보인다** → `null` 이던 값을 채우는 것만 허용한다
    (등록 필수화 이전 로봇을 살리는 경로). 장치를 교체했으면 로봇을 새로 등록한다
  - 같은 값 재전송은 통과시킨다 — 이름만 바꾸려는 요청까지 막으면 이름도 못 고친다.
    중복은 `DUPLICATE_DEVICE_ID` 409 (제약 이름 `uk_robots_device` 로 판별 —
    **schema.sql 에서 이름을 바꾸면 `RobotService` 도 같이 고쳐야 한다**)
- 권한 검증은 **`RobotAccessValidator` 한 곳** (`requireMember/requireManage/requireOwner`).
  **남의 팀 로봇은 `FORBIDDEN_ROBOT` 이 아니라 `FORBIDDEN_TEAM`** 으로 통일했다
- ★ **`robots.status` 는 제거했다** (2026-07-31). ONLINE/OFFLINE 을 채울 경로가 없었다 —
  MQTT `robot/{deviceId}/status` 구독에서 와야 하는데 백엔드가 구독하지 않아 **등록 직후 기본값에서
  영영 안 바뀌었다.** 화면엔 늘 "오프라인" 이 떠 있었다. **대시보드 `onlineCount` 도 같이 제거.**
  로봇 생존은 `GET /robots/{uid}/devices` 의 `lastSeenAt` 으로 본다 —
  갱신 주기가 길어 **"지금 온라인" 이 아니라 "최근 접속"** 으로 표현해야 정직하다
- `batteryLevel`·`lat`·`lng` 는 같은 이유로 아직 전부 NULL 이지만 **필드는 남겼다** (지도 화면이 쓸 예정)
- ★ **조종 점유 판정은 `control_sessions.status` 가 아니라 `last_ping_at > NOW()-10초`** 다.
  status 만 보면 앱이 죽었을 때 행이 ACTIVE 로 남아 로봇이 영영 잠긴다.
  **이 기준이 `RobotMapper.xml` · `ControlSessionMapper.xml` 두 곳에 있으니 같이 고쳐야 한다**
  (강제 회수 7.4 에서만 쓴다 — 조종 자체는 아직 안 열렸다)

### 4. 감지 수신 · 조회 · 통계 · 검수 — 구현완료 (`TODO.md` A-17 · A-18)
계약 정본은 **`CORE_AI_SYNC.md`**.

- **수신은 SQS 표준 큐가 주 경로**, `POST /internal/v1/detections`(REST)는 수동 재적재용 보조다.
  **1건 1메시지** — 배열로 묶으면 SQS 의 재배달·DLQ 판정 단위가 깨진다
- **식별자는 `deviceId`** 로 받아 백엔드가 `robots.device_id` 로 매핑한다. 로봇에 `robotUid` 를 심을 필요가 없다
- **S3 업로드는 파이썬 수집 서버**가 한다. 백엔드는 키만 받고 조회 시 presigned URL 을 발급한다
- 멱등 키는 `eventId`. 같은 배치를 다시 보내도 결과가 같다 (`CREATED` / `UPDATED` 로 구분)
- ★ **검수와 정정은 같은 기능이다.** `verification_status` 4상태로 합쳤다:
  `UNVERIFIED` / `VERIFIED` / **`CORRECTED`** / `FALSE_POSITIVE`
  - **`CORRECTED` 는 백엔드가 추가했다.** 종을 틀린 걸 "오탐" 으로 처리하면 **관측 사실 자체가 사라진다** —
    동물은 실제로 있었고 이름만 틀린 것이다. 통계에서 `FALSE_POSITIVE` 만 빼고 `CORRECTED` 는 정정된 종으로 센다
- **`species` 마스터에 FK 를 걸지 않는다.** 걸면 마스터에 없는 종이 올 때 **INSERT 가 통째로 실패해
  감지가 유실된다** — 이 시스템에서 가장 비싼 사고다. 대신 **미지 종을 자동 등록**한다(A-18).
  **수신·검수 두 경로 모두 붙어 있다** (2026-08-03 완결)
- 종 어휘는 **Core AI 데모 10종 + `unknown_animal`** 로 확정됐다. 색은 서버가 주지 않는다 —
  FE 가 `displayOrder` 로 팔레트를 인덱싱한다 (`color_hex` 제거)
- ★ **SQS 오류 분류가 곧 삭제 여부다.** `INVALID_DATA`(스키마 제약 위반) = 영구 → 삭제,
  `INTERNAL_ERROR` = 일시 → 재배달. **뒤집히면 큐가 영원히 막히거나 관측이 유실된다** —
  실제로 `temperature` 범위 초과가 일시로 분류돼 무한 재배달된 적이 있다

### 5. 영상·조종 — ★ **서버는 명령 경로에 없다** (2026-07-31 LiveKit 전환, A-19)

**예전 서술(WebSocket `/ws/control` → MQTT `cmd`)은 전부 폐기됐다.** 지금은 이렇다:

- 조종 명령은 **프론트 ↔ 라파가 LiveKit DataChannel 로 직접** 주고받는다. 서버를 안 거친다
- 백엔드가 하는 건 **입장 토큰 발급 + 시청자 수 세기** 뿐이다
  - `POST/DELETE /robots/{uid}/stream-sessions` (+`/keepalive`)
  - 첫 시청자에 MQTT `stream {"action":"START"}`, 마지막 시청자에 `STOP`
  - **라파는 평소 LiveKit 에 안 붙어 있다** — 배터리·발열·비용(800kbps × 24h = 8.6GB/일)
  - **LiveKit webhook**(`participant_left`)으로 브라우저 강제 종료도 즉시 정리한다.
    ★ 하지만 **webhook 이 스케줄러를 대체하지 않는다** — webhook 은 네트워크 신호라 유실될 수 있다
- **`ws/control`·`control_sessions` 락·`CONTROL_DENIED`·MOVE 발행은 구현된 적 없고 앞으로도 안 한다.**
  `API_SPEC.md` 7장 전체 폐기. **`7.4 OWNER 강제 회수`(REST)만 살아 있다**
- 조종권은 **뺏지 않는다** — "본인이 놓아야 다른 사람이 잡는다". 강제 회수는 비상구다
- ★ **`canControl` 은 2026-08-04 부터 `true`** 다. 라파 워치독(B-3)이 확인돼 조종을 열었다.
  🔴 **단 조종권 락이 없다** — 지금은 **보고 있는 사람 전원**이 `canPublishData=true` 라
  동시 조작이 된다. 라파에는 누구 명령을 들을지 고르는 로직이 없고, identity별 `seq` 판정은
  *같은 사람의* 순서 역전만 거른다. 운영자가 여럿이면 한 명에게만 주는 락이 필요하다

> **왜 이 전환이 안전 문제인가**: 서버가 명령 경로에서 빠지면서 **3단 안전 계층의 2번
> (서버가 STOP 발행)이 사라졌다.** 라파 워치독이 **유일한** 안전장치다.
> 정본은 `LIVEKIT_SYNC.md` (3자 공통 계약).

### 6. 로봇 상태 중계 — 미구현
- `robot/{deviceId}/status` 구독 → 앱 실시간 전달
- **저장 주체는 정해졌다** — Telemetry Collection Server → DWH (공통 아키텍처 v4).
  Spring 은 같은 토픽을 구독하되 **저장 없이 실시간 전달만** 한다. 아직 미구현이다
- 이게 없어서 `robots.status` 를 지웠다 (위 3번 참조)

### 7. Gold 스냅샷 수신 · 조회 — 구현완료 (수신 2026-08-04 · 조회 2026-08-05)

Airflow 가 dbt Gold 아홉 모델을 한 버전 스냅샷으로 밀면 MySQL projection(`web_*` 9개)에 저장하고,
화면이 그걸 읽는다. 수신 계약 정본은 `other/Java-Gold-스냅샷-연동-계약.md`,
화면 요구 정본은 **`CORE_AI_GOLD_API_HANDOFF.md`** (프론트 작성).

| 엔드포인트 | 원본 모델 |
|---|---|
| `GET /stats/species-summary` | `daily_species_metrics` |
| `GET /map/species-grid` | `daily_species_regions` |
| `GET /robots/status` | `robot_latest_status` + `robot_operation_status` |
| `GET /robots/{uid}/daily-activity` | `robot_daily_activity` + `robot_daily_operations` |
| `GET /robots/{uid}/missions` · `/faults` · `/telemetry` | 같은 이름의 모델 3개 |

- ★ **조회는 `status=ACTIVE` 인 세대만 본다.** `web_*` 행은 `gold_run_id` 별로 겹쳐 쌓이므로
  조건을 빠뜨리면 **옛 스냅샷과 새 스냅샷이 더해져 숫자가 두 배**가 되고, 적재 중인 `LOADING`
  세대까지 섞이면 **반쯤 들어온 데이터가 화면에 나간다**
- ★ **응답에 `snapshot{goldRunId, generatedAt}` 이 같이 나간다.** Gold 는 실시간이 아니라
  하루 한 번 밀려 오는데, 없으면 화면이 "지금 배터리 82%" 로 읽는다.
  **파이프라인이 멈춰도 기존 `ACTIVE` 가 그대로 남아 화면은 멀쩡한 숫자를 계속 보여준다** —
  날짜가 안 바뀌는 것이 유일한 신호다
- ★ **평균은 저장된 `average_*` 컬럼을 쓰지 않는다.** 그 값은 행 하나 안에서만 유효해서
  `AVG(average_*)` 로 묶으면 **관측 300건짜리와 1건짜리가 같은 무게**로 들어간다 →
  `SUM(sum)/NULLIF(SUM(count),0)`. 표본이 0이면 **`null` 이지 0.0 이 아니다**
- ★ **성공률(`missionSuccessRate`)은 재계산하지 않는다.** 분모가 **종료된 이벤트**라
  `missionStartedCount` 로 나누면 진행 중 임무가 실패로 잡힌다. 종료 이벤트가 없는 날은
  **`null` 이지 0% 가 아니다** — 차트에서 선을 끊어야 한다
- ★ **팀 격리는 `JOIN robots` 다.** Gold 는 `device_id` 만 들고 오고 팀을 모른다 —
  그 조인이 곧 권한 경계라 빠뜨리면 **남의 팀 로봇 데이터가 그대로 나간다**
- ★ **`/robots/status` 의 목록 주인은 `robots` 고 Gold 쪽은 `LEFT JOIN` 이다.**
  `gold_run_id` 조건을 `WHERE` 로 내리면 LEFT JOIN 이 INNER 로 무너져 **로봇 목록이 통째로 빈다** —
  로봇 6모델이 지금 전부 비어 있어서 잘못 짰으면 바로 그 증상이 났다
- **경로·파라미터의 로봇 식별자는 `robotUid` 다.** 핸드오프 문서는 `deviceId` 로 적었지만
  REST 경로 규약이 `robotUid` 라 여기만 다르면 프론트가 두 식별자를 섞어 들고 다닌다.
  변환은 서버가 한다
- **기간은 `LocalDate`(KST 발생일)** 다. `observed_date` 는 Core AI 가 이미 KST 로 끊어 놓은
  값이라 우리가 다시 변환하면 **하루가 밀린다** → `tz` 파라미터를 두지 않는다.
  ⚠️ **텔레메트리만 UTC 시각**이고 **최대 24시간**이다 (로봇당 1440행/일)
- 🟡 **지금은 로봇 6모델이 전부 비어 있어 응답이 빈 배열인 것이 정상**이다. 종 2모델만 값이 온다

### 8. Core AI 일일 리포트 — 구현완료 (2026-08-05)

Airflow 가 매일 **08:30 KST** 에 전일 Gold 지표를 요약한 한국어 리포트 1건을 push 한다.
계약 정본은 `other/Java-내부-API-구현-요청-계약.md` **3장**.

```
POST /internal/v1/core-ai/daily-reports        수신 (공용 내부 API Key)
GET  /api/v1/reports/daily/{date}              단건 (body 포함)
GET  /api/v1/reports/daily?from=&to=&limit=    목록 (body 없음)
```

- ★ **수치는 LLM 이 만들지 않는다.** 표·핵심 지표는 Core AI **코드**가 Gold 쿼리 결과를
  템플릿에 채우고 LLM 은 요약 문장과 "특이사항 분석" 문단만 쓴다 →
  **본문 수치를 검산하지 않는다.** 우리는 저장·전달만 한다
- ★ **재전송은 덮어쓴다 — Gold 스냅샷과 정반대다.** 저긴 같은 `gold_run_id` 에 다른 내용이 오면
  **409** 인데(스냅샷은 한 시점의 사실이라 조용히 갈리면 안 된다), 리포트는 **다시 생성한 최신본이
  유효하다**. 여기서 409 를 주면 **Airflow 재시도 루프에 갇힌다** (계약 0장)
- ★ **멱등 키를 `report_date` 로 잡았다** (계약이 말한 `reportId` 가 아니라).
  `reportId` 가 `report-{reportDate}` 라 둘은 1:1 이고, 우리 조회 경로가 "그날의 리포트" 하나다.
  `report_id` 에 유니크를 걸면 저쪽이 규칙을 바꿨을 때 INSERT 가 실패하고 영원히 못 들어온다
- ★★ **`highlights[].type` 을 enum 으로 받지 않는다.** 계약이 어휘 확장을 명시했고
  "모르는 type 을 거절하지 말 것" 이라고 못 박았다 — enum 이면 새 type 이 나오는 순간 400 이고,
  **Airflow 는 4xx 를 재시도하지 않아 그날 리포트가 영영 유실된다.**
  `List<Map<String,Object>>` 로 받아 JSON 컬럼에 그대로 넣는다 (Gold `rows` 와 같은 판단) —
  저쪽이 필드를 더 붙여도 보낸 것이 그대로 나간다
- ★ **본문이 `MEDIUMTEXT` 다.** 계약 상한이 64KB 인데 utf8mb4 는 한글 한 자가 3바이트라
  `TEXT`(65,535 **바이트**)면 잘린다. **잘린 마크다운은 에러가 아니라 "표가 깨진 리포트"** 로 나온다
- ★ **요청 본문이 camelCase 다.** 같은 문서·같은 키로 오는 Gold 스냅샷은 snake_case 라
  헷갈리기 쉽다 — 잘못 짜면 **전 필드가 null 로 들어온다**
- **없는 날짜는 404 `REPORT_NOT_FOUND`** 다. 빈 응답을 주면 프론트가 빈 마크다운을 렌더링해
  **"리포트가 없는 날"(정상)과 "본문이 비어 온 날"(장애)이 화면에서 같아진다**
- **목록에 `body` 를 담지 않는다** — 64KB × 30일이면 응답이 2MB 다. 그래서 단건과 목록의
  **경로를 나눴다**(핸드오프는 같은 경로에 겹쳐 뒀다). 파라미터로 응답 모양이 갈리면 눈에 안 보인다
- 🟡 **팀 구분이 없다** (2026-08-05 결정). 저쪽이 전역 1건 전제이고 로봇이 1대라 전역 = 팀 하나다.
  ⚠️ **팀이 둘이 되는 순간 남의 팀 관측이 섞인 리포트가 나간다** — 그때 `team_id` 추가 +
  백필 + 조회 팀 필터가 필요하다

---

## 다른 팀 영역 (인터페이스만 정의)

### 라즈베리파이 (Pi 5, 1대 — 주행 + 외부 전송 창구) (담당: 로봇/펌웨어 + 데이터 파이프라인)
Pi 5 한 대가 주행 제어와 **바깥으로 나가는 모든 전송**을 맡는다. **카메라는 달려 있지 않다.**

- **주행**: **LiveKit DataChannel** 로 조종 명령 수신 → GPIO/PWM으로 모터 직접 제어 (아두이노 없음).
  ~~MQTT `cmd` 구독~~ 은 폐기됐다
- **Watchdog**: 0.5초간 명령 없으면 자동 정지. systemd로 자동 실행/재시작.
  ★ **이제 이게 유일한 안전장치다**
- **전송 창구**: 젯슨이 넘긴 감지 이미지·관측 이벤트를 **라파가 밖으로 내보낸다.**
  LTE 회선이 라파에 물려 있으므로 외부 egress 가 한 점으로 모인다.
- 주행 프로세스와 전송 프로세스는 **별도 프로세스**로 분리 (전송이 막혀도 제어 독립)
- **MQTT 는 구독만 한다** — `robot/{deviceId}/stream`(START/STOP) · `robot/{deviceId}/estop`
- ⚠️ **Pi 5 는 RTC 가 내장이지만 별도 배터리를 꽂아야 유지된다.** 안 꽂으면 Pi 4 와 똑같이
  전원을 껐다 켤 때 시계가 초기화되고, 부팅 시 NTP 동기화가 늦으면 타임스탬프가 통째로 어긋난다.
  **서버는 이걸 막을 수 없다** → **배터리 연결 여부를 확인할 것** (`EMBEDDED_SYNC.md` T-2)

### 젯슨 나노 — 카메라 + AI 감지 (담당: 코어 AI)
- **카메라가 여기 달려 있다.** 촬영 → YOLO 로 **동물 유무 이진 판정** + 트래킹
- **종은 판정하지 않는다.** 트랙이 끝나면 대표 이미지(crop)를 라파에 넘기고, 라파가 전송한다
- 종 분류는 그 뒤 **코어 AI(BioCLIP)** 가 유일하게 한다
- **Spring은 이 결과의 "수신자".** 감지 결과 스키마는 `CORE_AI_SYNC.md` 가 정본

---

## 팀 경계 (중요)

내(백엔드) 접점은 세 곳:
1. **영상 입장 토큰**: 웹·로봇 → 나 (LiveKit 토큰 발급). 권한 판단이 팀 소속에 달려 있어 백엔드가 아니면 못 한다
2. **로봇 깨우기·정지**: 나 → MQTT (`stream` · `estop` 발행)
3. **AI 감지 결과**: 코어 AI → SQS → 나 → DB (내가 수신·저장)

**조종 명령 자체는 내 경로가 아니다** — 프론트↔라파 직결이다. 넘지 않는다.
~~`GET /robots/{robotUid}/stream-token`~~ 초안은 자체 스트림 서버 전제라 **폐기**됐고
`stream-sessions` 3종으로 대체됐다.

주의: 로봇 상태(`robot/{deviceId}/status`) 저장은 **Telemetry Collection Server 담당으로 확정**됐다.
Spring 은 같은 토픽을 구독하되 저장하지 않는다 — MQTT pub/sub 이라 코드는 안 겹친다.

---

## 다대(多臺) 설계 원칙 (필수)

현재 1대지만 여러 대 전제로 짠다. 아래를 처음부터 지켜 나중에 스키마를 안 엎는다.

1. **모든 데이터에 `robotUid` 포함** — 명령, 상태, 감지 이벤트 전부. 값이 하나여도 필드는 존재.
2. ★ **MQTT 토픽 키는 `deviceId`** — `robot/{deviceId}/stream` 형태 (2026-08-04, `robotUid` 에서
   변경). 고정 토픽(`robot/stream`) 금지. **라파는 자기 `deviceId` 만 알고 AWS IoT 인증도 그
   값 기준**이라, `robotUid` 로 쏘면 아무도 구독하지 않는 토픽에 나가고 **로그엔 성공이 찍힌다.**
3. ★ **LiveKit 룸 이름 = `deviceId`** (2026-08-04, `robotUid` 에서 변경). identity 도 같이
   (`JIRI-CAM-01-drive`). 라파·젯슨은 자기 `deviceId` 를 설정으로 들고 있지만 `robotUid` 는
   서버가 채번한 값이라 모른다 — 룸을 `deviceId` 로 두면 **장치가 서버에 묻지 않고도 자기 방을 안다.**
   **MQTT 토픽과 REST 경로는 `robotUid` 그대로다.** 한쪽만 고치면 서로 다른 방에 들어가고
   **에러 없이 "영상이 안 나온다" 로만 보인다**
   - ⚠️ 그래서 **`deviceId` 가 로봇 등록 필수값이 됐다.** 빈 문자열로 지우는 경로도 막았다
4. **Robot은 독립 엔티티** — DB `robots` 테이블. 팀(Team)이 소유, User는 팀 소속으로 접근.
5. **접근 권한 검증 계층** — "이 유저의 소속 팀이 이 로봇을 소유하는가" 확인. 1대일 땐 형식적, 다대일 땐 필수.
6. **감지 이벤트도 robotUid로 귀속** — `deviceId → robots.device_id` 매핑으로 항상 기록.

> **식별자 이름은 `robotUid` 로 통일한다.** 내부 PK `robots.id` 와 구분이 필요해서다.
> 엣지 장치 식별자인 `deviceId`(예 `JIRI-CAM-01`)는 **별개 값**이니 헷갈리지 말 것.

---

## 인터페이스 계약 (Contract)

### MQTT — ✅ **확정·구현됨.** 브로커는 **AWS IoT Core** (2026-08-02, `TODO.md` A-21)
브로커는 중계소. **Spring이 발행자, 라파가 구독자.**
LTE/CGNAT 환경이라 양쪽 모두 브로커로 바깥 연결 유지 → NAT 우회.

**토픽에 `{robotUid}`를 넣어 로봇별로 분리한다.** (다대 확장의 핵심 — 고정 토픽 금지)

| 토픽 | 발행자 | 구독자 | QoS | 페이로드 |
|------|--------|--------|---|----------|
| `robot/{deviceId}/stream` | Spring | 해당 라파 | 1 | START 는 **LiveKit 입장권 포함**, STOP 은 `{"action":"STOP"}` |
| `robot/{deviceId}/estop` | Spring | 해당 라파 | 1 | `{"estop":true}` |
| `robot/{deviceId}/status` | 라파 | Spring, 데이터파이프라인 | 1 | 텔레메트리 (구독 미구현) |
| ~~`robot/{deviceId}/cmd`~~ | — | — | — | **폐기.** LiveKit DataChannel 로 대체 |

전부 **UTF-8 JSON, `retained=false`**. retained 를 쓰면 브로커가 마지막 메시지를 붙들었다가
나중에 붙은 로봇에 흘려 **아무도 안 보는데 송출이 시작된다.**

- ★ **`cmd` 는 죽은 토픽이다.** 라파가 구독하지 않으므로 여기 뭘 쏘면 **로그엔 성공이 찍히고
  로봇은 반응하지 않는다.** 실제로 한 번 밟았다 (A-20 — 강제 회수가 이 토픽으로 정지를 쏘고 있었다)
- ★ **START 페이로드에 LiveKit 입장권이 실려 나간다** (2026-08-03). 라파는 HTTP 를 안 쓴다 —
  계약서에 서버 주소가 없어 부를 대상이 없었기 때문이다. `{"action":"START","token":..,"wsUrl":..,"room":..}`
  - **`identity` 는 안 보낸다** — JWT 의 `sub` 에 이미 있고 LiveKit SDK 가 거기서 읽어간다
  - **`room` 은 보낸다** — 라파가 `ROBOT_UID` 와 대조해 설정 착오를 부팅 때 잡는 용도
  - ⚠️ **라파는 START 를 받을 때마다 토큰을 갱신해야 한다.** "이미 송출 중이면 무시" 로 짜면
    갱신 토큰이 버려져 **1시간 뒤 재접속에 실패**한다. 서버는 10분마다 새 START 를 민다
- ★ **`estop` 이 서버가 로봇을 세울 수 있는 유일한 살아 있는 경로다.**
  ⚠️ 페이로드가 `{"estop":true}` 인데 `LIVEKIT_SYNC.md` 에 `{"type":"ESTOP"}` 로 잘못 적혀 있었다 —
  라파가 어느 쪽으로 짰는지 확인 대기 중이다
- 라파/젯슨은 **자기 `robotUid`가 박힌 토픽만** 구독한다. 와일드카드로 받으면 남의 로봇 신호에 반응한다
- MOVE 규격 논쟁(`-1~1` vs `-255~255`)은 **없어졌다** — 서버가 명령 경로에서 빠졌다

### AWS IoT 인증 — ★ **서버와 로봇의 방식이 다르다**

같은 브로커인데 자격증명 종류가 다르다. **서로의 방식을 따라 하면 안 된다.**

| | 백엔드(Spring) | 라파·젯슨 |
|---|---|---|
| 인증 | **SigV4 서명 (인증서 없음)** | **X.509 클라이언트 인증서** |
| 근거 | EC2 인스턴스 역할이 자격증명을 준다 (SQS·S3 와 같은 경로) | 장치는 AWS 자격증명을 안전하게 못 들고 있다 |
| 포트 | 443 `wss://` | 8883 `ssl://` |
| 설정 | `MQTT_IOT_ENDPOINT` 한 줄 | CA + cert + key 3개 |

- **IoT Core 는 username/password 를 지원하지 않는다.** `MQTT_USERNAME/PASSWORD` 는 로컬 mosquitto 전용
- `app.mqtt.iot-endpoint` 에 값이 있으면 IoT 모드다. **주소의 유무가 곧 스위치** (별도 플래그 없음)
- ⚠️ **EC2 역할에 `iot:Connect`·`iot:Publish` 가 있어야 한다.** SQS/S3 권한이 있다고 IoT 가 열리지 않는다.
  `iot:Connect` 리소스는 **`client/waildscope-server-*` 와일드카드**여야 한다 (clientId 에 임의 접미사가 붙는다)
- ⚠️ **라파 정책엔 `iot:Subscribe` 와 `iot:Receive` 가 둘 다 필요하다.**
  `Receive` 가 빠지면 **구독은 성공하는데 메시지가 안 온다** — 로그엔 "구독 완료"만 찍힌다
- ⚠️ 서명 URL 은 만료된다. Paho `automaticReconnect` 를 켜면 **만료된 주소로 영원히 재시도**하므로
  IoT 모드에서는 끄고 발행 시점에 매번 새로 서명한다 (`RobotCommandPublisher`)
- ⚠️ **IoT 정책의 토픽 리소스도 `deviceId` 기준이다** (2026-08-04 토픽 키 변경).
  `topic/robot/robot-001/*` 로 잡혀 있으면 전부 거부된다 → `topic/robot/JIRI-CAM-01/*`
- ★ **서명은 Paho 가 "실제로 보내는" 요청과 맞아야 한다.** canonical request 는 우리가 만들고
  HTTP 요청은 Paho 가 만드는데, **한 글자만 달라도 403** 이다. 지금까지 밟은 자리가 셋:
  - **`host` 에 포트(`:443`)** — Paho 1.2.5 는 `port != 80` 이면 무조건 `Host: <host>:<port>` 를
    보내고, `wss://` 는 포트를 안 적어도 443 으로 채워진다. 빼고 서명하면
    `SECURITY_TOKEN_SIGNATURE_MISMATCH` (2026-08-04 실제 발생)
  - `X-Amz-Security-Token` 은 **서명한 뒤에** 붙인다 (canonical query 에 넣으면 403)
  - 서비스 이름이 `iot` 가 아니라 **`iotdevicegateway`**
- ⚠️ **403 이 IAM 권한 부족과 구분되지 않는다.** 구분법은 IoT 로그의 `principalId` 다 —
  **`null` 이면 서명 문제**이고 정책 평가에 도달조차 못 한 상태다. 권한 문제면 주체는 식별된다.
  `AwsIotPresignerTest` 가 이 셋을 고정해 둔다
- 🟡 **길게는 `AwsIotPresigner` 를 지우는 게 맞다.** 서버는 발행만 하므로
  `IotDataPlaneClient.publish()`(AWS SDK)를 쓰면 서명을 손으로 만들 이유가 없다

### ★ MQTT 발행은 트랜잭션 안에서 하지 않는다 (2026-08-04)

브로커가 죽어 있으면 발행이 수 초를 기다린다. 그걸 `@Transactional` 안에서 하면
**DB 커넥션을 쥔 채** 대기하고, 요청이 몰리면 커넥션 풀(기본 10)이 말라
**MQTT 와 무관한 API 까지 통째로 멈춘다** — 밖에서 보면 데드락과 구분되지 않는다.
실제로 이 경로로 한 번 겪었다.

- 발행은 **`AfterCommit.run(...)`** 으로 커밋 뒤에 보낸다. 롤백되면 발행 자체가 안 일어나
  "라파는 붙었는데 DB 저장이 실패" 도 같이 막힌다
- 연결은 **`tryLock`** 이다 (`synchronized` 아님). 줄을 세우면 그게 곧 위 증상이 된다 —
  먼저 들어온 하나만 시도하고 나머지는 즉시 실패한다
- 연결 실패에 **10초 백오프**. 인증이 깨져 있으면 몇 번을 붙어도 403 이라 매 발행마다
  재시도하는 건 요청 스레드만 잡아먹는다
- ⚠️ `waitForCompletion` 은 **`connectionTimeout` 보다 길어야 한다.** 짧으면 연결이
  진행 중인 채로 락이 풀려 **32110(CONNECT_IN_PROGRESS)** 이 난다 — 락을 건 목적이 무력화된다
- ⚠️ **`spring.task.scheduling.pool.size` 를 2 이상으로.** 기본값 1 이면 `StreamTokenRefresher`
  가 막힐 때 `StreamSessionCleaner` 가 아예 안 돌아 좀비 세션이 안 닫히고 라파가 계속 송출한다

**서버는 로봇 자격증명을 발급하지 않는다** (`TODO.md` A-13 결정 2). 로봇 인증서는 콘솔에서 수동 발급이고,
`robots.control_key` 는 **NULL로 두고 지우지 않는다** — 나중에 로봇별 발급으로 확장해도 스키마를 안 엎는다.

### 장치(라파·젯슨) 인증 — ★ **이건 인증이 아니라 식별이다** (2026-07-31 변경, A-22)

장치 API 키를 **폐기했다.** 장치에 비밀값을 심는 절차를 없애기로 한 팀 결정이다.

```
이전: POST /internal/v1/robots/{uid}/devices/{type}/token   + Authorization: Bearer <장치 키>
이후: POST /internal/v1/devices/{deviceId}/{deviceType}/token  (헤더 없음)
```

- 서버는 `deviceId` 로 **등록된 로봇인지만** 확인하고 그 로봇의 룸 토큰을 준다
- **장치 등록 절차가 없어졌다.** `robot_devices` 행은 장치가 처음 토큰을 받아 갈 때 생긴다
- ⚠️ **`deviceId` 는 비밀번호가 아니다.** 감지 페이로드·S3 객체 키·서버 로그에 드러나는 공개값이라,
  아는 사람은 그 룸의 **발행** 토큰을 받을 수 있다 — 가짜 영상·텔레메트리를 올릴 수 있다는 뜻이다.
  🔴 **이 경로는 네트워크 계층(보안그룹·WAF)에서 막아야 한다. 코드로는 못 막는다**
- 다만 `canSubscribe=false` 는 유지한다 — `deviceId` 가 새도 **남의 영상을 훔쳐볼 수는 없다**
- 미등록 `deviceId` 는 404 가 아니라 **401** 이다. 404 면 값을 넣어 보며 등록 목록을 훑을 수 있다

> **`Authorization` 을 쓰는 내부 경로가 셋인데 자격증명이 전부 다르다** —
> 감지 수신=공용 API Key / 장치 토큰=**없음** / LiveKit webhook=LiveKit 서명.
> `InternalApiKeyFilter` 가 이걸 한 가지로 취급해서 **맞는 요청도 401** 이 나던 버그를 두 번 밟았다

### AI 감지 결과 (코어 AI → Spring) — ✅ **확정·구현됨** (`CORE_AI_SYNC.md` 가 정본)
- 주 경로 **SQS**(1건 1메시지) + 보조 `POST /internal/v1/detections`(공용 API Key)
- 식별자는 **`deviceId`**, 이미지는 **수집 서버가 S3 에 올리고 키만 전달**, 멱등 키는 `eventId`
- 시각은 **오프셋 필수**(`Z` / `+09:00` 둘 다 허용) → 서버가 UTC 로 정규화.
  `detectedAt` 은 **트랙 시작 시각**이다
- **안 받는 것**: `heading`·`altitude`·`gpsAccuracy`·`bbox` (데이터가 없다).
  🟢 **온·습도는 받는다** (센서 있음)
- 🔴 남은 미결은 `species` 어휘와 **`confidence` 스케일**(B-8) — FE 의 3구간 색상·필터가 이 숫자에 걸려 있다

---

## 안전 규칙 (타협 불가)

1. **Watchdog은 라즈베리파이에 있어야 한다.** Spring이 죽든 네트워크가 끊기든
   로봇이 스스로 정지. Spring 검증에만 의존하지 않는다.
2. **명령 값 clamping.** ~~Spring 1차~~, **라파가 유일한 방어선**이 됐다.
3. **E-stop이 일반 명령보다 우선.** 그래서 DataChannel 이 아니라 **MQTT 별도 토픽**에 남겼다 —
   DataChannel 로 보내면 일반 명령과 같은 줄에 서서 "우선" 이 성립하지 않는다

**안전 계층은 3단이었는데 2번이 사라졌다.**

| 계층 | 담당 | 동작 | 상태 |
|---|---|---|---|
| 1 | 앱 | 연결 끊기면 조이스틱 비활성 | 프론트 몫 |
| 2 | ~~Spring~~ | ~~세션 해제 시 STOP 발행~~ | ★ **사라졌다** (서버가 명령 경로에서 빠짐) |
| 3 | **라즈베리파이 워치독** | **명령 500ms 미수신 시 자동 정지** | ✅ **확인 완료** (2026-08-04) |

★ **3번이 유일한 안전장치다.** `stream_agent` 강제 kill 시 0.5초 안에 정지하는 것을 확인했고,
그걸 전제로 **같은 날 조종을 열었다**(`canControl`/`canPublishData` = `true`, B-3 종결).

🔴 **다만 조종권 락이 없다.** 지금은 **보고 있는 사람 전원**이 조종할 수 있고,
라파에는 누구 명령을 들을지 고르는 로직이 없다 — identity별 `seq` 판정은 *같은 사람의*
순서 역전만 거른다. 혼자 쓰면 문제없지만 둘이 동시에 붙으면 조작이 서로 밀어낸다.
운영자가 여럿인 팀에서 쓰려면 한 명에게만 주는 락이 필요하다 (`LIVEKIT_SYNC.md` 4.3).

---

## 기술 스택

**확정된 실제 구성**:
- 언어/런타임: **Java 17**
- 프레임워크: **Spring Boot 4.0.7** (3.x는 지원 종료됨)
- 빌드: **Gradle - Groovy**
- 패키지: `com.waildscope.backend`
- 영속성: **MyBatis 4.0.1** (JPA 아님 — 테이블 자동 생성 없으므로 DDL 직접 실행)
- DB: **MySQL 8.0** (Docker 컨테이너, utf8mb4, **TZ=UTC**)
- 인증: Google OAuth 2.0 + JWT (jjwt 0.13.0)
  - 앱이 구글 SDK로 로그인 → ID Token을 서버로 전달하는 방식
  - `google-api-client:2.9.0`으로 ID Token 검증
  - `spring-boot-starter-oauth2-client`는 웹 리다이렉트용이라 **불필요**
- API 문서: springdoc-openapi 2.8.6 (`/swagger-ui.html`). ⚠️ **배포 시 막을 것**
- **테스트: 태스크가 둘로 나뉘어 있다** (2026-07-31, A-22)

  | 명령 | 대상 | DB |
  |---|---|---|
  | `./gradlew test` | 단위 테스트 (Mockito) | 불필요 — **CI 가 쓰는 것** |
  | `./gradlew integrationTest` | **`*IT`** (실제 SQL·브로커) | **필요** (`docker compose -f ..\db\db.yml up -d`) |

  ★ **스키마나 매퍼 XML 을 고쳤으면 반드시 `integrationTest` 를 돌릴 것.**
  단위 테스트는 매퍼를 목으로 세우므로 **SQL 오타·없는 컬럼을 못 잡는다.**
  실제로 `robots.status` 를 지우고도 "BUILD SUCCESSFUL" 이 떠서 통과한 줄 알았는데
  그 쿼리를 검증하는 `DashboardMapperIT` 는 실행조차 되지 않았다.
  `check` 에는 안 걸어 뒀다 — CI 컨테이너에 MySQL 이 없어 build 가 통째로 깨진다
- MQTT 클라이언트: **Eclipse Paho 1.2.5** (발행 전용).
  spring-integration-mqtt 를 안 쓴 이유는 publish 만 하는데 채널·어댑터 인프라를 들일 게 없어서다.
  브로커는 **AWS IoT Core** — 접속은 `awssdk:auth` 로 SigV4 서명한 wss URL (인증서 없음)
- 메시지 수신: **AWS SDK v2 직접**. ⚠️ `@SqsListener`(spring-cloud-aws)는 **Boot 4 에서 기동이 터진다**
  (`NoSuchMethodError: PropertyMapper.alwaysApplyingWhenNonNull()`) — **컴파일은 통과한다**
- 파일저장: S3 (감지 이미지) — **업로드는 파이썬 수집 서버**, 백엔드는 키를 받아 presigned URL 발급
- 프론트: **React 웹** (Vite). 테스트용 프론트는 `C:\ssafy\workspace\fronttest`
- 라즈베리파이: **Pi 5 1대** — 주행 제어 + 외부 전송 창구 + 모터 드라이버(종류 TBD). **카메라 없음**
- 젯슨 나노: **카메라 + YOLO 동물 유무 판정** (종은 코어 AI)
- 영상·조종: **LiveKit Cloud** (프론트↔라파 직결). `.env` 의 `LIVEKIT_*` 는 **채워져 있다**
  (2026-08-03 확인). 비면 기동은 되고 토큰 발급만 막힌다(경고 로그)
  - ★ **토큰 발급은 네트워크를 안 쓴다.** API 시크릿으로 JWT 에 서명할 뿐이라 **서버는 LiveKit 에
    접속하지 않는다.** 발급 성공이 "룸이 살아 있다" 는 뜻이 아니다 (S3 presign 과 같은 구조)
- 실시간성: 제어 수백ms 허용 / 영상 저지연

### Spring Boot 4 함정 (전부 실제로 밟은 것들)

| 함정 | 내용 |
|---|---|
| 스타터 이름 | `spring-boot-starter-web` 이 아니라 **`spring-boot-starter-webmvc`** |
| **Jackson 3** | `com.fasterxml.jackson.databind.ObjectMapper` 가 아니라 **`tools.jackson.databind.ObjectMapper`**. 2.x도 google-api-client를 통해 클래스패스에 있어서 잘못 import해도 헷갈린다 |
| JSR-310 | Jackson 3에선 core로 통합돼 **`tools.jackson.databind.ext.javatime.*`** |
| `.env` | `me.paulschwarz:spring-dotenv` 가 **Boot 4에서 조용히 동작하지 않는다.** 직접 만든 `DotenvEnvironmentPostProcessor` 를 쓴다 |
| `spring.factories` 키 | `org.springframework.boot.env.EnvironmentPostProcessor` → **`org.springframework.boot.EnvironmentPostProcessor`** |
| `@SqsListener` | spring-cloud-aws 3.4.0 이 Boot 3 타깃이라 **기동이 터진다.** AWS SDK v2 를 직접 쓴다 |
| Security 기본값 | 바뀌어서 REST API가 조용히 깨지는 경우가 있다. 4.x 기준으로 작성 |

> **공통 패턴**: `spring-dotenv`·`@SqsListener` 둘 다 **컴파일은 통과하고 런타임에 조용히 깨진다.**
> Boot 4 에서 새 라이브러리를 붙일 땐 기동까지 확인할 것.

### MyBatis 규약 (record DTO를 쓰기 때문에 중요)
- 생성자 자동매핑은 기본이 **컬럼 순서** 기준이다. 타입만 맞으면 `name`↔`email` 이 뒤바뀌어도 **에러가 없다**
  → `arg-name-based-constructor-auto-mapping: true` + 조회 컬럼에 카멜케이스 별칭
- **generated column은 INSERT에 넣지 않는다** (`pending_email`, `pending_user_id`, `owner_flag`)
- XML 주석 안에 **하이픈 2개(`--`)를 쓸 수 없다** — `SAXParseException` 으로 기동이 터진다
- ⚠️ **affected rows 로 신규/갱신을 판단하지 말 것.** Connector/J 가 기본으로 "매칭된 행 수" 를
  돌려줘서 재전송에도 1 이 나온다 → upsert **전** 조회로 판단한다

---

## 미정 사항 (TBD)

**정본은 `docs/TODO.md` B장이다.** 여기엔 요약만 둔다.

| # | 항목 | 상대 |
|---|---|---|
| ~~B-1~~ | ~~감지 수신 방식~~ → **해결** (SQS + REST, A-17) | — |
| ~~B-2~~ | ~~MOVE 단위/변환~~ → **소멸** (서버가 명령 경로에서 빠졌다). E-stop **수신 후 동작**만 남음 | 펌웨어팀 |
| ~~B-3~~ | ~~워치독이 실제로 도는가~~ → **해결** (2026-08-04 확인, 조종 개방) | — |
| **B-10** | 🔴 **조종권 락** — 지금 시청자 전원이 동시에 조종 가능하다 | 내부 |
| ~~B-4~~ | ~~토픽 문자열~~ → **확정** (`robot/{deviceId}/stream`·`estop`. 2026-08-04 키를 deviceId 로) | — |
| ~~B-5~~ | ~~브로커·자격증명~~ → **확정** (AWS IoT Core. 서버 SigV4 / 로봇 X.509) | — |
| ~~B-6~~ | ~~영상 경계~~ → **해결** (LiveKit. `stream-token` 초안은 폐기) | — |
| B-7 | 영상 끊김 시 조종 차단 여부 | 영상팀 |
| ~~B-8~~ | ~~`species` 어휘 + `confidence` 스케일~~ → **해결** (데모 10종, 캘리브레이션 안 됨) | — |
| B-9 | 감지 실시간 알림 범위 | 내부 |
| — | ★ **오소리 코드가 `badger` 냐 `eurasian_badger` 냐** — 저쪽 문서 두 개가 서로 다르다 | 코어 AI팀 |
| — | 일일 리포트 **팀 단위 분리** (저쪽 스키마는 전역 1건 전제) | 코어 AI팀 |
| — | 🔴 **이미지 버킷** — 저쪽은 presigned 불가라는데 우리는 presigned 로 구현했다 | 인프라 |
| — | 🔴 **MQTT 브로커 불일치** — 서버는 로컬 mosquitto, **라파는 AWS IoT Core** | 인프라 |
| — | **IoT Core 실접속 검증** (엔드포인트 + IAM 정책) | 인프라 |
| — | **장치 토큰 경로의 네트워크 계층 차단** (인증이 없어졌다) | 인프라 |
| — | 라파 IoT Policy 에 **`iot:Receive`** 가 있는가 (없으면 조용히 안 온다) | 펌웨어·인프라 |
| — | E-stop 페이로드를 `{"estop":true}` 로 파싱하는가 (문서가 틀려 있었다) | 펌웨어팀 |

**[확정] 사항**:
- 클라이언트: **React 웹** (모바일 앱 아님)
- 인증: Google OAuth 2.0 + Access(body, 30분) / Refresh(**httpOnly 쿠키**, 14일, rotation)
- 시각: **전부 UTC ISO-8601 초 단위 `Z`** — 서버는 KST를 만들지 않는다
- 응답 봉투: `{success, data, error:{code, message}}`
- 소유: 팀(연구팀)이 로봇 소유, 유저는 팀 소속으로 접근
- 팀 롤: **OWNER(팀당 1명) / MANAGER / MEMBER** 3단계. 권한 변경 = 소유권 양도
- 영상·조종: **LiveKit** (프론트↔라파 직결). 서버는 토큰 발급 + 시청자 수만 센다.
  조종권은 **뺏지 않고**(본인이 놓아야 풀린다) OWNER 강제 회수만 비상구로 남는다.
  ~~`control_sessions` 배타적 락 / WebSocket 조종~~ 은 **폐기 — 구현된 적 없다**
- 장치 인증: **폐기.** `deviceId` 로 식별만 한다 → 네트워크 계층 차단이 필요해졌다
- 브로커: **AWS IoT Core**. 서버는 SigV4(인증서 없음), 로봇은 X.509
- 감지 수신: **SQS(주) + REST(보조)**, 식별자 `deviceId`, S3 업로드는 파이썬 수집 서버
- 로봇 대수: 현재 1대, 설계는 다대 전제 (모든 데이터에 robotUid, 토픽에 robotUid)
- 컴퓨팅: **Pi 5 1대**(주행 + 외부 전송 창구, 카메라 없음), **젯슨 나노**(카메라 + YOLO 동물 유무 판정)

---

## 작업 원칙

### ★ 작업 범위 — `java_backend/` 밖은 건드리지 않는다 (타협 불가)

저장소는 `S15P11D103/` 이고 그 아래 폴더를 **팀원끼리 나눠 갖는다.**
나는 `java_backend/` 담당이다. **다른 폴더는 절대 수정하지 않는다.**

```
S15P11D103/               ← 저장소 루트
├── .gitignore            ❌ 건드리지 않는다 (공용)
├── Sub-1/                ❌ 다른 담당자
├── docs/                 ❌ 다른 담당자
└── java_backend/         ✅ 여기만 내 작업 범위
```

- **루트 `.gitignore` 포함해서 공용 파일은 수정 금지.** 필요한 규칙은
  `java_backend/.gitignore` 안에서 해결한다.
- 커밋에 `java_backend/` 밖 경로가 섞이면 **다른 사람 작업을 덮어쓰거나 충돌**을 만든다.
  커밋 전에 `git status` 로 경로를 확인할 것.
- 브랜치는 `feature/java_backend`.

> ⚠️ **설계 문서(`C:\ssafy\workspace\docs\`)는 저장소 밖이다.**
> 저장소 안의 `S15P11D103/docs/` 와는 다른 폴더다 — 이름이 같아 헷갈린다.
> 문서를 고쳐도 이 저장소 커밋에는 안 들어간다.

### 공통 코딩 원칙

**생각 먼저, 코딩 나중**
- 가정하지 않는다. 불확실하면 물어본다.
- 여러 해석이 가능하면 선택지를 제시한다.
- 더 단순한 방법이 있으면 먼저 말한다.

**최소한의 코드**
- 요청된 기능만 구현한다. 추측성 기능 추가 금지.
- 단일 사용 코드에 추상화 금지.
- 200줄로 쓸 수 있는 걸 50줄로 쓴다.

**외과적 수정**
- 변경해야 할 것만 건드린다.
- 기존 스타일을 유지한다.
- 내 변경으로 생긴 dead code만 제거한다.

**기능을 짜면 테스트도 짠다**
- 기능 코드를 쓰면 대응 테스트도 같이 쓰고 **실제로 돌려서** 검증한다.
- 검증 대상은 **틀리면 사고가 나는 것들** — 권한 판정(404/403 구분), 유일성 제약, 남의 리소스 접근 차단.
- 새 테스트는 **DB 없이 도는 Mockito 단위 테스트**로 짠다. DB가 필요하면 **`*IT`** 로 만들어
  `integrationTest` 태스크에 넣는다 — CI 에는 MySQL 이 없다.

### 프로젝트 원칙

- 직접 짤 것과 가져다 쓸 것을 구분: 인증·감지저장·권한 로직은 직접 구현 / 영상 스택은 **LiveKit** 사용
- 조종·영상·AI감지 경로를 섞지 않는다.
- 안전 규칙은 어떤 이유로도 우회하지 않는다.
- 내 영역 밖의 코드는 인터페이스로만 다룬다.
- **권한 검증은 한 곳에 모은다** — 팀은 `TeamService.requireMember/requireManage/requireOwner`,
  로봇은 `RobotAccessValidator`. 컨트롤러에 흩뿌리지 않는다.
- **존재 노출을 막는다** — 남의 초대/신청, 타 팀 리소스는 403이 아니라 **같은 404**로 응답한다.
  (단 **로봇은 예외** — 없으면 404, 남의 팀이면 403 으로 구분한다. 개인정보가 걸려 있지 않다)
- Controller 작성 시 `java-controller-clean-code` 스킬 규칙을 따른다.

---

## 관련 문서

**설계 문서는 전부 `C:\ssafy\workspace\docs\` 에 있다.** 저장소 루트에는 두지 않는다.
아래 문서와 이 `CLAUDE.md` 를 함께 읽고 작업한다.

| 문서 | 내용 |
|---|---|
| **`docs/TODO.md`** | ★ **할 일·미결 사항의 정본.** 작업 시작 전에 먼저 본다 |
| `docs/API_SPEC.md` | **앱↔서버 REST 명세 (정본, v0.16).** Base URL `/api/v1`. **7장 WebSocket 은 폐기**.<br>**9장이 "지금 붙일 수 있는 API" 의 정본** — 공개 47개 + 내부 3개 |
| **`docs/LIVEKIT_SYNC.md`** | ★ **실시간 영상·주행 계약 (3자 공통 — 라파·프론트·백엔드).** 룸·토큰·명령·텔레메트리 정본 |
| `docs/CORE_AI_SYNC.md` | **Core AI → Spring 감지 수신 계약 (정본)** |
| `docs/schema.sql` | 전체 DDL **13개 테이블** (정본). MyBatis라 직접 실행해야 한다 |
| `docs/schema_reset.sql` | ★ **데이터를 전부 지운다.** `schema.sql` 과 **이어붙여** 실행 |
| `docs/EMBEDDED_SYNC.md` | **펌웨어팀 협의 문서** — 워치독·E-stop 수신 동작 확정용 |
| `docs/VISUALIZATION_DATA_SPEC_v0.3.md` | FE 작성 — 대시보드 시각화 필드 계약 |
| `docs/ERD_AUTH.md` | 인증/회원 설계 근거, MyBatis 매핑 규약 |
| `docs/USER_FLOW.md` | 화면 흐름·화면별 필드 |
| `docs/ERD_v3.png` | ERD 다이어그램 (⚠️ 9개만 그려져 있다 — 갱신 필요) |

> ⚠️ **`FRONTEND_GUIDE.md` 는 없어졌다** (2026-07-31 확인). 이 표가 계속 가리키고 있었는데
> `/docs` 에 파일이 존재하지 않는다. 지금은 `API_SPEC.md` 8장(화면↔API 대응표)이 그 역할을 한다.

**문서끼리 값이 다르면** `TODO.md` → `API_SPEC.md` → `schema.sql` 순으로 우선한다.
단 **영상·조종 계약만은 `LIVEKIT_SYNC.md`**, **감지 계약은 `CORE_AI_SYNC.md`** 가 정본이다.

## DDL 적용 시 주의 (반복해서 밟는 함정)

`schema.sql` 은 `CREATE TABLE IF NOT EXISTS` 라 **이미 있는 테이블의 정의 변경을 조용히 건너뛴다.**
컬럼·제약을 추가했으면 **`ALTER TABLE` 을 직접 실행**해야 한다.
실제로 이미 세 번 밟았다 — `uk_team_owner`, `teams.join_code`, `uk_inv_pending`.

**RDS 를 최신으로 맞추려면** `schema_reset.sql` + `schema.sql` 을 **이어붙여** 실행한다.
⚠️ `SOURCE schema.sql;` 은 파이프 입력에서 **에러도 없이 무시된다** — 테이블만 지워지고 재생성이 안 된다.
