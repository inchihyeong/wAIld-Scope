{{
    config(
        materialized='table',
        engine='ReplacingMergeTree(last_seen_at)',
        order_by=['device_id']
    )
}}

select
    device_id,
    max(captured_at) as last_seen_at,
    argMax(latitude, captured_at) as latitude,
    argMax(longitude, captured_at) as longitude,
    argMax(altitude_m, captured_at) as altitude_m,
    argMax(location_accuracy_m, captured_at) as location_accuracy_m,
    argMax(heading_deg, captured_at) as heading_deg,
    argMax(speed_mps, captured_at) as speed_mps,
    argMax(motion_state, captured_at) as motion_state,
    argMax(roll_deg, captured_at) as roll_deg,
    argMax(pitch_deg, captured_at) as pitch_deg,
    argMax(yaw_deg, captured_at) as yaw_deg,
    argMax(slope_deg, captured_at) as slope_deg,
    argMax(temperature_c, captured_at) as temperature_c,
    argMax(humidity_percent, captured_at) as humidity_percent,
    argMax(battery_percent, captured_at) as battery_percent,
    argMax(battery_voltage, captured_at) as battery_voltage,
    argMax(cpu_temperature_c, captured_at) as cpu_temperature_c,
    argMax(signal_strength_dbm, captured_at) as signal_strength_dbm,
    argMax(sensor_status, captured_at) as sensor_status
from {{ ref('silver_robot_telemetry') }}
group by device_id
