# 야생동물 Core AI

> **ClickHouse Cloud 분리 배포본**: 이 패키지는 원본 기능을 유지하면서
> 로컬 ClickHouse와 텔레메트리 큐 소비만 외부 서비스로 분리했다.
> 최초 실행 전에 [`CLOUD_LINKED_CHANGES.md`](CLOUD_LINKED_CHANGES.md)를 확인한다.


지리산 야생동물 관측 장비(고정 카메라·주행 로봇)가 보낸 이벤트를 받아 **종
분류**와 **개체 식별**을 수행하고, ClickHouse 메달리온으로 정제해 Spring
백엔드와 BI에 전달하는 데이터 파이프라인입니다.

엣지(Jetson)는 "동물이 있다/없다"만 판정해 트랙 단위로 이벤트를 보내고,
무슨 종인지(BioCLIP 2.5) · 어느 개체인지(MegaDescriptor)는 Core AI가 판정합니다.
사람이 웹에서 고친 정정은 다시 파이프라인으로 돌아와 통계에 반영됩니다.

- **수집** — 동물 관측 · 로봇 텔레메트리 · 운영 이벤트 3계열, 전 구간 멱등
  (같은 이벤트를 두 번 보내도 안전)
- **추론** — BioCLIP 2.5 종 분류 + MegaDescriptor 개체 식별.
  모델 서빙은 별도 서비스 → [gpu_service/README.md](gpu_service/README.md)
- **정제** — dbt가 Bronze/Silver/Gold를 매시 빌드하고 데이터 테스트로 검증
- **전달** — 실시간(SQS) · 집계(Gold 스냅샷) · 사람 정정(pull) 3경로로 Spring과 동기화

Java/MySQL은 이 저장소에 포함되지 않습니다. 로그인·계정·팀·장치 같은 운영
데이터는 백엔드가 소유하고, Core AI는 분석 데이터만 책임집니다.

## 기술 스택

| 영역 | 기술 |
| --- | --- |
| 수집 API | Python 3.11 · FastAPI · Pydantic v2 |
| 저장소 | ClickHouse 25.8 (append-only, 메달리온 전 계층 + Re-ID 벡터 gallery) |
| 변환·검증 | dbt-clickhouse (Silver view · Gold table · 데이터 테스트) |
| 오케스트레이션 | Apache Airflow 3.3 (LocalExecutor, 매시 ELT DAG) |
| 추론 모델 | BioCLIP 2.5 (종 분류·임베딩) · MegaDescriptor-L-384 (개체 임베딩, 1,536차원) — [gpu_service](gpu_service/README.md) |
| 전달 | AWS SQS (실시간 탐지) · REST (Gold 스냅샷, 정정 pull) |
| BI | Superset (로컬·시연용) |

## 아키텍처

```mermaid
flowchart LR
    subgraph EDGE["Jetson / 주행 로봇"]
        J[탐지·Crop·센서 수집]
    end

    subgraph CORE["Core AI 데이터 VM · core_ai Compose"]
        API[core-api]
        WORKER[core-worker]
        DSINK[detection-sink]
        CH[(ClickHouse)]
        AFAPI[airflow-api-server]
        AFS[airflow-scheduler]
        AFD[airflow-dag-processor]

        API --> CH
        WORKER --> CH
        CH --> DSINK
        AFS --> CH
    end

    subgraph GPU["외부 GPU VM · gpu_service Compose"]
        GI[gpu-inference]
    end

    subgraph BE["Java 운영 환경 · 별도 저장소/배포"]
        JAVA[Java Backend]
        MYSQL[(MySQL Server)]
        JAVA -->|운영 스키마| MYSQL
    end

    SQS[["SQS waildscope-detections"]]

    J --> API
    WORKER -->|HTTP 추론| GI
    DSINK -->|탐지 이벤트 1건 1메시지| SQS
    SQS -->|폴링| JAVA
    AFS -->|Gold snapshot HTTP| JAVA
    AFS -.->|정정 pull| JAVA
    AFAPI -.->|Airflow metadata 전용 DB| MYSQL
    AFS -.->|Airflow metadata 전용 DB| MYSQL
    AFD -.->|Airflow metadata 전용 DB| MYSQL
```

배포 묶음 원칙, BE MySQL 공유 설정, 장애 경계는
[배포 경계와 운영](docs/배포-경계와-운영.md)을 참고하세요.

## 프로젝트 구조

```text
core_ai/
├─ app/                  # 수집 API · Worker · 전달 프로세스 (하나의 파이썬 패키지)
│  ├─ main.py               # FastAPI 엔드포인트
│  ├─ ingestion.py          # 관측 접수 (멱등)
│  ├─ telemetry.py          # 로봇 텔레메트리 배치 접수
│  ├─ operation_events.py   # 로봇 운영 이벤트 접수
│  ├─ worker.py             # 추론 오케스트레이션 (GPU 호출, Re-ID 정책)
│  ├─ reid.py               # 종 집계·벡터 검색·개체 판정 정책
│  ├─ detection_sink.py     # 탐지 결과 SQS 발행 (polling publisher)
│  ├─ corrections.py        # Spring 정정 pull → Silver 반영
│  ├─ gold_delivery.py      # Gold 스냅샷 빌드·전달
│  ├─ reconciliation.py     # 누락 snapshot replay
│  ├─ clickhouse.py         # 테이블 DDL과 저장 계층
│  └─ *_demo_seed.py        # 지리산 데모 데이터 생성기
├─ dbt/                  # 메달리온 모델 (models/silver, models/gold)과 데이터 테스트
├─ airflow/              # core_ai_elt DAG + 로컬 Airflow Compose
├─ gpu_service/          # 추론 모델 서빙 (별도 배포, 자체 README)
├─ superset/             # 로컬 BI Compose
├─ docs/                 # 계약·명세·운영 문서 (아래 "문서" 표)
├─ tests/                # pytest (계약·멱등성·시드 검증)
└─ poc/                  # 벤치마크·검증 실험 스크립트
```

## 구성 요소

| 컨테이너 | 역할 |
| --- | --- |
| `core-api` | 엣지 이벤트 수집. 멱등키 검증, 내용 충돌 409, Bronze 기록 |
| `core-worker` | 비동기 추론 오케스트레이션과 개체 매칭 (**반드시 1개만 실행** — ClickHouse에 행 잠금이 없어 v0는 단일 Worker 전제) |
| `detection-sink` | 추론 결과를 SQS로 발행하는 polling publisher (기본 비활성) |
| `clickhouse` | Bronze/Silver/Gold 전 계층 + Re-ID gallery의 유일한 저장소 |
| `airflow-*` | 매시 15분: snapshot replay → 정정 pull → dbt build → Gold 전달 |
| `airflow-postgres` | 로컬 Airflow metadata 전용 (업무 데이터 없음) |

## 빠른 시작

```bash
cp .env.example .env                      # 필요 시 S3·GPU 설정 변경
cp airflow/.env.example airflow/.env      # 배포 시 비밀번호·키 교체 필수
docker compose up -d --build
```

1. `GET http://localhost:8000/health`가 `{"status":"ok"}`인지 확인합니다.
2. Airflow UI는 `http://localhost:8080`입니다. (로컬 기본 계정 `airflow`/`airflow`)
3. [수신 이벤트 예시](docs/수신-이벤트-예시.json)를
   `POST http://localhost:8000/v1/observations`로 전송해 봅니다.
4. 반환된 `event_id`를 `GET /v1/observations/{event_id}`로 조회하면 접수 →
   분석 완료까지의 상태 변화를 볼 수 있습니다.

기본 `INFERENCE_PROVIDER=mock`에서는 S3 다운로드나 GPU 모델 없이
수집→작업→Re-ID 정책 경로 전체를 검증할 수 있습니다. 실제 추론은
[gpu_service](gpu_service/README.md)를 CUDA 호스트에 띄우고
`INFERENCE_PROVIDER=http`로 전환하세요.

로컬 Python으로 실행하려면 `uv sync --extra dev` 후:

```bash
uv run uvicorn app.main:app --reload
uv run python -m app.worker
```

## API 요약

| 메서드·경로 | 용도 | 비고 |
| --- | --- | --- |
| `POST /v1/observations` | 동물 관측 접수 | `202` + `duplicate` 플래그. `event_id` 없으면 서버가 UUIDv5 생성 |
| `GET /v1/observations/{event_id}` | 분석 상태·결과 조회 | 종·개체·후보 목록 포함 |
| `POST /v1/robot-telemetry` | 텔레메트리 배치 접수 | 배치당 최대 300샘플, 같은 ID 다른 내용이면 `409` |
| `POST /v1/robot-operation-events` | 운영 이벤트 배치 접수 | 미지 event_type/severity는 `422` |
| `GET /health` | 헬스 체크 | |

요청·응답의 정본 계약은
[엣지 수집 이벤트 명세서](docs/엣지-수집-이벤트-명세서.md)입니다.

## 데이터 흐름

### 1) 수집 — 엣지 → Core API

| 계열 | endpoint | 전송 |
| --- | --- | --- |
| 동물 탐지 관측 | `POST /v1/observations` | 트랙 종료 시 1건, 이미지는 S3 `s3_key` 참조 |
| 로봇 텔레메트리 | `POST /v1/robot-telemetry` | 10초 샘플, 60초 배치 |
| 로봇 운영 이벤트 | `POST /v1/robot-operation-events` | 임무·충전·장애 전이 즉시 |

공통 규칙: 모든 시각은 ISO 8601 오프셋 필수(저장은 UTC), 멱등키는 전송자
소유, 이미지 바이트는 이벤트 body에 넣지 않습니다. 텔레메트리·운영
이벤트는 GPU를 거치지 않고 dbt로 직행합니다.

### 2) 온라인 추론

```text
FastAPI 수집 -> ClickHouse Bronze + append-only job event
  -> 단일 Core Worker -> 외부 GPU 추론 API
  -> Re-ID gallery -> run snapshot -> ClickHouse Silver
```

- Worker는 트랙들을 **encounter**(한 마리의 카메라 방문)로 묶어 종을
  판정합니다. 단일 트랙이 자신 있게 틀려도 encounter 전체 프레임이
  다수결로 이깁니다.
- 개체 식별은 종별 모드(`ENCOUNTER_ONLY`/`SHADOW`/`REVIEW_ONLY`/`AUTO_REID`)
  를 따릅니다. 검증된 threshold가 없는 종은 기본 `SHADOW`(기록만, 병합 안
  함)입니다.
- 완료 결과는 `analysis_run_id`가 붙은 불변 snapshot으로 먼저 기록되고,
  Silver append가 누락되면 Airflow reconciliation이 같은 snapshot을
  replay합니다. 그래서 전송·재시도가 몇 번 겹쳐도 결과는 한 번만 남습니다.

### 3) 메달리온 — ClickHouse + dbt

Airflow `core_ai_elt` DAG(매시 15분, Asia/Seoul)가 replay → 정정 반영 →
dbt build → Gold 전달 순서로 돕니다. 온라인 추론은 이 DAG를 기다리지
않습니다. dbt 데이터 테스트가 하나라도 실패하면 Gold는 전달되지 않습니다.

- Bronze: `bronze_observation_events` · `bronze_robot_telemetry_events` ·
  `bronze_robot_operation_events`
- Silver: `silver_observations` · `silver_analysis_results` ·
  `silver_observation_encounters` · `silver_robot_telemetry` ·
  `silver_robot_operation_events`
- Gold(야생동물): `gold_daily_species_metrics` · `gold_daily_species_regions` ·
  `gold_daily_encounter_metrics`
- Gold(로봇): `gold_robot_telemetry_minute` · `gold_robot_daily_operations` ·
  `gold_robot_latest_status` · `gold_robot_daily_activity` ·
  `gold_robot_mission_history` · `gold_robot_fault_history` ·
  `gold_robot_operation_status`
- Re-ID: `reid_identities` · `reid_identity_embeddings` · merge queue/events

규칙 요약:

- 관측일은 Jetson `first_seen_at`의 **KST**(`reporting_timezone` 변수) 기준,
  타임스탬프 저장은 전부 UTC입니다.
- GPS Gold는 0.01도 격자로 집계합니다.
- 진행 중 임무·충전·미해제 장애는 정상 상태입니다. 이력 Gold에는 종료
  건만 담고, 현재 상태는 `gold_robot_operation_status`가 노출하며, dbt
  테스트는 중복·고아 이벤트 같은 모순만 실패시킵니다.

### 4) Spring 전달

계약은 [CORE_AI_SYNC](docs/CORE_AI_SYNC.md)(v0.9), Core AI 쪽 구현과 미결
답변은 [Spring 연동 Core AI 구현 노트](docs/Spring-연동-Core-AI-구현-노트.md)를
참고하세요.

| 데이터 성격 | 경로 | 주기 |
| --- | --- | --- |
| 건 단위 실시간 (탐지 이벤트) | `detection-sink` → SQS → Spring | 추론 후 ~10초 |
| 집계 (Gold 9개 테이블) | Airflow → dbt 검증 → REST push | 매시 15분 |
| 사람 정정 (역방향) | Airflow가 Spring에서 pull → Silver 반영 | 매시, dbt 직전 |

`detection-sink`는 polling publisher입니다. Silver에 append된 추론 결과를
ClickHouse 영속 커서 이후로 10초마다 읽어 **1건 1메시지**(평평한 camelCase
JSON)로 SQS에 발행합니다.

- 추론과 전송이 분리되어 있어 SQS 장애가 추론을 막지 않습니다.
- 커서가 ClickHouse에 영속되어 sink 재시작·장기 장애 후에도 유실 없이
  소급 전송됩니다.
- 재분석 결과는 재발행되어 Spring이 `eventId`로 upsert하고, 사람
  정정(`HUMAN_CORRECTION`) 행은 다시 내보내지 않습니다 — 원본 층과 정정
  층을 섞지 않기 위해서입니다.
- 대표 이미지는 트랙의 1~5장 중 `quality_score` 최고 1장을 Core AI가
  선정해 URL로 전달합니다.

정정 pull은 `VERIFIED`(맞음)/`CORRECTED`(종 수정)/`FALSE_POSITIVE`(오탐)를
받아 Silver에 append합니다. 정정이 dbt **직전에** 반영되므로 그 시간의
Gold 집계와 실시간 경로의 숫자가 어긋나지 않습니다.

#### 활성화 준비물 (현재 대기 중)

세 경로 모두 기본 비활성입니다. 아래 값이 확정되면 env만 넣어 켭니다.

| 필요한 것 | 담당 | 주입할 env |
| --- | --- | --- |
| SQS 큐 URL·리전 (`waildscope-detections`) | 인프라 | `DETECTION_SQS_QUEUE_URL`, `AWS_REGION` |
| detection-sink의 `sqs:SendMessage` IAM 권한 | 인프라 | (자격 증명) |
| DLQ·`maxReceiveCount`·CloudWatch 알람·보존 기간(14일 권장) | 인프라 | — (큐 설정) |
| Spring 내부 API 주소·키 (정정 pull, Gold push, REST 보조) | 백엔드 | `JAVA_GOLD_BASE_URL`, `JAVA_GOLD_API_KEY` |

활성화 플래그: `DETECTION_SINK_ENABLED=true`(탐지) ·
`SPRING_CORRECTIONS_PULL_ENABLED=true`(정정) ·
`JAVA_GOLD_DELIVERY_ENABLED=true`(Gold, 2차)

- 이미지는 **S3 객체 키(`imageKey`)로 보냅니다** — URL을 조립하지 않으므로
  public-read 버킷도 CDN도 필요 없습니다. 백엔드가 팀 권한을 확인한 뒤 조회
  시점에 presigned URL로 서명합니다 (`CORE_AI_SYNC.md` 4.3).
- sink 첫 가동 시 커서가 0이라 **과거 누적분 전체가 소급 발행**됩니다
  (데모 기준 약 2,300건). 백엔드와 초기 적재 시점을 맞추세요.

## 주요 환경 변수

전체 목록과 기본값은 [.env.example](.env.example)에 주석과 함께 있습니다.

| 그룹 | 변수 | 설명 |
| --- | --- | --- |
| 추론 | `INFERENCE_PROVIDER` | `mock`(기본) 또는 `http`(실 GPU) |
| 추론 | `EXTERNAL_GPU_BASE_URL` / `EXTERNAL_GPU_API_KEY` | GPU 서비스 주소·키 |
| Re-ID 정책 | `SPECIES_CONFIRMATION_THRESHOLD` | 종 확정 임계 (기본 0.80, 미만은 `REVIEW_REQUIRED`) |
| Re-ID 정책 | `DEFAULT_IDENTITY_MODE` / `SPECIES_IDENTITY_MODES_JSON` | 종별 개체 식별 모드 |
| Re-ID 정책 | `MATCH_SIMILARITY_THRESHOLD` 외 | 개체 매칭 임계 — 보정 전 변경 금지 ([보정 가이드](docs/Re-ID-임계값-보정-가이드.md)) |
| 어휘 | `SPECIES_TAXONOMY_VERSION` | GPU와 반드시 동일 값. 라벨 변경 시 함께 bump |
| 전달 | `DETECTION_SINK_*` / `SPRING_CORRECTIONS_*` / `JAVA_GOLD_*` | 위 "활성화 준비물" 참조 |

## 개발 · 테스트

```bash
# 단위 테스트 + 린트 (로컬 uv 환경)
uv run pytest tests -q
uv run ruff check app tests

# dbt 모델 빌드 + 데이터 테스트 (ClickHouse가 떠 있어야 합니다)
dbt build --project-dir dbt --profiles-dir dbt --target clickhouse
```

로컬에 Python 환경이 없으면 컨테이너로도 돌릴 수 있습니다.

```bash
docker compose exec core-api python -m pytest tests -q   # 이미지에 tests가 없으면 마운트 필요
```

- 테스트는 외부 서비스 없이 돕니다 — HTTP는 mock transport, SQS·ClickHouse는
  fake 객체를 사용합니다.
- dbt 데이터 테스트는 grain 유일성, 값 범위, 이벤트 쌍 모순(중복 시작·고아
  종료), `accepted_values`를 검사합니다. 진행 중 상태는 실패로 보지
  않습니다.

## 데모 데이터

모두 결정론적 UUID를 사용하므로 같은 인자로 재실행해도 중복 적재되지
않습니다.

```bash
# 지리산 카메라 네트워크 야생동물 관측 (기본 45일, 카메라 15대, 약 2,300건)
docker compose exec core-api python -m app.demo_seed
docker compose exec core-api python -m app.telemetry_demo_seed \
  --start-date 2026-07-22 --days 7 --interval-minutes 30
docker compose exec core-api python -m app.robotics_demo_seed \
  --start-date 2026-07-22 --days 7
dbt build --project-dir dbt --profiles-dir dbt --target clickhouse
```

야생동물 데모는 지리산 능선·계곡·숲·탐방로의 고정 카메라 12대와 주행 로봇
2대, 서울 대조 카메라 1대를 흉내 냅니다. 종 구성과 시간대는 서식지·활동
리듬(야행성·주행성·박명성)을 따르고, 반달가슴곰은 KM-번호 개체로
매칭됩니다. 로봇 데모에는 진행 중 임무·미해제 장애 같은 열린 상태가
의도적으로 포함되어 있어, 살아있는 로그를 파이프라인이 수용하는지 매
시드마다 검증됩니다.

## Superset 로컬 BI

```bash
dbt build --project-dir dbt --profiles-dir dbt --target clickhouse
docker compose --env-file superset/.env -f superset/docker-compose.yml up -d --build
```

`superset/.env.example`을 복사해 비밀번호와 `SUPERSET_SECRET_KEY`를 교체한
뒤 `http://localhost:8088`로 접속합니다. 읽기 전용 `superset_ro` 계정과
Gold 데이터셋이 자동 구성되며, Bronze·Silver·Re-ID 원본은 조회할 수
없습니다. 상세는
[Superset 배포·연동 가이드](docs/Superset-배포-연동-가이드.md)를 참고하세요.

## 문서

| 구분 | 문서 |
| --- | --- |
| 수집 계약 | [엣지 수집 이벤트 명세서](docs/엣지-수집-이벤트-명세서.md) · [수신 이벤트 예시](docs/수신-이벤트-예시.json) · [젯슨-라즈베리 내부 통신](docs/젯슨-라즈베리-내부-통신-명세서.md) |
| Spring 연동 | [CORE_AI_SYNC](docs/CORE_AI_SYNC.md) · [구현 노트](docs/Spring-연동-Core-AI-구현-노트.md) · [Java Gold 스냅샷 계약](docs/Java-Gold-스냅샷-연동-계약.md) · [Gold 테이블 명세서](docs/Java-Gold-테이블-명세서.md) |
| 로봇 데이터 | [텔레메트리 파이프라인](docs/로봇-텔레메트리-데이터-파이프라인-명세서.md) · [운영 이벤트](docs/로보틱스-운영-이벤트-데이터-명세서.md) |
| 추론·Re-ID | [시스템 명세서](docs/Core-AI-시스템-명세서.md) · [임베딩 모델 벤치마크](docs/임베딩-모델-벤치마크.md) · [Re-ID 임계값 보정](docs/Re-ID-임계값-보정-가이드.md) · [생물학적 속성 추론](docs/생물학적-속성-추론-명세서.md) |
| 아키텍처·운영 | [배포 경계와 운영](docs/배포-경계와-운영.md) · [운영 DB·BI 아키텍처 결정](docs/운영-DB-BI-아키텍처-결정.md) · [BI 데이터 흐름 설계서](docs/BI-데이터-흐름-설계서.md) · [Airflow 실행·운영 가이드](docs/Airflow-로컬-실행-운영-가이드.md) |
