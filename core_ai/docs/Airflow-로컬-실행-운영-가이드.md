# Airflow 로컬 실행·운영 가이드

## 1. 목적

Airflow는 Core AI의 온라인 추론 요청을 처리하지 않는다. 이미 ClickHouse에
기록된 운영 결과를 정합화하고, dbt로 Silver/Gold를 생성·검증한 뒤 검증된
Gold snapshot을 Java 내부 API로 전달하는 배치 오케스트레이터이다.

루트 `docker-compose.yml`이 `airflow/docker-compose.yml`을 include하므로,
ClickHouse와 Core API/Worker, Airflow는 모두 하나의 `core_ai` Compose
프로젝트에 속한다. GPU 추론 VM과 Java/MySQL은 별도 배포 경계를 유지한다.

## 2. 저장소 경계

| 저장소 | 저장 데이터 | 사용 주체 |
| --- | --- | --- |
| ClickHouse | Bronze 원본 이벤트, Silver 정규화 결과, Gold 집계, Re-ID gallery와 처리 snapshot | Core API/Worker, dbt, Airflow task |
| Airflow PostgreSQL | DAG run, task instance, retry, scheduler heartbeat, UI 사용자와 연결 정보 | Airflow 내부 구성 요소 |
| Java MySQL | 로그인·계정·팀·장치 및 Java 화면용 Gold projection | Java Backend |

Airflow PostgreSQL은 업무 데이터의 이중화나 장애 대비 복제본이 아니다.
ClickHouse의 Bronze/Silver/Gold 행을 저장하지 않으며 Java에서도 조회하지
않는다.

Airflow 3.3의 운영용 metadata backend는 PostgreSQL 또는 MySQL이다.
ClickHouse는 지원 대상이 아니며, task 상태와 heartbeat처럼 작은 행을 자주
갱신하고 트랜잭션 일관성이 필요한 workload에도 맞지 않는다. 팀이 운영
MySQL을 제공한다면 `airflow` 전용 database와 최소 권한 계정을 만든 뒤
`AIRFLOW__DATABASE__SQL_ALCHEMY_CONN`을 교체할 수 있다. Core AI 로컬
환경에서는 의존성과 장애 범위를 분명히 하기 위해 전용 PostgreSQL 컨테이너를
사용한다.

## 3. 구성 요소

| Compose 서비스 | 역할 | 외부 포트 |
| --- | --- | --- |
| `airflow-api-server` | UI와 REST API | `8080` |
| `airflow-scheduler` | 스케줄 판정과 task 실행 요청 | 없음 |
| `airflow-dag-processor` | DAG 파일 parse와 직렬화 | 없음 |
| `airflow-postgres` | Airflow 전용 metadata DB | 없음 |
| `airflow-init` | metadata migration, 관리자 생성, volume 권한 초기화 | 없음 |

로컬 v0는 `LocalExecutor`를 쓴다. 별도 Redis/Celery를 두지 않으면서 task를
병렬 실행할 수 있고, 현재 하나의 DAG와 작은 처리량에 충분하다. 여러
scheduler/worker 노드로 확장할 때는 실행기와 메시지 브로커를 별도 설계한다.

## 4. 최초 실행

PowerShell:

```powershell
Copy-Item airflow/.env.example airflow/.env
docker compose up -d --build
docker compose ps
```

Bash:

```bash
cp airflow/.env.example airflow/.env
docker compose up -d --build
docker compose ps
```

`airflow/.env`의 기본값은 로컬 개발 전용이다. 공유 환경이나 서버에 배포하기
전에 다음 값을 독립적인 난수로 교체한다.

- `AIRFLOW_POSTGRES_PASSWORD`
- `AIRFLOW_ADMIN_PASSWORD`
- `AIRFLOW_FERNET_KEY`
- `AIRFLOW_JWT_SECRET`
- Java 전달을 활성화할 경우 `JAVA_GOLD_API_KEY`

`airflow-init`가 정상 종료된 뒤 API server, scheduler, DAG processor가
기동된다. init 컨테이너의 `Exited (0)` 상태는 실패가 아니라 정상 완료이다.

## 5. 상태 확인

Airflow UI:

```text
http://localhost:8080
```

로컬 기본 계정은 `airflow`/`airflow`이다.

서비스와 metadata 상태:

```bash
docker compose ps
curl http://localhost:8080/api/v2/monitor/health
docker compose exec -T airflow-scheduler airflow dags list
docker compose exec -T airflow-scheduler airflow dags list-import-errors
```

정상 조건은 다음과 같다.

- API server, scheduler, DAG processor와 PostgreSQL이 `healthy`
- health 응답의 `metadatabase`, `scheduler`, `dag_processor`가 `healthy`
- `core_ai_elt`가 DAG 목록에 존재
- DAG import error가 없음

## 6. DAG 실행 계약

`core_ai_elt`는 `Asia/Seoul` 기준 매시 15분에 실행되고, catchup은 하지
않으며 동시에 하나의 run만 허용한다.

```text
reconcile_operational_results
  -> dbt build --project-dir /opt/airflow/dbt --target clickhouse
  -> deliver_gold_to_java
```

1. reconciliation은 불변 analysis snapshot과 Silver를
   `analysis_run_id`로 대조하여 누락된 행만 replay한다.
2. dbt는 Silver/Gold 모델을 생성하고 schema/data test를 실행한다.
3. 모든 dbt test가 성공해야 동일 DAG run ID에서 결정한 Gold snapshot을
   Java 내부 API로 전달한다.
4. `JAVA_GOLD_DELIVERY_ENABLED=false`이면 세 번째 task는 외부 호출 없이
   `SKIPPED` 결과를 반환한다. 로컬 기본값은 비활성이다.

수동 실행:

```bash
docker compose exec -T airflow-scheduler \
  airflow dags trigger core_ai_elt
```

특정 run ID를 부여해야 할 때:

```bash
docker compose exec -T airflow-scheduler \
  airflow dags trigger core_ai_elt --run-id manual__verification_001
```

## 7. Java 전달 활성화

`airflow/.env`에서 다음 값을 설정하고 Airflow 서비스를 재생성한다.

```dotenv
JAVA_GOLD_DELIVERY_ENABLED=true
JAVA_GOLD_BASE_URL=http://java-backend:8080
JAVA_GOLD_API_KEY=<shared-secret>
```

Java Backend가 같은 Compose network에 없다면 Docker 컨테이너에서 접근 가능한
DNS 이름 또는 주소를 사용해야 한다. Windows/macOS 로컬 호스트의 Java
서비스라면 환경에 따라 `host.docker.internal`을 사용할 수 있다.

```bash
docker compose up -d --build \
  airflow-init airflow-api-server airflow-scheduler airflow-dag-processor
```

전달 계약, 멱등키와 staging/activate 규칙은
[Java Gold 스냅샷 연동 계약](Java-Gold-스냅샷-연동-계약.md)을 따른다.

## 8. 로그와 실패 처리

```bash
docker compose logs --tail 200 airflow-scheduler
docker compose logs --tail 200 airflow-dag-processor
docker compose logs --tail 200 airflow-api-server
```

- reconciliation 실패: dbt와 Java 전달을 실행하지 않는다. ClickHouse
  접속과 snapshot schema를 먼저 확인한다.
- dbt build/test 실패: 잘못된 Gold를 Java에 전달하지 않는다. 실패 모델과
  test를 수정한 뒤 같은 run을 clear/retry하거나 새 run을 실행한다.
- Java 전달 실패: ClickHouse Gold는 유효하다. 같은 DAG run의 retry는 같은
  `gold_run_id`를 사용하며, Java는 기존 `ACTIVE` snapshot을 계속 제공한다.
- scheduler만 재시작: metadata DB에 상태가 남으므로 기존 run을 이어서
  판단할 수 있다.

## 9. 볼륨과 종료

| 볼륨 | 내용 |
| --- | --- |
| `core_ai_airflow_postgres_data` | Airflow metadata |
| `core_ai_airflow_logs` | task/component 로그 |
| `core_ai_airflow_dbt_target` | dbt compiled artifact |
| `core_ai_airflow_dbt_logs` | dbt 로그 |

일반 종료는 데이터를 보존한다.

```bash
docker compose down
```

`docker compose down -v`는 Airflow 실행 이력뿐 아니라 같은 프로젝트의
ClickHouse volume까지 삭제하므로 초기화가 명확히 필요한 경우가 아니면
사용하지 않는다.

## 10. 운영 전 확인 사항

- 기본 계정과 모든 개발용 secret 교체
- Airflow metadata DB 정기 backup과 migration 전 backup
- scheduler heartbeat, task 실패, retry 초과, Silver replay 지연 경보
- Airflow PostgreSQL을 외부에 노출하지 않고 전용 계정에만 권한 부여
- DAG 및 이미지 version 고정과 배포 전 import error/dbt test 확인
- 운영 규모에 맞는 metadata DB connection pool 또는 PgBouncer 검토
- Java Gold 전달 TLS, 인증, timeout과 payload 제한 검증
