package com.waildscope.backend.domain.gold.vo;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.BOOL01;
import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.DATE;
import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.DOUBLE;
import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.LONG;
import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.STRING;
import static com.waildscope.backend.domain.gold.vo.GoldModel.ColumnType.TIMESTAMP;

/**
 * Gold 스냅샷 아홉 모델의 스키마. 정본은 docs/other/Java-Gold-테이블-명세서.md.
 *
 * <h2>왜 모델마다 DTO 를 안 만들었나</h2>
 * 아홉 모델 합쳐 컬럼이 <b>150개 가까이</b>다. DTO 로 만들면 필드 선언만 그만큼 늘어나는데,
 * <b>수신부는 값을 해석하지 않고 그대로 저장하기만 한다</b> — 타입을 아는 이유가 오직
 * "JSON 문자열을 DB 컬럼 타입으로 바꾸기" 하나뿐이다.
 *
 * <p>그래서 <b>컬럼 목록과 타입을 이 표 하나에 두고</b> 검증·변환·INSERT 가 전부 여기서 나온다.
 * 계약이 바뀌면 고칠 곳도 여기 하나다. 위험한 변환(시각·불리언)이 한곳에 모여 있는 것이
 * 아홉 군데 흩어진 것보다 안전하다.
 *
 * <p>⚠️ <b>{@link #columns()} 순서가 곧 INSERT 컬럼 순서다.</b> 값 리스트를 같은 순서로
 * 만들어 넘기므로 여기서 순서를 바꾸면 <b>값이 엉뚱한 컬럼에 들어간다</b> —
 * 타입만 맞으면 DB 도 안 막아 준다. 명세서의 열 순서를 그대로 옮겼다.
 */
public enum GoldModel {

    DAILY_SPECIES_METRICS("daily_species_metrics", "web_daily_species_summary", List.of(
            col("observed_date", DATE),
            col("device_id", STRING),
            col("species", STRING),
            col("analysis_status", STRING),
            col("identity_status", STRING),
            col("observation_count", LONG),
            col("species_confidence_sum", DOUBLE),
            col("species_confidence_count", LONG),
            col("average_species_confidence", DOUBLE),
            col("identity_similarity_sum", DOUBLE),
            col("identity_similarity_count", LONG),
            col("average_identity_similarity", DOUBLE),
            col("matched_count", LONG),
            col("new_count", LONG),
            col("uncertain_count", LONG))),

    DAILY_SPECIES_REGIONS("daily_species_regions", "web_daily_species_region_summary", List.of(
            col("observed_date", DATE),
            col("device_id", STRING),
            col("species", STRING),
            col("analysis_status", STRING),
            col("identity_status", STRING),
            col("latitude_grid", DOUBLE),
            col("longitude_grid", DOUBLE),
            col("observation_count", LONG),
            col("identified_observation_count", LONG))),

    ROBOT_TELEMETRY_MINUTE("robot_telemetry_minute", "web_robot_telemetry_minute", List.of(
            col("observed_minute", TIMESTAMP),
            col("device_id", STRING),
            col("sample_count", LONG),
            col("gps_sample_count", LONG),
            col("moving_sample_count", LONG),
            col("average_speed_mps", DOUBLE),
            col("maximum_speed_mps", DOUBLE),
            col("maximum_absolute_acceleration_mps2", DOUBLE),
            col("average_slope_deg", DOUBLE),
            col("maximum_slope_deg", DOUBLE),
            col("maximum_absolute_roll_deg", DOUBLE),
            col("maximum_absolute_pitch_deg", DOUBLE),
            col("average_temperature_c", DOUBLE),
            col("average_humidity_percent", DOUBLE),
            col("average_battery_percent", DOUBLE),
            col("minimum_battery_percent", DOUBLE),
            col("average_cpu_temperature_c", DOUBLE),
            col("maximum_cpu_temperature_c", DOUBLE),
            col("last_latitude", DOUBLE),
            col("last_longitude", DOUBLE),
            col("last_signal_strength_dbm", DOUBLE),
            col("last_sensor_status", STRING),
            col("warning_sample_count", LONG),
            col("critical_sample_count", LONG))),

    ROBOT_DAILY_OPERATIONS("robot_daily_operations", "web_robot_daily_operations", List.of(
            col("observed_date", DATE),
            col("device_id", STRING),
            col("sample_count", LONG),
            col("first_sample_at", TIMESTAMP),
            col("last_sample_at", TIMESTAMP),
            col("gps_sample_count", LONG),
            col("moving_sample_count", LONG),
            col("average_speed_mps", DOUBLE),
            col("maximum_speed_mps", DOUBLE),
            col("maximum_absolute_acceleration_mps2", DOUBLE),
            col("high_acceleration_sample_count", LONG),
            col("maximum_slope_deg", DOUBLE),
            col("maximum_absolute_roll_deg", DOUBLE),
            col("maximum_absolute_pitch_deg", DOUBLE),
            col("average_temperature_c", DOUBLE),
            col("minimum_temperature_c", DOUBLE),
            col("maximum_temperature_c", DOUBLE),
            col("average_humidity_percent", DOUBLE),
            col("maximum_cpu_temperature_c", DOUBLE),
            col("minimum_battery_percent", DOUBLE),
            col("odometer_delta_m", DOUBLE),
            col("warning_sample_count", LONG),
            col("critical_sample_count", LONG))),

    ROBOT_LATEST_STATUS("robot_latest_status", "web_robot_latest_status", List.of(
            col("device_id", STRING),
            col("last_seen_at", TIMESTAMP),
            col("latitude", DOUBLE),
            col("longitude", DOUBLE),
            col("altitude_m", DOUBLE),
            col("location_accuracy_m", DOUBLE),
            col("heading_deg", DOUBLE),
            col("speed_mps", DOUBLE),
            col("motion_state", STRING),
            col("roll_deg", DOUBLE),
            col("pitch_deg", DOUBLE),
            col("yaw_deg", DOUBLE),
            col("slope_deg", DOUBLE),
            col("temperature_c", DOUBLE),
            col("humidity_percent", DOUBLE),
            col("battery_percent", DOUBLE),
            col("battery_voltage", DOUBLE),
            col("cpu_temperature_c", DOUBLE),
            col("signal_strength_dbm", DOUBLE),
            col("sensor_status", STRING))),

    ROBOT_DAILY_ACTIVITY("robot_daily_activity", "web_robot_daily_activity", List.of(
            col("observed_date", DATE),
            col("device_id", STRING),
            col("mission_started_count", LONG),
            col("mission_completed_count", LONG),
            col("mission_failed_count", LONG),
            col("command_sent_count", LONG),
            col("command_acked_count", LONG),
            col("command_failed_count", LONG),
            col("average_command_latency_ms", DOUBLE),
            col("charging_session_count", LONG),
            col("charging_duration_minutes", DOUBLE),
            col("completed_mission_distance_m", DOUBLE),
            col("fault_raised_count", LONG),
            col("fault_cleared_count", LONG),
            col("critical_fault_count", LONG),
            col("emergency_stop_count", LONG),
            col("mission_success_rate", DOUBLE),
            col("command_success_rate", DOUBLE))),

    ROBOT_MISSION_HISTORY("robot_mission_history", "web_robot_mission_history", List.of(
            col("mission_id", STRING),
            col("device_id", STRING),
            col("mission_started_at", TIMESTAMP),
            col("mission_ended_at", TIMESTAMP),
            col("mission_status", STRING),
            col("mission_type", STRING),
            col("route_id", STRING),
            col("planned_distance_m", DOUBLE),
            col("actual_distance_m", DOUBLE),
            col("duration_seconds", LONG),
            col("failure_code", STRING))),

    ROBOT_FAULT_HISTORY("robot_fault_history", "web_robot_fault_history", List.of(
            col("fault_id", STRING),
            col("device_id", STRING),
            col("raised_at", TIMESTAMP),
            col("cleared_at", TIMESTAMP),
            col("is_open", BOOL01),
            col("duration_minutes", DOUBLE),
            col("severity", STRING),
            col("fault_code", STRING),
            col("fault_component", STRING),
            col("fault_message", STRING),
            col("mission_id", STRING))),

    ROBOT_OPERATION_STATUS("robot_operation_status", "web_robot_operation_status", List.of(
            col("device_id", STRING),
            col("last_event_at", TIMESTAMP),
            col("last_event_type", STRING),
            col("is_on_mission", BOOL01),
            col("current_mission_id", STRING),
            col("current_mission_started_at", TIMESTAMP),
            col("current_mission_type", STRING),
            col("current_mission_route_id", STRING),
            col("is_charging", BOOL01),
            col("charging_started_at", TIMESTAMP),
            col("open_fault_count", LONG),
            col("latest_open_fault_id", STRING),
            col("latest_open_fault_code", STRING),
            col("latest_open_fault_severity", STRING),
            col("latest_open_fault_raised_at", TIMESTAMP)));

    /** JSON 값이 어떤 자바 타입으로 바뀌어야 하는가. 변환은 {@code GoldRowConverter} 가 한다. */
    public enum ColumnType {
        STRING,
        /** {@code "2026-07-28"} — KST 발생일이라 <b>변환하지 않고 그대로</b> 쓴다. */
        DATE,
        /** {@code "2026-07-28T13:30:00+00:00"} — 오프셋을 붙여 오므로 UTC 로 정규화한다. */
        TIMESTAMP,
        LONG,
        DOUBLE,
        /** 0/1 정수로 온다 ({@code true}/{@code false} 아님). TINYINT(1) 에 그대로 넣는다. */
        BOOL01
    }

    public record Column(String name, ColumnType type) {
    }

    private static Column col(String name, ColumnType type) {
        return new Column(name, type);
    }

    private final String payloadKey;
    private final String table;
    private final List<Column> columns;
    private final List<String> columnNames;

    GoldModel(String payloadKey, String table, List<Column> columns) {
        this.payloadKey = payloadKey;
        this.table = table;
        this.columns = columns;
        this.columnNames = columns.stream().map(Column::name).toList();
    }

    /** 요청 본문 {@code models} 객체의 키. */
    public String payloadKey() {
        return payloadKey;
    }

    /**
     * MySQL projection 테이블 이름.
     *
     * <p>⚠️ SQL 에 {@code ${}} 로 꽂힌다. <b>여기 값은 enum 상수라 외부 입력이 아니다</b> —
     * 요청 본문의 문자열이 이 자리에 오는 경로는 없다({@link #ofPayloadKey} 가 화이트리스트다).
     */
    public String table() {
        return table;
    }

    public List<Column> columns() {
        return columns;
    }

    /** 계약이 보내야 하는 컬럼 이름, <b>순서 그대로</b>. INSERT 컬럼 순서이기도 하다. */
    public List<String> columnNames() {
        return columnNames;
    }

    /** grain(unique key) 검증에 쓰는 이름표. 실제 유일성은 DB 의 uk_* 제약이 최종 방어선이다. */
    public String label() {
        return payloadKey;
    }

    public static GoldModel ofPayloadKey(String key) {
        for (GoldModel model : values()) {
            if (model.payloadKey.equals(key)) {
                return model;
            }
        }
        throw new IllegalArgumentException("모르는 Gold 모델: " + key);
    }

    /** 계약이 요구하는 아홉 키. 하나라도 빠지면 400 이다. */
    public static Set<String> allPayloadKeys() {
        return java.util.Arrays.stream(values())
                .map(GoldModel::payloadKey)
                .collect(Collectors.toUnmodifiableSet());
    }
}
