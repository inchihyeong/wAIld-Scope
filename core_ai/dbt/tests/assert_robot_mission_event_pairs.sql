-- A mission that has started but not yet ended is a normal in-flight state,
-- so this test only fails on true contradictions: duplicate starts, duplicate
-- terminal events, or a terminal event without a start.
select
    mission_id,
    countIf(event_type = 'MISSION_STARTED') as started_count,
    countIf(event_type in ('MISSION_COMPLETED', 'MISSION_FAILED')) as terminal_count
from {{ ref('silver_robot_operation_events') }}
where mission_id is not null and event_type like 'MISSION_%'
group by mission_id
having
    started_count > 1
    or terminal_count > 1
    or (terminal_count = 1 and started_count = 0)
