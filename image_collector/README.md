# Waild Scope Go Collector

동물 감지 이미지와 메타데이터를 `multipart/form-data`로 받아 S3에 저장하는 최소 수집 서버입니다.
SQS 전송은 애플리케이션이 아니라 S3 Event Notification이 담당합니다.

## API

### `POST /v1/detection-events`

필수 multipart 필드:

- `image`: JPEG, PNG 또는 WebP
- `device_id`: 영문, 숫자, `.`, `_`, `-`
- `temperature_c`: 섭씨 온도
- `humidity_percent`: 0~100
- `latitude`: -90~90
- `longitude`: -180~180
- `captured_at`: RFC3339 시각. 예: `2026-07-30T13:20:00+09:00`
- `first_seen_at`: 트랙이 처음 감지된 시각. 예: `2026-08-06T23:41:12.345+09:00`
- `last_seen_at`: 트랙이 마지막으로 감지된 시각. 예: `2026-08-06T23:41:14.106+09:00`
- `duration_ms`: 관측 지속시간(밀리초). `last_seen_at - first_seen_at`. 예: `1761`

선택 필드:

- `event_id`: 디바이스가 생성한 고유 이벤트 ID. 재전송 중복 방지를 위해 보내는 것을 권장합니다.

예시:

```bash
curl -X POST http://localhost:8080/v1/detection-events \
  -F "image=@./sample.jpg" \
  -F "event_id=device-01-20260730-000001" \
  -F "device_id=device-01" \
  -F "temperature_c=26.4" \
  -F "humidity_percent=71.2" \
  -F "latitude=37.5665000" \
  -F "longitude=126.9780000" \
  -F "captured_at=2026-07-30T13:20:00+09:00" \
  -F "first_seen_at=2026-08-06T23:41:12.345+09:00" \
  -F "last_seen_at=2026-08-06T23:41:14.106+09:00" \
  -F "duration_ms=1761"
```

S3 객체 키 예시:

```text
events/2026/07/30/device-01/device-01-20260730-000001.jpg
```

메타데이터는 S3 객체의 사용자 정의 메타데이터로 저장됩니다:

- `event-id`
- `device-id`
- `temperature-c`
- `humidity-percent`
- `latitude`
- `longitude`
- `captured-at`
- `first-seen-at`
- `last-seen-at`
- `duration-ms`
- `received-at`

S3가 SQS에 보내는 이벤트에는 이 사용자 정의 메타데이터가 직접 들어가지 않습니다. 소비자는 이벤트에서 bucket/key를 읽은 뒤 S3 `HeadObject`를 호출해야 합니다.

## 실행

```bash
cp .env.example .env
set -a
. ./.env
set +a

go run ./cmd/server
```

AWS 자격 증명은 로컬에서는 AWS CLI 프로필, ECS에서는 **Task Role**을 사용합니다. 액세스 키를 ECS 환경 변수에 직접 넣지 마세요.

## Docker

```bash
docker build -t waild-scope-go-collector .
docker run --rm -p 8080:8080 \
  -e AWS_REGION=ap-northeast-2 \
  -e S3_BUCKET=waild-scope-detection-images \
  -e S3_PREFIX=events \
  waild-scope-go-collector
```

로컬 Docker에서 실제 AWS에 접근하려면 AWS 프로필 또는 임시 자격 증명을 컨테이너에 별도로 전달해야 합니다. ECS에서는 Task Role이 자동으로 임시 자격 증명을 제공합니다.

## IAM 및 S3 → SQS

1. `deploy/ecs-task-role-policy.json`의 버킷명을 바꾸고 ECS **Task Role**에 연결합니다.
2. `deploy/sqs-queue-policy.json`의 큐 ARN, 버킷명, 계정 ID를 바꾸고 SQS 액세스 정책에 적용합니다.
3. `deploy/s3-notification.json` 값을 바꾼 뒤 다음 명령으로 S3 알림을 설정합니다.

```bash
aws s3api put-bucket-notification-configuration \
  --bucket REPLACE_BUCKET_NAME \
  --notification-configuration file://deploy/s3-notification.json
```

S3 직접 이벤트 대상에는 Standard SQS 큐를 사용합니다. FIFO 큐가 필요하면 EventBridge를 사이에 둬야 합니다.

## 헬스 체크

```text
GET /healthz
```

ALB 대상 그룹 헬스 체크 경로를 `/healthz`로 설정하면 됩니다.
