# 야생동물 Core AI v0 시스템 명세서

> 문서 버전: v0.2
>
> 기준 구현: ClickHouse-only Core AI v0
>
> 작성일: 2026-07-27
> 대상: Jetson/수집 백엔드, Core AI, GPU 추론 서버, Java 대시보드 개발자

## 1. 목적과 범위

이 시스템은 엣지 카메라가 검출·추적한 야생동물 관측 이벤트를 받아 다음 두 판단을 수행한다.

1. **종 분류(Species Classification)**: 관측된 동물이 설정된 후보 종 중 무엇인지 판단한다.
2. **전역 개체 식별(Global Re-identification)**: 다른 시간·다른 `track_id`로 들어온 관측도 같은 실제 동물인지 판단하고, 영구 `animal_id`를 반환한다.

Jetson은 객체 검출, 화면 안의 로컬 추적, crop과 대표 이미지 선택까지만 담당한다. `track_id`는 카메라 화면 안에서만 유효한 임시 ID다. Core AI의 `animal_id`가 화면 이탈·재진입 이후에도 유지되는 전역 ID다.

### 1.1 포함 범위

- FastAPI 기반 관측 이벤트 수집 API
- S3 대표 이미지 참조와 presigned URL 발급
- ClickHouse append-only 작업 이벤트와 실행 snapshot
- 외부 GPU 서버의 BioCLIP 2.5 종 분류, MegaDescriptor-L-384 Re-ID 임베딩 추출
- ClickHouse Bronze/Silver/Gold 분석 로그와 Re-ID 임베딩 갤러리
- dbt/Airflow 배치 ELT
- Java 백엔드가 조회할 관측 결과 API

### 1.2 포함하지 않는 범위

- Jetson의 YOLO 모델, ByteTrack 등의 검출·추적 구현
- 원본 이미지의 영구 저장(이미지는 S3가 소유)
- 사람이 최종 라벨을 수정하는 운영 UI
- WildFusion 특징점 재검증, BioCLIP 속성 분류, ClickHouse HNSW ANN의 온라인 적용

마지막 항목들은 후속 고도화 후보이며, v0의 기본 결과에는 포함하지 않는다.

## 2. 핵심 용어

| 용어                            | 정의                                                                                |
| ------------------------------- | ----------------------------------------------------------------------------------- |
| 관측 이벤트 (observation event) | 하나의 Jetson 로컬 track이 종료되었을 때 전송하는 완료 단위 로그                    |
| `event_id`                    | 관측 이벤트의 멱등성 키. 호출자가 제공하거나 Core AI가 결정적으로 생성하는 UUID     |
| `track_id`                    | 단일 디바이스/화면 내 추적 ID. 전역 개체 ID가 아님                                  |
| `encounter_id`                | 한 디바이스에서 시간으로 이어진 하나의 출현. Edge tracker가 자른 여러 track을 다시 묶는 단위이며 종·개체 판단의 기준 |
| `animal_id`                   | Core AI가 관리하는 개체 ID. `encounter_id`에서 파생한다. 예:`WATER_DEER_300000000000`   |
| 대표 이미지                     | Jetson이 선택한 crop 이미지. 이벤트당 1~5장이 현재 입력 계약                        |
| Bronze                          | 수신 시점의 원본 이벤트 로그를 변경 없이 보관하는 ClickHouse 계층                   |
| Silver                          | 정규화된 관측 필드와 Core AI의 분석 결과를 저장하는 계층                            |
| Gold                            | 일별 종·Re-ID 지표 등 대시보드용 집계 계층                                         |
| Re-ID gallery                   | 기존`animal_id`별 Re-ID 임베딩을 저장하고 후보 검색에 사용하는 ClickHouse 데이터. `embedding_model`로 파티션되어 모델이 섞이지 않는다 |

## 3. 책임 분리

| 구성요소         | 책임                                                                                   | 하지 않는 일                          |
| ---------------- | -------------------------------------------------------------------------------------- | ------------------------------------- |
| Jetson Edge      | YOLO 검출, 로컬`track_id`, crop, 대표 이미지 품질 선택, S3 업로드                    | 종 최종 판정, 전역`animal_id` 할당  |
| Python FastAPI   | 입력 검증, Bronze 기록, ClickHouse 작업 이벤트 생성, 조회 API 제공                     | GPU 모델 실행, Re-ID 정책 결정        |
| Core Worker      | GPU 호출, 여러 이미지 결과 집계, 후보 검색,`MATCHED`/`NEW`/`UNCERTAIN` 정책 적용 | GPU 모델 보유, 이미지 영구 저장       |
| GPU Inference VM | BioCLIP 2.5 종 확률 및 Re-ID 임베딩 반환                                              | DB 접근,`animal_id` 생성, 정책 판단 |
| ClickHouse       | 원본, 작업 상태 이력, 실행 snapshot, Re-ID 갤러리, Silver/Gold                          | 사용자 계정·권한 CRUD                 |
| Airflow + dbt    | 온라인 경로와 분리된 정기 ELT·정합성 점검                                             | 실시간 추론 대기                      |
| Java + MySQL     | 로그인·계정·팀·장치, 정정·검토, 웹용 운영·Gold 요약 projection                         | AI 원본 로그·벡터·전체 DW 저장        |
| Superset         | ClickHouse Gold 읽기 전용 BI                                                           | 업무 원본 수정                        |

## 4. 전체 데이터 흐름

```mermaid
flowchart TD
    A[Jetson Edge Device] -->|YOLO detect / local track_id / crop| B[S3 대표 이미지]
    A -->|관측 이벤트 + S3 key| C[Core API / FastAPI]

    C -->|원문 payload append| D[ClickHouse Bronze<br/>bronze_observation_events]
    C -->|PENDING append| E[ClickHouse Job Events<br/>core_ai_analysis_job_events]

    E -->|PENDING 또는 RETRY 작업 claim| F[Core Worker]
    F -->|S3 presigned HTTPS URL| G[외부 GPU Inference VM]
    G -->|BioCLIP 2.5: 종 Top-3| F
    G -->|MegaDescriptor-L-384: 1,536-d L2 vector| F

    F -->|동일 종 + 모델 버전 범위 검색| H[ClickHouse Re-ID Gallery]
    H -->|Top-K 후보·유사도| F
    F -->|불변 실행 결과| S[ClickHouse Run Snapshots]
    F -->|분석 결과 append| I[ClickHouse Silver<br/>silver_analysis_results]

    D --> J[dbt Silver<br/>silver_observations]
    I --> K[dbt Gold<br/>gold_daily_species_metrics]
    L[Airflow hourly] --> J
    L --> K

    D -->|GET /v1/observations/:event_id| M[Java Backend]
    S --> M
    C -->|OBSERVATION_RECEIVED, 계획| Q[SQS Integration Events<br/>후속 구현]
    F -->|ANALYSIS_COMPLETED / FAILED| Q
    Q --> M
    K --> N[Superset BI]
    K -->|Airflow versioned snapshot POST| M
    M --> O[(Java MySQL<br/>Gold Projection)]
```

집계는 SQS를 타지 않는다. Airflow가 dbt 검증 성공 후 Java 내부 API로
versioned snapshot을 전달하고, Java는 MySQL의 `ACTIVE` projection을 조회한다.

### 4.1 온라인 처리 순서

1. Jetson이 대표 crop을 S3에 업로드하고, 해당 `s3_key`를 포함한 이벤트를 `POST /v1/observations`로 전송한다.
2. FastAPI는 스키마와 시간대 정보를 검증하고, 이벤트 원문을 ClickHouse Bronze에 append한다.
3. 같은 `event_id`의 최초 수신이면 `PENDING` 작업 이벤트를 append한다.
4. 단일 Worker가 최신 상태가 `PENDING`/`RETRY`인 작업을 골라 `PROCESSING` 이벤트를 append한다.
5. Worker가 각 `s3_key`의 짧은 수명 presigned URL을 만들고 GPU 서버에 전송한다.
6. GPU 서버는 이미지별 BioCLIP 2.5 종 Top-3와 정규화된 Re-ID 임베딩을 반환한다.
7. Worker는 품질 점수로 여러 이미지의 종 결과와 임베딩을 집계한다.
8. 종이 확정되면 같은 `species`, 같은 `reid_model_version` 범위에서 ClickHouse Re-ID gallery Top-K를 검색한다.
9. 정책에 따라 `MATCHED`, `NEW`, `UNCERTAIN`을 결정한다. `NEW`/`MATCHED`일 때만 새 gallery 임베딩을 append한다.
10. Worker는 실행별 `analysis_run_id`와 불변 결과 snapshot을 먼저 ClickHouse에 append하고, 그 뒤 분석 Silver를 append한다.
11. Silver append가 실패하면 Airflow가 snapshot의 `analysis_run_id`를 기준으로 누락 행만 replay한다.
12. Java 백엔드는 `GET /v1/observations/{event_id}`로 현재 결과를 조회한다.

## 5. 외부 입력 로그 명세

### 5.1 전송 규칙

- 엔드포인트: `POST /v1/observations`
- Content-Type: `application/json`
- 대표 이미지는 **1~5장**이다.
- 모든 시각은 ISO 8601 시간대 오프셋을 반드시 포함한다. 예: `+09:00`.
- 이미지 바이트는 전송하지 않는다. S3 객체 키(`s3_key`)만 전송한다.
- 재시도 시에는 같은 `event_id`를 재사용하는 것을 권장한다.
- `event_id`가 없으면 `device_id:track_id:first_seen_at`에서 UUID v5를 결정적으로 생성한다.

### 5.2 요청 예시

```json
{
  "schema_version": 1,
  "event_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "device_id": "DEVICE_01",
  "track_id": 7,
  "species_candidate": "asiatic_black_bear",
  "species_confidence": 0.91,
  "edge_taxonomy_version": "jetson-yolo-v1",
  "first_seen_at": "2026-07-20T14:32:10.235+09:00",
  "last_seen_at": "2026-07-20T14:32:15.402+09:00",
  "duration_ms": 5167,
  "frame_count": 138,
  "valid_frame_count": 121,
  "gps": {
    "latitude": 35.3221,
    "longitude": 127.7302
  },
  "environment": {
    "temperature_c": 27.4,
    "humidity_percent": 63.8
  },
  "representative_images": [
    {
      "s3_key": "observations/device_id=DEVICE_01/date=2026-07-20/d8ecb4ec-7c86-4fbd-b33e-916e44d445e1/01.jpg",
      "file_name": "DEVICE01_TRACK0007_20260720T143210_01.jpg",
      "captured_at": "2026-07-20T14:32:10.735+09:00",
      "detection_confidence": 0.94,
      "quality_score": 0.91,
      "bbox": {"x_min": 0.412, "y_min": 0.335, "x_max": 0.681, "y_max": 0.792},
      "frame_width_px": 1920,
      "frame_height_px": 1080
    },
    {
      "s3_key": "observations/device_id=DEVICE_01/date=2026-07-20/d8ecb4ec-7c86-4fbd-b33e-916e44d445e1/02.jpg",
      "file_name": "DEVICE01_TRACK0007_20260720T143212_02.jpg",
      "captured_at": "2026-07-20T14:32:12.201+09:00",
      "detection_confidence": 0.92,
      "quality_score": 0.88,
      "bbox": {"x_min": 0.388, "y_min": 0.352, "x_max": 0.664, "y_max": 0.815},
      "frame_width_px": 1920,
      "frame_height_px": 1080
    }
  ],
  "processing_status": "READY_FOR_CORE_AI"
}
```

### 5.3 필드 정의

| 필드                                 | 형식/제약                    | 설명                                          |
| ------------------------------------ | ---------------------------- | --------------------------------------------- |
| `schema_version`                   | integer, 기본값`1`         | 이벤트 계약 버전                              |
| `event_id`                         | UUID, 선택                   | 호출자 멱등성 키. 미입력 시 서버 생성         |
| `device_id`                        | string, 1~128자              | 카메라/Jetson 식별자                          |
| `track_id`                         | integer, 0 이상              | Jetson 로컬 추적 ID                           |
| `species_candidate`                | string, 선택                 | 종 분류 펌웨어 전용 힌트. 이진 탐지 펌웨어는 생략. Core AI 최종 종이 아님 |
| `species_confidence`               | float, 0~1, 선택             | 엣지 힌트의 신뢰도                            |
| `edge_taxonomy_version`            | string, 선택                 | Jetson 종 코드가 따르는 taxonomy 릴리스       |
| `first_seen_at` / `last_seen_at` | timezone-aware datetime      | 로컬 track의 시작·종료 시각                  |
| `duration_ms`                      | integer, 0 이상              | track 지속 시간                               |
| `frame_count`                      | integer, 0 이상              | 전체 프레임 수                                |
| `valid_frame_count`                | integer,`frame_count` 이하 | 유효 검출 프레임 수                           |
| `gps`                              | object, 필수                 | WGS84 위도·경도. 고정 카메라는 설치 좌표, 로봇은 마지막 유효 fix |
| `environment`                      | object, 필수                 | 장치 주변 센서. `temperature_c` -50~100, `humidity_percent` 0~100. 센서 고장 시 내부 값만 `null` |
| `representative_images`            | 배열, 1~5개                  | Core AI가 처리할 S3 crop 목록                 |
| `representative_images[].s3_key`   | string                       | S3 객체 키. 필수                              |
| `file_name`                        | string, 선택                 | 표시/추적용 이름. 객체 주소로 사용하지 않음   |
| `captured_at`                      | timezone-aware datetime      | 해당 crop 촬영 시각                           |
| `detection_confidence`             | float, 0~1                   | 엣지 검출 신뢰도                              |
| `quality_score`                    | float, 0~1                   | 엣지 대표 이미지 품질 점수                    |
| `bbox`                             | object, 권장                 | 원본 프레임 정규화 [0,1] 검출 box (`x_min`<`x_max`, `y_min`<`y_max`) |
| `frame_width_px` / `frame_height_px` | integer ≥ 1, 권장         | 원본 프레임 해상도. bbox 픽셀 복원용          |
| `processing_status`                | 고정값`READY_FOR_CORE_AI`  | Core AI에 넘길 수 있는 완료 이벤트임을 표시   |

### 5.4 수집 API 응답

수집 성공은 추론 완료가 아니라 **내구성 있게 접수되었음**을 뜻한다. HTTP 상태는 `202 Accepted`다.

```json
{
  "event_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "analysis_status": "RECEIVED",
  "duplicate": false
}
```

같은 이벤트를 다시 보낸 경우 기존 ClickHouse 작업 상태를 반환하며
`duplicate`는 `true`다. v0 API는 최초로 확인한 `event_id`만 Bronze에
기록한다. 다중 API 인스턴스에서 check-then-insert 경합을 완전히 막으려면
향후 broker 또는 별도 멱등성 저장소가 필요하다.

| HTTP    | 의미                                            | 호출자 행동                          |
| ------- | ----------------------------------------------- | ------------------------------------ |
| `202` | 접수 성공                                       | 반환된`event_id` 저장 후 결과 조회 |
| `422` | 형식/제약 위반                                  | 이벤트를 수정하여 재전송             |
| `503` | Bronze 또는 작업 이벤트에 내구성 있게 접수하지 못함 | **같은`event_id`**로 재시도        |

## 6. GPU 추론

GPU 서비스는 상태를 갖지 않는 별도 Docker Compose 배포다. GPU 서비스는 ClickHouse·S3 에 접근하지 않고, Core Worker가 만든 presigned HTTPS URL만 다운로드한다.

### 6.1 요청

엔드포인트: `POST /v1/infer/observation`. 인증: `Authorization: Bearer <GPU_API_KEY>` (키가 설정된 경우)

```json
{
  "event_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "species_hint": "asiatic_black_bear",
  "tasks": ["species_classification", "reid_embedding"],
  "images": [
    {
      "image_id": "0",
      "s3_url": "https://bucket.s3.amazonaws.com/...short-lived-presigned-url...",
      "quality_score": 0.91,
      "captured_at": "2026-07-20T14:32:10.735+09:00"
    }
  ]
}
```

| 필드            | 제약                                                                      |
| --------------- | ------------------------------------------------------------------------- |
| `tasks`       | `species_classification`, `reid_embedding`을 각각 한 번씩 반드시 포함 |
| `images`      | 계약상 1~20개, 현재 GPU 런타임 기본 최대 처리 수는 5개                    |
| `s3_url`      | HTTPS URL. 운영에서는 허용 호스트 접미사`amazonaws.com` 검증            |
| `captured_at` | 시간대 오프셋 필수                                                        |
| 다운로드        | 기본 최대 12 MiB, 40 MP, 20초. 운영 환경 변수로 조정 가능                 |

### 6.2 응답

```json
{
  "species_model_version": "imageomics/bioclip-2.5-vith14",
  "reid_model_version": "BVRA/MegaDescriptor-L-384",
  "species_taxonomy_version": "wildlife-core-v1",
  "images": [
    {
      "image_id": "0",
      "quality_score": 0.91,
      "predictions": [
        {"species": "asiatic_black_bear", "confidence": 0.95},
        {"species": "wild_boar", "confidence": 0.02},
        {"species": "water_deer", "confidence": 0.01}
      ],
      "embedding": [0.0142, -0.0201],
      "reid_embedding": {
        "model": "BVRA/MegaDescriptor-L-384",
        "dimension": 2152,
        "preprocess_version": "raw-rgb-v1",
        "vector": [0.0142, -0.0201]
      },
      "bioclip_embedding": {
        "model": "imageomics/bioclip-2.5-vith14",
        "dimension": 1024,
        "preprocess_version": "raw-rgb-v1",
        "vector": [0.0311, -0.0088]
      }
    }
  ]
}
```

- `species_taxonomy_version`은 후보 목록의 릴리스 식별자다. Core AI와 GPU 설정이 다르면 HTTP 추론은 실패하며 결과를 저장하지 않는다.
- `predictions`는 현재 설정된 후보 taxonomy에서의 BioCLIP 2.5 Top-3다.
- API에는 전체 벡터를 전송한다. 예시에서는 길이를 줄여 표시했다.
- `embedding`은 최초 계약의 필드이며 구 클라이언트 호환용으로 유지한다. 신규 코드는 `reid_embedding`을 읽는다.
- 각 임베딩은 `model`, `dimension`, `preprocess_version`을 함께 싣는다. 모델·차원·전처리가 다른 벡터는 서로 비교할 수 없으므로, 이 세 값이 없으면 저장된 벡터를 나중에 해석할 수 없다.
- `reid_embedding`은 **L2-normalized `Float32`** Re-ID 벡터여야 한다. 차원은 백엔드에 딸린 값이라(MegaDescriptor-L-384 1,536 · MiewID 2,152) Core AI가 고정하지 않고, **벡터가 자기 `dimension` 선언과 길이가 다르면** 실패 처리한다. 한 관측의 모든 프레임이 model·dimension·preprocess에 합의해야 한다는 조건도 함께 건다.
- `bioclip_embedding`은 1,024차원이며 **개체 판단에 사용하지 않는다.** 저장만 하여 나중의 재채점에 쓴다.
- GPU 서버는 `animal_id`를 만들거나 `MATCHED`/`NEW`를 판단하지 않는다.

### 6.3 모델과 후보 taxonomy

| 역할      | 모델      | 현재 기본값                       | 출력                            |
| --------- | --------- | --------------------------------- | ------------------------------- |
| 종 분류   | BioCLIP 2.5 Huge | `hf-hub:imageomics/bioclip-2.5-vith14` | 설정된 종 후보의 zero-shot 확률, 1,024차원 이미지 임베딩 |
| 개체 특징 | MegaDescriptor | `BVRA/MegaDescriptor-L-384` | 1,536차원 L2 정규화 벡터 |
| 개체 특징 (대체) | MiewID | `conservationxlabs/miewid-msv3` | 2,152차원 L2 정규화 벡터. `REID_BACKEND=miewid` |

역할을 나눈 근거는 [임베딩 모델 벤치마크](임베딩-모델-벤치마크.md)에 있다. 요약하면 BioCLIP은 종 분류에 강하지만 개체 분리에는 쓸 수 없고(개 검증 세트 AUC 0.40), Re-ID 전용 모델은 검증 세트에서 개체를 분리했다. 그중 MegaDescriptor-L-384가 삵 crop 세트에서 MiewID msv3를 앞서 기본값이 됐다(오매칭 0 기준 포지티브 98% 대 73%).

현재 기본 종 후보는 아래와 같다. 이 목록 밖의 종을 정확하게 식별하려면 GPU 서버의 `BIOCLIP_SPECIES_LABELS_JSON`을 함께 변경해야 한다.

```text
dog, asiatic_black_bear, wild_boar, water_deer, roe_deer,
raccoon_dog, leopard_cat, badger, yellow_throated_marten
```

## 7. Core AI 판단 정책

### 7.0 track, encounter, animal_id

Edge tracker는 한 마리를 여러 track으로 자른다. 따라서 track은 종도 개체도 판단할 단위가 아니다. 판단 단위는 **encounter**, 즉 한 카메라에서 이어진 하나의 출현이다.

```text
track_id      Edge/YOLO가 부여한 로컬 번호. 한 개체가 여러 개를 가질 수 있다.
encounter_id  같은 디바이스에서 시간으로 이어진 하나의 출현
animal_id     Core AI의 개체 ID. encounter 단위로 부여한다.
```

`animal_id`는 `event_id`가 아니라 **`encounter_id`에서 파생한다.** 그래서 한 encounter의 여러 track이 병합 없이 같은 ID를 공유한다.

#### encounter 배정 규칙

시간만으로 판단하며 임베딩을 쓰지 않는다. 따라서 어떤 모델을 쓰든 동작이 같다.

| 조건 | 판정 | 근거 |
| --- | --- | --- |
| 시간이 **겹침** | 반드시 다른 encounter | 한 마리가 동시에 두 곳에 있을 수 없다. 카메라에 3마리가 있으면 동시에 3개 track이 들어온다. |
| 순차적이고 `ENCOUNTER_MAX_GAP_SECONDS` 이내이며 후보가 **하나** | 같은 encounter | 명확한 연속이다. |
| 순차적이지만 후보가 **둘 이상** | bbox로 판별. 불가하면 새 encounter | 여러 마리가 있었으므로 시간만으로는 결정할 수 없다. |

모호할 때 **분리**를 택하는 이유는 되돌릴 수 있기 때문이다. 나중에 근거가 생기면 병합 큐로 합칠 수 있지만, 잘못 합친 개체는 "원래 서로 달랐다"는 사실 자체를 잃는다.

encounter 배정은 멱등하다. 재시도한 이벤트는 이미 배정된 encounter를 그대로 유지한다.

#### bbox 기반 후보 판별

시간이 고갈된 지점에서 검출 box가 결정한다. 동물은 순간이동하지 않으므로, 사라진 자리 근처에서 다시 나타난 track이 그 연속이다.

- 각 track의 **entry**(가장 이른 대표 이미지 box 중심)와 **exit**(가장 늦은 것)를 저장한다.
- 후보 encounter의 exit 위치와 새 track의 entry 위치 사이 거리를 프레임 정규화 좌표에서 잰다.
- 1위가 2위보다 `ENCOUNTER_BBOX_MIN_MARGIN`(기본 `0.10`, 프레임의 10%) 이상 가까울 때만 채택한다. 두 마리가 붙어 있으면 거리가 비슷해지고, 그때 찍는 것이 바로 피해야 할 오류다.
- 후보 중 하나라도 box가 없으면 판별하지 않는다. 진짜 연속이 box 없는 쪽일 수 있어, 남은 것 중 가장 가까운 것을 고르면 거짓 승자가 된다.

box는 crop이 아니라 **원본 프레임 기준 정규화 좌표**이므로 같은 카메라의 track끼리 직접 비교된다. 상세는 [엣지 수집 이벤트 명세서](엣지-수집-이벤트-명세서.md) 3.4를 따른다.

#### 남은 한계

**entry/exit는 근사값이다.** 대표 이미지는 전체 프레임 중 최대 5장만 오므로, 마지막 대표 이미지가 `last_seen_at`보다 앞설 수 있다. 두 개체를 가르는 데는 충분하지만 운동 모델로 쓸 정밀도는 아니다. 더 정확히 하려면 Edge가 track 종료 시점의 좌표를 별도 필드로 보내야 한다.

**무리 이동과 교차는 여전히 어렵다.** 여러 마리가 붙어 이동하면 거리 차이가 margin 미만이 되어 분리된다. 이 경우 남은 수단은 임베딩 기반 후보 상대 비교인데, 절대 임계값이 아니라 "둘 중 누가 더 닮았는가"를 묻는 방식이라 보정 없이도 쓸 수 있다. 미구현이다.

**단일 후보는 거리를 검사하지 않는다.** 후보가 하나면 아무리 멀어도 이어붙인다. 거리로 거르려면 종·지형별 최대 이동 속도 모델이 필요한데 근거가 없어 넣지 않았다.

### 7.1 encounter 단위 종 집계

종은 track 하나가 아니라 encounter 전체로 결정한다. 한 track이 확신을 갖고 틀릴 수 있기 때문이다. 실측 사례로 BioCLIP 2.5는 고라니 한 track을 `wild_boar` 0.937로 분류했고, 같은 개체의 다른 7장은 `water_deer` 0.99대였다.

**1단계, track 내부.** 이미지 `i`의 품질을 `q_i`, 종 `s`의 확률을 `p_i(s)`라 하면

```text
score(s)      = Σ max(q_i, 0.01) × p_i(s)
confidence(s) = score(s) / Σ max(q_i, 0.01)
```

**2단계, encounter 전체.** 각 이벤트의 투표를 품질과 프레임 수로 가중해 합산한다.

```text
weight(e)     = max(quality(e), 0.01) × max(frame_count(e), 1)
confidence(s) = Σ weight(e) × confidence_e(s) / Σ weight(e)
```

`SPECIES_CONFIRMATION_THRESHOLD`(기본 `0.80`) 이상이면 `CONFIRMED`다. track 자체의 판정은 `track_species`로 따로 남기므로, encounter 집계가 언제 단일 track을 뒤집었는지 감사할 수 있다.

#### 절대 품질 하한

품질 가중치는 `Σ weight`로 나뉘므로 **상대값**이다. 프레임끼리 비교할 때만 작동하고 전부 흐리면 방어력이 없다. 위의 흐린 고라니 프레임 하나만 들어오면 `0.937 × 0.05 ÷ 0.05 = 0.937`이 되어 `CONFIRMED wild_boar`로 기록된다.

모델 confidence로는 이를 탐지할 수 없다. 흐린 입력에도 확신을 갖고 틀리기 때문이다. 그래서 가중 투표 **이전에** `MIN_SPECIES_QUALITY`(기본 `0.30`)로 절대 하한을 검사한다.

```text
max(q_i) < MIN_SPECIES_QUALITY
  -> species = unknown_animal, status = UNCERTAIN, reason = LOW_IMAGE_QUALITY
```

종을 `unknown_animal`로 바꾸는 이유는 Gold의 종 집계가 `species_status`를 보지 않고 `species`로 group by 하기 때문이다. 잘못된 라벨을 그대로 흘리면 통계가 오염된다. 기본값 `0.30`은 종 식별이 개체 식별보다 쉬우므로 `MIN_EMBEDDING_QUALITY`보다 낮게 두었으나, **라벨된 흐린 프레임으로 보정이 필요하다.**

종이 확정되지 않으면 Re-ID를 실행하지 않는다.

```text
analysis_status = REVIEW_REQUIRED
identity_status = NOT_PROCESSED
failure_reason  = AMBIGUOUS_SPECIES_VOTE | LOW_IMAGE_QUALITY
```

두 사유를 나눈 이유는 운영 대응이 정반대이기 때문이다. 전자는 사람이 검토하면 해결되고, 후자는 재촬영 외에 방법이 없다.

### 7.2 프레임별 임베딩 보관

관측의 프레임을 평균 벡터 하나로 접지 않는다. 여러 각도에서 찍힌 동물의 평균은 어느 각도와도 닮지 않으며, gallery 쪽은 원래 프레임별로 비교하므로 query 쪽만 정보를 잃고 있었다.

1. `quality_score >= MIN_EMBEDDING_QUALITY`(기본 `0.60`)인 이미지만 쓴다.
2. 각 프레임의 벡터를 **개별 행으로** 저장한다. `frame_index`로 구분한다.
3. 모델·차원·전처리가 프레임 간에 다르면 거절한다. 섞이면 같은 `animal_id` 아래 비교 불가능한 벡터가 들어간다.
4. 사용 이미지의 품질 평균을 `embedding_quality`로 기록한다.

조건을 만족하는 이미지가 없으면 `InsufficientImageQuality`로 구분한다. 이는 모델 장애가 아니라 관측의 성질이므로 **재시도하지 않는다.** 같은 이미지를 다시 내려받아도 결과가 같고, 이미 계산된 종 결과를 버릴 이유가 없다.

### 7.3 후보 검색과 유사도

검색 범위는 종, 임베딩 모델, 전처리 버전이 모두 같은 gallery로 한정한다.

```sql
WHERE species = :species
  AND embedding_model = :embedding_model
  AND preprocess_version = :preprocess_version
```

저장·질의 벡터가 모두 L2 정규화되어 있으므로 쌍별 유사도는 다음과 같다.

```text
pair_similarity = 1 - L2Distance(stored, query)^2 / 2
```

개체 점수는 모든 (query 프레임 × gallery 프레임) 쌍 중 **상위 `REID_TOP_K_FRAMES`개의 평균**이다.

```text
similarity = mean(top_k(all pair_similarity for that animal_id))
```

`max()`만 쓰면 운 좋은 한 프레임이 결정하고, 전체 평균을 쓰면 실제로 대응하지 않는 각도가 점수를 끌어내린다. 늑대 검증 세트에서 상위 3개 평균이 두 방식보다 나았고, 서로 독립적인 세 모델에서 같은 방향이 나왔다. 상세는 [임베딩 모델 벤치마크](임베딩-모델-벤치마크.md)에 있다.

### 7.4 종별 운영 모드

**어떤 종도 기본적으로 자동 병합하지 않는다.** 검증된 임계값을 가진 종이 아직 없기 때문이다. 서로 다른 개체의 음성 쌍 없이는 오매칭률을 계산할 수 없고, 그러면 임계값은 추측이 된다.

`DEFAULT_IDENTITY_MODE`와 `SPECIES_IDENTITY_MODES_JSON`으로 종별 허용 범위를 정한다.

| 모드 | gallery 검색 | 자동 병합 | 용도 |
| --- | --- | --- | --- |
| `ENCOUNTER_ONLY` | 안 함 | 안 함 | 개체 표지가 약한 종. encounter가 곧 개체다. |
| `SHADOW` (기본) | 함 | **안 함** | 점수만 기록해 보정 데이터를 모은다. |
| `REVIEW_ONLY` | 함 | 안 함, 검토 큐에 넣음 | 사람이 확인한다. |
| `AUTO_REID` | 함 | 함 | 보정이 끝난 종만. |

`SHADOW`와 `REVIEW_ONLY`에서는 encounter가 자기 `animal_id`를 갖고, 기존 gallery와의 점수는 `reid_shadow_scores`에 기록되지만 병합에 쓰이지 않는다.

```text
identity_status = ENCOUNTER_LINKED
analysis_status = COMPLETED
```

`reid_shadow_scores`에는 후보별 유사도와 **"임계값 정책이라면 내렸을 판단"**(`would_be_decision`)을 남긴다. 실제 트래픽으로 임계값을 보정한 뒤에야 해당 종을 `AUTO_REID`로 올린다.

#### AUTO_REID 임계값

`AUTO_REID`일 때만 적용된다. 기본값은 시연용 시작값이며 배포 전 보정이 필요하다.

| 환경 변수                      |   기본값 | 의미                                         |
| ------------------------------ | -------: | -------------------------------------------- |
| `MATCH_SIMILARITY_THRESHOLD` | `0.85` | 이 값 이상인 1위 후보만 자동 MATCH 후보      |
| `NEW_SIMILARITY_THRESHOLD`   | `0.65` | 이 값 미만이면 기존 개체와 다르다고 보고 NEW |
| `MIN_CANDIDATE_MARGIN`       | `0.10` | 1위와 2위 후보의 최소 유사도 차이            |

```text
gallery가 비어 있음                         -> NEW
1위 similarity >= match_threshold
  그리고 (1위 - 2위) >= min_margin          -> MATCHED
1위 similarity < new_threshold              -> NEW
그 외                                      -> UNCERTAIN
```

| `identity_status` | `animal_id` | gallery 쓰기 | 의미 |
| --- | --- | --- | --- |
| `ENCOUNTER_LINKED` | encounter ID | `NEW` 원천으로 append | 같은 encounter의 track을 하나로 묶었다. 전역 병합은 하지 않았다. |
| `MATCHED` | 기존 ID | `MATCHED` 원천으로 append | `AUTO_REID`에서 기존 개체와 동일하다고 자동 판단 |
| `NEW` | 새 ID | identity와 첫 임베딩을 `NEW` 원천으로 append | `AUTO_REID`에서 새 개체로 판단 |
| `UNCERTAIN` | `null` | 쓰지 않음 | 자동 판정을 보류하고 후보만 기록 |
| `NOT_PROCESSED` | `null` | 쓰지 않음 | 종이 불확실하여 Re-ID 미수행 |

`animal_id`는 `encounter_id`에서 결정적으로 생성한다. 종 코드가 `WATER_DEER`이면 `WATER_DEER_<encounter_id 앞 12자리 대문자>` 형식이다. 종 코드는 `app/reid.py`의 `SPECIES_CODES`가 정본이며 BioCLIP 라벨 전 종에 대해 서로 다른 값을 갖는다 — 접두사는 사람이 ID를 읽기 위한 것이고 유일성은 뒤의 해시가 보장한다. 따라서 같은 encounter의 여러 track이 같은 ID를 얻고, 재시도해도 같은 ID가 나온다. 신규 identity의 gallery 상태는 우선 `PROVISIONAL`이다.

**이 `animal_id`가 그대로 백엔드로 나가지는 않는다.** encounter에서 파생된 값은 개체가 아니라 방문을 뜻하므로, 탐지 이벤트에는 `identity_status`가 `MATCHED`/`NEW`인 경우에만 `animalId`로 실린다 (`CORE_AI_SYNC.md` 4.2). 방문 자체는 `encounterId`로 항상 전달된다.

#### shadow 임베딩

결정에 쓰지 않은 모델의 벡터도 `source='SHADOW'`로 함께 저장한다. BioCLIP 임베딩은 종 분류와 같은 forward pass에서 나오므로 추가 GPU 비용이 없다. 저장해두면 **재추론 없이** 다른 모델이나 모델 조합으로 과거 관측을 재채점할 수 있다. shadow 쓰기 실패는 이미 확정된 분석 결과를 버리지 않도록 로그만 남기고 넘어간다.

v0는 Core Worker를 하나만 실행해 후보 검색과 NEW 생성을 직렬화한다. 여러
Worker를 동시에 실행하면 같은 신규 개체에 중복 ID가 생길 수 있으므로
수평 확장 전 keyed broker/consumer group이 필요하다. 이미 생긴 중복 또는
사람 검토 결과는 `reid_identity_merge_queue`와
`reid_identity_merge_events`의 계보로 처리한다. 후보 검색은 merge event의
canonical `animal_id`로 결과를 접는다.

## 8. ClickHouse 메달리온 아키텍처

```mermaid
flowchart LR
    A[FastAPI 수신 원문] --> B[Bronze<br/>bronze_observation_events]
    B --> C[dbt Silver<br/>silver_observations]

    D[Worker 최종 분석] --> E[Silver 로그<br/>silver_analysis_results]
    E --> F[dbt Gold<br/>gold_daily_species_metrics]
    C --> F

    G[Re-ID 임베딩] --> H[Re-ID Gallery<br/>reid_identities<br/>reid_embeddings]
    H --> D
    I[encounter 배정<br/>core_ai_observation_encounters] --> D
    D --> J[shadow 점수<br/>reid_shadow_scores]
```

| 계층            | 객체                                              | 기록 주체   | 보존 목적                             | 갱신 방식   |
| --------------- | ------------------------------------------------- | ----------- | ------------------------------------- | ----------- |
| Bronze          | `bronze_observation_events`                     | FastAPI     | 원본 수신 이벤트, 재처리·감사        | append-only |
| Silver          | `silver_observations`                           | dbt         | Bronze JSON에서 뽑은 정규화 관측 필드 | dbt 모델    |
| Silver          | `silver_analysis_results`                       | Core Worker | 실행 ID·모델/taxonomy 버전을 포함한 최종 판단 이력 | append-only |
| Gold            | `gold_daily_species_metrics`, `gold_daily_species_regions` | dbt | 실제 관측일·GPS 격자 기반 대시보드 집계 | table |
| Serving/Gallery | `reid_identities`, `reid_embeddings`, merge queue/events | Core Worker / 운영자 | 전역 개체 정의, 벡터 검색, 병합 계보 | append-only |
| Serving         | `core_ai_observation_encounters`                 | Core Worker | track을 출현 단위로 묶은 결과와 종 투표 | append-only |
| Calibration     | `reid_shadow_scores`                            | Core Worker | 자동 병합 없이 모은 유사도. 임계값 보정 근거 | append-only |

Bronze와 분석 Silver은 수정하지 않는 로그다. 같은 이벤트가 재처리될 경우
분석 Silver에 여러 행이 있을 수 있으며, 재처리 이력을 의도적으로 보존한다.
Core 조회 API는 Bronze metadata와 최신 run snapshot을 결합해 현재 값을
반환한다.

## 9. ClickHouse ERD

ClickHouse는 foreign key를 강제하지 않는 분석 DB다. 아래 선은 물리 FK가 아니라 `event_id`·`animal_id` 기반의 **논리적 관계**다.

```mermaid
erDiagram
    BRONZE_OBSERVATION_EVENTS {
        UUID event_id PK
        DateTime64 received_at
        String device_id
        Int64 track_id
        LowCardinalityString processing_status
        ArrayString s3_keys
        String payload
    }

    CORE_AI_ANALYSIS_JOB_EVENTS {
        UUID event_id
        LowCardinalityString status
        UInt16 attempt
        UInt64 analysis_run_id
        UInt64 event_sequence
        String worker_id
        String detail
        DateTime64 recorded_at
    }

    CORE_AI_ANALYSIS_RUN_SNAPSHOTS {
        UInt64 analysis_run_id
        UUID event_id
        DateTime64 completed_at
        String result_payload
        DateTime64 written_at
    }

    SILVER_ANALYSIS_RESULTS {
        UInt64 analysis_run_id
        UUID event_id
        DateTime64 completed_at
        LowCardinalityString analysis_status
        LowCardinalityString species
        Float32 species_confidence
        LowCardinalityString species_status
        String animal_id
        LowCardinalityString identity_status
        Float32 identity_similarity
        String failure_reason
        String species_model_version
        String reid_model_version
        String species_taxonomy_version
        DateTime64 written_at
        LowCardinalityString write_source
    }

    REID_IDENTITIES {
        String animal_id PK
        LowCardinalityString species
        UUID created_from_event_id
        DateTime64 created_at
        LowCardinalityString status
    }

    REID_IDENTITY_EMBEDDINGS {
        UUID event_id
        String animal_id
        LowCardinalityString species
        LowCardinalityString model_version
        ArrayFloat32 embedding
        Float32 embedding_quality
        DateTime64 observed_at
        LowCardinalityString source
    }

    SILVER_OBSERVATIONS {
        UUID event_id
        DateTime64 received_at
        String device_id
        Int64 track_id
        String edge_species_candidate
        Float64 edge_species_confidence
        DateTime64 first_seen_at
        DateTime64 last_seen_at
        Float64 latitude
        Float64 longitude
    }

    GOLD_DAILY_SPECIES_METRICS {
        Date observed_date
        String device_id
        LowCardinalityString species
        LowCardinalityString analysis_status
        LowCardinalityString identity_status
        UInt64 observation_count
        Float64 species_confidence_sum
        UInt64 species_confidence_count
        Float64 average_species_confidence
        Float64 identity_similarity_sum
        UInt64 identity_similarity_count
        Float64 average_identity_similarity
        UInt64 matched_count
        UInt64 new_count
        UInt64 uncertain_count
    }

    GOLD_DAILY_SPECIES_REGIONS {
        Date observed_date
        String device_id
        LowCardinalityString species
        Float64 latitude_grid
        Float64 longitude_grid
        UInt64 observation_count
    }

    BRONZE_OBSERVATION_EVENTS ||--o{ CORE_AI_ANALYSIS_JOB_EVENTS : "event_id"
    BRONZE_OBSERVATION_EVENTS ||--o{ CORE_AI_ANALYSIS_RUN_SNAPSHOTS : "event_id"
    CORE_AI_ANALYSIS_RUN_SNAPSHOTS ||--o| SILVER_ANALYSIS_RESULTS : "analysis_run_id"
    BRONZE_OBSERVATION_EVENTS ||--o{ SILVER_ANALYSIS_RESULTS : "event_id (logical)"
    BRONZE_OBSERVATION_EVENTS ||--|| SILVER_OBSERVATIONS : "event_id (dbt)"
    REID_IDENTITIES ||--o{ REID_IDENTITY_EMBEDDINGS : "animal_id (logical)"
    SILVER_ANALYSIS_RESULTS ||--o| REID_IDENTITIES : "NEW: created animal_id"
    SILVER_ANALYSIS_RESULTS ||--o{ REID_IDENTITY_EMBEDDINGS : "NEW or MATCHED event_id"
    SILVER_ANALYSIS_RESULTS ||--o{ GOLD_DAILY_SPECIES_METRICS : "aggregation"
    SILVER_ANALYSIS_RESULTS ||--o{ GOLD_DAILY_SPECIES_REGIONS : "aggregation"
```

### 9.1 물리 테이블 상세

#### `bronze_observation_events`

| 컬럼                  | 타입                       | 설명                   |
| --------------------- | -------------------------- | ---------------------- |
| `event_id`          | `UUID`                   | 수신 이벤트 ID         |
| `received_at`       | `DateTime64(3, 'UTC')`   | Core API 수신 시각     |
| `device_id`         | `String`                 | 디바이스 ID            |
| `track_id`          | `Int64`                  | 엣지 로컬 track ID     |
| `processing_status` | `LowCardinality(String)` | 입력 상태              |
| `s3_keys`           | `Array(String)`          | 대표 이미지 S3 키 목록 |
| `payload`           | `String`                 | UTF-8 JSON 원문        |

```sql
ENGINE = MergeTree
PARTITION BY toYYYYMM(received_at)
ORDER BY (toDate(received_at), device_id, event_id)
```

#### `silver_analysis_results`

| 컬럼                      | 타입                       | 설명                                                   |
| ------------------------- | -------------------------- | ------------------------------------------------------ |
| `analysis_run_id`       | `UInt64`                 | `event_id`와 시도 횟수에서 결정적으로 만든 replay 식별 키 |
| `event_id`              | `UUID`                   | 분석한 관측 이벤트                                     |
| `completed_at`          | `DateTime64(3, 'UTC')`   | Worker의 분석 완료 시각                                |
| `analysis_status`       | `LowCardinality(String)` | `COMPLETED`, `REVIEW_REQUIRED`, `FAILED` 등      |
| `species`               | `LowCardinality(String)` | Worker 최종 종. 없으면 빈 문자열                       |
| `species_confidence`    | `Float32`                | 품질 가중 종 확률                                      |
| `species_status`        | `LowCardinality(String)` | `CONFIRMED` 또는 `UNCERTAIN`                       |
| `animal_id`             | `String`                 | 최종 개체 ID. 없으면 빈 문자열                         |
| `identity_status`       | `LowCardinality(String)` | `MATCHED`, `NEW`, `UNCERTAIN`, `NOT_PROCESSED` |
| `identity_similarity`   | `Float32`                | 1위 후보 유사도. 없으면`0.0`                         |
| `failure_reason`        | `String`                 | 정책 보류·실패 사유                                   |
| `species_model_version` | `String`                 | 응답 BioCLIP 모델 버전                                 |
| `reid_model_version`    | `String`                 | 응답 Re-ID 모델 버전. 갤러리 파티션 키와 같은 값       |
| `species_taxonomy_version` | `String`              | BioCLIP 후보 목록 릴리스                               |
| `written_at` / `write_source` | `DateTime64` / `LowCardinality(String)` | Silver 기록 시각과 `ONLINE`/`RECONCILIATION` 원천 |

```sql
ENGINE = MergeTree
PARTITION BY toYYYYMM(completed_at)
ORDER BY (analysis_run_id, written_at)
```

Gold는 `silver_observations.first_seen_at`과 최신 Silver 실행 결과를 `event_id`로 join한다. 따라서 `observed_date`는 분석 완료일이 아니라 실제 edge 관측일이다. Bronze 재시도는 `event_id`별 첫 수신 행으로 정규화하며, GPS가 있는 관측은 `gold_daily_species_regions`에서 0.01도 격자로 집계한다.

#### `reid_identities`

| 컬럼                      | 타입                       | 설명                    |
| ------------------------- | -------------------------- | ----------------------- |
| `animal_id`             | `String`                 | 안정적인 개체 ID. 신규는 `PROVISIONAL` 상태로 시작 |
| `species`               | `LowCardinality(String)` | 생성 당시 확정 종       |
| `created_from_event_id` | `UUID`                   | ID를 최초 생성한 이벤트 |
| `created_at`            | `DateTime64(3, 'UTC')`   | 생성 시각               |
| `status`                | `LowCardinality(String)` | 신규 기본값 `PROVISIONAL` |

```sql
ENGINE = MergeTree
PARTITION BY species
ORDER BY (species, animal_id, created_at)
```

#### `reid_embeddings`

프레임마다 한 행이다. `reid_identity_embeddings`를 대체한다. 구 테이블은 길이 2152를 하드코딩한 CHECK 때문에 BioCLIP 1,024차원을 담을 수 없었고, 이벤트당 병합 벡터 하나만 저장했다. 구 테이블은 마이그레이션하지 않고 그대로 남긴다. 그 행들은 더 이상 설정되지 않은 msv2에서 나왔고, 모델이 다른 벡터 간 유사도는 의미가 없다.

| 컬럼                  | 타입                       | 설명                                     |
| --------------------- | -------------------------- | ---------------------------------------- |
| `event_id`          | `UUID`                   | 임베딩을 얻은 관측 이벤트                |
| `encounter_id`      | `UUID`                   | 이벤트가 속한 출현                       |
| `animal_id`         | `String`                 | 연결된 전역 개체 ID                      |
| `species`           | `LowCardinality(String)` | 검색 필터                                |
| `embedding_model`   | `LowCardinality(String)` | 모델별 벡터 공간 분리                    |
| `embedding_dimension` | `UInt32`               | 벡터 길이. CHECK로 실제 길이와 일치 강제 |
| `preprocess_version` | `LowCardinality(String)` | 전처리가 다르면 비교 불가하므로 검색 필터에 포함 |
| `frame_index`       | `UInt16`                 | 관측 내 프레임 순번                      |
| `embedding`         | `Array(Float32)`         | L2 정규화된 벡터                         |
| `embedding_quality` | `Float32`                | 사용 이미지의 평균 품질                  |
| `observed_at`       | `DateTime64(3, 'UTC')`   | gallery에 기록한 시각                    |
| `source`            | `LowCardinality(String)` | `NEW`, `MATCHED`, `SHADOW`         |

```sql
ENGINE = MergeTree
PARTITION BY (species, embedding_model)
ORDER BY (species, embedding_model, preprocess_version, animal_id, observed_at)
CONSTRAINT dimension_matches_vector CHECK length(embedding) = embedding_dimension
```

`source='SHADOW'`는 결정에 쓰지 않은 모델의 벡터다. 후보 검색은 `embedding_model` 필터로 자연히 분리되므로 shadow 벡터가 판단에 섞이지 않는다.

#### `core_ai_observation_encounters`

이벤트를 encounter로 묶은 결과와, 각 이벤트의 종 투표를 담는다. append-only이며 이벤트별 최신 행은 `argMax(assigned_at)`으로 해석한다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `event_id` | `UUID` | 관측 이벤트 |
| `encounter_id` | `UUID` | 배정된 출현 |
| `device_id` | `String` | 배정 범위를 한정하는 키 |
| `first_seen_at` / `last_seen_at` | `DateTime64(3, 'UTC')` | track의 시간 범위. encounter 전체 범위는 소속 이벤트의 합집합 |
| `species` | `LowCardinality(String)` | 이 track만 본 종 판정 |
| `species_confidence` | `Float32` | 이 track의 confidence |
| `species_quality` | `Float32` | 이 track 최고 이미지 품질 |
| `frame_count` | `UInt32` | encounter 집계 가중치 |
| `assigned_at` | `DateTime64(3, 'UTC')` | 기록 시각 |
| `entry_x` / `entry_y` | `Float32` | 가장 이른 대표 이미지 box 중심. 프레임 정규화 좌표 |
| `exit_x` / `exit_y` | `Float32` | 가장 늦은 대표 이미지 box 중심 |
| `has_position` | `UInt8` | box가 실제로 왔는지. `0,0`에 있는 box와 "box 없음"을 구분한다 |

```sql
ENGINE = MergeTree
PARTITION BY toYYYYMM(first_seen_at)
ORDER BY (device_id, encounter_id, first_seen_at, event_id)
```

#### `reid_shadow_scores`

자동 병합을 하지 않는 모드에서도 유사도를 남겨, 실제 트래픽으로 임계값을 보정할 수 있게 한다.

| 컬럼 | 타입 | 설명 |
| --- | --- | --- |
| `event_id` / `encounter_id` | `UUID` | 대상 관측 |
| `species` | `LowCardinality(String)` | 검색 범위 |
| `embedding_model` | `LowCardinality(String)` | 점수를 낸 모델 |
| `identity_mode` | `LowCardinality(String)` | 당시 적용된 종별 모드 |
| `candidate_animal_id` | `String` | 후보 개체 |
| `candidate_rank` | `UInt8` | 1부터 시작하는 순위 |
| `similarity` | `Float32` | 상위 K 프레임 쌍 평균 |
| `would_be_decision` | `LowCardinality(String)` | 임계값 정책이라면 내렸을 판단 |
| `recorded_at` | `DateTime64(3, 'UTC')` | 기록 시각 |

```sql
ENGINE = MergeTree
PARTITION BY toYYYYMM(recorded_at)
ORDER BY (species, embedding_model, event_id, candidate_rank)
```

#### `reid_identity_merge_queue`와 `reid_identity_merge_events`

신규 identity는 즉시 삭제·수정하지 않는다. 운영자 또는 후속 검증기가 중복을 발견하면 먼저 queue에 검토 요청을 append하고, 승인 시 merge event를 append한다.

| 테이블 | 주요 컬럼 | 역할 |
| --- | --- | --- |
| `reid_identity_merge_queue` | `request_id`, source/target `animal_id`, `status`, `updated_at`, `merge_batch_id` | `PENDING`과 `MERGED` 상태 이력을 append. 최신 상태는 `argMax(updated_at)`로 해석 |
| `reid_identity_merge_events` | `merge_batch_id`, source/target `animal_id`, `merged_by`, `reason`, evidence event IDs | source ID를 canonical target ID로 연결하는 변경 불가 계보 |

`python -m app.identity_merge request`로 요청을 남기고, 승인 후 source·target·actor·reason과 `--request-id <UUID>`를 포함한 `python -m app.identity_merge merge`로 확정한다. 병합 시 기존 alias도 같은 canonical target으로 평탄화하여 후보 검색의 Top-K가 중복 ID로 나뉘지 않게 한다.

### 9.2 dbt 파생 모델

| 모델                           | 원천                          | 핵심 로직                                                                             |
| ------------------------------ | ----------------------------- | ------------------------------------------------------------------------------------- |
| `silver_observations`        | `bronze_observation_events` | `event_id`별 첫 Bronze 행에서 edge 힌트, 실제 시각, GPS, 프레임을 추출 |
| `silver_observation_encounters` | `core_ai_observation_encounters` + `silver_analysis_results` | 이벤트별 encounter 배정과 encounter 단위 종 판정. track 단독 판정(`track_species`)을 함께 보존해 집계가 언제 단일 track을 뒤집었는지 감사한다 |
| `gold_daily_species_metrics` | `silver_analysis_results` + `silver_observations` | 최신 실행 결과를 `first_seen_at` 관측일·장치·종·상태별로 집계. 상위 재집계용 confidence 합계·건수를 함께 보존 |
| `gold_daily_species_regions` | `silver_analysis_results` + `silver_observations` | GPS가 있는 최신 관측을 실제 관측일·장치와 0.01도 격자로 집계 |
| `gold_daily_encounter_metrics` | `silver_observation_encounters` | encounter 단위 일별 집계. `encounter_count`, `track_count`, `tracks_per_encounter`, `species_override_count` |

dbt 설정에서 Silver는 `view`, Gold는 명시적으로 `table` materialization이다. Gold의 retention과 대량 데이터용 incremental 전략은 운영 데이터량을 기준으로 별도 결정한다.

#### track 수와 개체 수의 구분

`gold_daily_species_metrics`의 `observation_count`는 **관측 이벤트, 즉 track 수**다. Edge tracker가 한 마리를 여러 track으로 자르므로 이 값은 "몇 마리"가 아니다. 개체 수에 가장 가까운 값은 `gold_daily_encounter_metrics`의 `encounter_count`다.

기존 테이블에 컬럼을 더하지 않고 별도 테이블로 만든 이유는, encounter 그레인이 `gold_daily_species_metrics`의 집계 단위와 유일성 테스트, 그리고 Java Gold 전달 계약을 함께 바꾸기 때문이다.

`tracks_per_encounter`와 `species_override_count`는 운영 감시 지표다. 전자가 1에 가까우면 Edge tracker가 한 마리를 잘 유지하고 있다는 뜻이고, 1보다 크면 쪼개진 것을 Core AI가 붙였다는 뜻이다. 후자가 오르면 단일 track의 종 판정을 점점 신뢰할 수 없다는 신호다.

검증 시점의 실측값은 다음과 같다. 순차 track 2개가 하나로 묶인 경우와, 시간이 겹쳐 분리를 유지한 경우가 지표로 구분된다.

| 시나리오 | track | encounter | `tracks_per_encounter` |
| --- | ---: | ---: | ---: |
| 순차 track 2개 + 20분 뒤 1개 | 3 | 2 | 1.5 |
| 동시 track 3개 | 3 | 3 | 1.0 |

## 10. Core AI 운영 상태와 Java/MySQL 경계

Core AI의 운영 상태도 ClickHouse append-only 테이블에 남긴다.

| 테이블 | 역할 | 현재 상태 계산 |
| --- | --- | --- |
| `core_ai_analysis_job_events` | `PENDING`부터 `COMPLETED`/`FAILED`까지 작업 이벤트 | `event_sequence`, `recorded_at` 기준 `argMax` |
| `core_ai_analysis_run_snapshots` | 실행 시점 결과·Top-K 후보·모델/taxonomy 버전의 불변 JSON | `analysis_run_id`별 최신 `written_at` |

`event_sequence`는 같은 밀리초에 상태가 연속 기록되어도 lifecycle 순서를
결정하기 위한 값이다. Worker가 `PROCESSING` 상태에서 죽으면
`WORKER_LEASE_SECONDS`가 지난 뒤 같은 `analysis_run_id`로 snapshot을
재사용하거나 분석을 재시도한다.

Java 서비스의 MySQL은 이 저장소의 Core AI 테이블을 대체하거나 전체
복제하지 않는다. MySQL은 로그인·계정·팀·장치·사용자 정정과 함께 웹에
필요한 최신 관측 상태 및 제한된 Gold 요약 projection을 소유한다. AI 원본,
전체 실행 이력과 임베딩은 ClickHouse에만 둔다. BI는 Superset이 ClickHouse
Gold를 직접 읽으며, Java용 projection은 통합 이벤트와 versioned Gold
snapshot 전달로 갱신한다. 상세 경로는
[BI 데이터 흐름 설계서](BI-데이터-흐름-설계서.md)를 따른다.

## 11. 결과 조회 API

### 11.1 요청

```text
GET /v1/observations/{event_id}
```

### 11.2 응답 예시: 기존 개체와 매칭

```json
{
  "event_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "device_id": "DEVICE_01",
  "track_id": 7,
  "analysis_status": "COMPLETED",
  "species": "water_deer",
  "species_confidence": 0.93,
  "species_status": "CONFIRMED",
  "animal_id": "WATER_DEER_300000000000",
  "identity_status": "MATCHED",
  "identity_similarity": 0.89,
  "failure_reason": null,
  "candidates": [
    {"animal_id": "WATER_DEER_300000000000", "similarity": 0.89},
    {"animal_id": "WATER_DEER_122222222222", "similarity": 0.51}
  ]
}
```

### 11.3 응답 필드

| 필드                                 | 설명                                             |
| ------------------------------------ | ------------------------------------------------ |
| `analysis_status`                  | 현재 전체 처리 상태                              |
| `species` / `species_confidence` | 여러 대표 이미지 집계 후의 최종 종·신뢰도       |
| `species_status`                   | 종 자동 확정 여부                                |
| `animal_id`                        | `MATCHED` 또는 `NEW`일 때만 존재             |
| `identity_status`                  | 전역 개체 판단 결과                              |
| `identity_similarity`              | 최상위 Re-ID 후보 유사도. 후보가 없으면`null`  |
| `failure_reason`                   | 보류 또는 실패 이유                              |
| `candidates`                       | 검색한 개체 후보 목록. UI에서 사람이 검토할 근거 |

### 11.4 상태 정의

| 구분                | 값                                                                | 의미                                                      |
| ------------------- | ----------------------------------------------------------------- | --------------------------------------------------------- |
| `analysis_status` | `RECEIVED`                                                      | 접수 완료, Worker 처리 대기 또는 시작 전                  |
|                     | `COMPLETED`                                                     | 종과 개체 모두 자동 결정 완료                             |
|                     | `REVIEW_REQUIRED`                                               | 종 또는 개체 판단이 애매하여 검토 필요                    |
|                     | `FAILED`                                                        | GPU 호출·입력 이미지·임베딩 처리 오류                   |
| job`status`       | `PENDING`, `PROCESSING`, `RETRY`, `COMPLETED`, `FAILED` | 내부 작업 큐 상태. 현재 public API에는 직접 반환하지 않음 |
| `species_status`  | `CONFIRMED`, `UNCERTAIN`                                      | 종 자동 확정 여부                                         |
| `identity_status` | `MATCHED`, `NEW`, `UNCERTAIN`, `NOT_PROCESSED`            | 전역 ID 판단 상태                                         |

`UNCERTAIN`은 오류가 아니다. 시스템이 근거가 부족한 자동 ID 생성을 피하기 위해 의도적으로 보류한 정상 결과다.

## 12. 재시도, 멱등성, 장애 처리

### 12.1 멱등성

- 단일 API 인스턴스에서는 같은 `event_id`의 Bronze와 최초 `PENDING` 작업을 한 번만 만든다.
- API/네트워크 재시도는 같은 `event_id`로 한다.
- 입력에 `event_id`가 없을 때는 `device_id`, `track_id`, `first_seen_at` 조합으로 UUID v5를 만든다.
- dbt Silver는 `event_id`별 최초 Bronze 행을 canonical 입력으로 사용한다.
- 새 `animal_id`도 이벤트 ID에 기반하므로 같은 NEW 이벤트의 재처리에 안정적이다.

### 12.2 Worker 재시도

1. Worker는 `PENDING` 또는 `RETRY` 작업을 claim한다.
2. 실패하면 `attempt`를 증가시키고, 기본 최대 시도 수 `MAX_ANALYSIS_ATTEMPTS=3` 미만이면 `RETRY` 이벤트를 append한다.
3. 최대 시도 수에 도달하면 job은 `FAILED`가 된다.
4. 최종 실패 run snapshot에는 `analysis_status=FAILED`, `failure_reason=MODEL_INFERENCE_ERROR`가 기록된다.
5. `PROCESSING`에서 Worker가 중단되면 lease 만료 후 같은 run을 회수한다.

### 12.3 snapshot과 분석 Silver의 정합성

Core Worker는 `core_ai_analysis_run_snapshots`를 먼저 기록하고
`silver_analysis_results`를 나중에 기록한다. 따라서 Silver append 중 오류가
나더라도 동일 실행의 판단 결과는 snapshot에 남는다.

Airflow의 `reconcile_operational_results`는 snapshot의 `analysis_run_id`가
Silver에 있는지 대조하고, 없는 경우에만 `write_source=RECONCILIATION`으로
append한다.

## 13. Airflow와 dbt

Airflow DAG `core_ai_elt`는 매시 15분(`15 * * * *`)에 실행된다.

```text
reconcile_operational_results (analysis_run_id 기준 replay)
  -> dbt build --target clickhouse
  -> deliver_gold_to_java
```

원칙은 다음과 같다.

- 온라인 추론은 Airflow를 기다리지 않는다.
- FastAPI/Worker가 운영 결과를 먼저 처리한다.
- Airflow는 분석 모델 생성과 정합성 확인만 담당한다.
- 대량 backfill, 모델 버전별 품질 분석, Gold 재생성도 Airflow 배치에 둔다.
- Airflow 전용 PostgreSQL에는 DAG run, task instance, 재시도와 scheduler
  heartbeat만 저장한다. 관측·추론·Gold 업무 데이터는 저장하지 않는다.
- ClickHouse는 Airflow metadata backend로 공식 지원되지 않으며 갱신 중심의
  실행 상태 저장에도 적합하지 않다. 업무 데이터 저장소와 오케스트레이터의
  상태 저장소를 분리한다.

## 14. 배포 구성과 필수 환경 변수

### 14.1 Compose 분리

| 배포              | Compose 위치                       | 구성                                                 |
| ----------------- | ---------------------------------- | ---------------------------------------------------- |
| 데이터 파이프라인 | 루트 `docker-compose.yml`         | ClickHouse, `core-api`, 단일 `core-worker`, Airflow, Airflow 전용 PostgreSQL |
| GPU 추론          | `gpu_service/docker-compose.yml` | `gpu-inference` 단일 서비스                        |
| Java 운영 서비스  | 별도 저장소/배포                  | Java Backend, MySQL                                 |
| BI                | `superset/docker-compose.yml`     | Superset, 로컬 SQLite metadata                     |

두 Compose는 독립적으로 다른 호스트에서 실행할 수 있다. Vast.ai 등 외부 GPU VM에서는 `gpu_service/`만 배포한다.

### 14.2 Core AI 주요 환경 변수

| 변수                               | 기본값                     | 설명                                     |
| ---------------------------------- | -------------------------- | ---------------------------------------- |
| `INFERENCE_PROVIDER`             | `mock`                   | `mock` 또는 외부 GPU를 부르는 `http` |
| `EXTERNAL_GPU_BASE_URL`          | 없음                       | 예:`http://<gpu-host>:8081`            |
| `EXTERNAL_GPU_API_KEY`           | 없음                       | GPU API Bearer 키                        |
| `S3_BUCKET`                      | `wildlife-core-ai-local` | 원본 crop 버킷                           |
| `PRESIGNED_URL_TTL_SECONDS`      | `300`                    | GPU 다운로드 URL 만료 시간               |
| `REID_EXPECTED_MODEL`            | (빈 값)                  | 박아 두면 그 모델 버전이 아닌 응답을 거절한다. 비우면 GPU가 보내는 모델을 수용 |
| `BIOCLIP_EMBEDDING_DIMENSION`    | `1024`                   | shadow로 저장하는 BioCLIP 벡터 차원      |
| `EMBEDDING_PREPROCESS_VERSION`   | `raw-rgb-v1`             | 크롭 방식이 바뀌면 올린다. 다르게 전처리된 벡터는 비교할 수 없다 |
| `REID_TOP_K_FRAMES`              | `3`                      | 개체 점수로 평균낼 상위 프레임 쌍 개수   |
| `SPECIES_TAXONOMY_VERSION`       | `wildlife-core-v1`       | GPU 후보 종 목록 릴리스와 반드시 일치    |
| `EDGE_SPECIES_MAPPING_JSON`      | `{}`                     | Jetson 종 코드에서 canonical 종 코드로의 매핑 |
| `ENCOUNTER_MAX_GAP_SECONDS`      | `120`                    | 이 간격 안에 순차로 이어지면 같은 encounter |
| `ENCOUNTER_BBOX_MIN_MARGIN`      | `0.10`                   | 후보가 여럿일 때 1·2위 box 거리 차이 최소값. 프레임 대비 비율 |
| `DEFAULT_IDENTITY_MODE`          | `SHADOW`                 | `ENCOUNTER_ONLY`/`SHADOW`/`REVIEW_ONLY`/`AUTO_REID` |
| `SPECIES_IDENTITY_MODES_JSON`    | `{}`                     | 종별 모드 예외                           |
| `SPECIES_CONFIRMATION_THRESHOLD` | `0.80`                   | 종 확정 threshold                        |
| `MIN_SPECIES_QUALITY`            | `0.30`                   | 종을 단정할 최소 이미지 품질. 절대 하한이며 보정 필요 |
| `MATCH_SIMILARITY_THRESHOLD`     | `0.85`                   | `AUTO_REID`에서만 쓰는 자동 MATCH threshold |
| `NEW_SIMILARITY_THRESHOLD`       | `0.65`                   | `AUTO_REID`에서만 쓰는 자동 NEW threshold |
| `MIN_CANDIDATE_MARGIN`           | `0.10`                   | 1·2위 후보 최소 간격                    |
| `MIN_EMBEDDING_QUALITY`          | `0.60`                   | Re-ID 집계에 사용할 최소 이미지 품질     |
| `MAX_ANALYSIS_ATTEMPTS`          | `3`                      | 작업 최대 재시도 수                      |
| `WORKER_ID`                      | `core-worker`            | 작업 상태 이력에 남길 Worker ID           |
| `WORKER_LEASE_SECONDS`           | `300`                    | 중단된 `PROCESSING` run 회수 시간         |

### 14.3 GPU 주요 환경 변수

| 변수                                            | 기본값            | 설명                               |
| ----------------------------------------------- | ----------------- | ---------------------------------- |
| `MODEL_MODE`                                  | `real`          | 실제 모델 또는 계약 검증용`mock` |
| `GPU_DEVICE`                                  | `cuda`          | 추론 장치                          |
| `GPU_REQUIRE_CUDA`                            | `true`          | CUDA가 없으면 기동 실패            |
| `GPU_API_KEY`                                 | 없음              | 설정 시 API Bearer 인증 사용       |
| `ALLOWED_URL_HOST_SUFFIXES`                   | `amazonaws.com` | 이미지 URL 허용 도메인             |
| `BIOCLIP_SPECIES_LABELS_JSON`                 | 기본 9개 종       | BioCLIP 비교 대상 taxonomy         |
| `SPECIES_TAXONOMY_VERSION`                    | `wildlife-core-v1` | Core AI와 일치해야 하는 taxonomy 릴리스 |
| `MIEWID_MODEL_ID` / `MIEWID_MODEL_REVISION` | msv3 /`main`    | 실제 운영에서는 revision pin 권장  |
| `GPU_REID_EMBEDDING_DIMENSION`                | `2152`          | Core의 차원과 일치해야 함          |
| `BIOCLIP_EMBEDDING_ENABLED`                   | `true`          | 응답에 BioCLIP 임베딩 포함. 추가 연산 비용 없음 |
| `GPU_BIOCLIP_EMBEDDING_DIMENSION`             | `1024`          | Core의 값과 일치해야 함            |
| `EMBEDDING_PREPROCESS_VERSION`                | `raw-rgb-v1`    | Core의 값과 일치해야 함            |

`gpu_service/.env`는 gitignore 대상이며 코드 기본값과 `.env.example`을 모두 덮어쓴다. 모델을 교체할 때는 `.env`도 함께 갱신하고 `/health`의 `reid_model_version`으로 확인한다.

## 15. 보안·데이터 관리 원칙

- S3 객체 공개 URL을 저장·전달하지 않는다. Worker가 짧은 수명 presigned URL을 GPU 서버에 전달한다.
- GPU API 키와 AWS 자격증명은 `.env` 또는 Secret Manager에서만 관리하며 로그·응답에 포함하지 않는다.
- GPU 서비스에는 DB 자격증명을 주지 않는다.
- ClickHouse와 Java MySQL에는 S3 이미지 바이트가 아닌 `s3_key`와 메타데이터만 저장한다.
- `gps`는 민감 위치 정보일 수 있다. Java 대시보드의 팀·사용자 권한과 S3 버킷 접근 권한을 분리해야 한다.
- 입력 URL의 호스트, 다운로드 크기, 이미지 pixel 수를 제한해 SSRF·메모리 고갈을 줄인다.

## 16. 용량·성능 기준과 확장

### 16.1 현재 v0 검색 방식

- ClickHouse는 종·모델 버전으로 partition/filter한 뒤 `L2Distance` 정확 검색을 수행한다.
- 시연·소규모 gallery에서는 정확 검색이 기준값이며, ANN 근사 검색보다 판단 재현성이 좋다.
- 2,152차원 normalized MiewID 벡터에 대한 ClickHouse exact/HNSW POC는 `poc/` 및 `docs/ClickHouse-Re-ID-정확-검색-HNSW-POC.md`에 있다.

### 16.2 HNSW 전환 조건

gallery가 커져 정확 검색이 p95 지연 목표를 넘을 때만 ClickHouse `vector_similarity('hnsw', 'L2Distance', 2152)` index를 검토한다. 전환 전 다음을 만족해야 한다.

1. 실제 라벨 이미지 쌍으로 exact 검색을 기준값으로 만든다.
2. HNSW의 Recall@3가 최소 99%인지 측정한다.
3. species/model_version filter가 적용된 실제 gallery 크기에서 p95 지연과 메모리를 측정한다.
4. 자동 `MATCHED` 전환이 늘지 않는지 검증한다.

HNSW는 v0 기본 테이블에 아직 생성하지 않는다.

### 16.3 GPU 처리 모델

- 한 GPU 서비스 프로세스는 CUDA context 하나와 lock 하나로 추론을 직렬화한다.
- VRAM 예측 가능성을 위해 Uvicorn worker 수를 늘리기보다 GPU 컨테이너를 수평 확장한다.
- Core Worker는 GPU 서비스의 HTTP capacity보다 크게 늘리지 않는다.
- GPU가 부족하거나 장애이면 작업은 `RETRY`/`FAILED`가 될 수 있으므로 큐 적체, 실패율, GPU p95 latency를 모니터링해야 한다.

## 17. 후속 고도화 명세

### 17.1 속성 추론: BioCLIP 2.5 기반

BioCLIP 2.5 임베딩은 성별·생애주기·형태 형질을 구별할 잠재력을 보이지만, v0 API는 그 값을 반환하지 않는다. 추가 시 종 분류와 Re-ID를 대체하지 않고 별도 `attribute_inference` 결과로 다룬다.

권장 흐름은 아래와 같다.

```text
확정 종 -> 해당 종의 허용 attribute prompt만 비교
        -> score + 1위/2위 margin 기록
        -> UNKNOWN / UNCERTAIN / EXPERIMENTAL / VALIDATED로 반환
```

처음부터 성별을 확정값으로 노출하지 않는다. 성적 이형이 뚜렷한 종·화질·촬영 각도·라벨 검증 조건을 만족하지 않으면 `UNKNOWN`이 정상 결과다. 상세 초안은 `docs/생물학적-속성-추론-명세서.md`를 따른다.

### 17.2 WildFusion 재검증

`UNCERTAIN` Re-ID에서만 Top-K 후보의 대표 이미지와 query 이미지를 LoFTR/LightGlue 등으로 비교하는 2차 경로를 둘 수 있다. 모든 요청에 실행하면 GPU 비용과 VRAM이 불필요하게 커진다.

```text
Re-ID Top-K -> MATCHED 또는 NEW: 종료
             -> UNCERTAIN: WildFusion 특징점 재검증 -> MATCHED / NEW / REVIEW_REQUIRED
```

### 17.3 threshold 보정과 사람이 하는 병합

- 종·카메라·주야간별 라벨 Top-K gallery 결과로 threshold를 보정한다. `poc/calibrate_reid_thresholds.py`는 현재 정책의 자동 MATCH/NEW 정밀도와 보류율을 계산한다.
- 전역 `0.85/0.65`는 시연 시작값일 뿐, 실제 야생동물에 대한 보증값이 아니다.
- 신규 ID는 `PROVISIONAL`로 생성하고, `reid_identity_merge_queue` 요청을 검토한 뒤 `reid_identity_merge_events`로 canonical ID를 확정한다. CLI는 `python -m app.identity_merge request|merge`다.
- v0는 단일 Core Worker로 NEW/MATCHED 판단을 직렬화한다. merge 계보는 legacy·수동 중복을 흡수한다.

### 17.4 Java/MySQL과 BI 통합

Core AI는 ClickHouse 중심으로 동작한다. Java 서비스는 별도 MySQL에서
로그인·계정·팀·장치와 사용자 정정 workflow 및 웹 조회용 projection을
관리한다. ClickHouse Gold는 집계 정의의 원천이고 Java MySQL은 웹 제공용
versioned projection을 보관한다.

- 후속 운영 연동: 관측 접수·분석 완료 이벤트를 SQS로 전달하고 Java가 MySQL
  projection을 멱등 upsert
- Java 요약 BI: Airflow가 dbt 성공 후 두 Gold 테이블을 하나의
  `gold_run_id` snapshot으로 Java 내부 API에 POST하고 Java가 MySQL에서
  `LOADING → ACTIVE → SUPERSEDED`로 원자 전환
- 시연 단계: Superset을 별도 웹페이지로 제공
- 제품 단계: Java 웹에 Embedded SDK로 표시하고 Backend가 Guest Token 발급
- 정정 단계: Java/MySQL에 감사 이력을 남기고 ClickHouse correction Silver로 동기화
- 보안 단계: Gold의 `team_id` 기준 Row Level Security 적용

Superset Webhook은 alert/report 통지용이며 업무 데이터 writeback으로
사용하지 않는다. 상세 경계와 도입 순서는
[운영 DB·BI 아키텍처 결정](운영-DB-BI-아키텍처-결정.md)에 있다. BI 데이터의
발행 시점, 이벤트 계약, Gold 전달 방식과 장애 시 화면 동작은
[BI 데이터 흐름 설계서](BI-데이터-흐름-설계서.md)에 정의한다.
Java Gold HTTP payload와 멱등 반영 규칙은
[Java Gold 스냅샷 연동 계약](Java-Gold-스냅샷-연동-계약.md)을 따른다.

## 18. 운영 체크리스트

### 배포 전

- [ ] S3 bucket, IAM 권한, presigned URL 만료 시간 확인
- [ ] GPU `/health`가 `ready`, `cuda_available=true`, embedding dimension `2152`인지 확인
- [ ] Core의 `INFERENCE_PROVIDER=http`, GPU URL/키, 두 embedding dimension 일치 확인
- [ ] GPU의 S3 URL host allowlist 확인
- [ ] BioCLIP 후보 taxonomy와 Jetson/대시보드의 종 코드 매핑 확인
- [ ] Re-ID 모델 revision을 고정하고 모델 버전을 기록 (MiewID 백엔드는 HF custom code라 특히 필요)
- [ ] 실데이터로 종별 Re-ID threshold를 검증

### 운영 중

- [ ] `PENDING`/`RETRY` job 적체와 최대 재시도 초과 건수 경보
- [ ] GPU API 실패율, p50/p95 latency, VRAM 사용량 관찰
- [ ] `REVIEW_REQUIRED`, `UNCERTAIN`, `FAILED` 비율을 종·디바이스·시간대별로 집계
- [x] Airflow runtime에 Core AI package와 ClickHouse 환경 변수를 설치
- [ ] Silver replay 지연과 Airflow task 실패를 모니터링
- [x] Superset용 ClickHouse read-only 계정과 Gold dataset 권한 검증
- [ ] S3 객체 lifecycle과 Bronze/Gold 보존 기간을 정책화

## 19. 관련 문서

- [수신 이벤트 예시](수신-이벤트-예시.json)
- [GPU 추론 HTTP 계약](GPU-추론-HTTP-계약.md)
- [GPU 배포·확장 가이드](GPU-추론-배포-확장-가이드.md)
- [ClickHouse Re-ID 정확 검색/HNSW POC](ClickHouse-Re-ID-정확-검색-HNSW-POC.md)
- [Re-ID 임계값 보정 가이드](Re-ID-임계값-보정-가이드.md)
- [임베딩 모델 벤치마크](임베딩-모델-벤치마크.md)
- [BioCLIP 속성 추론 고도화 초안](생물학적-속성-추론-명세서.md)
- [운영 DB·BI 아키텍처 결정](운영-DB-BI-아키텍처-결정.md)
- [BI 데이터 흐름 설계서](BI-데이터-흐름-설계서.md)
- [Java Gold 스냅샷 연동 계약](Java-Gold-스냅샷-연동-계약.md)
- [로봇 텔레메트리 데이터 파이프라인 명세서](로봇-텔레메트리-데이터-파이프라인-명세서.md)
- [로보틱스 운영 이벤트 데이터 명세서](로보틱스-운영-이벤트-데이터-명세서.md)
- [Airflow 로컬 실행·운영 가이드](Airflow-로컬-실행-운영-가이드.md)
- [Superset 배포·연동 가이드](Superset-배포-연동-가이드.md)
- [Core AI v0.2 검증 기록](Core-AI-v0.2-검증-기록.md)
- [프로젝트 실행 방법](../README.md)
