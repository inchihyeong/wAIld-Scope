# Spring 연동 — Core AI 구현 노트

> 문서 버전: 1.1 — SQS 전환(계약 v0.9) 반영
>
> 기준일: 2026-07-30
>
> 대응 계약: `CORE_AI_SYNC.md` v0.9

`CORE_AI_SYNC.md`가 요구한 Core AI 쪽 구현 상태와, 7.1 미결 항목에 대한
Core AI팀 답변을 기록한다.

## 1. 구현 상태

| 계약 경로 | 구현 | 활성화 |
| --- | --- | --- |
| ① 탐지 push — **SQS 주 경로** + REST 보조 | `app/detection_sink.py` — 전용 `detection-sink` 컨테이너 | `DETECTION_SINK_ENABLED=true` + `DETECTION_SQS_QUEUE_URL` |
| ③ `GET /internal/v1/corrections` pull | `app/corrections.py` — Airflow `pull_spring_corrections` task | `SPRING_CORRECTIONS_PULL_ENABLED=true` |
| ② Gold 스냅샷 | 기존 계약 v4 (2차) | `JAVA_GOLD_DELIVERY_ENABLED=true` |

REST 경로들은 `JAVA_GOLD_BASE_URL` · `JAVA_GOLD_API_KEY`를 공유하고(계약
3.1), SQS는 IAM으로 인증한다.

### 1.1 ① 탐지 push 동작

- Silver 분석 결과(`written_at` 커서 기준)를 읽어 계약 4.1의 camelCase
  이벤트로 변환한다.
- **주 경로 SQS** (`DETECTION_SINK_TRANSPORT=sqs`, 기본값): 이벤트 1건 =
  메시지 1건, 평평한 JSON, 배열 봉투 없음(계약 4.1). `SendMessageBatch`로
  10개씩 묶어 호출하지만 각 entry는 독립 메시지라 실패 격리는 유지된다.
  부분 실패 시 커서를 전진시키지 않고 전체를 재전송한다 — 표준 큐
  at-least-once + Spring eventId upsert가 중복을 흡수한다.
- **보조 REST** (`DETECTION_SINK_TRANSPORT=rest`): 수동 재적재·백필·로컬
  테스트용. 배열 봉투, 최대 500건(계약 4.1b).
- **전달 주기(계약 4.8): 10초 폴링** — 새 Silver 행이 생기면 수 초 내
  큐로 나간다. 밀린 이벤트는 ClickHouse 영속 커서가 소급 전송하므로,
  `SendMessage` 실패 구간도 유실 없이 이어진다.
- 대표 이미지는 `quality_score` 최고 1장을 Core AI가 선정한다(계약 4.3).
  `thumbnailUrl`은 v0.9에서 계약에서 제거되어 보내지 않는다.
- 같은 배치에 같은 이벤트의 재분석 행이 여러 개면 최신 행만 보낸다.
- 오류 처리: SQS 부분 실패·스로틀·`5xx`·timeout은 지수 백오프(1s→최대
  300s)로 같은 커서를 재시도한다. IAM 거부·큐 없음·REST `400`/`422`는
  재시도로 낫지 않으므로 **전송을 멈추고 크게 실패**한다 — 조용히
  이벤트를 버리는 것보다 낫다.
- 재분석·정정 규칙: `write_source=HUMAN_CORRECTION` 행은 push하지 않는다.
  정정은 Spring에서 온 것이고, 원본 층과 정정 층을 섞지 않는다(계약 5.2).
- FAILED 분석은 `species`가 없어 계약 4.2 필수 제약을 만족할 수 없으므로
  **전송하지 않는다.** GPS 없는 과거 이벤트도 같은 이유로 스킵하고 로그를
  남긴다. (드롭 규칙 상세는 2.1 답변 참조)

### 1.2 ③ 정정 pull 동작

Airflow가 매시 dbt build **직전에** 정정을 당겨 Silver에 append한다.
다음 Gold 스냅샷에 자동 반영된다.

| verificationStatus | Silver 반영 |
| --- | --- |
| `CORRECTED` | 사람 종으로 새 분석 행 append (`write_source=HUMAN_CORRECTION`, `completed_at=verifiedAt`) → Gold의 argMax가 사람 행을 선택 |
| `FALSE_POSITIVE` | `analysis_status=FALSE_POSITIVE` 행 append → 종 KPI에서 자동 분리, negative sample로 보존 |
| `VERIFIED` | Silver 변경 없음 (AI 원본이 이미 정답), 수신 수만 기록 |

`(eventId, status, verifiedAt)` 결정론 run ID로 중복 수신은 no-op이다 —
계약 5.5의 "중복 허용, 유실 금지"와 맞물린다.

## 2. 미결 항목(계약 7.1) 답변 — Core AI팀

### 2.1 관측 1건이 이벤트 1건으로 그대로 오는가 (v0.9 재구성 1a/1b/1c)

**1a — 원칙적으로 그렇다.** 수집 API가 수락한 관측 1건은 분석 1건이 되고
push 대상 1건이 된다. 단 push 단계에서 제외되는 두 경우가 있다 (드롭이
아니라 **push 제외** — ClickHouse 원본과 Gold에는 남는다):

1. `analysisStatus=FAILED` — 재시도 소진된 파이프라인 오류. `species`가
   없어 계약 필수 제약을 만족할 수 없다 (4장 확인 요청 1번).
2. 계약 필수 필드를 못 채우는 행 — GPS 없는 과거 이벤트 등. 신규 계약은
   `gps` 필수라 실운영에서는 발생하지 않아야 정상이다.

**1b — 드롭하지 않고 표시해 보낸다.** 규칙:

| 상황 | analysisStatus |
| --- | --- |
| encounter 종 확신도 ≥ 0.80 (`SPECIES_CONFIRMATION_THRESHOLD`) | `COMPLETED` |
| 확신도 미달 또는 개체 식별 모호 | `REVIEW_REQUIRED` |
| 프레임 품질이 `MIN_SPECIES_QUALITY` 미만 | `REVIEW_REQUIRED` + `species=unknown_animal` |
| 파이프라인 오류 (재시도 소진) | `FAILED` — **push 제외** |

**1c — push 제외 건수는 sink가 로그로 남긴다** (건별 경고 + 배치 요약의
`skipped`). 별도 대사(對査) 테이블은 없다. 건수 대사가 필요해지면 Gold
일별 관측 수(② 경로)와 백엔드 집계를 비교하는 방안을 논의하자 — 계약
6.1이 말한 "대조용 안전장치" 용도 그대로다.

참고: 오탐 1차 필터는 엣지 YOLO+트래킹이라는 v0.9의 정리가 우리 이해와
일치한다. 잔여 오탐이 실측에서 문제가 되면 BioCLIP 라벨 목록에 배경
클래스를 추가하는 것(`BIOCLIP_SPECIES_LABELS_JSON` 설정 변경)으로 2차
거부 게이트를 만들 수 있다 — 현 시점 미적용.

### 2.2 이미지 URL 방식 → ✅ **`imageKey`로 확정, 인프라 결정 불필요**

계약이 `imageUrl`(조립된 URL)에서 **`imageKey`(S3 객체 키)** 로 바뀌었다
(백엔드 `DetectionEventRequest` 확정, `CORE_AI_SYNC.md` 4.2/4.3). sink는
`s3_key`를 그대로 보내고, 백엔드가 팀 권한을 확인한 뒤 조회 시점에
presigned URL로 서명한다.

**이 변경으로 원래 blocker였던 public-read 버킷·CDN 결정이 사라졌다** —
저장되는 값이 URL이 아니라 키라 만료 문제가 없다. 인프라 대기 항목에서 제거.

### 2.3 `species` 어휘 목록

데모 어휘 10종: `water_deer`, `wild_boar`, `asiatic_black_bear`,
`leopard_cat`, `yellow_throated_marten`, `eurasian_badger`, `raccoon_dog`,
`siberian_roe_deer`, `korean_hare`, `dog`. 품질 게이트 실패 시
`unknown_animal`이 나갈 수 있다. 실운영 목록은 `SPECIES_TAXONOMY_VERSION`
릴리스와 함께 확정해 공유한다. FK 없이 저장 가능하게 해둔 백엔드 설계(3.5)
덕에 어휘 확정 전에도 연동 가능하다.

### 2.4 전달 주기·소급 전송 → **SQS 전환으로 해소** (1.1 참조)

10초 폴링으로 새 결과가 수 초 내 큐에 실린다. 소급은 이중이다: 큐 보존이
백엔드 장애를, ClickHouse 영속 커서가 Core AI 쪽 전송 실패 구간을 덮는다.

### 2.5 썸네일 → ✅ **v0.9에서 계약 자체가 제거** (질문 소멸)

### 2.6 "Java Outbox" → **오해 정리 완료, 백엔드 현재 작업 없음**

로봇 **운영 이벤트**(임무·충전·장애)의 미래 발행 옵션을 언급한 것이며 1차
탐지 경로와 무관하다. 엣지 명세서 5장 문구를 수정했고,
`로보틱스-운영-이벤트-데이터-명세서.md`를 공유하면 된다. 제어 기능이
구현될 때 별도 계약으로 논의한다.

### 2.7 (신규 7·8) 큐·IAM·보존 기간 — Core AI 쪽 필요 사항

- Core AI가 인프라에서 받아야 하는 것: **큐 URL**(`DETECTION_SQS_QUEUE_URL`
  로 주입), **리전**, sink 실행 주체(현재 `detection-sink` 컨테이너)의
  **`sqs:SendMessage` IAM 권한**.
- 큐 종류(표준)·DLQ·`maxReceiveCount`·CloudWatch 알람은 계약 4.7 권장값에
  동의한다. 보존 기간은 **14일**을 권한다 — Core AI 커서 소급이 있어도,
  큐에 이미 실린 메시지의 백엔드 측 장기 장애 여유는 보존 기간이 결정한다.

### 2.8 (신규 9) `confidence` 캘리브레이션·스케일

백엔드의 추정이 정확하다. BioCLIP `CustomLabelsClassifier`는 설정된 라벨
집합에 대한 **softmax 유사도**를 반환한다.

- **(a) 캘리브레이션: 안 돼 있다.** `0.4`는 "40% 확률"이 아니다.
- **(b) 후보 집합: 현재 9종 고정** (`BIOCLIP_SPECIES_LABELS_JSON`). 어휘가
  바뀌면 같은 사진의 값이 전부 변한다. 그래서 어휘 변경은 반드시
  `SPECIES_TAXONOMY_VERSION` 범프와 함께 가며, 그 시점에 구간 경계도 다시
  공지한다. (백엔드 지적대로 **3번 어휘와 한 덩어리**다.)
- **(c) 잠정 구간 경계**: `≥ 0.80` 신뢰 / `0.40~0.80` 보통 / `< 0.40`
  의심. 0.80은 Core 내부의 `COMPLETED`/`REVIEW_REQUIRED` 분기점
  (`SPECIES_CONFIRMATION_THRESHOLD`)과 같은 값이라 화면 색상과 상태가
  일관된다. 라벨 검증 데이터가 쌓이면 재보정해서 공지한다.

## 3. Gold 계약 조정(계약 6.2) 반영

| # | 요청 | 처리 |
| --- | --- | --- |
| 1 | 타임스탬프 오프셋 | ✅ 모든 datetime에 `+00:00` 명시. 테이블 명세서 v1.1 |
| 2 | `content_sha256` 재계산 안 함 | 동의 — Core AI 변경 없음 |
| 3 | 응답 봉투 없음 | 동의 — Core AI 파서 유지 |
| 4 | 분 Gold 보존 범위 | 방향 합의(최근 N일). 실로봇 10초 캐던스 확정 시 함께 적용 |
| 5 | 평균 재집계 | 기존 계약 6절 그대로 |

## 4. Core AI가 백엔드에 확인 요청하는 것

1. **①의 `analysisStatus=FAILED`는 오지 않는다** — species가 없어 계약
   필수 제약과 양립 불가. 계약 3.5 열거값에서 FAILED는 (배치 ② Gold 경로
   전용으로) 남겨두거나 ①에서 제외로 명시해달라.
2. 탐지 push가 시작되면 초기 1회는 **과거 누적분 전체**가 소급 전송된다
   (데모 기준 약 2,300건). 초기 적재로 간주해달라.
3. 로봇 → 수집 서버 구간 인증 우려(계약 7.1 마지막)는 타당하다. 내부망
   전제이며, 장치 API key 도입은 엣지 명세서 다음 버전에서 다룬다.
