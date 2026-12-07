# Waild Scope Telemetry Ingestion

AWS IoT Core가 `telemetry-queue`에 전달한 텔레메트리를 소비해 기존 Core AI 프로젝트와 동일한 ClickHouse Bronze 테이블에 저장하는 경량 Go 서비스다.

```text
IoT Core → SQS telemetry-queue → telemetry-ingestion → ClickHouse
```

이 서비스는 외부 API를 제공하지 않는다. ECS에서 ALB 없이 1개 태스크로 계속 실행하면 된다.

## 주요 동작

- SQS long polling: 한 번에 최대 10개 메시지 수신
- 성공적으로 ClickHouse에 저장하거나 기존 중복임을 확인한 경우에만 SQS 메시지 삭제
- JSON 오류, 검증 실패, ID 충돌, ClickHouse 장애 시 메시지를 삭제하지 않음
- SQS Redrive Policy가 설정돼 있으면 반복 실패 메시지는 DLQ로 이동
- 기존 Python 코드와 같은 UUID v5 규칙 사용
- 기존 `bronze_robot_telemetry_events` 스키마와 dbt JSON 키 호환
- 동일 `telemetry_id` + 동일 내용은 중복 처리
- 동일 `telemetry_id` + 다른 내용은 충돌 처리
- ClickHouse HTTP/TLS 연결 지원
- ECS 컨테이너 헬스체크 제공
- 외부 Go 모듈이 없는 단일 정적 바이너리

## 지원 입력 형식

### 1. 현재 디바이스 단건 형식

`sequence`와 `telemetryId`는 생략 가능하다. `sequence` 기본값은 `0`이다.

```json
{
  "deviceId": "JIRI-CAM-01",
  "temperatureC": 23.5,
  "humidityPercent": 61.2,
  "latitude": 37.5665,
  "longitude": 126.9780,
  "batteryPercent": 87,
  "capturedAt": "2026-08-05T16:30:00+09:00"
}
```

지원하는 평면 필드는 다음과 같다.

- 식별: `telemetryId`, `batchId`, `schemaVersion`, `deviceId`, `sequence`, `capturedAt`
- 위치: `latitude`, `longitude`, `altitudeM`, `accuracyM`, `locationAccuracyM`, `headingDeg`
- 환경: `temperatureC`, `humidityPercent`
- 전원: `batteryPercent`, `batteryVoltage`
- 시스템: `cpuTemperatureC`, `signalStrengthDbm`, `sensorStatus`
- 이동: `speedMps`, `linearAccelerationMps2`, `distanceM`, `motionState`
- 자세: `rollDeg`, `pitchDeg`, `yawDeg`, `slopeDeg`
- IMU: `accelerationXMps2/YMps2/ZMps2`, `angularVelocityXDps/YDps/ZDps`, `magneticFieldXUt/YUt/ZUt`

### 2. 기존 Core AI 배치 형식

```json
{
  "schema_version": 1,
  "device_id": "JIRI-ROBOT-01",
  "samples": [
    {
      "sequence": 12,
      "captured_at": "2026-08-05T16:30:00+09:00",
      "location": {
        "latitude": 37.5665,
        "longitude": 126.9780,
        "altitude_m": null,
        "accuracy_m": 2.5,
        "heading_deg": 90
      },
      "environment": {
        "temperature_c": 23.5,
        "humidity_percent": 61.2
      },
      "power": {
        "battery_percent": 87,
        "battery_voltage": null
      }
    }
  ]
}
```

camelCase 중첩 키도 허용한다. 알 수 없는 필드는 오타나 계약 불일치로 간주해 거부한다.

## ID 및 중복 처리

`telemetry_id`가 없으면 기존 Python 코드와 동일하게 다음 문자열로 UUID v5를 만든다.

```text
device_id:sequence:captured_at
```

단건 예시에서 생성되는 ID:

```text
f5678942-ea0e-5002-b445-d1ed476c462a
```

`batch_id`가 없으면 `device_id`와 해당 배치의 `telemetry_id` 목록으로 결정론적으로 생성한다. SQS가 같은 메시지를 재전달해도 동일 ID가 생성된다.

## ClickHouse 스키마

서비스 시작 시 `CLICKHOUSE_AUTO_MIGRATE=true`이면 다음 테이블을 자동 생성한다.

```sql
CREATE TABLE IF NOT EXISTS bronze_robot_telemetry_events
(
    telemetry_id UUID,
    batch_id UUID,
    received_at DateTime64(3, 'UTC'),
    device_id String,
    captured_at DateTime64(3, 'UTC'),
    sequence UInt64,
    payload String
)
ENGINE = MergeTree
PARTITION BY toYYYYMM(received_at)
ORDER BY (toDate(received_at), device_id, captured_at, telemetry_id);
```

동일 DDL은 `migrations/001_bronze_robot_telemetry_events.sql`에 있다. 기존 dbt의 `silver_robot_telemetry.sql`이 기대하는 snake_case JSON 구조로 `payload`를 저장한다.

ClickHouse 데이터베이스 자체는 미리 생성해야 한다. `deploy/clickhouse-user.example.sql`을 참고한다.

## 환경변수

필수 항목:

| 변수 | 설명 |
|---|---|
| `TELEMETRY_QUEUE_URL` | 소비할 SQS Queue URL |
| `CLICKHOUSE_URL` | ClickHouse HTTP URL. Cloud는 보통 `https://host:8443` |
| `CLICKHOUSE_DATABASE` | 기본값 `core_ai` |
| `CLICKHOUSE_USERNAME` | ClickHouse 사용자 |
| `CLICKHOUSE_PASSWORD` | ClickHouse 비밀번호 |

주요 선택 항목:

| 변수 | 기본값 | 설명 |
|---|---:|---|
| `AWS_REGION` | `ap-northeast-2` | SQS 리전 |
| `SQS_WAIT_TIME_SECONDS` | `20` | Long polling 시간 |
| `SQS_VISIBILITY_TIMEOUT_SECONDS` | `60` | 처리 중 메시지 숨김 시간 |
| `SQS_MAX_MESSAGES` | `10` | 한 번에 받을 메시지 수 |
| `CLICKHOUSE_AUTO_MIGRATE` | `true` | 시작 시 테이블 생성 |
| `CLICKHOUSE_TIMEOUT_SECONDS` | `20` | ClickHouse HTTP 제한 시간 |
| `CLICKHOUSE_TLS_SKIP_VERIFY` | `false` | 로컬 테스트 외 사용 금지 |
| `CLICKHOUSE_CA_FILE` | 빈 값 | 사설 CA PEM 경로 |
| `HEALTH_ADDR` | `:8080` | 내부 헬스 서버 주소 |
| `READINESS_MAX_STALE_SECONDS` | `90` | SQS/DB 성공 기록 허용 최대 정체 시간 |
| `LOG_LEVEL` | `info` | `debug`, `info`, `warn`, `error` |

전체 예시는 `.env.example`에 있다.

## AWS 자격증명

ECS에서는 태스크 정의의 `taskRoleArn`을 사용한다. 서비스는 ECS가 제공하는 Task Metadata credential endpoint에서 임시 자격증명을 읽고 만료 전에 갱신한다.

로컬 실행에서는 다음 순서로 찾는다.

1. `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN`
2. ECS 컨테이너 자격증명 환경변수
3. `~/.aws/credentials`의 `AWS_PROFILE` 프로필

AWS SSO 프로필을 직접 해석하지는 않는다. 로컬에서는 임시 환경변수나 일반 shared credentials를 사용한다.

## 로컬 빌드 및 테스트

Go 1.23 이상이 필요하다.

```bash
go test ./...
go vet ./...
go build -o bin/telemetry-ingestion ./cmd/telemetry-ingestion
```

로컬 ClickHouse와 함께 실행:

```bash
cp .env.example .env
# .env의 TELEMETRY_QUEUE_URL과 AWS 자격증명을 설정
docker compose -f docker-compose.local.yml up -d --build
```

헬스 확인:

```bash
curl http://localhost:8080/health/live
curl http://localhost:8080/health/ready
```

## ECS on EC2 배포

### 1. ECR 이미지 빌드 및 Push

```bash
aws ecr create-repository \
  --repository-name telemetry-ingestion \
  --region ap-northeast-2

aws ecr get-login-password --region ap-northeast-2 \
  | docker login \
      --username AWS \
      --password-stdin 354551173765.dkr.ecr.ap-northeast-2.amazonaws.com

docker build -t telemetry-ingestion .
docker tag telemetry-ingestion:latest \
  354551173765.dkr.ecr.ap-northeast-2.amazonaws.com/telemetry-ingestion:latest

docker push \
  354551173765.dkr.ecr.ap-northeast-2.amazonaws.com/telemetry-ingestion:latest
```

### 2. Task Role

`deploy/task-role-policy.json`을 `telemetry-ingestion-task-role`에 연결한다.

필수 권한은 다음 두 개다.

```text
sqs:ReceiveMessage
sqs:DeleteMessage
```

Queue가 고객 관리형 KMS 키를 사용한다면 해당 키의 `kms:Decrypt` 권한도 추가한다.

### 3. ClickHouse 비밀번호

예시는 Parameter Store SecureString을 사용한다.

```bash
aws ssm put-parameter \
  --name /waild-scope/clickhouse/telemetry-password \
  --type SecureString \
  --value 'CLICKHOUSE_PASSWORD' \
  --overwrite \
  --region ap-northeast-2
```

`ecsTaskExecutionRole`에 `deploy/execution-role-ssm-policy.json` 권한이 필요하다. 커스텀 KMS 키로 SecureString을 암호화했다면 실행 역할에 해당 키의 `kms:Decrypt`도 추가한다.

### 4. CloudWatch 로그 그룹

```bash
aws logs create-log-group \
  --log-group-name /ecs/waild-scope-telemetry-ingestion \
  --region ap-northeast-2
```

### 5. 태스크 정의와 서비스 생성

`deploy/ecs-task-definition.example.json`의 ClickHouse 호스트와 ARN을 수정한 뒤 등록한다.

```bash
aws ecs register-task-definition \
  --cli-input-json file://deploy/ecs-task-definition.example.json

aws ecs create-service \
  --cli-input-json file://deploy/ecs-service.example.json
```

태스크 정의는 `bridge` 네트워크 모드를 사용한다. 이 서비스는 인바운드 요청이나 ALB가 필요 없으므로 ECS EC2 인스턴스의 네트워크를 공유하고 태스크별 ENI를 소비하지 않는다.

서비스의 `desiredCount`는 `1`을 권장한다. 여러 Consumer도 데이터 정합성은 유지하지만 현재 처리량에는 단일 Consumer가 충분하고 ClickHouse의 소규모 INSERT 수를 줄일 수 있다.

## 네트워크 조건

태스크는 다음 아웃바운드 연결이 필요하다.

- SQS HTTPS
- ClickHouse HTTPS
- ECS Task Role credential endpoint `169.254.170.2`

ClickHouse Cloud를 사용하면 외부 HTTPS 통신이 필요하므로 프라이빗 서브넷의 ECS 인스턴스에는 NAT 경로가 필요하다. 인바운드 포트와 ALB는 필요 없다.

## SQS DLQ

검증 실패 메시지는 삭제하지 않는다. 따라서 `telemetry-queue`에 Redrive Policy를 반드시 설정해야 한다. 권장 `maxReceiveCount`는 3~5다.

DLQ 메시지에는 원본 본문이 그대로 남으며, CloudWatch 로그에는 최대 2KB의 본문 미리보기와 오류 이유가 기록된다.

## 폴더 구조

```text
telemetry_ingestion/
├── cmd/telemetry-ingestion/       실행 진입점
├── internal/awscred/              ECS/환경/shared credentials
├── internal/sigv4/                AWS SigV4 서명
├── internal/sqsclient/             SQS Query API client
├── internal/model/                 계약 검증, 정규화, UUID
├── internal/repository/            ClickHouse HTTP 저장소
├── internal/consumer/              수신·처리·삭제 루프
├── internal/health/                live/ready 상태
├── migrations/                     ClickHouse DDL
├── deploy/                         IAM/ECS 예시
├── Dockerfile
└── docker-compose.local.yml
```
