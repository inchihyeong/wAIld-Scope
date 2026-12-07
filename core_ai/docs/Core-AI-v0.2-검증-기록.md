# Core AI v0.2 검증 기록

> 검증일: 2026-07-27
>
> 대상: ClickHouse-only Core AI, Re-ID, reconciliation, dbt 메달리온

## 1. 감사에서 확인한 불일치

감사 시작 시 온라인 API와 Worker는 이미 ClickHouse-only로 변경되어 있었지만,
다음 PostgreSQL 전용 코드와 설명이 남아 있었다.

- `app/db.py`, `app/models.py`
- PostgreSQL을 읽는 `app/reconciliation.py`
- Airflow DAG의 PostgreSQL session 생성
- 루트 Compose의 pgvector/PostgreSQL 서비스
- SQLAlchemy·psycopg 의존성
- PostgreSQL queue·snapshot을 설명하는 README와 시스템 명세

그 상태에서는 Core 설정에 `postgres_dsn`이 없기 때문에 Airflow
reconciliation이 `app.db`를 import하는 시점에 실패할 수 있었다.

## 2. 정리한 내용

- Core API, Worker, snapshot, Silver replay를 ClickHouse-only로 통일
- PostgreSQL 서비스와 Python 전용 의존성 제거
- 작업 상태를 `core_ai_analysis_job_events` append 이벤트로 관리
- 실행 결과를 `core_ai_analysis_run_snapshots` 불변 snapshot으로 관리
- 같은 밀리초 상태 변경을 구분하도록 `event_sequence` 추가
- Worker 중단 시 lease가 지난 `PROCESSING` run 회수
- 재시도 시 자기 event의 gallery embedding을 후보에서 제외
- 최종 모델 실패도 `FAILED` snapshot으로 조회·replay 가능하게 기록
- Airflow가 누락 snapshot만 Silver로 replay
- Java 운영 MySQL과 Superset BI의 데이터 소유권을 별도 문서로 확정

## 3. 실행 검증

### Python

```text
ruff check app tests airflow
All checks passed

pytest -q
4 passed
```

### Docker Compose

루트 Compose를 새로 빌드했으며 다음 세 서비스가 정상 실행됐다.

- `clickhouse`
- `core-api`
- `core-worker`

기존 PostgreSQL 컨테이너는 제거했지만 기존 Docker volume은 삭제하지 않았다.

### API와 Worker

감사용 고정 이벤트:

```text
event_id = 50000000-0000-0000-0000-000000000027
```

확인 결과:

```text
POST 수신       -> RECEIVED
Worker 처리     -> COMPLETED
종              -> dog / CONFIRMED
개체 판단       -> NEW
중복 POST       -> duplicate=true
```

동일 이벤트 재전송 후 ClickHouse 행 수:

```text
Bronze          1
job events      3  (PENDING -> PROCESSING -> COMPLETED)
run snapshot    1
Silver result   1
```

작업 이벤트 순서:

```text
PENDING     attempt=0 event_sequence=0
PROCESSING  attempt=1 event_sequence=11
COMPLETED   attempt=1 event_sequence=13
```

### Reconciliation

감사 이벤트의 snapshot과 Silver가 모두 존재해 replay 대상은 0건이었다.

```json
{"checked": 0, "already_present": 0, "replayed": 0}
```

단위 테스트에서는 Silver에 없는 snapshot만
`write_source=RECONCILIATION`으로 기록하는 것을 확인했다.

### dbt

실제 ClickHouse에 대해 dbt build를 실행했다.

```text
PASS=7
WARN=0
ERROR=0
```

검증 범위:

- `silver_observations` view
- `gold_daily_species_metrics` table
- `gold_daily_species_regions` table
- not-null data test 4개

## 4. 아직 증명되지 않은 것

- 실야생동물 라벨셋 기반 Re-ID 정확도와 threshold
- 여러 Core Worker 또는 여러 API 인스턴스의 동시성 안전성
- 장기간 장애·대량 backlog에서의 lease/replay 처리량
- MySQL 사용자 정정 → ClickHouse correction Silver 동기화
- Superset dashboard, Guest Token, 팀별 Row Level Security
- Gold의 장기 retention과 incremental materialization

v0는 단일 API·단일 Worker 시연 구성을 기준으로 한다. Worker를 여러 개
실행하기 전에는 keyed broker/consumer group을 추가해야 한다.
