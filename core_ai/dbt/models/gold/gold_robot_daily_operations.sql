{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_date', 'device_id']
    )
}}

select
    toDate(captured_at, '{{ var("reporting_timezone") }}') as observed_date,
    device_id,
    count() as sample_count,
    min(captured_at) as first_sample_at,
    max(captured_at) as last_sample_at,
    countIf(latitude is not null and longitude is not null) as gps_sample_count,
    countIf(motion_state in ('MOVING', 'TURNING')) as moving_sample_count,
    avg(speed_mps) as average_speed_mps,
    max(speed_mps) as maximum_speed_mps,
    max(abs(linear_acceleration_mps2)) as maximum_absolute_acceleration_mps2,
    countIf(abs(linear_acceleration_mps2) >= 3.0) as high_acceleration_sample_count,
    max(slope_deg) as maximum_slope_deg,
    max(abs(roll_deg)) as maximum_absolute_roll_deg,
    max(abs(pitch_deg)) as maximum_absolute_pitch_deg,
    avg(temperature_c) as average_temperature_c,
    min(temperature_c) as minimum_temperature_c,
    max(temperature_c) as maximum_temperature_c,
    avg(humidity_percent) as average_humidity_percent,
    max(cpu_temperature_c) as maximum_cpu_temperature_c,
    min(battery_percent) as minimum_battery_percent,
    greatest(max(distance_m) - min(distance_m), 0) as odometer_delta_m,
    countIf(sensor_status = 'WARNING') as warning_sample_count,
    countIf(sensor_status = 'CRITICAL') as critical_sample_count
from {{ ref('silver_robot_telemetry') }}
group by 1, 2
