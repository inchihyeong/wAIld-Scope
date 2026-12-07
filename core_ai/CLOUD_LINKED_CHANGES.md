# Cloud-linked Core AI 변경 사항

이 패키지는 원본 Core AI의 애플리케이션 코드, Airflow DAG, dbt 모델,
Superset 구성, 일일 보고서 및 Re-ID 구조를 유지한다. 배포 경계만 다음과
같이 변경했다.

## 변경된 실행 경계

```text
image-analysis-queue -> 로컬 sqs-ingestion -> ClickHouse Cloud
                                      -> core-worker -> 로컬 GPU
                                      -> detection-sink

telemetry-queue -> 클라우드 Go telemetry-ingestion -> ClickHouse Cloud

Airflow -> dbt -> ClickHouse Cloud -> Gold/리포트
Superset ---------------------------> ClickHouse Cloud Gold
```

- 루트 Compose의 로컬 `clickhouse` 컨테이너와 로컬 데이터 볼륨을 제거했다.
- 원본 `app/clickhouse.py`의 DDL을 그대로 호출하는 `clickhouse-init` 일회성
  서비스를 추가했다.
- 원본 Python `sqs-consumer`와 텔레메트리 코드/API는 삭제하지 않았다.
  다만 Go 수집기와 중복 소비하지 않도록 `legacy-ingestion` 프로필로 이동했다.
- Airflow, dbt, Superset은 외부 ClickHouse Cloud TLS 엔드포인트를 사용한다.
- 저장소에 포함돼 있던 실제 `.env` 파일은 제거했다. 각 `.env.example`을
  복사하고 값을 입력해야 한다.

## 1. 환경 파일 준비

```bash
cp .env.example .env
cp airflow/.env.example airflow/.env
cp superset/.env.example superset/.env
```

루트 `.env`와 `airflow/.env`에는 동일한 ClickHouse Cloud 접속 정보를 넣는다.
`CLICKHOUSE_HOST`에는 `https://`를 붙이지 않는다.

```dotenv
CLICKHOUSE_HOST=xxxx.ap-northeast-2.aws.clickhouse.cloud
CLICKHOUSE_PORT=8443
CLICKHOUSE_DATABASE=core_ai
CLICKHOUSE_USERNAME=default
CLICKHOUSE_PASSWORD=...
CLICKHOUSE_SECURE=true
```

ClickHouse Cloud의 IP access list에는 로컬 PC의 공인 IP를 등록해야 한다.

## 2. 스키마 초기화 및 Core AI 시작

```bash
docker compose run --rm clickhouse-init
docker compose up -d --build
```

일반 `docker compose up`에도 `clickhouse-init`이 선행되며, 모든 DDL이
`CREATE ... IF NOT EXISTS`이므로 반복 실행해도 안전하다. 초기화 계정에는
`core_ai` 데이터베이스에 대한 CREATE/ALTER 권한이 필요하다.

기본 실행에는 `sqs-consumer`가 포함되지 않는다. 이미지 큐는
`sqs-ingestion`이 소비하고, 텔레메트리 큐는 클라우드 Go 서비스가 소비한다.

기존 통합 소비기를 재현해야 할 때만 다음을 사용한다.

```bash
docker compose --profile legacy-ingestion up sqs-consumer
```

이때 Go 텔레메트리 수집기는 반드시 중지하거나 `TELEMETRY_QUEUE_URL`을 비워
두어야 한다.

## 3. Airflow와 dbt

원본 Airflow DAG와 dbt 모델은 유지된다. Airflow 컨테이너는
`airflow/.env`의 ClickHouse Cloud 접속 정보를 사용한다.

```bash
docker compose up -d airflow-postgres airflow-init airflow-api-server \
  airflow-scheduler airflow-dag-processor
```

직접 dbt를 실행할 때도 동일한 환경변수가 필요하다.

```bash
export CLICKHOUSE_HOST=xxxx.ap-northeast-2.aws.clickhouse.cloud
export CLICKHOUSE_PORT=8443
export CLICKHOUSE_DATABASE=core_ai
export CLICKHOUSE_USERNAME=default
export CLICKHOUSE_PASSWORD='...'
export CLICKHOUSE_SECURE=true

dbt build --project-dir dbt --profiles-dir dbt --target clickhouse
```

## 4. Superset

Superset은 별도 Compose 프로젝트로 실행한다. `superset/.env`에 native TLS
포트 `9440`과 HTTPS 포트 `8443`을 함께 설정한다.

```bash
cd superset
cp .env.example .env
docker compose up -d --build
```

`clickhouse-bi-init`은 Cloud에 읽기 전용 계정을 만들고 종료한다. Superset
본체는 `superset_ro` 계정으로만 Gold 테이블을 조회한다.
