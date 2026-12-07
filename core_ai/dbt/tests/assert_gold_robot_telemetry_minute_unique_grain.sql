select
    observed_minute,
    device_id,
    count() as duplicate_count
from {{ ref('gold_robot_telemetry_minute') }}
group by 1, 2
having duplicate_count > 1
