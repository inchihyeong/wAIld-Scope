# Core AI ↔ Spring 연동 계약

> **문서 버전**: v0.9
> **작성일**: 2026-07-29 (최종 수정 2026-07-30)
> **작성자**: Spring 백엔드 담당
> **독자**: **Core AI팀 · 파이썬 수집팀 · Spring 백엔드** (참고: 프론트 · 임베디드)

**이 문서는 "어떤 데이터가 어떤 형태로 오가는가"의 정본이다.**
근거·검토 과정은 `DATA_CONTRACT_GAP.md`에 있고, 여기엔 **확정된 계약과 미결 항목만** 둔다.

| 관련 문서 | 구간 | 작성 |
|---|---|---|
| **`엣지-수집-이벤트-명세서.md`** | **엣지 → Core API** (상류) | Core AI팀 |
| **이 문서** | **Core AI → Spring** | 백엔드 |
| `other/Java-Gold-스냅샷-연동-계약.md` (v4) | Core AI → Spring (배치) | Core AI팀 — **6장에서 참조** |
| `DATA_CONTRACT_GAP.md` | 이 계약이 왜 이렇게 됐는지 | 백엔드 |
| `API_SPEC.md` · `schema.sql` | 앱 ↔ 서버 API · DDL | 백엔드 |

**값이 충돌하면** 이 문서(내부 연동) → `API_SPEC.md`(외부 API) → `schema.sql` 순으로 우선한다.

---

## 1. 전체 데이터 흐름

```
[로봇]
  ├─ 젯슨나노 (카메라 탑재) ──► 촬영 + YOLO "동물이 있다/없다" 판정 + 트래킹
  │        │  트랙 종료 시 대표 이미지(crop)를 라파에 넘김
  │        ▼
  └─ 라즈베리파이 Pi 5 ──► 주행 제어 + **외부 전송 창구** (LTE 가 여기 물려 있다)
        │                   센서: 위치(GPS) · 온습도
        │
        │  트랙 종료 시 1건 (라파가 보낸다)
        ▼
[파이썬 수집 서버]  (중앙, 여러 로봇 수신)
  ├─ 대표 이미지(crop) ──► S3 업로드 ──► 접근 가능한 URL 발급
  └─ POST /v1/observations  { device_id, gps, environment, images … }
        │
        ▼
[Core AI]
  ├─ 종 분류 (BioCLIP)
  ├─ 트래킹 · 중복 제거 · 오탐 필터  ← 2.1 전제
  │
  ├──① SQS ──► [ waildscope-detections ] ──폴링──► [Spring] ──► detections ──► React  ★1차
  │                      │                              ▲          (탐지 로그·지도·통계)
  │                      └──► [ DLQ ]                    │
  │                                                      │
  │      (보조) REST POST /internal/v1/detections ───────┤   수동 재적재·테스트용
  │                                                      │
  │            ③ 정정 pull ── 사람이 고친 결과 ──────────┘                        ★1차
  │
  └──② dbt Gold 배치 ─► [Spring] ──► web_* ──► React (AI 분석 전용 화면)          2차
```

| 경로 | 방향 | 성격 | 범위 |
|---|---|---|---|
| **① 탐지 이벤트 (SQS)** | Core AI → 큐 → Spring | **비동기, 건 단위** | **1차 · 주 경로** |
| ①' 탐지 이벤트 (REST) | Core AI → Spring | 동기, 배치 | 1차 · **보조** |
| ② Gold 스냅샷 | Core AI → Spring | 배치, 집계 | 2차 |
| ③ 정정 피드백 | Core AI가 pull | 배치, 건 단위 | **1차** |

> **화면 통계는 ①을 백엔드가 직접 집계해서 만든다.**
> ②는 AI 분석 전용 화면에만 쓰고 일반 대시보드에는 쓰지 않는다.
> 이유: 사람의 정정(③)이 통계에 **즉시** 반영돼야 하는데, 배치를 거치면 지연된다.

### 1.1 이 계약에 **없는** 경로

| 경로 | 담당 | 비고 |
|---|---|---|
| 로봇 실시간 상태 (배터리·위치·조종 UI) | **MQTT `robot/{robotUid}/status`** | 5~10초. `EMBEDDED_SYNC.md` T-1 |
| 로봇 제어 명령 | **MQTT `robot/{robotUid}/cmd`** | `EMBEDDED_SYNC.md` 1장 |
| 로봇 텔레메트리 (분석용) | 엣지 → Core AI `POST /v1/robot-telemetry` | Gold로 집계되어 **2차**에 도달 |

⚠️ **텔레메트리는 두 경로로 나간다** — MQTT(실시간 UI용)와 HTTP(Core AI 분석용).
임베디드팀 입장에선 중복 전송이므로 **의도된 설계임을 명시**한다.
Gold 배치로는 5초 폴링 UI를 만들 수 없고, MQTT로는 dbt 집계를 할 수 없다.

---

## 2. 역할 경계 — 누가 무엇을 책임지나 ★

| 책임 | 주체 |
|---|---|
| 동물 유무 판정 · 트래킹 | 젯슨나노 |
| **이미지 S3 업로드 + 접근 가능한 URL 발급** | **파이썬 수집 서버** |
| `event_id` 발급 | 파이썬 수집 서버 / 엣지 (상류 명세 3.3) |
| `device_id` 부여 | 엣지 장치 (예: `JIRI-CAM-01`) |
| **종 분류** | **Core AI** — 파이프라인 내 유일한 종 판정자 |
| **중복 제거 · 오탐 필터 · 대표 이미지 선정** | **Core AI** — 2.1 전제 |
| SQS 메시지 발행 | Core AI |
| **재배달 · DLQ** | **SQS** (큐 설정) — 4.6 |
| 큐 · DLQ · IAM 생성 | 인프라 (합의 필요, 7.1) |
| `device_id → 로봇 · 팀` 매핑 | **Spring** (3.3) |
| 수신 · 저장 · 권한 · 조회 · 집계 | Spring |
| **정정(오판 수정)** | **사람 (웹 화면)** |

### 2.1 백엔드가 전제하는 것 ★★

| # | 전제 | 상태 |
|---|---|---|
| 1 | **이벤트 1건 = 동물 관측 1건** | ✅ **확인됨** — 상류가 "트랙 종료 시 1건"으로 명시 |
| 2 | **오탐(동물 아님)은 걸러서 보내지 않는다** | ✅ **성립** — 젯슨의 이진 판정이 곧 필터다. 아래 |
| 3 | 한 프레임에 여러 마리면 **트랙 단위로 분리**된다 | ✅ 트랙 기반이므로 성립 |

> **2번은 젯슨이 이미 하고 있다.** 파이프라인이 이렇게 나뉜다 —
> **젯슨이 "동물인가" 를 판정하고(= 오탐 필터), Core AI 는 그 뒤에서 "무슨 종인가" 만 정한다.**
> Core AI 에게 "동물 아님" 판정을 기대할 이유가 없고, 그건 애초에 종 분류기의 일이 아니다.
>
> 남는 것은 **젯슨 자신의 오검출**뿐이다. 나뭇가지를 동물로 본 프레임이 Core AI 로 넘어가면
> 분류기는 가장 그럴듯한 종을 뱉는다 — 구조적 구멍이 아니라 **검출기 오차율**이고,
> 사람 검수(`FALSE_POSITIVE`)로 처리하면 되는 정상 범위다.

**그래서 사람이 하는 일도 둘로 갈린다.** 화면과 통계가 이 둘을 다르게 다뤄야 한다.

| 사건 | 무엇 | 처리 | 통계 |
|---|---|---|---|
| **오분류** (주된 경우) | 동물은 맞는데 종이 틀림 | 연구자가 종을 고친다 → `CORRECTED` | **정정된 종으로 집계** |
| **오탐** (젯슨이 틀린 경우) | 애초에 동물이 아님 | 연구자가 지운다 → `FALSE_POSITIVE` | **제외** |

> 둘을 한 상태로 합치면 안 된다. 오분류를 오탐으로 처리하면 **관측 사실 자체가 사라진다** —
> 동물은 실제로 있었고 이름만 틀린 것이다. 이것이 `verification_status` 를 4상태로 둔 이유다.

**백엔드 집계 기준 (2026-07-30 확정)**

| # | 결정 | 이유 |
|---|---|---|
| 1 | **통계 WHERE 는 `verification_status <> 'FALSE_POSITIVE'` 하나뿐.** `analysis_status` 로 거르지 않는다 | 목록과 통계의 기준이 갈리면 "목록 600건인데 도넛 합이 580" 이 된다. 기능이 아니라 **신뢰**가 깨진다 |
| 2 | **`REVIEW_REQUIRED` 는 거르는 데 쓰지 않고 줄 세우는 데 쓴다** — REVIEW 화면 기본 필터·우선 정렬 | 걸러야 할 근거가 아니라 "먼저 볼 것" 이라는 신호다 |

---

## 3. 공통 규약

### 3.1 전달 경로 · 인증

| # | 경로 | 인증 |
|---|---|---|
| **①** | **SQS 큐 `waildscope-detections`** | **AWS IAM** |
| ①' | `POST /internal/v1/detections` (보조) | `Bearer <JAVA_GOLD_API_KEY>` |
| ③ | `GET /internal/v1/corrections` | `Bearer <JAVA_GOLD_API_KEY>` |
| ② | `POST /internal/v1/core-ai/gold-snapshots` (2차) | `Bearer <JAVA_GOLD_API_KEY>` |

**SQS 권한은 IAM 으로 나눈다.** 고정 키보다 정교하고 회수도 쉽다.

| 주체 | 필요 권한 |
|---|---|
| Core AI | `sqs:SendMessage` |
| Spring | `sqs:ReceiveMessage`, `sqs:DeleteMessage`, `sqs:GetQueueAttributes` |

- REST 경로(`/internal/**`)는 **내부망 전용**이며 운영은 TLS. 일반 사용자 JWT와 완전히 분리된다.
- ⚠️ 다만 백엔드 포트는 프론트(브라우저)가 닿아야 해서 **인터넷에 열린다.**
  `/internal/**` 도 같이 열리므로 **API Key 나 리버스 프록시 차단 중 하나는 반드시 필요하다.**
  키가 비어 있으면 `/internal/**` 은 전부 401 로 닫힌다 —
  설정 누락이 "아무나 열림" 이 되지 않게 한 것이다.

### 3.2 시각 ★

| 규칙 | 내용 |
|---|---|
| **오프셋 필수** | `Z` 또는 `+09:00`. **둘 다 허용**한다 (상류 명세 2장과 통일) |
| 거부 | 오프셋 없는 `"2026-07-22T01:21:44"` → `422`. UTC인지 KST인지 구분 불가 |
| 저장 | 서버가 **UTC로 정규화**해 저장한다 |
| 응답 | 백엔드가 FE로 내보낼 때는 **항상 `Z`** (`API_SPEC.md` 0.2b) |
| 집계 기준 | 화면 집계는 백엔드가 **KST(`Asia/Seoul`)로 그룹핑**한다 |

**`detectedAt` = 상류의 `first_seen_at`(트랙 시작 = 동물을 처음 포착한 시각)이다.** ✅

관측에는 시각이 셋 있다(`first_seen_at` / `last_seen_at` / 이미지별 `captured_at`).
**`first_seen_at`을 쓴다** — 분석 시각이나 이미지 촬영 시각을 쓰면
파이프라인 지연이 "탐지 시각"으로 둔갑해 시간대 그래프가 왜곡된다.

> ⚠️ **로봇 시계를 신뢰할 수 없다** (`EMBEDDED_SYNC.md` T-2).
> Pi 5 는 RTC 가 내장이지만 **별도 배터리를 꽂아야 유지되고**, 연결 여부가 미확인이다.
> 게다가 이 시각을 찍는 건 **촬영 주체인 젯슨**이라 라파 시계가 맞아도 어긋날 수 있다.
> 부팅 시 NTP 동기화가 실패하면 시각이 통째로 밀리고 **서버는 막을 수 없다.**
> → 중앙 수집 서버는 NTP로 동기화된 시계를 가지므로,
> `ingestedAt`(수집 서버 수신 시각)을 같이 실어주면 두 값을 비교해 이상치를 걸러낸다.

### 3.3 식별자 — **`deviceId` 로 받고, 백엔드가 매핑한다** ✅ 확정

| 식별자 | 소유 | 설명 |
|---|---|---|
| **`deviceId`** | **엣지** | `"JIRI-CAM-01"`. **Core AI가 이 값을 그대로 전달한다** |
| `eventId` | 엣지 / 수집 서버 | 관측 1건(트랙 1개)의 고유 ID. **멱등 키** |
| `robotUid` | Spring | `"robot-001"`. 서버가 자동 채번. **외부로 요구하지 않는다** |
| `detectionId` | Spring | 내부 PK. 응답으로 돌려주지만 Core AI가 저장할 필요는 없다 |

**매핑은 백엔드가 갖는다.** `robots` 테이블에 `device_id` 컬럼을 두고,
로봇 등록 시 관리자가 엣지 장치 ID를 입력한다.

```
deviceId ("JIRI-CAM-01")  →  robots.device_id  →  robots.id · robots.team_id
```

**이 방식의 이점**: 엣지·Core AI는 **이미 갖고 있는 값을 그대로 보내면 된다.**
로봇에 `robotUid`를 심어 배포하는 절차가 통째로 사라진다.

**팀(team) 귀속은 이 매핑으로만 결정된다.** 등록되지 않은 `deviceId`가 오면
그 건은 저장할 수 없다(`DEVICE_NOT_REGISTERED`).

> ★ **`deviceId` 는 촬영 주체(젯슨)를 가리킨다. 전송 주체(라파)가 아니다.**
> 이미지를 찍는 건 젯슨이고 밖으로 내보내는 건 라파지만, 이벤트에 실리는 값은 **젯슨 것**이다.
> → `robots.device_id` 에 등록할 값도 **젯슨의 ID** 다. 라파 ID 를 넣으면 매핑이 안 붙는다.
>
> ⚠️ **2차 주의**: 상류 명세는 카메라·젯슨(`JIRI-CAM-01`)과 주행 로봇·라파(`JIRI-ROBOT-01`)에
> **서로 다른 `device_id`** 를 쓴다. 1차는 탐지 경로만 붙이므로 젯슨 ID 하나면 되지만,
> 2차에 텔레메트리(Gold)를 붙이면 **라파 ID가 별도로 나타난다.**
> 그때 `robots`에 컬럼을 하나 더 두면 된다 — 지금 구조를 안 엎는다.

### 3.4 응답 봉투 — **내부 API는 봉투를 씌우지 않는다** ★

일반 API는 `{success, data, error}` 봉투를 쓰지만(`API_SPEC.md` 0.1),
**`/internal/**` 은 평평한 객체를 그대로 반환한다.**

> 전역 `ResponseBodyAdvice`가 자동으로 감싸면 **Core AI 파서가 조용히 깨진다.**
> 백엔드는 내부 경로를 봉투 대상에서 제외해야 한다.

### 3.5 열거값

```
analysisStatus  : COMPLETED | REVIEW_REQUIRED | FAILED
identityStatus  : MATCHED | NEW | UNCERTAIN
species         : 영문 소문자 스네이크 (예: water_deer)   🔴 어휘 목록 미확정 (B-7)
```

**마스터에 없는 `species` 코드가 와도 저장은 성공한다.** FK를 걸지 않았다.
조회 시 표시명 자리에 코드를 그대로 노출한다(`LEFT JOIN + COALESCE`).
→ **어휘가 확정되기 전에도 파이프라인을 붙일 수 있다.**

---

## 4. ① 탐지 이벤트 수신 (SQS) ★ 1차

```
SendMessage → 큐 waildscope-detections
```

### 4.1 메시지 형식 — **1건 1메시지** ★

**메시지 본문은 관측 1건의 평평한 JSON이다. 배열로 감싸지 않는다.**

```json
{
  "eventId": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
  "deviceId": "JIRI-CAM-01",

  "species": "water_deer",
  "confidence": 0.9234,
  "analysisStatus": "COMPLETED",
  "identityStatus": "NEW",
  "detectionConfidence": 0.803,

  "lat": 35.336867,
  "lng": 127.731810,

  "temperature": 18.4,
  "humidity": 81.2,

  "imageKey": "observations/device_id=JIRI-CAM-01/date=2026-06-15/<eventId>/01.jpg",
  "imageWidth": 1920,
  "imageHeight": 1080,

  "encounterId": "7f2b1c44-9a01-4d3e-8b55-2c6d7e8f9a0b",
  "animalId": "LEOPARD_CAT_3F0E9A1B2C4D",

  "detectedAt": "2026-06-15T07:49:56+09:00",
  "durationMs": 1761,
  "analyzedAt": "2026-06-15T07:50:12Z",
  "ingestedAt": "2026-06-15T07:49:58+09:00"
}
```

**배열을 금지하는 이유**: 실패 격리다. SQS 는 **메시지 단위**로 재배달·DLQ 를 판단한다.
한 메시지에 10건을 담으면 그중 1건이 잘못됐을 때 **나머지 9건까지 재배달되거나 DLQ 로 간다.**
수신 처리량은 `ReceiveMessage` 가 최대 10건씩 묶어 가져오므로 본문에 배열을 넣어 얻을 이점이 없다.

메시지 크기 제한은 256KB 인데 이 페이로드는 1KB 미만이라 여유롭다.

### 4.1b (보조) REST 경로

큐를 거치지 않고 직접 넣어야 할 때 쓴다 — **수동 재적재, 로컬 테스트, 백필**.
운영 트래픽은 SQS 로 간다.

```http
POST /internal/v1/detections
Content-Type: application/json
Authorization: Bearer <JAVA_GOLD_API_KEY>
```

이쪽만 **배열 봉투**를 쓴다. 한 번에 500건까지.

```json
{
  "events": [
    { "eventId": "...", "deviceId": "JIRI-CAM-01", "…": "위와 동일한 필드" }
  ]
}
```

`events` 가 빈 배열이면 `200` + `accepted: 0` 이다.

### 4.2 필드 명세

**SQS·REST 두 경로가 같은 필드를 쓴다.** 봉투만 다르다.

| 필드 | 타입 | 필수 | null | 의미 · 비고 |
|---|---|---|---|---|
| `eventId` | string(64) | **O** | X | 관측 1건(트랙) 고유 ID. **멱등 키** — 4.5 참조 |
| `deviceId` | string(128) | **O** | X | 엣지 장치 ID. 미등록이면 그 건은 거부(3.3) |
| `species` | string(100) | **O** | X | 영문 스네이크. 🔴 어휘 목록 B-7 |
| `confidence` | number | **O** | X | **종 분류** 신뢰도 `0.0 ~ 1.0`. 소수 4자리로 저장 |
| `analysisStatus` | enum | **O** | X | 3.5 참조 |
| `identityStatus` | enum | X | O | 개체 식별 미사용이면 생략 가능 |
| `encounterId` | string(36) | X | O | **관측이 속한 "방문" 단위 UUID.** 한 디바이스에서 시간 간격(120초) + bbox 연속성으로 묶인 트랙 묶음 = 동물 한 마리의 한 번 방문. **임베딩과 무관하게 분석이 돌면 항상 채워지므로** 개체 식별이 안 되는 종·프레임에서도 유효하다. `animalId`와 혼동 금지 — 같은 개체가 내일 다시 오면 `encounterId`는 달라진다 |
| `animalId` | string(64) | X | O | **Core AI 개체 식별자** (`{종코드}_{12자}`, 예 `LEOPARD_CAT_3F0E9A1B2C4D`). 전송 시점의 **병합 반영(canonical) ID**다. **`identityStatus`가 `MATCHED`/`NEW`일 때만 실린다** — 그 외 상태의 내부 ID는 encounter 에서 파생된 값이라 개체가 아니라 방문을 뜻하므로 보내지 않는다. **따라서 이 필드가 오면 개체로 세도 된다** |
| `detectionConfidence` | number | X | O | **젯슨의 "동물일 확률".** 대표 이미지 기준. 오탐 검수 신호로 쓴다 |
| `lat` | number | **O** | X | 위도 `-90 ~ 90`. **원본 좌표** (격자 아님) |
| `lng` | number | **O** | X | 경도 `-180 ~ 180` |
| `temperature` | number | X | **O** | **섭씨.** 필드명에 단위를 넣지 않는다. 센서 고장 시 `null`(0 아님) |
| `humidity` | number | X | **O** | **%RH.** 위와 동일 |
| `imageKey` | string(500) | **O** | X | **크롭된 대표 이미지 1장**의 **S3 객체 키** (URL 아님). 버킷이 퍼블릭 차단이라 백엔드가 조회 시점에 presigned URL 로 서명한다. 4.3 참조 |
| `imageWidth` | int | X | O | 원본 프레임 해상도. FE 레이아웃 확보(CLS 방지)용 |
| `imageHeight` | int | X | O | 위와 동일 |
| `detectedAt` | datetime | **O** | X | **트랙 시작 시각**(상류 `first_seen_at`). 3.2 참조 |
| `durationMs` | int | X | O | 관측 지속 시간. "얼마나 머물렀나" |
| `analyzedAt` | datetime | X | O | Core AI 분석 완료 시각 |
| `ingestedAt` | datetime | X | O | 중앙 수집 서버 수신 시각. **로봇 시계 이상 탐지용** (3.2) |

**좌표는 필수다.** 상류 명세도 `gps`를 필수로 두고 있어(3.3) 정합한다.
GPS 순단 시에는 마지막 유효 좌표를 쓴다.

**`temperature`/`humidity`는 필드 자체는 항상 오되 값이 `null`일 수 있다.**
상류가 "센서 고장 시 객체는 유지하고 내부 값만 `null`"로 규정했다.

**받지 않기로 한 필드**

| 필드 | 이유 |
|---|---|
| `heading` (방위각) | **로봇에 방위 센서가 없다** |
| `altitude` (고도) | **고도 값이 없다.** 상류 관측 `gps`도 위경도 2개뿐이다 |
| `gpsAccuracy` (오차) | **오차값이 없다.** 상류 `gps`가 `{latitude, longitude}` 2개뿐이다 |
| `bbox` | 백엔드가 받는 이미지는 이미 **crop된 대표 이미지**라 원본 프레임 기준 박스를 그릴 수 없다. 애초에 이미지 자체가 동물 부분이므로 박스가 불필요하다 |
| `thumbnailUrl` (축소본) | **받는 이미지가 이미 crop 이다.** 동물 부분만 잘라낸 작은 이미지라 목록 썸네일로 그대로 쓸 수 있다. 별도로 만들면 생성 주체를 정하는 협의가 하나 더 붙는다 (2026-07-30 확정) |

`detections` 테이블의 `heading` · `altitude` · `gps_accuracy` 컬럼은 남지만
**항상 NULL**이다. 삭제하지 않는다 — 나중에 센서가 붙어도 스키마를 안 엎는다.

**즉 위치 정보는 `lat` / `lng` 두 개가 전부다.** FE 기획에서 고도·오차·방향 표기를 뺀다.

### 4.3 이미지 규칙 — **크롭 1장만 받는다** ✅ 확정

상류는 대표 이미지를 **1~5장** 올리지만, 백엔드는 **`quality_score`가 가장 높은 1장**만 받는다.
**축소본(썸네일)도 받지 않는다 — 이미지 참조는 `imageKey`(S3 객체 키) 하나뿐이다.**
URL 이 아니라 키를 보내는 이유: 버킷이 퍼블릭 차단이라 URL 을 보내봐야 브라우저가
못 열고, 백엔드가 팀 권한을 확인한 뒤 조회 시점에 presigned URL 로 서명한다.

- `schema.sql` 7번이 **"감지 1건 = 사진 1장"** 으로 확정돼 있다.
- FE 화면(탐지 로그 · 지도 팝업 · 상세 모달)이 전부 1장 기준이다.
- **선정은 Core AI가 한다.** 백엔드로 5장을 보내고 고르게 하지 않는다.

**썸네일을 없앤 이유 (2026-07-30 확정)**

받는 이미지가 **이미 crop** 이다. 원본 프레임이 아니라 동물 부분만 잘라낸 작은 이미지라
목록 썸네일로 **그대로 쓸 수 있다.** 별도 축소본을 두면 "누가 만드는가" 협의가 하나 더 붙고
(원래 7.1-5 미결이었다), 수집 서버가 못 만들면 백엔드가 이미지 처리를 떠안게 된다.

- 대가: 목록(최대 200건)이 crop 원본을 그대로 불러온다. crop 이 작아 감당 가능한 수준이고,
  프론트는 CSS 로 줄여 그리면 된다.
- 되돌리려면: `detections.thumbnail_url` 컬럼을 **지우지 않고 남겨뒀다.** 수집 서버가
  나중에 썸네일을 만들어 주면 필드만 되살리면 되고 스키마는 안 엎는다.

> **갤러리(FE 4.3 "탐지 이미지 갤러리")를 붙이려면 2차**에 `detection_images` 테이블을
> 분리한다. `schema.sql` 7번 주석에 이미 예고돼 있어 스키마를 안 엎는다.

**URL 형태**: `s3_key`가 아니라 **브라우저가 바로 로드할 수 있는 완전한 URL**로 준다.
파이썬 수집 서버가 S3 업로드 후 발급한다(2장).

> 🔴 **확인 필요**: 버킷이 private이면 URL만으로는 브라우저가 읽지 못한다.
> public read인지, CDN을 거치는지, presigned URL이 필요한지 확정해야 한다.
> **presigned라면 만료가 있어 목록 조회 때마다 재발급이 필요하고, 그건 백엔드 작업이 는다.**

### 4.4 서버 동작

1. `deviceId` → `robots.device_id` 조회 → `robots.id` · `team_id` 확정
   **없으면 그 건만 거부** (`DEVICE_NOT_REGISTERED`)
2. `eventId`로 upsert
   - 처음 보는 `eventId` → INSERT (`CREATED`)
   - 이미 있는 `eventId` → **원본 컬럼만** UPDATE (`UPDATED`)
3. `location` 컬럼을 `ST_SRID(POINT(lng, lat), 4326)`로 **함께** 채운다
4. 시각을 UTC로 정규화해 저장
5. 해당 로봇을 조종 중인 세션이 있으면 WebSocket `DETECTION` 푸시 (`API_SPEC.md` 7.2)

> ★ **2번이 핵심이다.** 사람이 이미 정정한 이벤트에 재분석 결과가 와도
> **정정 컬럼은 건드리지 않는다. 사람이 이긴다.** (5장 참조)

### 4.5 메시지 삭제 규칙 (SQS) ★

SQS 는 **삭제해야 사라진다.** 안 지우면 visibility timeout 뒤 재배달되고,
`maxReceiveCount` 를 넘기면 DLQ 로 간다. 백엔드는 두 오류를 갈라 처리한다.

| 상황 | 삭제? | 이유 |
|---|---|---|
| 저장 성공 (`CREATED`/`UPDATED`) | **삭제** | 끝 |
| 본문 JSON 파싱 실패 | **삭제** | 몇 번을 받아도 똑같다. 남기면 큐가 막힌다 |
| 필수 필드 누락·범위 위반 | **삭제** | 위와 같다 |
| `DEVICE_NOT_REGISTERED` | **삭제** | 로봇을 등록해야 풀리는 문제라 재시도로 안 낫는다 |
| **DB 장애 등 일시 오류** | **삭제 안 함** | 재배달로 복구를 노린다. 여기서 지우면 **관측이 영영 사라진다** |

영구 오류는 삭제되지만 **백엔드 로그에 `eventId` 와 사유가 남는다.**

> ⚠️ **SQS 로 오면 Core AI 는 건별 성공/실패를 즉시 알 수 없다.** REST 는 `results` 배열로
> 바로 돌려줬지만 SQS 는 비동기다. 대신 **DLQ 에 쌓인 메시지**와 백엔드 로그로 확인한다.
> → **DLQ 모니터링(CloudWatch 알람)을 걸어 둘 것.** 안 걸면 조용히 유실된다.

### 4.5b (보조) REST 응답

REST 경로는 **건별 결과를 즉시 돌려준다.** 한 건이 잘못돼도 나머지는 저장한다.

```json
{
  "accepted": 2,
  "rejected": 1,
  "results": [
    { "eventId": "50d4f594-...", "detectionId": 4821, "status": "CREATED", "error": null },
    { "eventId": "7a2b19cc-...", "detectionId": 4820, "status": "UPDATED", "error": null },
    { "eventId": "9c8d33ef-...", "detectionId": null, "status": "REJECTED",
      "error": { "code": "DEVICE_NOT_REGISTERED", "message": "등록되지 않은 deviceId 입니다: JIRI-CAM-99" } }
  ]
}
```

| `status` | 의미 |
|---|---|
| `CREATED` | 새로 저장됨 |
| `UPDATED` | 기존 `eventId` 갱신 (원본만) |
| `REJECTED` | 이 건은 저장되지 않음. `error.code` 확인 |

| HTTP | 의미 | Core AI 처리 |
|---|---|---|
| `200` | 처리됨 (건별 결과는 `results`) | `rejected > 0` 이면 로그 확인 |
| `400` / `422` | 페이로드·스키마 위반 | **재시도 금지** |
| `401` / `403` | 인증 실패 | **재시도 금지** |
| `5xx` / timeout | 일시 장애 | 재시도 |

**건별 오류 코드** — 전부 영구 오류라 재시도해도 같은 결과다.

| 코드 | 원인 |
|---|---|
| `DEVICE_NOT_REGISTERED` | `robots.device_id` 에 없는 `deviceId` |
| `MISSING_REQUIRED_FIELD` | 필수 필드 누락 |
| `INVALID_COORDINATE` | 위경도 범위 초과 |
| `INVALID_TIMESTAMP` | 오프셋 누락, 파싱 실패, 미래 시각 |

### 4.6 멱등성 · 재시도

- **`eventId` 가 멱등 키다.** 같은 이벤트가 두 번 와도 행이 하나이고 결과가 같다.
- **SQS 표준 큐는 at-least-once 라 중복 배달이 정상이다.** 위 멱등성 덕에 그대로 안전하다.
  → **FIFO 큐를 쓸 필요가 없다.** 표준 큐가 더 싸고 처리량도 높다.
- 재시도는 **SQS 가 한다.** Core AI 는 `SendMessage` 자체가 실패했을 때만 재시도하면 된다.

> **상류(엣지)는 first-write-wins** 지만 **백엔드는 last-write-wins** 다.
> Core AI 가 종 판정을 개선해 다시 보내면 **원본이 갱신된다.**
> 사람의 정정은 이와 무관하게 유지된다(4.4-2).

### 4.7 큐 설정 — 합의 필요

| 항목 | 권장 | 이유 |
|---|---|---|
| 큐 종류 | **표준** (FIFO 아님) | 멱등 키가 있어 중복이 무해하다 |
| **DLQ** | **필수** | 없으면 독약 메시지가 영원히 돈다 |
| `maxReceiveCount` | 5 | 일시 장애는 회복되고, 진짜 문제는 DLQ 로 |
| Visibility timeout | **30초 이상** | 백엔드 처리 시간보다 길어야 중복 처리가 안 난다 |
| 메시지 보존 | 4~14일 | 백엔드 장기 장애 시 유실 방지 |
| DLQ 알람 | **CloudWatch** | 4.5 경고 참조 |

### 4.8 전달 주기 (B-8) — 🟢 SQS 로 대부분 해소

- **즉시 전송을 권한다.** 큐가 버퍼 역할을 하므로 Core AI 가 모아 보낼 이유가 없다.
  백엔드는 long polling(20초)으로 받으므로 지연은 수 초 수준이다.
- **밀린 이벤트 소급 전송이 불필요해졌다.** 백엔드가 죽어 있어도 메시지는 큐에 남고,
  복구되면 그대로 이어서 처리한다. 이게 REST 대비 SQS 의 가장 큰 이점이다.
- 🔴 남은 것: 메시지 **보존 기간**을 며칠로 둘지 (4.7 표).
  안 하면 그 구간의 탐지가 화면에서 영구히 사라진다.

---

## 5. ③ 정정 피드백 조회 ★ 1차

### 5.1 왜 필요한가

Core AI가 종을 오판했을 때 **연구자가 웹에서 고친다.** 그 결과가 Core AI로 돌아가야 한다.

- **Gold projection은 백엔드가 고치지 않는다.** 스냅샷 전체 교체 방식이라
  고쳐도 **다음 스냅샷이 오는 순간 정정이 날아간다.**
- 대신 백엔드가 **정정 목록을 노출**하고, Core AI가 가져가 원천(Silver)에 반영한다.

```
사람이 정정
   → Spring DB (정정 레이어)  ──[즉시]──► 탐지 로그·통계 화면 반영
   → Airflow가 pull
   → Core AI가 Silver 반영 → dbt 재빌드
   → 다음 Gold 스냅샷에 반영
```

**pull 방식인 이유**: Airflow가 이미 배치로 돌고 재시도·백오프가 있다.
push면 Core AI가 죽었을 때 백엔드가 재시도 큐를 따로 만들어야 한다.

> **종에 관한 유일한 교차 검증자가 사람이다.** 젯슨은 동물 유무만 판단하므로
> Core AI의 종 판정을 파이프라인 안에서 검증할 수단이 없다. 이 경로의 가치가 그만큼 크다.

### 5.2 원본과 정정은 분리 저장한다 ★

백엔드는 AI가 준 값을 **덮어쓰지 않는다.**

| 층 | 내용 | 쓰는 주체 |
|---|---|---|
| 원본 | `species`, `confidence`, `detection_confidence` … | **AI만** |
| 정정 | `verification_status`, `species_corrected`, `verified_by`, `verified_at` | **사람만** |
| 표시 | `COALESCE(species_corrected, species)` | 조회 API가 계산 |

**`verification_status` 4상태** — 프론트의 "검수"와 이 문서의 "정정"은 **같은 기능**이다.
용어를 `verification_status` 하나로 통일했다 (`API_SPEC_DETECTION.md` 참조).

| 값 | 의미 | Core AI에 전달 |
|---|---|---|
| `UNVERIFIED` | 아직 사람이 안 봄 (기본값) | ✗ |
| `VERIFIED` | 사람이 확인 — **AI 판정이 맞다** | ✅ positive sample |
| `CORRECTED` | 사람이 종을 고침 (`species_corrected` 채워짐) | ✅ 오분류 사례 |
| `FALSE_POSITIVE` | 오탐 — 동물이 아니거나 잘못 잡힘 | ✅ negative sample |

이렇게 하면 **AI 재분석과 사람 정정이 충돌하지 않는다.** 재분석은 원본만 갱신하고,
정정은 그대로 살아남는다.

**오탐은 삭제하지 않고 `FALSE_POSITIVE`로 남긴다.** 조회·통계에서만 제외한다.
→ 오탐 사례는 AI팀에게 **negative sample로 가치가 있다.** 지우면 학습에 못 쓴다.

### 5.3 요청

```http
GET /internal/v1/corrections?since=2026-07-29T00:00:00Z&limit=500
Authorization: Bearer <JAVA_GOLD_API_KEY>
```

| 쿼리 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `since` | datetime | X | 이 시각 **이상**(inclusive)의 정정만. 생략하면 전체 |
| `limit` | int | X | 기본 500, 최대 2000 |

### 5.4 응답

```json
{
  "items": [
    {
      "eventId": "50d4f594-d6a0-5f47-a98e-4d09dd6e4866",
      "verificationStatus": "CORRECTED",
      "originalSpecies": "dog",
      "correctedSpecies": "water_deer",
      "verifiedAt": "2026-07-29T04:12:00Z",
      "verifiedBy": 7
    },
    {
      "eventId": "9a11c3de-4ff1-5a02-8b7e-1c2d3e4f5a6b",
      "verificationStatus": "FALSE_POSITIVE",
      "originalSpecies": "water_deer",
      "correctedSpecies": null,
      "verifiedAt": "2026-07-29T04:15:00Z",
      "verifiedBy": 12
    },
    {
      "eventId": "1b7e4a2c-8d3f-5e91-a4c6-0f8b2d1e3a57",
      "verificationStatus": "VERIFIED",
      "originalSpecies": "wild_boar",
      "correctedSpecies": null,
      "verifiedAt": "2026-07-29T04:18:00Z",
      "verifiedBy": 7
    }
  ],
  "nextSince": "2026-07-29T04:18:00Z",
  "hasMore": false
}
```

| 필드 | 타입 | null | 의미 |
|---|---|---|---|
| `eventId` | string | X | Core AI가 보냈던 그 ID |
| `verificationStatus` | enum | X | `VERIFIED` / `CORRECTED` / `FALSE_POSITIVE` (5.2 표) |
| `originalSpecies` | string | X | AI가 준 원래 값 |
| `correctedSpecies` | string | O | 사람이 고른 종. `CORRECTED`일 때만 값이 있다 |
| `verifiedAt` | datetime | X | 검수 시각 (커서 기준) |
| `verifiedBy` | long | X | 검수한 사용자 ID |

**`UNVERIFIED`(미검수)는 응답에 포함하지 않는다.** 사람이 판단을 내린 건만 나간다.
`VERIFIED`를 포함하는 이유는 **"AI가 맞았다"는 확인도 학습 신호**이기 때문이다.

### 5.5 커서 규칙 — **중복은 허용하고 유실은 막는다**

- `since`는 **inclusive**다. 같은 `correctedAt`에 여러 건이 있어도 잘리지 않는다.
- 그래서 **같은 정정을 두 번 받을 수 있다.** 정정 반영은 멱등하므로 무해하다.
- `hasMore: true`면 `nextSince`로 이어서 호출한다.

> 유실보다 중복이 낫다. 정정 한 건이 유실되면 **AI가 영영 틀린 채로 학습**한다.

### 5.6 정정 권한

**팀원이면 누구나 정정할 수 있다** (OWNER / MANAGER / MEMBER 무관). ✅ 확정

> 권한으로 막지 않으므로 **`correctedBy` 감사 기록이 유일한 방어선**이다. 반드시 남긴다.

### 5.7 🔴 미결 — 개체(individual) 정정

개체 식별(re-ID) 결과의 정정은 **2차**다.
Core AI 는 탐지 이벤트에 `animalId`(4.2)를 실어 보내고, 백엔드는 이를
`animal_individuals` 의 팀 단위 개체와 매핑해 관리한다 (매핑·자동 생성은 백엔드 재량).
개체 **정정**(사람이 "다른 개체다"라고 고치는 것)은 여전히 2차이며,
필요해지면 아래 형태를 추가한다.

```json
{ "eventId": "...", "identityVerdict": "WRONG_MATCH" }
```

---

## 6. ② Gold 스냅샷 수신 — **2차로 이월**

계약 전문은 `other/Java-Gold-스냅샷-연동-계약.md`(v4)와
`other/Java-Gold-테이블-명세서.md`(v1.0)를 따른다. 여기엔 **백엔드 쪽 결정만** 기록한다.

### 6.1 범위 결정

| 결정 | 내용 |
|---|---|
| **일반 대시보드에는 쓰지 않는다** | 화면 통계는 개별 이벤트(①)를 백엔드가 직접 집계한다 |
| **AI 분석 전용 화면**에서만 쓴다 | 별도 메뉴로 분리 |
| **구현 시점** | **2차.** 1차는 ①·③만 붙인다 |
| 로봇 운영 6모델 | `robot_telemetry_minute` / `daily_operations` / `daily_activity` / `mission_history` / `fault_history` / `operation_status` → **2차** (대응 화면이 아직 없다) |

**왜 화면 통계를 Gold로 하지 않는가**
1. 사람의 정정(③)이 배치 지연만큼 늦게 반영된다 → 탐지 로그와 통계 숫자가 어긋난다
2. 집계 시간대(KST)와 격자 정밀도(0.01도)가 Gold에 고정돼 FE 요구를 못 맞춘다
3. 로봇 1대·하루 수백 건 규모라 MySQL 직접 집계로 충분하다

**그래도 Gold를 받는 이유**: 내 집계와 Gold 집계가 어긋나면
**파이프라인 어딘가에서 이벤트가 유실됐다는 신호**다. 대조용 안전장치로 쓴다.

### 6.2 백엔드가 요청하는 계약 조정

| # | 항목 | 요청 |
|---|---|---|
| 1 | 타임스탬프 | 테이블 명세서 2절이 offset 없는 형식(`"2026-07-28T13:30:00"`)인데 **오프셋을 붙여달라.** 엣지 명세는 이미 오프셋 필수인데 Gold만 다르다 |
| 2 | `content_sha256` | **백엔드는 재계산 검증을 하지 않는다.** Jackson과 Python의 float 직렬화가 달라 정상 요청이 409로 튕긴다. 헤더 값을 저장해 **같은 `gold_run_id` 재전송 판정(409)에만** 쓴다 |
| 3 | 응답 봉투 | 계약 4장 응답 형식(snake_case 평평한 객체)을 그대로 쓴다. 3.4 참조 |
| 4 | 보존 범위 | 🟢 엣지 명세 4.4가 같은 문제를 지적했다(10초 샘플 → 3~4일이면 10MB). **"최근 N일 제한"** 안에 동의한다 |
| 5 | 평균 재집계 | 계약 6절 준수 — `SUM(sum)/NULLIF(SUM(count),0)`. 백엔드는 합계·개수 컬럼을 `DOUBLE`로 저장한다 |

---

## 7. 미결 항목 🔴

### 7.1 답이 필요한 것

| # | 항목 | 답할 팀 | 참조 |
|---|---|---|---|
| **1** | **관측 1건이 이벤트 1건으로 그대로 오는가** — 중간에 빠지는 게 있나 | AI | 2.1 · 아래 상세 |
| **2** | **이미지 URL 접근 방식** — public / CDN / presigned | 수집 · 인프라 | 4.3 |
| **3** | `species` 어휘 목록 (실제 BioCLIP 클래스) | AI | 3.5 |
| **4** | 전달 주기 · 소급 전송 | AI | 4.8 |
| ~~5~~ | ~~썸네일 생성 주체~~ → ✅ **질문 자체가 사라졌다.** 축소본을 안 받기로 했다 (4.3) | — | — |
| **6** | 🔴 **"Java Outbox"가 무엇인가** | AI | 아래 |
| **7** | **큐 이름·ARN·리전, DLQ, IAM 권한 분리** | 인프라 · AI | 3.1 · 4.7 |
| **8** | 메시지 **보존 기간** (4~14일) | 인프라 | 4.7 |
| **9** | **`confidence` 의 스케일** — 캘리브레이션된 확률인가 | AI | 3.5 · 4.2 · 아래 상세 |

**1번 상세 — 건수가 맞는가**

역할은 명확하다: **젯슨이 동물 여부를 판정하고(= 오탐 필터), Core AI 는 종만 정한다** (2.1).
그래서 묻는 것은 "걸러내느냐" 가 아니라 **"보낸 것이 그대로 오느냐"** 다.

| # | 질문 | 왜 필요한가 |
|---|---|---|
| 1a | 수집 서버가 올린 관측 1건이 **항상 이벤트 1건**으로 나오나 | 안 그러면 백엔드 건수와 엣지 건수가 다른데 **어느 쪽이 맞는지 판단할 근거가 없다** |
| 1b | 분류에 실패하거나 신뢰도가 너무 낮으면 **드롭하나, `analysisStatus` 로 표시해 보내나** | 표시해 보낸다면 무엇을 `REVIEW_REQUIRED` / `FAILED` 로 찍는지 규칙을 달라 |
| 1c | 드롭한다면 **그 건수를 어딘가에 남기나** | 조용히 사라지면 "오늘 탐지 0건" 이 카메라 고장인지 실제로 동물이 없었던 것인지 구분할 수 없다 |

> **백엔드는 드롭이 없다고 보고 짠다.** 통계는 받은 것을 그대로 세고,
> `analysisStatus` 로는 거르지 않는다 (2.1 집계 기준). 위 답이 달라도 구조는 안 바뀌고,
> 1c 가 "안 남긴다" 면 그때 건수 대사(對査) 수단을 따로 논의한다.

**9번 상세 — `confidence` 가 확률인가**

BioCLIP 이 CLIP 계열이면 출력은 **후보 라벨 집합에 대한 유사도 softmax** 다. 그렇다면 둘이 성립한다.

- **캘리브레이션이 안 돼 있다.** `0.4` 가 "40% 확률로 고라니" 를 뜻하지 않는다.
- **후보 집합이 바뀌면 같은 사진의 값이 바뀐다.** 라벨을 10개에서 30개로 늘리면 전부 내려간다.

지금 이 값 하나에 걸려 있는 것:

| 소비처 | 용도 |
|---|---|
| FE 시각화 | 신뢰도 **3구간 색상** (높음 / 보통 / 낮음) |
| `GET /detections` | `minConfidence` · `maxConfidence` 필터 |
| 검수 화면 | 낮은 순 정렬 = "먼저 볼 것" |

→ 답해 달라: **(a)** 캘리브레이션 여부, **(b)** 후보 집합 크기가 고정인가,
**(c)** 아니라면 **구간 경계로 쓸 값을 AI팀이 제시**해 달라 (예: `≥0.7` 신뢰 / `<0.4` 의심).

**3번과 한 덩어리다.** 후보 집합이 곧 어휘고, 어휘 크기가 곧 이 값의 스케일이다.

**7·8번이 SQS 전환으로 새로 생겼고, 9번은 v0.8 에서 추가됐다.** 특히 **DLQ 는 선택이 아니다** —
없으면 파싱 불가 메시지 하나가 큐를 영원히 돌면서 처리량을 갉아먹는다.

**6번 상세**: 엣지 명세 5장에
*"`event_id`는 전송자(로봇 또는 **Java Outbox**)가 소유한다"* 는 문장이 있다.
**백엔드가 운영 이벤트를 Core AI로 push한다는 전제**로 읽히는데, 그런 요구를 받은 적이 없다.

- `COMMAND_SENT` / `COMMAND_ACKED` / `COMMAND_FAILED`는 제어 명령 발행자인 백엔드가 아는 정보다
- 하지만 **제어 기능 자체가 아직 미착수**다 (MQTT 계약 `EMBEDDED_SYNC.md` 미결)
- → **1차 범위 밖**으로 본다. 필요하다면 별도 계약을 열어야 한다
- 참조된 `로보틱스-운영-이벤트-데이터-명세서.md`는 아직 받지 못했다

**경계 밖이지만 확인 요망**: 로봇 → 중앙 수집 서버 구간의 인증.
`deviceId`만 맞히면 가짜 탐지를 밀어넣을 수 있다.

### 7.2 초안으로 박아둔 것 — 이견 없으면 그대로 간다

삭제 규칙(4.5) · REST 응답 형태(4.5b) · 큐 설정 권장값(4.7) ·
정정 커서 규칙(5.5) · Gold 조정 5건(6.2)

### 7.3 확정 ✅

| 항목 | 결정 |
|---|---|
| **전달 방식** | **SQS 표준 큐.** REST 는 수동 재적재용 보조 경로로 유지 |
| **메시지 단위** | **1건 1메시지** (배열 금지 — 실패 격리) |
| 인증 | SQS 는 **IAM**, REST 는 API Key |
| **식별자** | **`deviceId`로 받고 백엔드가 `robots.device_id`로 매핑** |
| `detectedAt` | **트랙 시작 시각**(상류 `first_seen_at`) |
| 시각 형식 | **오프셋 필수** (`Z` / `+09:00` 둘 다 허용) |
| **이미지** | **크롭 1장.** 선정은 Core AI. URL은 수집 서버가 발급. **축소본(썸네일)은 안 받는다** |
| S3 업로드 | **파이썬 수집 서버.** 백엔드는 URL만 받는다 |
| 온·습도 | 로봇 센서 값. 필드는 항상 오되 값은 `null` 가능 |
| 젯슨 종 판정 | **없다.** 종은 Core AI가 유일하게 정한다 |
| 관측 단위 | **트랙 1개 = 이벤트 1건** (상류 명세로 확인됨) |
| `heading` / `altitude` / `gpsAccuracy` / `bbox` | **제외.** 위치는 `lat`/`lng` 둘뿐 |
| 화면 통계 정본 | **백엔드 직접 집계** |
| Gold 스냅샷 | **2차 이월**, AI 분석 전용 화면 |
| 정정 권한 | **팀원 전원** |

---

## 8. 변경 이력

| 버전 | 날짜 | 변경 |
|---|---|---|
| **v1.1** | 2026-08-03 | **`animalId` 는 `MATCHED`/`NEW` 일 때만 보낸다.** 그 외 모드(SHADOW·REVIEW_ONLY·ENCOUNTER_ONLY)의 내부 `animal_id` 는 `allocate_animal_id(species, encounter_id)` 로 **encounter 에서 기계적으로 파생된 값**이라 방문 ID 를 다르게 쓴 것에 불과하다. 그대로 보내면 백엔드 개체 수가 방문 수로 부풀려지는데, 에러가 아니라 숫자가 조용히 틀리는 유형이다. 방문은 이미 `encounterId`(v1.0)로 가므로 정보 손실도 없다. **백엔드가 `identityStatus` 로 거를 필요가 없어졌다.** / **종별 식별 정책 확정** — 개체마다 생김새가 다른 종(삵·반달가슴곰·담비·오소리)만 식별을 시도하고, 무늬가 없어 개체 구분이 불가능한 종(고라니·노루·멧돼지·너구리·개)은 `ENCOUNTER_ONLY` 로 갤러리 검색 자체를 건너뛴다 |
| **v1.0** | 2026-08-03 | **`imageUrl` → `imageKey` 로 교체** — 조립된 URL 이 아니라 **S3 객체 키**를 보낸다. 버킷이 퍼블릭 차단이라 URL 을 보내봐야 브라우저가 못 열고, 백엔드가 팀 권한 확인 후 조회 시점에 presigned 로 서명한다. 백엔드 `DetectionEventRequest` 가 이미 이 형태로 구현돼 있어 계약을 실구현에 맞춘 것이다. **원래 blocker 였던 public-read 버킷·CDN 결정이 함께 소멸**(`DETECTION_IMAGE_URL_BASE` 설정 제거). / **`animalId` 추가** — Core AI 개체 식별자를 optional 로 전달한다. 전송 시점의 **병합 반영(canonical) ID** 이며, 개체 미배정 관측은 생략한다. 5.7 의 "개체 ID 를 전달하지 않는다" 를 정정 — **개체 정정(사람이 고치는 것)만 2차로 남는다** |
| **v0.9** | 2026-07-30 | **`thumbnailUrl` 제거 — 이미지 URL 은 `imageUrl` 하나뿐이다.** 받는 이미지가 이미 crop 이라 목록 썸네일로 그대로 쓸 수 있고, 별도 축소본은 생성 주체 협의만 늘린다. **미결 7.1-5(썸네일 생성 주체)가 질문째로 해소됐다.** `detections.thumbnail_url` 컬럼은 남겨둔다 — 나중에 수집 서버가 만들어 주면 필드만 되살린다 |
| v0.8 | 2026-07-30 | **7.1-1(오탐)을 답할 수 있는 형태로 재작성** — "거르는가" → **드롭(네거티브 라벨) / 드롭(유사도 임계) / 표시만** 세 갈래 + 드롭 건수 기록 여부. **미결 9번 신설: `confidence` 캘리브레이션·스케일** (3번 어휘와 한 덩어리). **2.1 에 백엔드 선행 결정 2건 명시** — 통계 WHERE 는 `FALSE_POSITIVE` 만 제외하고 `analysis_status` 로 거르지 않는다 · `REVIEW_REQUIRED` 는 정렬용 |
| v0.1 | 2026-07-29 | 최초 작성. `DATA_CONTRACT_GAP.md` v0.4의 확정 사항을 계약 형태로 분리 |
| v0.2 | 2026-07-29 | B-3 확정(당시 `robotUid` 정본) · 프로비저닝 절 신설 · 수집 서버 중앙 반영 |
| v0.3 | 2026-07-29 | `heading` 필드 제외 (방위 센서 없음) |
| **v0.7** | 2026-07-29 | **전달 방식을 SQS 로 전환** (B-15 정정). 1건 1메시지 · 삭제 규칙(4.5) · 큐 설정(4.7) 신설, 인증을 IAM 으로, 전달 주기(4.8) 대부분 해소. **REST 는 수동 재적재용 보조 경로로 유지.** 미결 2건 추가(큐/DLQ/IAM, 보존 기간) |
| v0.6 | 2026-07-29 | **`gpsAccuracy` 제외** — 위치는 `lat`/`lng` 둘뿐으로 확정. **정정 ↔ 검수 용어 통합** — `verification_status` 4상태(`UNVERIFIED`/`VERIFIED`/`CORRECTED`/`FALSE_POSITIVE`)로 5장 재작성. `VERIFIED`도 Core AI에 전달(positive sample) |
| v0.5 | 2026-07-29 | **`altitude` 제외** (고도 값 없음). 제외 필드를 표로 정리 |
| v0.4 | 2026-07-29 | **엣지-수집-이벤트-명세서(v1.0) 대조 반영.** 식별자를 **`deviceId`로 전환**(백엔드가 매핑) · `detectedAt` = `first_seen_at` 명확화 · 시각 오프셋 허용 완화 · **대표 이미지 1장 확정** · `bbox` 제외 · `durationMs` 추가 · 트래킹 전제 확인(2.1-1) · 텔레메트리 이중 경로 명시(1.1) · **미결 6건 재편**(Java Outbox 신규) |
