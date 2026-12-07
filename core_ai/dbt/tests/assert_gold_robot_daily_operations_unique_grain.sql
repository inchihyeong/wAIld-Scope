select
    observed_date,
    device_id,
    count() as duplicate_count
from {{ ref('gold_robot_daily_operations') }}
group by 1, 2
having duplicate_count > 1
