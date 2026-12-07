# BI 데이터 흐름 설계서

> 문서 상태: 설계 확정 전 구현 기준안
>
> ⚠️ **Core AI ↔ Spring 전달 구간의 정본은 [CORE_AI_SYNC](CORE_AI_SYNC.md)(v0.9)다.**
> 이 문서와 충돌하는 부분은 CORE_AI_SYNC가 우선하며, 이 문서는 메달리온
> 계층 정의, Superset 경로, 장애 시나리오 등 전체 흐름의 배경 설계로 남긴다.
>
> 작성일: 2026-07-27
>
> 개정일: 2026-07-28 (Java MySQL용 versioned Gold snapshot 전달)
>
> 대상: Core AI·데이터 파이프라인, Java Backend, Web, BI 담당자

## 1. 문서 목적

이 문서는 Jetson이 전송한 야생동물 관측 데이터가 Core AI에서 분석된 뒤
Java 웹의 운영 화면과 Superset BI 대시보드에 도달하는 전체 흐름을 정의한다.

다음 질문에 대한 공통 기준을 제공하는 것이 목적이다.

- 탐지 이벤트가 접수되면 Java 웹에는 언제 무엇을 보여주는가?
- AI 분석이 완료되면 Java Backend와 MySQL에는 어떤 결과를 전달하는가?
- Bronze, Silver, Gold는 각각 어떤 데이터를 보관하는가?
- Gold 데이터는 Superset과 Java 웹에 어떤 방식으로 제공하는가?
- ClickHouse, Java 또는 MySQL에 장애가 발생하면 화면은 어떻게 동작하는가?
- 재시도나 재처리로 같은 데이터가 여러 번 전달되면 어떻게 처리하는가?

이 문서는 로그인, 계정, 장치 제어와 같은 Java 업무 기능의 상세 설계나
Superset chart의 시각 디자인은 다루지 않는다.

## 2. 설계 원칙

데이터 경로는 **저장소 소유자나 화면 종류가 아니라 질의 성격으로 나눈다.**

| 질의 성격 | 예시 | 적합한 저장소 |
| --- | --- | --- |
| 단건 조회·목록·정렬·페이지네이션 | 최근 탐지 20건, 관측 상세 | MySQL (OLTP) |
| 기간·차원별 집계 | 일별 종 추이, 지역 분포 | ClickHouse Gold (OLAP) |

이 원칙에서 다음 목표가 따라온다.

1. 탐지 접수와 분석 완료 상태를 Java 웹에서 빠르게 확인할 수 있어야 한다.
2. 기간·종·지역별 통계는 ClickHouse Gold **한 곳에서만 계산**하고, Java는
   계산 결과를 웹 제공용 projection으로 전달받는다.
3. MySQL의 Gold projection은 별도 DW나 계산 계층이 아니라 마지막으로 검증된
   Gold snapshot의 서빙 복사본이다.
4. MySQL은 AI 원본·임베딩·전체 분석 이력을 저장하지 않고 웹에 필요한 제한된
   Gold 결과만 저장한다.
5. 모든 비동기 전달은 중복 수신과 순서 변경을 허용하도록 멱등하게 처리해야
   한다.
6. 재처리·정정·모델 변경이 발생해도 어떤 결과에서 파생되었는지 추적할 수
   있어야 한다.
7. 모든 화면은 표시 중인 데이터의 기준 시각을 함께 제공해야 한다.

### 2.1 전달 방식 결정

Gold는 현재 단일 JSON payload 제한 안에 들어오는 작은 일별 집계다. 따라서
v1은 Airflow가 dbt 성공 후 두 Gold 테이블을 하나의 versioned snapshot으로
묶어 Java 내부 API에 직접 POST한다.

- 같은 Airflow DAG run의 재시도에는 같은 `gold_run_id`를 사용한다.
- Java는 `gold_run_id`를 unique key로 사용해 중복 요청을 멱등 처리한다.
- 두 모델이 모두 검증된 뒤에만 MySQL의 새 run을 `ACTIVE`로 전환한다.
- HTTP payload가 설정된 제한을 넘으면 실패시키고 S3 manifest 방식으로
  확장한다.

## 3. 화면과 데이터 소비자

시스템에는 성격이 다른 두 종류의 데이터 소비가 있다.

### 3.1 Java 운영 화면

운영 화면은 개별 관측의 최신 상태를 빠르게 보여준다.

- 최근 탐지 목록
- 장치별 탐지 현황
- `PENDING`, `PROCESSING`, `COMPLETED`, `FAILED` 상태
- 최종 종과 confidence
- 기존 개체 매칭 또는 신규 개체 생성 결과
- 대표 이미지
- 운영자 검토·정정 상태

이 화면은 Java Backend가 MySQL의 운영 projection을 조회하여 제공한다.
projection은 Core AI 통합 이벤트로 갱신되므로 ClickHouse 장애 중에도 마지막
동기화 상태를 보여줄 수 있다.

### 3.2 Superset BI 화면

BI 화면은 여러 관측을 기간·종·지역 단위로 집계해 분석한다.

- 일별·주별 종 출현 추이
- 종별 관측 수와 고유 개체 수
- `MATCHED`, `NEW`, `UNCERTAIN` 비율
- 종 분류 평균 confidence
- GPS 격자별 출현 분포
- 장치·팀·지역별 비교

Superset은 MySQL을 거치지 않고 ClickHouse Gold를 read-only로 직접 조회한다.

### 3.3 Java 웹의 요약 BI

Java 웹 첫 화면에 오늘의 관측 수, 주요 종, 최근 지역별 출현과 같은 작은
통계를 표시한다.

이 요약은 Java MySQL의 마지막 `ACTIVE` Gold projection을 조회한다. 집계
계산은 ClickHouse/dbt만 수행하며 Java는 전달받은 행을 다시 계산하거나
정의하지 않는다.

### 3.4 데이터 경로를 분리하는 이유

| 요구사항 | 선택한 경로 | 설계 이유 |
| --- | --- | --- |
| 탐지·분석 상태를 빠르게 표시 | Core 이벤트 → SQS → Java MySQL projection | 배치 Gold 생성을 기다리지 않고, Java 장애와 Core 처리를 분리 |
| 기간·종·지역 분석 | dbt Gold → Superset 직접 조회 | 같은 집계 정의를 여러 Backend에서 다시 구현하지 않음 |
| Java 웹 요약 BI | dbt Gold → Airflow HTTP snapshot → Java MySQL | ClickHouse 장애와 Java 웹 조회를 분리하고 마지막 정상 run을 제공 |

관측 단위 상태는 이벤트로 흐르고, 집계 결과는 versioned snapshot으로 흐른다.

## 4. 전체 데이터 흐름

```mermaid
flowchart TD
    Edge[Jetson Edge<br/>YOLO·track·crop] -->|관측 로그| API[Python FastAPI]
    Edge -->|대표 이미지| S3Image[S3 Image]

    API -->|원문 append| Bronze[(ClickHouse Bronze)]
    API -->|작업 이벤트 append| Job[ClickHouse Job Events]
    API -->|OBSERVATION_RECEIVED| Queue[SQS Event Queue]

    Job --> Worker[Core AI Worker]
    Worker -->|presigned URL| GPU[External GPU VM]
    GPU -->|BioCLIP 2.5 + MiewID| Worker
    Worker --> Snapshot[(Run Snapshot)]
    Worker --> SilverResult[(Silver Analysis Results)]
    Worker -->|ANALYSIS_COMPLETED / FAILED| Queue

    Bronze --> dbtSilver[dbt Silver]
    Snapshot --> Reconcile[Reconciliation]
    Reconcile --> SilverResult
    dbtSilver --> dbtGold[dbt Gold]
    SilverResult --> dbtGold
    dbtGold --> Gold[(ClickHouse Gold)]
    Gold --> Superset[Superset BI]
    Gold --> GoldDelivery[Airflow Gold Delivery<br/>versioned JSON snapshot]
    GoldDelivery -->|HTTP POST + Idempotency-Key| JavaGold[Java Gold Receiver]

    Queue --> JavaConsumer[Java Event Consumer]
    JavaConsumer --> MySQL[(MySQL)]
    JavaGold --> MySQL

    MySQL --> JavaAPI[Java Backend API]
    JavaAPI --> Web[Java Web]
    Superset -->|향후 Embedded SDK| Web
```

데이터는 두 경로로 소비된다.

- 개별 관측 상태는 통합 이벤트를 통해 Java MySQL projection에 전달한다.
- 집계는 ClickHouse Gold에서 생성하고, Airflow가 Java MySQL projection으로
  전달한다.

MySQL에서 ClickHouse로 거슬러 올라가는 경로는 사람이 만든 정정뿐이다. AI
결과가 MySQL을 경유해 ClickHouse로 재유입되는 순환은 존재하지 않는다.

## 5. 메달리온 계층

### 5.1 Bronze

Bronze는 Jetson에서 수신한 원문을 보존한다.

현재 테이블:

- `bronze_observation_events`

주요 데이터:

- `event_id`
- `device_id`
- Jetson의 로컬 `track_id`
- 최초·마지막 관측 시각
- GPS
- 대표 이미지 S3 key
- Edge 종 후보와 confidence
- 원문 JSON payload

Bronze의 목적은 감사, 재처리, 입력 오류 분석이다. Java 웹이나 Superset이
Bronze를 직접 조회하지 않는다.

### 5.2 Silver

Silver는 관측 원문과 Core AI 결과를 분석 가능한 형태로 정규화한다.

현재 테이블:

- `silver_observations`
- `silver_analysis_results`

`silver_observations`는 같은 `event_id`로 재전송된 Bronze 중 최초 접수 데이터를
선택하고 관측 시각과 GPS를 컬럼으로 분리한다.

`silver_analysis_results`는 다음 결과를 가진다.

- 종과 종 confidence
- 종 확정 상태
- `animal_id`
- `MATCHED`, `NEW`, `UNCERTAIN`
- Re-ID similarity
- 모델 및 taxonomy 버전
- `analysis_run_id`
- 온라인 기록 또는 reconciliation replay 구분

Silver는 상세 결과 분석과 Gold 생성의 기준이다.

### 5.3 Gold

Gold는 화면에서 반복 사용하는 집계를 미리 계산한 데이터 제품이다.
**Superset과 Java MySQL projection의 공통 계산 원천이다.**

현재 테이블:

| 테이블 | 집계 단위 | 주요 지표 |
| --- | --- | --- |
| `gold_daily_species_metrics` | 관측일·장치·종·분석 상태·개체 상태 | 관측 수, confidence 합계·건수·평균, 매칭·신규·보류 건수 |
| `gold_daily_species_regions` | 관측일·장치·종·상태·위경도 격자 | 관측 수, 식별 완료 관측 수 |

Gold의 날짜는 AI 분석 완료일이 아니라 Jetson의 `first_seen_at`에서 파생한
`observed_date`다.

Gold는 일별 사전 집계이므로 상세 Silver보다 행 수가 작다. 종 9개와 현재 장치
수를 기준으로 1년치가 수천~수만 행 수준일 것으로 예상한다. HTTP snapshot
크기와 전달 시간은 운영 데이터량으로 측정하며, 직접 전달의 전환 조건은
[9.5](#95-s3-manifest-방식으로-확장하는-조건)에 정리한다.

현재 Gold 모델에는 `device_id`가 있으며 `team_id`는 없다. 따라서 팀 단위
기능을 구현하기 전에 `team_id` 차원을 확장해야 한다.

- 팀별 대시보드
- Java 사용자별 데이터 격리
- Superset Row Level Security

`device_id`가 포함된 여러 Gold 행을 장치·상태·기간에 걸쳐 다시 합칠 때는
`AVG(average_species_confidence)`처럼 평균의 평균을 계산하지 않는다. 종
신뢰도는 `SUM(species_confidence_sum) / SUM(species_confidence_count)`,
개체 유사도는 `SUM(identity_similarity_sum) /
SUM(identity_similarity_count)`로 계산한다. 기존 `average_*` 컬럼은 Gold
한 행의 표시와 호환성을 위해 제공한다.

## 6. 실시간 운영 데이터 흐름

### 6.1 관측 접수

FastAPI가 관측 이벤트를 받으면 다음 순서로 처리한다.

1. 입력 스키마와 `event_id`를 검증한다.
2. Bronze에 원문을 append한다.
3. 최초 이벤트이면 `PENDING` 작업 이벤트를 append한다.
4. 두 기록이 내구성 있게 저장된 후 `OBSERVATION_RECEIVED` 통합 이벤트를
   발행 대상으로 만든다.
5. Event Publisher가 SQS에 발행한다.
6. Java Consumer가 MySQL 운영 projection을 `PENDING` 상태로 upsert한다.
7. 웹은 최근 탐지 목록에 새 관측을 표시한다.

저장이 먼저이고 발행이 나중이다. 순서가 반대이면 Java가 접수를 표시하는데
Core AI에는 근거 데이터가 없는 상태가 생긴다.

Core API의 HTTP 요청이 Java Backend의 응답을 기다리지는 않는다. Java가
중단되어도 Core API 수신과 AI 처리가 계속 진행되도록 비동기로 분리한다.

### 6.2 AI 분석 완료

Worker가 GPU 추론과 Re-ID 판단을 끝내면 다음 순서로 처리한다.

1. `analysis_run_id`가 있는 불변 결과 snapshot을 ClickHouse에 append한다.
2. Silver 분석 결과를 append한다.
3. 작업 상태를 `COMPLETED`로 append한다.
4. `ANALYSIS_COMPLETED` 통합 이벤트를 발행 대상으로 만든다.
5. Java Consumer가 같은 `event_id`의 운영 projection을 완료 상태로 갱신한다.

snapshot을 먼저 기록하는 이유는 snapshot이 원본이고 Silver가 재생성 가능한
파생물이기 때문이다. Silver 기록이 실패하더라도 snapshot이 남아 있으면
reconciliation이 누락된 Silver 행을 replay한다. 통합 이벤트 역시 snapshot과
작업 상태를 기준으로 누락 여부를 점검할 수 있어야 한다.

### 6.3 AI 분석 실패

최대 재시도를 초과하면 `ANALYSIS_FAILED`를 발행한다.

Java 웹은 해당 관측을 삭제하지 않고 다음 정보를 표시한다.

- 분석 실패 상태
- 마지막 시도 시각
- 실패 분류 코드
- 재처리 가능 여부

운영자가 재처리를 요청하면 같은 `event_id`를 유지하고 새
`analysis_run_id`로 실행한다.

## 7. Java 연동 이벤트 계약

모든 통합 이벤트는 공통 envelope을 사용한다.

```json
{
  "integration_event_id": "019c...",
  "event_type": "ANALYSIS_COMPLETED",
  "event_schema_version": 1,
  "aggregate_type": "OBSERVATION",
  "aggregate_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "aggregate_version": 13,
  "occurred_at": "2026-07-27T15:30:08.000Z",
  "trace_id": "trace-...",
  "payload": {}
}
```

필드 의미:

| 필드 | 의미 |
| --- | --- |
| `integration_event_id` | 전달 이벤트의 중복 제거 키 |
| `event_type` | 업무 이벤트 유형 |
| `event_schema_version` | payload 계약 버전 |
| `aggregate_id` | 관측 이벤트이면 Core AI `event_id` |
| `aggregate_version` | 같은 관측의 상태 순서 |
| `occurred_at` | Core AI에서 해당 사실이 확정된 시각 |
| `trace_id` | Edge·Core·Java 로그 연계용 ID |
| `payload` | 이벤트별 데이터 |

Java는 `integration_event_id`를 unique key로 기록한다. 같은 이벤트를 여러 번
수신해도 한 번만 처리해야 한다.

`aggregate_version`이 현재 MySQL projection보다 낮으면 오래된 이벤트로
간주하고 상태를 되돌리지 않는다. 이 규칙으로 SQS Standard의 중복과 순서
변경을 허용한다.

### 7.1 이벤트 유형

통합 이벤트는 **관측 단위 상태 변화만** 전달한다. 집계는 이벤트로 전달하지
않는다.

| 이벤트 | 발생 시점 | Java 처리 |
| --- | --- | --- |
| `OBSERVATION_RECEIVED` | Bronze와 `PENDING` 저장 후 | 관측 projection 생성 |
| `ANALYSIS_COMPLETED` | snapshot·Silver·완료 상태 기록 후 | 종·개체 결과 갱신 |
| `ANALYSIS_FAILED` | 최대 재시도 초과 후 | 실패 상태와 사유 갱신 |
| `IDENTITY_REVIEW_REQUIRED` | 개체 판단에 사람 검토가 필요할 때 | 검토 작업 생성 |
| `IDENTITY_MERGED` | 두 개체 ID의 병합이 승인될 때 | canonical ID 반영 |

Gold 집계는 관측 상태 이벤트와 섞지 않는다. dbt 성공 뒤 별도 HTTP snapshot
경로로 전달하며 Java는 payload의 `gold_run_id`와 `generated_at`을 기준으로
projection을 관리한다.

### 7.2 `ANALYSIS_COMPLETED` payload 예시

```json
{
  "event_id": "d8ecb4ec-7c86-4fbd-b33e-916e44d445e1",
  "analysis_run_id": 1283910239123,
  "device_id": "DEVICE_01",
  "track_id": 7,
  "observed_at": "2026-07-27T15:29:55.000Z",
  "analysis_status": "COMPLETED",
  "species": "water_deer",
  "species_confidence": 0.93,
  "species_status": "CONFIRMED",
  "animal_id": "WATER_DEER_300000000000",
  "identity_status": "MATCHED",
  "identity_similarity": 0.89,
  "representative_image_key": "observations/DEVICE_01/track-7/01.jpg",
  "species_model_version": "bioclip2-r1",
  "reid_model_version": "miewid-msv2-r1",
  "taxonomy_version": "wildlife-core-v1"
}
```

Top-K 전체 후보와 임베딩 벡터는 Java MySQL로 전달하지 않는다. 검토 화면에
후보가 필요하면 별도 상세 API로 요청한다.

## 8. Java MySQL projection

MySQL은 Java 웹에 필요한 **관측 단위 현재 상태**를 빠르게 조회하기 위한
저장소다. 집계 테이블은 두지 않는다.

### 8.1 이벤트 inbox

`core_ai_event_inbox`

| 컬럼 | 설명 |
| --- | --- |
| `integration_event_id` | PK, 중복 처리 방지 |
| `event_type` | 이벤트 유형 |
| `aggregate_id` | 관측 `event_id` |
| `aggregate_version` | 상태 순서 |
| `received_at` | Java 수신 시각 |
| `processed_at` | projection 반영 완료 시각 |
| `processing_status` | `RECEIVED`, `PROCESSED`, `FAILED` |
| `last_error` | 처리 실패 사유 |

Inbox 기록과 projection 갱신은 같은 MySQL 트랜잭션에서 수행한다. 따로
수행하면 처리했다고 기록했으나 반영되지 않은 상태가 생긴다.

### 8.2 관측 운영 projection

`core_observation_projection`

| 컬럼 | 설명 |
| --- | --- |
| `event_id` | PK |
| `device_id`, `track_id` | Edge 관측 식별 정보 |
| `observed_at` | 실제 관측 시각 |
| `processing_status` | 최신 분석 상태 |
| `species`, `species_confidence` | 최종 종 결과 |
| `animal_id` | 영구 개체 ID |
| `identity_status`, `identity_similarity` | Re-ID 결과 |
| `representative_image_key` | 대표 이미지 참조 |
| `analysis_run_id` | 결과를 만든 Core AI run |
| `aggregate_version` | 마지막 반영 이벤트 순서 |
| `source_updated_at` | Core AI 결과 발생 시각 |
| `last_synced_at` | MySQL 반영 시각 |

이 테이블은 현재 상태 조회용이다. ClickHouse의 append-only 분석 이력이나
임베딩을 보존하는 용도로 사용하지 않는다.

### 8.3 MySQL에 두지 않는 것

- 임베딩과 Top-K 후보 벡터
- 분석 실행 전체 이력
- Bronze 원문

MySQL에는 Java 화면이 사용하는 제한된 Gold projection만 둔다. ClickHouse
Gold 전체를 일반 목적 DW처럼 복제하거나 MySQL에서 같은 지표를 다시 계산하지
않는다.

## 9. Gold 생성과 제공

### 9.1 Airflow/dbt 실행

`core_ai_elt` DAG는 매시 15분에 실행한다.

```text
reconciliation
  -> dbt Silver
  -> dbt Gold
  -> dbt tests
  -> versioned Gold snapshot 생성
  -> Java 내부 API POST
```

어느 모델이나 테스트가 실패하면 Java 전달 task가 실행되지 않는다. 전달이
실패하면 Airflow가 같은 `gold_run_id`로 재시도하며 Java의 기존 `ACTIVE`
snapshot은 유지된다.

### 9.2 Gold run과 payload

성공한 Airflow DAG run마다 결정적인 `gold_run_id`를 생성한다. task 재시도는
같은 ID를 사용하므로 Java가 중복 반영하지 않는다.

```json
{
  "gold_run_id": "gold-81fd6cd4-3ed0-5aa6-80f4-9dc715e1b240",
  "schema_version": 1,
  "generated_at": "2026-07-28T01:18:53.123000+00:00",
  "source": "clickhouse",
  "models": {
    "daily_species_metrics": {
      "row_count": 120,
      "columns": ["observed_date", "device_id", "species"],
      "rows": []
    },
    "daily_species_regions": {
      "row_count": 430,
      "columns": ["observed_date", "device_id", "species"],
      "rows": []
    }
  }
}
```

전체 payload와 Java 반영 규칙은
[Java Gold 스냅샷 연동 계약](Java-Gold-스냅샷-연동-계약.md)을 따른다.

### 9.3 Superset 제공

Superset은 dbt가 만든 ClickHouse Gold 테이블을 직접 조회한다.

```text
Superset -> ClickHouse superset_ro 계정 -> Gold
```

별도 데이터 전송이 없으므로 dbt가 Gold 테이블을 성공적으로 교체한 직후
새 결과를 조회할 수 있다.

Superset query cache를 사용할 경우 대시보드에 데이터 기준 시각을 함께
제공한다.

### 9.4 Java 요약 BI 제공

Airflow는 Gold를 Java 내부 API로 전달하고 Java는 MySQL에 versioned
projection으로 반영한다.

```text
ClickHouse Gold
  -> Airflow snapshot POST
  -> Java LOADING run
  -> 행 수·schema 검증
  -> ACTIVE 원자 전환
  -> Java Backend API
  -> 브라우저
```

Java는 `gold_run_id`를 unique key로 사용한다. 같은 run을 다시 받으면 이미
성공한 결과를 반환하며 새 행을 만들지 않는다. 적재 도중 장애가 발생해도
기존 `ACTIVE` run을 바꾸지 않는다.

#### 응답 계약

Java 요약 API는 값과 기준 시각을 함께 반환한다.

```json
{
  "data_freshness": "FRESH",
  "gold_run_id": "gold-20260727T071500Z-a1b2c3",
  "gold_generated_at": "2026-07-27T07:15:00.000Z",
  "last_synced_at": "2026-07-27T07:42:11.000Z",
  "items": [
    {"species": "water_deer", "observation_count": 42},
    {"species": "wild_boar", "observation_count": 17}
  ]
}
```

`data_freshness`는 현재 시각과 `gold_generated_at`의 차이로 계산한다.

### 9.5 S3 manifest 방식으로 확장하는 조건

다음 중 하나라도 성립하면 직접 HTTP JSON 전달을 versioned S3 export와
manifest 알림 방식으로 전환한다.

1. JSON payload가 `JAVA_GOLD_MAX_PAYLOAD_BYTES`에 근접하거나 초과한다.
2. Java 요청 timeout 안에 전송·검증을 완료하기 어렵다.
3. 여러 소비자가 같은 snapshot 파일을 독립적으로 받아야 한다.
4. 감사·재처리를 위해 전송 파일 자체를 장기 보존해야 한다.

## 10. Java Gold projection 구현 지침

1. `gold_projection_runs.gold_run_id`에 unique 제약을 둔다.
2. 새 run의 두 모델을 staging에 모두 적재하고 row count를 검증한다.
3. 한 MySQL 트랜잭션에서 새 run을 `ACTIVE`, 기존 run을 `SUPERSEDED`로
   전환한다.
4. 웹 조회는 항상 `ACTIVE` run만 사용하고 `gold_generated_at`과
   `last_synced_at`을 함께 반환한다.
5. `schema_version`이나 `columns`가 지원 범위와 다르면 자동으로 일부 컬럼을
   버리지 말고 전체 run을 거부한다.
6. 장치·기간을 합친 평균은 전달된 합계와 건수로 가중 계산한다.

## 11. 데이터 갱신 주기

| 데이터 | 갱신 방식 | 화면 |
| --- | --- | --- |
| 탐지 접수 상태 | 이벤트 기반, 수초~수분 | Java 최근 탐지 |
| AI 분석 결과 | 분석 완료 이벤트 기반 | Java 관측 상세 |
| ClickHouse Gold | Airflow/dbt 배치, 현재 매시 | 분석 원천 |
| Java Gold projection | dbt 성공 직후 HTTP snapshot | Java 요약 |
| 운영자 정정 | 승인 이벤트 후 Silver/Gold 재생성 | Java·Superset |

정확한 지연 목표는 운영 환경에서 SLO로 확정한다. 화면은 단순히 성공 여부만
표시하지 않고 다음 시각을 제공해야 한다.

- `source_updated_at` (관측 상태)
- `last_synced_at` (MySQL projection 반영)
- `gold_generated_at` (집계 기준)

## 12. 장애와 지연 시 화면 동작

| 상황 | 데이터 흐름 | 사용자 화면 |
| --- | --- | --- |
| Java Backend 중단 | 이벤트는 SQS에 보존 | 복구 후 순차 반영 |
| MySQL 중단 | Java Consumer 재시도, DLQ 정책 적용 | 운영 화면 일시 제한 |
| ClickHouse 중단 | 신규 Core 저장·Gold 생성·전달 중단 | Java는 MySQL의 마지막 `ACTIVE` Gold와 기준 시각 표시 |
| GPU 중단 | 분석 재시도 후 실패 이벤트 | 탐지는 표시하고 분석 실패 상태 표시 |
| dbt 실패 | Java 전달 task 미실행 | 이전 Gold와 Java `ACTIVE` run 유지 |
| Java 전달 실패 | Airflow가 같은 `gold_run_id`로 재시도 | 이전 `ACTIVE` run 유지 |
| Superset 중단 | Gold는 정상 | BI 화면만 제한, Java 요약은 정상 |
| 중복 이벤트 | Inbox에서 중복 제거 | 변화 없음 |
| 순서가 바뀐 이벤트 | `aggregate_version` 비교 | 완료 상태가 PENDING으로 되돌아가지 않음 |

ClickHouse 장애 중 운영 화면이 동작한다는 것은 MySQL projection이 관측 단위
상태를 이미 갖고 있기 때문이다. 신규 관측을 계속 분석하거나 ClickHouse를
완전히 대체한다는 의미는 아니다.

화면은 동기화 지연 기준을 넘으면 다음 상태를 명확히 표시한다.

```json
{
  "data_freshness": "STALE",
  "gold_generated_at": "2026-07-27T07:15:00.000Z",
  "message": "현재 최신 분석 데이터 동기화가 지연되고 있습니다."
}
```

## 13. 정합성과 재처리

### 13.1 식별 키

| 키 | 용도 |
| --- | --- |
| `event_id` | Edge 관측의 멱등성 |
| `analysis_run_id` | 같은 관측의 분석 실행과 재처리 구분 |
| `integration_event_id` | SQS 전달 중복 제거 |
| `aggregate_version` | 관측 상태 이벤트 순서 |
| `gold_run_id` | Gold 빌드 식별과 기준 시각 표시 |

### 13.2 이벤트 누락 reconcile

ClickHouse의 Bronze·작업 이벤트·run snapshot과 통합 이벤트 발행 결과를
주기적으로 대조한다.

- Bronze와 `PENDING`은 있는데 `OBSERVATION_RECEIVED` 발행 기록이 없으면 재발행
- 완료 snapshot과 `COMPLETED`는 있는데 `ANALYSIS_COMPLETED`가 없으면 재발행

통합 이벤트는 at-least-once 전달을 전제로 하므로 재발행은 정상 동작이다.

Gold HTTP 전달 실패는 Airflow task 상태와 재시도로 관리한다. 같은 DAG run의
재시도는 같은 `gold_run_id`를 사용하고, Java는 이미 활성화한 run을 멱등
성공으로 응답한다.

### 13.3 정정 반영

사용자 정정은 Java MySQL에 감사 이력으로 저장한다. 승인된 정정은
ClickHouse correction Silver에 append하고 dbt가 Gold를 재생성한다.

새 Gold snapshot이 Java에서 활성화되기 전까지 Java는 이전 정상 run을 계속
사용한다. Superset과 Java projection은 같은 dbt Gold 정의에서 나오지만
전달 시간 때문에 화면 갱신 시각은 잠시 다를 수 있다. 두 화면 모두 데이터
기준 시각을 표시한다.

## 14. 데이터 접근과 보안

- Java Event Consumer는 SQS에 접근한다.
- Java Gold Receiver는 인증된 내부 HTTP endpoint만 노출한다.
- Superset 계정(`superset_ro`)은 Gold 테이블의 `SELECT`만 가진다.
- Java Backend에는 ClickHouse 계정을 부여하지 않는다.
- Java MySQL에는 임베딩과 전체 Top-K 벡터를 저장하지 않고 웹용 Gold
  projection만 저장한다.
- 대표 이미지의 영구 public URL을 저장하지 않고 S3 key를 저장한다.
- 브라우저에 이미지를 보여줄 때 Java Backend가 권한 확인 후 presigned URL을
  발급한다.
- GPS가 민감한 종은 Gold 단계에서 격자 크기나 공개 정밀도를 별도로 적용한다.
- SQS는 암호화하고 IAM 권한을 서비스 단위로 분리한다.

## 15. 관찰 지표

### 이벤트 경로

- SQS oldest message age
- Java event consumer 성공·실패·재시도 건수
- DLQ message count
- `OBSERVATION_RECEIVED`부터 MySQL 반영까지의 지연
- `ANALYSIS_COMPLETED`부터 MySQL 반영까지의 지연

### 집계 경로

- dbt run 성공·실패와 실행 시간
- Gold 모델별 row count 추이
- Gold HTTP payload bytes와 모델별 row count
- Java Gold 전달 성공·실패·재시도 횟수
- Gold 생성부터 Java `ACTIVE` 전환까지의 지연
- Java의 현재 `ACTIVE` Gold snapshot age
- Superset query 실패율

## 16. 구현 단계

### 단계 0: 현재 구현

- FastAPI → ClickHouse Bronze
- Core Worker → GPU → run snapshot/Silver
- Airflow reconciliation → dbt Gold
- Superset → ClickHouse Gold read-only

### 단계 1: Gold 차원과 메타데이터

- Gold `device_id` 차원과 재집계 가능한 confidence 합계·건수 추가
- Gold grain 중복·필수값 dbt 테스트
- Airflow versioned Gold snapshot과 Java HTTP 전달
- Java 멱등 수신 계약과 MySQL `ACTIVE` projection

### 단계 2: 운영 이벤트 연동

- ClickHouse 통합 이벤트 원본·발행 이력 테이블
- `OBSERVATION_RECEIVED`, `ANALYSIS_COMPLETED`, `ANALYSIS_FAILED`
- SQS와 DLQ
- Java `core_ai_event_inbox`
- Java `core_observation_projection`

### 단계 3: 서비스 통합

- Java 최근 탐지·분석 상세 API
- Java MySQL Gold projection 조회 API
- Superset 초기 dashboard
- Java 웹 Superset Embedded SDK

### 단계 4: 팀별 격리와 정정

- 관측 데이터에 `team_id` 연결
- Gold에 `team_id` 차원 추가
- Superset RLS와 Guest Token
- Java 정정 승인 이벤트와 correction Silver

## 17. 컴포넌트별 담당 범위

| 담당 | 구현 범위 |
| --- | --- |
| Core AI/Data | 통합 이벤트 생성, SQS 발행, reconcile, Gold snapshot 전달 |
| Java Backend | SQS Consumer, inbox, 운영 projection, Gold 수신·활성화·조회 API |
| Web | 최신성·지연 상태 표시, 운영 화면, 임베디드 BI |
| Data/BI | dbt 모델, Gold schema, 데이터 품질 테스트, Superset dataset·dashboard |
| Infra | SQS/DLQ, ClickHouse 계정·권한, IAM, 모니터링, 백업 |

## 18. 완료 조건

- 같은 탐지 이벤트를 여러 번 보내도 Java 관측 행이 중복 생성되지 않는다.
- 분석 완료 이벤트가 먼저 도착하고 접수 이벤트가 나중에 도착해도 상태가
  `PENDING`으로 되돌아가지 않는다.
- Java가 중단된 동안 발생한 이벤트가 복구 후 모두 반영된다.
- dbt 또는 Gold 전달 실패 시 Java의 이전 `ACTIVE` run이 유지된다.
- 같은 `gold_run_id`를 여러 번 전송해도 MySQL 행이 중복 생성되지 않는다.
- 두 Gold 모델의 적재와 검증이 끝나기 전에는 새 run이 활성화되지 않는다.
- Java 요약 화면과 Superset 차트가 같은 기간·차원에서 동일한 숫자를 보여준다.
- ClickHouse를 일시 중단해도 Java는 마지막 Gold snapshot과 기준 시각을
  반환한다.
- MySQL에 임베딩과 AI 원문이 저장되지 않는다.

## 19. 구현 전 확정할 항목

- SQS queue와 DLQ의 보존 기간 및 최대 재시도 횟수
- Java 요약 BI에 필요한 화면과 쿼리 목록
- 운영 화면의 허용 동기화 지연
- `team_id`를 Edge, 장치 registry 또는 Java MySQL 중 어디서 결합할지
- Gold의 장기 retention과 incremental materialization 전환 기준
- 정정 이벤트 승인자와 correction Silver 계약

## 부록 A: 대용량 전환 구성요소

현재 직접 HTTP payload가 [9.5](#95-s3-manifest-방식으로-확장하는-조건)의
조건에 도달하면 다음 구성요소를 도입한다.

| 구성요소 | 위치 | 역할 |
| --- | --- | --- |
| Gold 파일 export task | Airflow | JSONL/Parquet 생성 |
| `bi-exports/` S3 prefix | 인프라 | versioned 파일과 manifest 저장 |
| manifest checksum | Core AI/Java | 파일 무결성 검증 |
| `GOLD_REFRESHED` 알림 | SQS | Java에 manifest 위치 통지 |
