select *
from {{ ref('silver_robot_telemetry') }}
where
    (latitude is not null and (latitude < -90 or latitude > 90))
    or (longitude is not null and (longitude < -180 or longitude > 180))
    or (humidity_percent is not null and (humidity_percent < 0 or humidity_percent > 100))
    or (battery_percent is not null and (battery_percent < 0 or battery_percent > 100))
    or (slope_deg is not null and (slope_deg < 0 or slope_deg > 90))
    or speed_mps < 0
