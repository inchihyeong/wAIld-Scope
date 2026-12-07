with ranked_bronze_events as (
    select
        *,
        row_number() over (
            partition by telemetry_id
            order by received_at asc
        ) as bronze_attempt_rank
    from {{ source('core_ai', 'bronze_robot_telemetry_events') }}
)

select
    telemetry_id,
    batch_id,
    received_at,
    device_id,
    captured_at,
    sequence,
    JSONExtract(
        JSONExtractRaw(payload, 'location'),
        'latitude',
        'Nullable(Float64)'
    ) as latitude,
    JSONExtract(
        JSONExtractRaw(payload, 'location'),
        'longitude',
        'Nullable(Float64)'
    ) as longitude,
    JSONExtract(
        JSONExtractRaw(payload, 'location'),
        'altitude_m',
        'Nullable(Float64)'
    ) as altitude_m,
    JSONExtract(
        JSONExtractRaw(payload, 'location'),
        'accuracy_m',
        'Nullable(Float64)'
    ) as location_accuracy_m,
    JSONExtract(
        JSONExtractRaw(payload, 'location'),
        'heading_deg',
        'Nullable(Float64)'
    ) as heading_deg,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'acceleration_mps2'),
        'x',
        'Nullable(Float64)'
    ) as acceleration_x_mps2,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'acceleration_mps2'),
        'y',
        'Nullable(Float64)'
    ) as acceleration_y_mps2,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'acceleration_mps2'),
        'z',
        'Nullable(Float64)'
    ) as acceleration_z_mps2,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'angular_velocity_dps'),
        'x',
        'Nullable(Float64)'
    ) as angular_velocity_x_dps,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'angular_velocity_dps'),
        'y',
        'Nullable(Float64)'
    ) as angular_velocity_y_dps,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'angular_velocity_dps'),
        'z',
        'Nullable(Float64)'
    ) as angular_velocity_z_dps,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'magnetic_field_ut'),
        'x',
        'Nullable(Float64)'
    ) as magnetic_field_x_ut,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'magnetic_field_ut'),
        'y',
        'Nullable(Float64)'
    ) as magnetic_field_y_ut,
    JSONExtract(
        JSONExtractRaw(JSONExtractRaw(payload, 'imu'), 'magnetic_field_ut'),
        'z',
        'Nullable(Float64)'
    ) as magnetic_field_z_ut,
    JSONExtract(
        JSONExtractRaw(payload, 'orientation'),
        'roll_deg',
        'Nullable(Float64)'
    ) as roll_deg,
    JSONExtract(
        JSONExtractRaw(payload, 'orientation'),
        'pitch_deg',
        'Nullable(Float64)'
    ) as pitch_deg,
    JSONExtract(
        JSONExtractRaw(payload, 'orientation'),
        'yaw_deg',
        'Nullable(Float64)'
    ) as yaw_deg,
    JSONExtract(
        JSONExtractRaw(payload, 'orientation'),
        'slope_deg',
        'Nullable(Float64)'
    ) as slope_deg,
    JSONExtract(
        JSONExtractRaw(payload, 'motion'),
        'speed_mps',
        'Nullable(Float64)'
    ) as speed_mps,
    JSONExtract(
        JSONExtractRaw(payload, 'motion'),
        'linear_acceleration_mps2',
        'Nullable(Float64)'
    ) as linear_acceleration_mps2,
    JSONExtract(
        JSONExtractRaw(payload, 'motion'),
        'distance_m',
        'Nullable(Float64)'
    ) as distance_m,
    JSONExtract(
        JSONExtractRaw(payload, 'motion'),
        'motion_state',
        'Nullable(String)'
    ) as motion_state,
    JSONExtract(
        JSONExtractRaw(payload, 'environment'),
        'temperature_c',
        'Nullable(Float64)'
    ) as temperature_c,
    JSONExtract(
        JSONExtractRaw(payload, 'environment'),
        'humidity_percent',
        'Nullable(Float64)'
    ) as humidity_percent,
    JSONExtract(
        JSONExtractRaw(payload, 'power'),
        'battery_percent',
        'Nullable(Float64)'
    ) as battery_percent,
    JSONExtract(
        JSONExtractRaw(payload, 'power'),
        'battery_voltage',
        'Nullable(Float64)'
    ) as battery_voltage,
    JSONExtract(
        JSONExtractRaw(payload, 'system'),
        'cpu_temperature_c',
        'Nullable(Float64)'
    ) as cpu_temperature_c,
    JSONExtract(
        JSONExtractRaw(payload, 'system'),
        'signal_strength_dbm',
        'Nullable(Float64)'
    ) as signal_strength_dbm,
    JSONExtract(
        JSONExtractRaw(payload, 'system'),
        'sensor_status',
        'Nullable(String)'
    ) as sensor_status
from ranked_bronze_events
where bronze_attempt_rank = 1
