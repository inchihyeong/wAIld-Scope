# 운영 DB·BI 아키텍처 결정

> 상태: 채택
>
> 결정일: 2026-07-27
>
> 개정일: 2026-07-28 (Java MySQL용 versioned Gold projection 채택)
>
> 적용 범위: Core AI, Java 운영 서비스, ClickHouse DW, Superset

## 1. 결정 요약

시스템의 저장소는 데이터 성격에 따라 나눈다.

| 영역 | 저장소/서비스 | 소유 데이터 |
| --- | --- | --- |
| 이미지 | Amazon S3 | 원본·crop·대표 이미지 |
| Core AI 및 DW | ClickHouse | 관측 원문, 작업 이벤트, 추론 snapshot, Silver/Gold, Re-ID 벡터·계보 |
| Java 운영 서비스 | MySQL | 로그인·계정·팀·장치, 사용자 검토·정정, 웹용 관측·Gold projection |
| BI | Apache Superset | ClickHouse Gold 읽기 전용 시각화 |

이 저장소의 Python Core AI는 PostgreSQL/MySQL에 의존하지 않는다. Java
서비스의 MySQL은 별도 애플리케이션이 소유한다. 두 시스템은 동일한 DB
테이블을 공동 수정하지 않는다.

**집계는 ClickHouse Gold 한 곳에서만 계산한다.** Airflow가 검증된 Gold
snapshot을 Java 내부 API로 전달하고 Java는 웹 제공용 versioned projection을
MySQL에 저장한다. MySQL은 같은 집계를 다시 계산하는 두 번째 DW가 아니다.

| 질의 성격 | 저장소 |
| --- | --- |
| 단건 조회·목록·정렬·페이지네이션 | MySQL |
| 기간·차원별 집계 | ClickHouse Gold |

## 2. 전체 흐름

```mermaid
flowchart LR
    Edge[Jetson] -->|관측 이벤트| API[Core FastAPI]
    Edge -->|대표 이미지| S3[S3]
    API --> CH[(ClickHouse)]
    CH --> Bronze[Bronze]
    Bronze --> Silver[dbt Silver]

    Worker[단일 Core Worker] -->|presigned URL| GPU[외부 GPU VM]
    GPU -->|BioCLIP 2.5 + MiewID| Worker
    Worker --> CH
    Silver --> Gold[dbt Gold]

    API -->|OBSERVATION_RECEIVED| Queue[SQS / Integration Events]
    Worker -->|ANALYSIS_COMPLETED / FAILED| Queue

    User[사용자] --> Web[Java 웹]
    Web --> Java[Java Backend]
    Queue --> Java
    Java --> MySQL[(MySQL 운영 DB)]

    Gold -->|Airflow versioned snapshot POST| Java
    Web -->|향후 Embedded SDK| Superset[Superset]
    Superset -->|superset_ro 읽기 전용| Gold
    Java -->|향후 Guest Token/RLS| Superset
```

Gold snapshot은 관측 상태 SQS 이벤트와 섞지 않는다. dbt 검증 성공 뒤 Airflow
HTTP task가 별도 `gold_run_id`로 전달한다.

## 3. Java 웹이 데이터를 보는 방법

브라우저가 MySQL이나 ClickHouse에 직접 연결하지 않는다.

### 운영 화면

로그인, 계정, 팀, 장치, 명령, 검토·정정과 최근 AI 처리 상태 화면은 다음
경로를 사용한다.

```text
브라우저 -> Java Backend API -> MySQL
```

### BI 화면

초기 시연에서는 Superset 웹페이지를 별도로 연다.

```text
브라우저 -> Superset -> ClickHouse Gold
```

제품 통합 단계에서는 Java 웹 안에 Superset Embedded SDK로 대시보드를
표시한다.

```text
브라우저 -> Java Backend에서 Guest Token 발급
브라우저 -> 임베디드 Superset
Superset -> ClickHouse Gold
```

### 요약 BI 화면

Java 웹 첫 화면의 작은 통계(오늘의 관측 수, 주요 종 등)는 Java Backend가
MySQL의 마지막 `ACTIVE` Gold projection을 조회한다.

```text
ClickHouse Gold -> Airflow HTTP snapshot -> Java MySQL ACTIVE projection
브라우저 -> Java Backend API -> MySQL
```

Java MySQL에 projection을 두는 이유는 세 가지다.

- Java 웹의 조회와 ClickHouse 가용성을 분리한다.
- Java 팀이 익숙한 MySQL 조회·권한·트랜잭션 안에서 웹을 제공한다.
- `gold_run_id` 단위 원자 전환으로 절반만 반영된 집계를 노출하지 않는다.

일반적인 기간·종·지역별 BI 차트는 Superset이 담당한다. Java는 첫 화면
요약과 제품 고유 화면을 MySQL projection으로 조회한다. 두 경로의 계산
정의는 ClickHouse/dbt Gold 하나이며 실제 노출 시점은 전달 지연만큼 다를 수
있으므로 `gold_generated_at`을 함께 표시한다.

## 4. 데이터 소유권

### MySQL

사용자 또는 운영자가 만들고 자주 수정하는 데이터를 저장한다.

- `users`
- `teams`
- `team_members`
- `devices`
- `control_sessions`
- `robot_commands`
- `alert_rules`
- `observation_corrections`
- `identity_review_tasks`
- `identity_merge_requests`
- `core_ai_event_inbox`
- `core_observation_projection`

Core AI projection은 Java가 소유하는 **관측 단위** 웹 조회 모델이다. AI 원본,
전체 실행 이력과 임베딩을 보관하는 용도로 사용하지 않는다.

MySQL에 두지 않는 것:

- 임베딩과 Top-K 후보 벡터
- 분석 실행 전체 이력
- Bronze 원문

웹용 Gold projection은 `gold_projection_runs`와 제한된 요약 테이블로
versioned 저장한다. MySQL에서 Gold 지표를 다시 계산하지 않는다.

### ClickHouse

시간에 따라 계속 쌓이고 분석되는 데이터를 저장한다.

- Jetson 관측 원문
- Core AI 작업 상태 이벤트
- 모델 실행 snapshot
- 종 분류와 개체 매칭 결과
- GPS 관측 이력
- Re-ID 임베딩과 병합 계보
- Bronze/Silver/Gold 분석 모델

### Superset

Superset은 업무 데이터의 원본 저장소가 아니다. 차트, dashboard, dataset,
권한 같은 Superset 자체 메타데이터만 별도 metadata DB에 저장한다. 업무
데이터 연결 계정에는 ClickHouse Gold 읽기 권한만 준다.

## 5. 잘못된 데이터 정정

Superset Alert Webhook은 조건 충족 알림을 외부 HTTP endpoint로 보내는
기능이다. 사용자가 차트의 업무 데이터를 직접 수정하는 writeback 계약으로
사용하지 않는다.

정정은 Java 운영 화면에서 받는다.

```mermaid
sequenceDiagram
    participant User as 운영자
    participant Java as Java Backend
    participant MySQL
    participant CH as ClickHouse
    participant dbt
    participant BI as Superset

    User->>Java: 잘못된 종/개체/위치 정정 제출
    Java->>MySQL: 정정 이력과 승인자 저장
    MySQL-->>CH: Outbox/CDC 또는 배치 동기화
    CH->>dbt: Silver correction과 원본 결합
    dbt->>CH: 수정 반영 Gold 생성
    BI->>CH: Gold 재조회
```

Bronze와 AI 원본 판단은 덮어쓰지 않는다. 정정은 다음 감사 필드를 가진
append-only 이벤트로 전달한다.

| 필드 | 의미 |
| --- | --- |
| `correction_id` | 정정 식별자 |
| `event_id` | 대상 관측 |
| `field_name` | 종, 개체 ID, GPS, 유효 여부 등 |
| `original_value` | 정정 전 값 |
| `corrected_value` | 승인된 값 |
| `reason` | 수정 이유 |
| `corrected_by` | 작업자 |
| `corrected_at` | 작업 시각 |
| `version` | 같은 대상의 정정 순서 |
| `status` | `PENDING`, `APPROVED`, `REJECTED` |

ClickHouse에는 후속 단계에서 `silver_observation_corrections`를 만들고 Gold가
최신 `APPROVED` 값을 우선 사용하도록 한다.

## 6. 접근 권한 원칙

Gold를 읽는 소비자마다 전용 read-only 계정을 만든다.

| 계정 | 사용자 | 권한 |
| --- | --- | --- |
| `superset_ro` | Superset | Gold 테이블 `SELECT` |

- Java Backend에는 ClickHouse 계정을 부여하지 않는다.
- Airflow만 Gold를 읽고 인증된 Java 내부 API로 전달한다.
- Superset 계정은 Bronze, Silver, 작업 이벤트, 임베딩 원본에 접근할 수 없다.
- Bronze, 작업 이벤트, 임베딩 원본은 Superset dataset으로 공개하지 않는다.
- 기본 dataset은 Gold 테이블로 제한한다.
- 팀별 서비스 적용 전에 Gold에 `team_id`, 필요 시 `device_id` 차원을 추가하고
  `observed_date`와 함께 유지한다.
- Java 웹 임베딩 시 Guest Token에 팀별 Row Level Security 조건을 넣는다.
- Superset metadata DB와 Java 업무 MySQL schema는 분리한다.
- Alert Webhook은 이상 징후 알림이나 검토 작업 생성에만 사용한다.

## 7. 현재 구현과 다음 단계

현재 구현된 범위:

- ClickHouse-only Core API/Worker 운영 경로
- ClickHouse Bronze/Silver/Gold
- Re-ID exact 검색과 merge 계보
- Airflow snapshot reconciliation
- dbt Gold 일별 종·GPS 격자 집계
- dbt 성공 후 versioned Gold snapshot 생성과 Java HTTP 전달 task
- Gold 전달 schema·멱등성·payload 크기 제한
- 로컬·시연용 Superset 별도 Compose
- ClickHouse Gold 전용 read-only 계정과 `Core AI Gold` datasource
- 일별 종·지역 Gold dataset 자동 등록

아직 구현하지 않은 범위:

- SQS 통합 이벤트와 Java event inbox
- Java 관측 운영 projection
- Java의 Gold snapshot 수신 endpoint와 MySQL `ACTIVE` projection
- Java/MySQL 정정 API와 outbox/CDC
- `silver_observation_corrections`
- 시연용 Superset chart와 초기 dashboard
- Java 웹 Embedded SDK/Guest Token
- 팀별 `team_id` 차원과 RLS

도입 순서는 다음과 같다.

1. Gold 차원과 Airflow Gold snapshot 전달 계약을 먼저 고정한다.
2. 관측 접수·분석 완료 통합 이벤트와 Java 운영 projection을 연결한다.
3. Java Gold Receiver와 MySQL versioned projection으로 요약 BI를 연결한다.
4. 시연용 종·지역·개체 대시보드를 만든다.
5. Java 서비스가 준비되면 Guest Token과 팀별 RLS를 연결한다.
6. 정정 UI가 필요해지면 MySQL outbox와 correction Silver/Gold를 추가한다.

## 8. 직접 HTTP 전달 재검토 조건

이 결정은 다음 상황에서 다시 검토한다.

- HTTP snapshot이 설정된 최대 payload 크기에 근접하거나 초과
- Java timeout 안에 전송·검증이 완료되지 않음
- 여러 소비자에게 같은 snapshot 파일을 제공해야 함
- 전달 파일 자체의 장기 보관이 감사 요건이 됨

위 조건에서는 S3 JSONL/Parquet export와 manifest 알림으로 확장한다.

로컬 실행과 운영 전환 조건은
[Superset 배포·연동 가이드](Superset-배포-연동-가이드.md)에 정리한다.
관측부터 Java와 Superset 화면까지의 상세 경로는
[BI 데이터 흐름 설계서](BI-데이터-흐름-설계서.md)를 따른다.
