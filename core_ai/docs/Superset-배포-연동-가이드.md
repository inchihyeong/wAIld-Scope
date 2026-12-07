# Superset 배포·연동 가이드

> 상태: 로컬·시연용 구현 완료
>
> 기준 버전: Apache Superset 6.1.0, clickhouse-connect 0.15.1, ClickHouse 25.8
>
> 적용 범위: ClickHouse Gold 조회와 BI 대시보드 제작

## 1. 목적과 책임 경계

Superset은 Core AI의 분석 결과를 시각화한다. 업무 원본 저장소나 운영 데이터
수정 도구로 사용하지 않는다.

| 구성 요소 | 책임 |
| --- | --- |
| Java Backend + MySQL | 로그인, 계정, 팀, 장치, 권한, 정정 요청과 승인 |
| Core AI + ClickHouse | 관측 원본, AI 결과, Re-ID, Bronze/Silver/Gold |
| Superset | ClickHouse Gold 읽기 전용 조회, chart, dashboard |
| Superset metadata DB | Superset 사용자, 연결, dataset, chart, dashboard 설정 |

현재 Compose의 metadata DB는 SQLite다. 한 대에서 기능을 검증하는 로컬·시연
구성이며 다중 인스턴스나 운영 배포를 위한 구성이 아니다. 운영에서는 Superset
metadata DB를 전용 PostgreSQL/MySQL로 바꾸고 Redis/Celery, HTTPS, CSP,
비밀 관리와 백업 정책을 추가한다.

## 2. 구성

```mermaid
flowchart LR
    dbt[dbt] -->|table 생성·갱신| Gold[(ClickHouse Gold)]
    InitCH[clickhouse-bi-init] -->|read-only 계정·GRANT| Gold
    InitSS[superset-init] -->|metadata migration·admin·datasource·dataset| Meta[(SQLite volume)]
    Superset[Superset :8088] --> Meta
    Superset -->|superset_ro / SELECT only| Gold
    Browser[브라우저] --> Superset
```

`superset/docker-compose.yml`에는 다음 서비스가 있다.

| 서비스 | 역할 | 수명 |
| --- | --- | --- |
| `clickhouse-bi-init` | BI 계정 생성·비밀번호 동기화·Gold 권한 부여 | 초기화 후 종료 |
| `superset-init` | metadata migration, 관리자, 연결과 dataset 등록 | 초기화 후 종료 |
| `superset` | 웹 UI와 SQL/차트 실행 | 상시 실행 |

Superset은 루트 Compose가 만든 `${CORE_AI_NETWORK}` 외부 네트워크를 사용한다.
기본 네트워크 이름은 `core_ai_default`다.

## 3. 자동 등록 범위

초기화는 `Core AI Gold` 데이터베이스 연결과 다음 두 dataset을 멱등적으로
등록한다.

| dataset | 주요 용도 |
| --- | --- |
| `core_ai.gold_daily_species_metrics` | 관측일·종별 관측 수, 개체 수, 평균 confidence |
| `core_ai.gold_daily_species_regions` | 관측일·종·GPS 격자별 출현 집계 |

ClickHouse 계정에는 위 두 테이블의 `SELECT`만 부여한다. Bronze, Silver,
작업 이벤트, Re-ID 임베딩과 gallery에는 권한을 부여하지 않는다.

## 4. 사전 조건

1. Docker가 실행 중이어야 한다.
2. 루트 Compose의 ClickHouse가 먼저 실행 중이어야 한다.
3. dbt가 두 Gold 테이블을 생성한 상태여야 한다.

```bash
docker compose up -d --build
dbt build --project-dir dbt --profiles-dir dbt --target clickhouse
```

Airflow 환경에서는 `core_ai_elt` DAG가 reconciliation 후 같은 dbt build를
수행한다.

## 5. 최초 실행

저장소 루트에서 환경 파일을 만든다.

PowerShell:

```powershell
Copy-Item superset/.env.example superset/.env
```

Bash:

```bash
cp superset/.env.example superset/.env
```

`superset/.env`의 다음 값을 반드시 교체한다.

- `SUPERSET_SECRET_KEY`: 42자 이상의 무작위 값
- `SUPERSET_ADMIN_PASSWORD`: 관리자 비밀번호
- `CLICKHOUSE_BI_PASSWORD`: Gold 읽기 계정 비밀번호
- `CLICKHOUSE_ANALYST_PASSWORD`: 전체 DW 읽기 계정 비밀번호
- 필요 시 `SUPERSET_ADMIN_USERNAME`, `CORE_AI_NETWORK`

ClickHouse 읽기 계정은 용도별로 분리한다.

| 계정 | 권한 | 용도 |
| --- | --- | --- |
| `superset_ro` | `core_ai.gold_*`의 `SELECT` | 운영 BI chart와 dashboard |
| `analyst_ro` | `core_ai.*`의 `SELECT` | Bronze/Silver/Gold 개발·정합성 분석 |

두 계정 모두 쓰기 권한이 없다. `gold_*` prefix wildcard grant는 이후 생성되는
Gold 모델에도 적용되므로 새 Gold 테이블을 추가할 때마다 GRANT 목록을 수동으로
고치지 않는다. Superset dashboard 연결에는 `superset_ro`를 사용하고,
`analyst_ro`는 SQL Lab이나 외부 SQL client에서 데이터 계보와 원본을 조사할
때만 사용한다.

그 다음 별도 Compose를 실행한다.

```bash
docker compose --env-file superset/.env -f superset/docker-compose.yml up -d --build
```

접속 주소는 `http://localhost:8088`이다.

## 6. 검증

컨테이너 상태:

```bash
docker compose -f superset/docker-compose.yml ps -a
```

정상 상태는 다음과 같다.

- `clickhouse-bi-init`: `Exited (0)`
- `superset-init`: `Exited (0)`
- `superset`: `Up (healthy)`

웹 health:

```bash
curl http://localhost:8088/health
```

응답은 `OK`여야 한다.

초기화 로그:

```bash
docker compose -f superset/docker-compose.yml logs --no-color superset-init
```

로그에서 `Creating database reference for Core AI Gold` 또는 기존 연결 갱신과
두 `dataset=core_ai...` 행을 확인한다.

Superset 내부 드라이버·네트워크 연결은 다음처럼 검증한다. URI의 사용자와
비밀번호는 실제 환경 값으로 바꾼다.

```bash
docker compose -f superset/docker-compose.yml exec -T superset \
  superset test-db --connect-args "{}" \
  "clickhousedb://<user>:<url-encoded-password>@clickhouse:8123/core_ai"
```

마지막에 `Connected successfully`와 `SELECT 1` 결과가 표시되어야 한다.

## 7. 첫 대시보드 권장 구성

초기 구현은 dataset까지 자동 등록하고 chart/dashboard는 사용 목적에 따라
UI에서 만든다.

| chart | dataset | 권장 차원·지표 |
| --- | --- | --- |
| 일별 종 출현 추이 | `gold_daily_species_metrics` | `observed_date`, `species`, 관측 수 |
| 종별 확인 개체 수 | `gold_daily_species_metrics` | `species`, 고유 개체 수 |
| 지역별 출현 | `gold_daily_species_regions` | 위도·경도 격자, 관측 수 |
| 평균 신뢰도 | `gold_daily_species_metrics` | `species`, `SUM(species_confidence_sum) / SUM(species_confidence_count)` |

대시보드의 날짜 기준은 AI 분석 완료일이 아니라 Jetson
`first_seen_at`에서 파생한 `observed_date`다.

## 8. Java 웹과의 관계

시연 단계에서는 Superset 웹을 별도로 제공해도 된다. Java Backend가
ClickHouse를 직접 조회하지 않아도 된다.

제품 통합 단계에서는 다음 흐름을 사용한다.

```text
Java Backend -> Superset Guest Token 발급
브라우저 -> Superset Embedded SDK
Superset -> ClickHouse Gold
```

팀별 격리가 필요하면 Gold에 `team_id`를 유지하고 Guest Token에 대응하는
Row Level Security 규칙을 적용한다. 이 기능은 현재 범위에 포함되지 않는다.

## 9. 정정과 writeback

Superset alert webhook은 알림 전송 수단이지 사용자가 chart에서 업무 데이터를
수정하는 일반 writeback API가 아니다. 종, 개체 ID, GPS 정정은 Java 운영
화면에서 받고 MySQL에 감사 이력과 승인 상태를 저장한다. 승인된 정정은
outbox/CDC 또는 배치로 ClickHouse correction Silver에 전달하고 dbt가 Gold를
다시 만든다.

## 10. 재실행·중지·보존

초기화 서비스는 멱등적으로 설계했다. 같은 명령을 재실행하면 BI 계정
비밀번호, 데이터베이스 URI와 dataset metadata를 현재 설정에 맞춰 갱신한다.

중지:

```bash
docker compose -f superset/docker-compose.yml down
```

위 명령은 `superset_home` volume을 보존한다. `down -v`는 Superset 사용자,
연결, chart와 dashboard metadata를 삭제하므로 데이터를 버리려는 경우에만
사용한다.

## 11. 운영 전환 체크리스트

- [ ] SQLite metadata를 전용 PostgreSQL/MySQL로 이전
- [ ] Redis cache와 Celery worker/beat 구성
- [ ] 강한 `SECRET_KEY`, 외부 secret manager, 정기 key 회전
- [ ] HTTPS reverse proxy, CSP/Talisman, 쿠키 보안 설정
- [ ] 관리자 기본 계정 제거 또는 SSO/OIDC 연동
- [ ] metadata DB와 dashboard export 백업
- [ ] `team_id` 기반 RLS와 Guest Token 권한 검증
- [ ] 사용자 SQL Lab 권한과 query timeout/row limit 검토
- [ ] ClickHouse BI 계정의 Gold 외 접근 거부 회귀 테스트

## 12. 현재 검증 결과

2026-07-27 로컬 환경에서 다음을 확인했다.

- Superset 6.1.0 이미지와 `clickhouse-connect` 드라이버 빌드 성공
- ClickHouse BI 초기화 서비스 종료 코드 0
- Gold 조회 성공, Bronze 조회 `ACCESS_DENIED`
- `Core AI Gold` 연결 자동 등록
- 두 Gold dataset metadata 자동 동기화
- Superset 자체 `test-db`에서 ClickHouse engine spec 인식과 연결 성공
- `GET /health` 응답 `OK`
