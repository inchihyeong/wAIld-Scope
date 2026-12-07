# Java Gold 스냅샷 연동 계약

> 계약 버전: 4
>
> 작성일: 2026-07-28
>
> 송신자: Core AI Airflow
>
> 수신자: Java Backend

## 1. 목적

dbt가 ClickHouse Gold 모델과 데이터 테스트를 모두 성공한 뒤, Java 웹에 필요한
집계 결과를 하나의 버전 스냅샷으로 전달한다. Java는 스냅샷을 MySQL에
projection으로 저장하고 웹은 마지막으로 활성화된 정상 스냅샷만 조회한다.

이 경로는 AI 원본이나 임베딩을 복제하는 경로가 아니다. 전달 범위는 다음 아홉
Gold 데이터 제품으로 제한한다.

- `gold_daily_species_metrics`
- `gold_daily_species_regions`
- `gold_robot_telemetry_minute`
- `gold_robot_daily_operations`
- `gold_robot_latest_status`
- `gold_robot_daily_activity`
- `gold_robot_mission_history`
- `gold_robot_fault_history`
- `gold_robot_operation_status`

해석 규칙:

- 모든 `observed_date`는 `Asia/Seoul` 기준 발생일이다. 타임스탬프 열은 UTC다.
- `robot_mission_history`는 종료된 임무만 담는다. 진행 중 임무는
  `robot_operation_status`의 `current_mission_*` 열로 제공된다.
- `robot_fault_history`는 미해제 장애를 `is_open = 1`, `cleared_at = null`로
  포함한다. 이후 스냅샷에서 같은 `fault_id`가 해제 상태로 갱신될 수 있다.

각 모델의 grain, 열, 직렬화 타입과 소비 규칙은
[Java 전달 Gold 테이블 명세서](Java-Gold-테이블-명세서.md)를 따른다.

## 2. 실행 순서

```text
Airflow reconciliation
  -> dbt build와 dbt data tests
  -> 웹 제공용 Gold 아홉 테이블 snapshot 읽기
  -> Java 내부 API POST
  -> Java MySQL staging 적재
  -> 검증 성공
  -> ACTIVE snapshot 원자 전환
```

dbt 또는 전달이 실패하면 Java는 기존 `ACTIVE` 스냅샷을 계속 제공한다.
Airflow는 전달 작업을 최대 3회 재시도하며, 같은 DAG run의 재시도에는 항상
같은 `gold_run_id`를 사용한다.

## 3. HTTP 요청

```http
POST /internal/v1/core-ai/gold-snapshots
Content-Type: application/json
Authorization: Bearer <JAVA_GOLD_API_KEY>
Idempotency-Key: <gold_run_id>
X-Gold-Run-Id: <gold_run_id>
X-Content-SHA256: <content_sha256>
```

내부망 또는 사설 네트워크에서만 노출한다. 운영 환경에서는 TLS를 사용하고
API key는 Secret Manager 또는 동등한 비밀 저장소에서 주입한다.

### 3.1 요청 본문

```json
{
  "gold_run_id": "gold-81fd6cd4-3ed0-5aa6-80f4-9dc715e1b240",
  "schema_version": 4,
  "generated_at": "2026-07-28T01:18:53.123000+00:00",
  "source": "clickhouse",
  "content_sha256": "d44e7c...",
  "models": {
    "daily_species_metrics": {
      "row_count": 1,
      "columns": [
        "observed_date",
        "device_id",
        "species",
        "analysis_status",
        "identity_status",
        "observation_count",
        "species_confidence_sum",
        "species_confidence_count",
        "average_species_confidence",
        "identity_similarity_sum",
        "identity_similarity_count",
        "average_identity_similarity",
        "matched_count",
        "new_count",
        "uncertain_count"
      ],
      "rows": [
        {
          "observed_date": "2026-07-27",
          "device_id": "DEVICE_01",
          "species": "dog",
          "analysis_status": "COMPLETED",
          "identity_status": "NEW",
          "observation_count": 3,
          "species_confidence_sum": 2.73,
          "species_confidence_count": 3,
          "average_species_confidence": 0.91,
          "identity_similarity_sum": 0.0,
          "identity_similarity_count": 0,
          "average_identity_similarity": null,
          "matched_count": 0,
          "new_count": 3,
          "uncertain_count": 0
        }
      ]
    },
    "daily_species_regions": {
      "row_count": 1,
      "columns": [
        "observed_date",
        "device_id",
        "species",
        "analysis_status",
        "identity_status",
        "latitude_grid",
        "longitude_grid",
        "observation_count",
        "identified_observation_count"
      ],
      "rows": [
        {
          "observed_date": "2026-07-27",
          "device_id": "DEVICE_01",
          "species": "dog",
          "analysis_status": "COMPLETED",
          "identity_status": "NEW",
          "latitude_grid": 35.32,
          "longitude_grid": 127.73,
          "observation_count": 3,
          "identified_observation_count": 3
        }
      ]
    },
    "robot_telemetry_minute": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_daily_operations": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_latest_status": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_daily_activity": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_mission_history": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_fault_history": {
      "row_count": 0,
      "columns": [],
      "rows": []
    },
    "robot_operation_status": {
      "row_count": 0,
      "columns": [],
      "rows": []
    }
  }
}
```

ClickHouse에서 `NaN`이나 무한대가 반환되면 JSON 표준에 맞게 `null`로
전환한다. `columns`는 Java가 지원하지 않는 schema 변경을 감지하기 위한
메타데이터이며, `row_count`는 수신 후 검증에 사용한다. `content_sha256`은
`models` 객체를 key 정렬·공백 없는 UTF-8 JSON으로 직렬화해 계산한다.

## 4. Java 응답

Java는 요청 본문을 완전히 검증하고 내구성 있게 반영한 경우에만 2xx를
반환한다.

```json
{
  "gold_run_id": "gold-81fd6cd4-3ed0-5aa6-80f4-9dc715e1b240",
  "status": "ACTIVE",
  "loaded_rows": {
    "daily_species_metrics": 1,
    "daily_species_regions": 1,
    "robot_telemetry_minute": 0,
    "robot_daily_operations": 0,
    "robot_latest_status": 0,
    "robot_daily_activity": 0,
    "robot_mission_history": 0,
    "robot_fault_history": 0,
    "robot_operation_status": 0
  },
  "activated_at": "2026-07-28T01:19:01.000Z"
}
```

| 응답 | 의미 | Core AI 처리 |
| --- | --- | --- |
| `200`, `201`, `202`, `204` | 반영 완료 또는 같은 run의 멱등 재응답 | 성공 |
| `400`, `422` | schema 또는 행 검증 실패 | Airflow 실패, 계약 확인 |
| `401`, `403` | 인증·권한 실패 | Airflow 실패, 비밀·권한 확인 |
| `409` | 같은 run ID에 다른 내용이 존재 | Airflow 실패, 자동 덮어쓰기 금지 |
| `429`, `5xx`, timeout | 일시 장애 | Airflow 재시도 |

## 5. Java 멱등성과 MySQL 반영 규칙

Java는 `gold_run_id`를 unique key로 사용한다.

권장 테이블:

- `gold_projection_runs`
- `web_daily_species_summary`
- `web_daily_species_region_summary`
- `web_robot_telemetry_minute`
- `web_robot_daily_operations`
- `web_robot_latest_status`
- `web_robot_daily_activity`
- `web_robot_mission_history`
- `web_robot_fault_history`
- `web_robot_operation_status`

권장 상태:

- `LOADING`
- `ACTIVE`
- `SUPERSEDED`
- `FAILED`

처리 순서:

1. 같은 `gold_run_id`와 `content_sha256`이 이미 `ACTIVE`이면 현재 성공 결과를
   그대로 반환한다. run ID는 같지만 hash가 다르면 `409`를 반환한다.
2. 처음 보는 run이면 `LOADING`으로 생성한다.
3. 아홉 모델의 `columns`, `row_count`, 필수값과 schema version을 검증한다.
4. 각 요약 행을 `gold_run_id`에 속한 staging 데이터로 bulk insert한다.
5. 실제 적재 행 수와 요청의 `row_count`가 같은지 확인한다.
6. 한 MySQL 트랜잭션에서 새 run을 `ACTIVE`, 기존 run을 `SUPERSEDED`로
   전환한다.
7. 웹 조회는 항상 `ACTIVE` run만 사용한다.

전달 도중 Java가 종료되거나 한 모델만 적재되면 기존 `ACTIVE` run은 바뀌지
않는다. 같은 run 재수신 시 미완료 staging을 삭제하고 다시 적재하거나, 동일
내용임을 확인한 뒤 이어서 처리할 수 있다.

## 6. 평균 재집계 규칙

장치·상태·기간을 합쳐 평균을 계산할 때 `AVG(average_*_confidence)`를 사용하면
안 된다.

```sql
SUM(species_confidence_sum) / NULLIF(SUM(species_confidence_count), 0)
```

```sql
SUM(identity_similarity_sum) / NULLIF(SUM(identity_similarity_count), 0)
```

`average_species_confidence`와 `average_identity_similarity`는 전달된 Gold 한
행을 그대로 보여줄 때만 사용한다.

## 7. 설정

| 환경변수 | 기본값 | 설명 |
| --- | --- | --- |
| `JAVA_GOLD_DELIVERY_ENABLED` | `false` | Java endpoint 준비 후 `true` |
| `JAVA_GOLD_BASE_URL` | 없음 | 예: `https://java.internal` |
| `JAVA_GOLD_API_KEY` | 없음 | Bearer 인증 키 |
| `JAVA_GOLD_TIMEOUT_SECONDS` | `30` | HTTP timeout |
| `JAVA_GOLD_MAX_PAYLOAD_BYTES` | `10000000` | 단일 JSON snapshot 최대 크기 |

payload가 제한을 넘으면 전달하지 않고 Airflow task를 실패시킨다. 운영 Gold가
이 크기에 가까워지면 HTTP body를 무제한으로 키우지 않고 versioned S3
JSONL/Parquet export와 manifest 전달 방식으로 전환한다.
