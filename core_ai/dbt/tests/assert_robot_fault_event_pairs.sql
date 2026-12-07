-- An open fault (raised but not yet cleared) is a normal state, so this test
-- only fails on true contradictions: one fault_id raised or cleared more than
-- once, or cleared without ever being raised. Recurring faults must use a new
-- fault_id per occurrence.
select
    fault_id,
    countIf(event_type = 'FAULT_RAISED') as raised_count,
    countIf(event_type = 'FAULT_CLEARED') as cleared_count
from {{ ref('silver_robot_operation_events') }}
where fault_id is not null and event_type in ('FAULT_RAISED', 'FAULT_CLEARED')
group by fault_id
having
    raised_count > 1
    or cleared_count > 1
    or (cleared_count = 1 and raised_count = 0)
