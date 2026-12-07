{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_minute', 'device_id']
    )
}}

select
    toStartOfMinute(captured_at) as observed_minute,
    device_id,
    count() as sample_count,
    countIf(latitude is not null and longitude is not null) as gps_sample_count,
    countIf(motion_state in ('MOVING', 'TURNING')) as moving_sample_count,
    avg(speed_mps) as average_speed_mps,
    max(speed_mps) as maximum_speed_mps,
    max(abs(linear_acceleration_mps2)) as maximum_absolute_acceleration_mps2,
    avg(slope_deg) as average_slope_deg,
    max(slope_deg) as maximum_slope_deg,
    max(abs(roll_deg)) as maximum_absolute_roll_deg,
    max(abs(pitch_deg)) as maximum_absolute_pitch_deg,
    avg(temperature_c) as average_temperature_c,
    avg(humidity_percent) as average_humidity_percent,
    avg(battery_percent) as average_battery_percent,
    min(battery_percent) as minimum_battery_percent,
    avg(cpu_temperature_c) as average_cpu_temperature_c,
    max(cpu_temperature_c) as maximum_cpu_temperature_c,
    argMax(latitude, captured_at) as last_latitude,
    argMax(longitude, captured_at) as last_longitude,
    argMax(signal_strength_dbm, captured_at) as last_signal_strength_dbm,
    argMax(sensor_status, captured_at) as last_sensor_status,
    countIf(sensor_status = 'WARNING') as warning_sample_count,
    countIf(sensor_status = 'CRITICAL') as critical_sample_count
from {{ ref('silver_robot_telemetry') }}
group by 1, 2
