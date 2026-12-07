# Java 전달 Gold 테이블 명세서

> 문서 버전: 1.1 — 타임스탬프에 UTC 오프셋 명시 (백엔드 요청 CORE_AI_SYNC 6.2-1)
>
> 기준일: 2026-07-29
>
> 대응 계약 버전: 4

## 1. 목적과 범위

HTTP 전송, 멱등성, 스냅샷 활성화 규칙은
[Java Gold 스냅샷 연동 계약](Java-Gold-스냅샷-연동-계약.md)이 정의한다. 이
문서는 그 요청 본문 `models` 객체에 담기는 아홉 모델 각각의 grain, 열,
직렬화 타입, 의미와 소비 규칙을 정의한다. Java는 이 문서를 기준으로 MySQL
projection 스키마와 적재 검증을 구현한다.

| payload key | ClickHouse 원본 | 권장 MySQL projection |
| --- | --- | --- |
| `daily_species_metrics` | `gold_daily_species_metrics` | `web_daily_species_summary` |
| `daily_species_regions` | `gold_daily_species_regions` | `web_daily_species_region_summary` |
| `robot_telemetry_minute` | `gold_robot_telemetry_minute` | `web_robot_telemetry_minute` |
| `robot_daily_operations` | `gold_robot_daily_operations` | `web_robot_daily_operations` |
| `robot_latest_status` | `gold_robot_latest_status` | `web_robot_latest_status` |
| `robot_daily_activity` | `gold_robot_daily_activity` | `web_robot_daily_activity` |
| `robot_mission_history` | `gold_robot_mission_history` | `web_robot_mission_history` |
| `robot_fault_history` | `gold_robot_fault_history` | `web_robot_fault_history` |
| `robot_operation_status` | `gold_robot_operation_status` | `web_robot_operation_status` |

## 2. 공통 직렬화 규칙

모든 행은 JSON 객체이며 열 이름은 ClickHouse 열 이름과 같다.

| 원본 타입 | JSON 표현 | 예시 |
| --- | --- | --- |
| `Date` | `"YYYY-MM-DD"` 문자열 | `"2026-07-28"` |
| `DateTime`, `DateTime64` | ISO 8601 문자열, **UTC 오프셋 명시** (`+00:00`) | `"2026-07-28T13:30:00+00:00"` |
| `UUID` | 문자열 | `"3f4987ed-7ccc-5f87-9615-092d6f2a3900"` |
| 불리언 성격의 `UInt8` | **정수 `0` 또는 `1`** (`true`/`false` 아님) | `"is_open": 1` |
| 정수 (`UInt64` 등) | JSON 숫자 | `42` |
| 실수 (`Float64`) | JSON 숫자. `NaN`·무한대는 `null`로 변환 | `0.7799999713897705` |
| `Nullable(...)` 결측 | `null` | |

주의 사항:

- **타임스탬프는 전부 UTC이며 `+00:00` 오프셋을 명시한다** —
  `OffsetDateTime.parse()`로 바로 파싱된다. 밀리초가 0이 아닌 값은
  `"...T22:29:00.142000+00:00"`처럼 소수부가 붙는다.
- **`observed_date`는 UTC 날짜가 아니라 `Asia/Seoul` 기준 발생일**이다
  (dbt 변수 `reporting_timezone`). 웹에서 "하루"를 표시할 때 추가 변환 없이
  그대로 쓴다.
- Float32에서 유래한 신뢰도 값은 `0.7799999713897705` 같은 부동소수점
  노이즈를 포함한다. 표시 반올림은 소비자 책임이다.
- 각 모델의 `rows`는 아래 표의 정렬 순서로 전달되고, grain 열 조합의
  유일성은 dbt 테스트가 보장한다. Java도 적재 시 unique key로 재검증한다.

| payload key | grain (unique key) | 전달 정렬 |
| --- | --- | --- |
| `daily_species_metrics` | observed_date, device_id, species, analysis_status, identity_status | 좌동 |
| `daily_species_regions` | 위 + latitude_grid, longitude_grid | 좌동 |
| `robot_telemetry_minute` | observed_minute, device_id | 좌동 |
| `robot_daily_operations` | observed_date, device_id | 좌동 |
| `robot_latest_status` | device_id | 좌동 |
| `robot_daily_activity` | observed_date, device_id | 좌동 |
| `robot_mission_history` | mission_id | mission_started_at, device_id, mission_id |
| `robot_fault_history` | fault_id | raised_at, device_id, fault_id |
| `robot_operation_status` | device_id | 좌동 |

공통 열거값:

- `analysis_status`: `COMPLETED`, `REVIEW_REQUIRED`, `FAILED`
- `identity_status`: `MATCHED`, `NEW`, `UNCERTAIN`
- `severity`: `INFO`, `WARNING`, `ERROR`, `CRITICAL`
- `sensor_status`: `NORMAL`, `WARNING`, `CRITICAL`, `UNKNOWN`
- `motion_state`: `STOPPED`, `MOVING`, `TURNING`, `UNKNOWN`
- 운영 `event_type` 11종: `MISSION_STARTED`, `MISSION_COMPLETED`,
  `MISSION_FAILED`, `COMMAND_SENT`, `COMMAND_ACKED`, `COMMAND_FAILED`,
  `CHARGING_STARTED`, `CHARGING_COMPLETED`, `FAULT_RAISED`, `FAULT_CLEARED`,
  `EMERGENCY_STOP`

## 3. `daily_species_metrics` — 일별 종 관측 지표

관측일(KST)·장치·종·상태별 관측 수와 신뢰도 합계. 이벤트별 최신 분석
결과만 반영한다.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `observed_date` | 날짜 문자열 | X | Jetson `first_seen_at`의 KST 발생일 |
| `device_id` | 문자열 | X | 관측을 만든 엣지 장치 |
| `species` | 문자열 | X | 확정 종 |
| `analysis_status` | 문자열 | X | 열거값 참조 |
| `identity_status` | 문자열 | X | 열거값 참조 |
| `observation_count` | 정수 | X | 관측 이벤트 수 |
| `species_confidence_sum` | 실수 | X | 가중 평균용 분자 (가산 가능) |
| `species_confidence_count` | 정수 | X | 가중 평균용 분모 (가산 가능) |
| `average_species_confidence` | 실수 | O | 이 행 안에서만 유효한 평균 |
| `identity_similarity_sum` | 실수 | X | MATCHED·UNCERTAIN 유사도 분자 |
| `identity_similarity_count` | 정수 | X | MATCHED·UNCERTAIN 유사도 분모 |
| `average_identity_similarity` | 실수 | O | 이 행 안에서만 유효한 평균 |
| `matched_count` | 정수 | X | MATCHED 수 |
| `new_count` | 정수 | X | NEW 수 |
| `uncertain_count` | 정수 | X | UNCERTAIN 수 |

**소비 규칙**: 여러 행을 합쳐 평균을 낼 때는 반드시
`SUM(sum) / NULLIF(SUM(count), 0)`을 쓴다. `AVG(average_*)`는 행마다 분모가
달라 틀린 값이 된다.

## 4. `daily_species_regions` — 일별 종 GPS 격자 지표

3절과 같은 grain에 0.01도 GPS 격자(`round(x, 2)`)를 더한 것. GPS가 있는
관측만 포함하므로 격자 열은 타입만 Nullable이고 실제로는 항상 값이 있다.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `observed_date` | 날짜 문자열 | X | KST 발생일 |
| `device_id` | 문자열 | X | 엣지 장치 |
| `species` | 문자열 | X | 확정 종 |
| `analysis_status` | 문자열 | X | 열거값 참조 |
| `identity_status` | 문자열 | X | 열거값 참조 |
| `latitude_grid` | 실수 | 사실상 X | 0.01도 격자 위도 |
| `longitude_grid` | 실수 | 사실상 X | 0.01도 격자 경도 |
| `observation_count` | 정수 | X | 관측 수 |
| `identified_observation_count` | 정수 | X | MATCHED·NEW 관측 수 |

## 5. `robot_telemetry_minute` — 로봇 분 단위 센서 집계

주행·자세·환경·전원 차트용 분 버킷. `observed_minute`은 UTC 분 시작
타임스탬프다 (분 버킷 경계는 KST와 UTC가 동일하다).

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `observed_minute` | 타임스탬프 문자열 | X | UTC 분 버킷 |
| `device_id` | 문자열 | X | 로봇 |
| `sample_count` | 정수 | X | 버킷 내 샘플 수 |
| `gps_sample_count` | 정수 | X | GPS 유효 샘플 수 |
| `moving_sample_count` | 정수 | X | MOVING·TURNING 샘플 수 |
| `average_speed_mps` / `maximum_speed_mps` | 실수 | O | 속력 (m/s) |
| `maximum_absolute_acceleration_mps2` | 실수 | O | 최대 절대 가속도 |
| `average_slope_deg` / `maximum_slope_deg` | 실수 | O | 경사 (도) |
| `maximum_absolute_roll_deg` / `maximum_absolute_pitch_deg` | 실수 | O | 최대 절대 자세각 |
| `average_temperature_c` | 실수 | O | 평균 기온 |
| `average_humidity_percent` | 실수 | O | 평균 습도 |
| `average_battery_percent` / `minimum_battery_percent` | 실수 | O | 배터리 |
| `average_cpu_temperature_c` / `maximum_cpu_temperature_c` | 실수 | O | CPU 온도 |
| `last_latitude` / `last_longitude` | 실수 | O | 버킷 마지막 위치 |
| `last_signal_strength_dbm` | 실수 | O | 마지막 신호 세기 |
| `last_sensor_status` | 문자열 | O | 버킷 마지막 센서 상태 |
| `warning_sample_count` / `critical_sample_count` | 정수 | X | 경고·위험 샘플 수 |

## 6. `robot_daily_operations` — 로봇 일일 운행 요약

샘플 수집일(KST)·장치 grain의 일일 주행 요약.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `observed_date` | 날짜 문자열 | X | 샘플 `captured_at`의 KST 발생일 |
| `device_id` | 문자열 | X | 로봇 |
| `sample_count` | 정수 | X | 일일 샘플 수 |
| `first_sample_at` / `last_sample_at` | 타임스탬프 문자열 | X | 첫·마지막 샘플 시각 (UTC) |
| `gps_sample_count` / `moving_sample_count` | 정수 | X | GPS 유효·주행 샘플 수 |
| `average_speed_mps` / `maximum_speed_mps` | 실수 | O | 속력 |
| `maximum_absolute_acceleration_mps2` | 실수 | O | 최대 절대 가속도 |
| `high_acceleration_sample_count` | 정수 | X | \|가속도\| ≥ 3.0 샘플 수 |
| `maximum_slope_deg` | 실수 | O | 최대 경사 |
| `maximum_absolute_roll_deg` / `maximum_absolute_pitch_deg` | 실수 | O | 최대 절대 자세각 |
| `average_temperature_c` / `minimum_temperature_c` / `maximum_temperature_c` | 실수 | O | 기온 |
| `average_humidity_percent` | 실수 | O | 습도 |
| `maximum_cpu_temperature_c` | 실수 | O | CPU 온도 |
| `minimum_battery_percent` | 실수 | O | 일 최저 배터리 |
| `odometer_delta_m` | 실수 | O | 일일 누적 주행거리 증가분 (m, 음수 방지 처리됨) |
| `warning_sample_count` / `critical_sample_count` | 정수 | X | 경고·위험 샘플 수 |

## 7. `robot_latest_status` — 로봇 최신 센서 상태

장치당 정확히 한 행. 마지막 텔레메트리 샘플 기준의 위치·자세·환경·전원
상태다. 업무 관점(임무·충전·장애)의 현재 상태는 11절
`robot_operation_status`가 담당한다.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `device_id` | 문자열 | X | 로봇 |
| `last_seen_at` | 타임스탬프 문자열 | X | 마지막 샘플 시각 (UTC) |
| `latitude` / `longitude` / `altitude_m` / `location_accuracy_m` | 실수 | O | 마지막 위치 |
| `heading_deg` / `speed_mps` | 실수 | O | 진행 방향·속력 |
| `motion_state` | 문자열 | O | 열거값 참조 |
| `roll_deg` / `pitch_deg` / `yaw_deg` / `slope_deg` | 실수 | O | 자세 |
| `temperature_c` / `humidity_percent` | 실수 | O | 환경 |
| `battery_percent` / `battery_voltage` | 실수 | O | 전원 |
| `cpu_temperature_c` / `signal_strength_dbm` | 실수 | O | 시스템 |
| `sensor_status` | 문자열 | O | 열거값 참조 |

## 8. `robot_daily_activity` — 로봇 일일 업무 KPI

운영 이벤트 발생일(KST)·장치 grain의 임무·명령·충전·장애 KPI.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `observed_date` | 날짜 문자열 | X | 이벤트 `occurred_at`의 KST 발생일 |
| `device_id` | 문자열 | X | 로봇 |
| `mission_started_count` | 정수 | X | 시작한 임무 수 (진행 중 포함) |
| `mission_completed_count` / `mission_failed_count` | 정수 | X | 종료 임무 수 |
| `command_sent_count` / `command_acked_count` / `command_failed_count` | 정수 | X | 명령 수 |
| `average_command_latency_ms` | 실수 | O | ACKED 명령의 평균 응답 지연 |
| `charging_session_count` | 정수 | X | 완료된 충전 세션 수 |
| `charging_duration_minutes` | 실수 | O | 완료 충전 시간 합 (분) |
| `completed_mission_distance_m` | 실수 | O | 완료 임무 실주행 거리 합 |
| `fault_raised_count` / `fault_cleared_count` | 정수 | X | 장애 발생·해제 수 |
| `critical_fault_count` | 정수 | X | CRITICAL 장애 발생 수 |
| `emergency_stop_count` | 정수 | X | 비상정지 수 |
| `mission_success_rate` | 실수 | O | `completed / (completed + failed)` |
| `command_success_rate` | 실수 | O | `acked / (acked + failed)` |

**소비 규칙**: 성공률의 분모는 **종료 이벤트**다. 진행 중 임무는 성공도
실패도 아니므로 분모에 들어가지 않으며, 그래서
`mission_started_count > mission_completed_count + mission_failed_count`인
날이 정상적으로 존재한다. 종료 이벤트가 없는 날의 성공률은 `null`이다
(0%가 아니다).

## 9. `robot_mission_history` — 임무 이력

**종료된 임무만** 담는다. 진행 중 임무는 11절 `robot_operation_status`의
`current_mission_*`으로 제공되고, 종료된 뒤의 스냅샷부터 이 테이블에
나타난다.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `mission_id` | UUID 문자열 | X | 임무 식별자 |
| `device_id` | 문자열 | X | 로봇 |
| `mission_started_at` / `mission_ended_at` | 타임스탬프 문자열 | X | 시작·종료 시각 (UTC) |
| `mission_status` | 문자열 | X | `MISSION_COMPLETED` 또는 `MISSION_FAILED` |
| `mission_type` | 문자열 | O | 임무 종류 (예: `PATROL`, `WILDLIFE_SURVEY`) |
| `route_id` | 문자열 | O | 경로 식별자 |
| `planned_distance_m` / `actual_distance_m` | 실수 | O | 계획·실제 거리 |
| `duration_seconds` | 정수 | O | 소요 시간 |
| `failure_code` | 문자열 | O | 실패 임무의 원인 코드 (예: `ROUTE_BLOCKED`) |

## 10. `robot_fault_history` — 장애 이력

장애 발생 1건당 한 행. **미해제 장애를 포함한다.**

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `fault_id` | 문자열 | X | 장애 발생 식별자 (재발 시 새 ID) |
| `device_id` | 문자열 | X | 로봇 |
| `raised_at` | 타임스탬프 문자열 | X | 발생 시각 (UTC) |
| `cleared_at` | 타임스탬프 문자열 | O | 해제 시각. 미해제면 `null` |
| `is_open` | 정수 0/1 | X | `1`이면 미해제 |
| `duration_minutes` | 실수 | O | 발생→해제 시간 (분). 미해제면 `null` |
| `severity` | 문자열 | X | 발생 이벤트의 심각도 |
| `fault_code` | 문자열 | O | 장애 코드 (예: `MOTOR_OVERCURRENT`) |
| `fault_component` | 문자열 | O | 관련 부품 (예: `DRIVE_MOTOR`) |
| `fault_message` | 문자열 | O | 사람이 읽는 메시지 |
| `mission_id` | UUID 문자열 | O | 임무 중 발생한 경우 해당 임무 |

**소비 규칙**: `is_open = 1`인 행은 다음 스냅샷에서 같은 `fault_id`가 해제
상태(`is_open = 0`, `cleared_at` 채워짐)로 바뀔 수 있다. 스냅샷은 전체
교체 방식이므로 Java가 행 단위 병합을 구현할 필요는 없고, 활성 스냅샷을
통째로 바꾸면 자동 반영된다.

## 11. `robot_operation_status` — 로봇 운영 현재 상태

장치당 정확히 한 행. 업무 관점의 "지금": 진행 중 임무, 충전 진행 여부,
미해제 장애 요약. 운영 이벤트를 한 번이라도 보낸 장치만 포함되며, "현재"는
스냅샷 생성 시각이 아니라 **마지막으로 수집된 이벤트 기준**이다.

| 열 | JSON 타입 | null | 의미 |
| --- | --- | --- | --- |
| `device_id` | 문자열 | X | 로봇 |
| `last_event_at` | 타임스탬프 문자열 | X | 마지막 운영 이벤트 시각 (UTC) |
| `last_event_type` | 문자열 | X | 마지막 이벤트 종류 (11종 열거값) |
| `is_on_mission` | 정수 0/1 | X | 진행 중 임무 존재 여부 |
| `current_mission_id` | UUID 문자열 | O | 진행 중 임무. 없으면 `null` |
| `current_mission_started_at` | 타임스탬프 문자열 | O | 진행 중 임무 시작 시각 |
| `current_mission_type` / `current_mission_route_id` | 문자열 | O | 진행 중 임무 종류·경로 |
| `is_charging` | 정수 0/1 | X | 진행 중 충전 세션 존재 여부 |
| `charging_started_at` | 타임스탬프 문자열 | O | 진행 중 충전 시작 시각 |
| `open_fault_count` | 정수 | X | 미해제 장애 수 (없으면 0) |
| `latest_open_fault_id` / `latest_open_fault_code` / `latest_open_fault_severity` | 문자열 | O | 최신 미해제 장애 |
| `latest_open_fault_raised_at` | 타임스탬프 문자열 | O | 최신 미해제 장애 발생 시각 |

## 12. Java 적재 검증 체크리스트

1. `schema_version = 4`, 아홉 모델 key가 모두 존재하는지 확인한다.
2. 모델별 `columns`가 이 문서와 일치하는지 확인한다 (열 추가·삭제 감지).
3. 모델별 grain unique key 위반이 없는지 확인한다.
4. 열거값 열이 2절 목록을 벗어나지 않는지 확인한다.
5. 타임스탬프를 UTC로 파싱하고, `observed_date`는 변환 없이 그대로 쓴다.
6. `is_open`, `is_on_mission`, `is_charging`은 정수 0/1을 불리언으로
   매핑한다.
7. 평균 재집계는 3절·8절의 sum/count 규칙만 사용한다.
