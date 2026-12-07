{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['raised_at', 'device_id', 'fault_id']
    )
}}

-- One row per fault occurrence. Unlike mission history, open (uncleared)
-- faults are included with is_open = true: an unresolved fault is exactly
-- what an operations dashboard must surface, so hiding it until it clears
-- would defeat the table's purpose.
select
    assumeNotNull(fault_id) as fault_id,
    device_id,
    minIf(occurred_at, event_type = 'FAULT_RAISED') as raised_at,
    if(
        countIf(event_type = 'FAULT_CLEARED') = 0,
        cast(null, 'Nullable(DateTime64(3, ''UTC''))'),
        maxIf(occurred_at, event_type = 'FAULT_CLEARED')
    ) as cleared_at,
    countIf(event_type = 'FAULT_CLEARED') = 0 as is_open,
    if(
        countIf(event_type = 'FAULT_CLEARED') = 0,
        cast(null, 'Nullable(Float64)'),
        dateDiff(
            'second',
            minIf(occurred_at, event_type = 'FAULT_RAISED'),
            maxIf(occurred_at, event_type = 'FAULT_CLEARED')
        ) / 60.0
    ) as duration_minutes,
    argMinIf(severity, occurred_at, event_type = 'FAULT_RAISED') as severity,
    argMinIf(fault_code, occurred_at, event_type = 'FAULT_RAISED') as fault_code,
    argMinIf(fault_component, occurred_at, event_type = 'FAULT_RAISED')
        as fault_component,
    argMinIf(fault_message, occurred_at, event_type = 'FAULT_RAISED') as fault_message,
    -- Filled when the fault was raised during a mission; null otherwise.
    argMinIf(mission_id, occurred_at, event_type = 'FAULT_RAISED') as mission_id
from {{ ref('silver_robot_operation_events') }}
where
    fault_id is not null
    and event_type in ('FAULT_RAISED', 'FAULT_CLEARED')
group by fault_id, device_id
-- A cleared event without a raised event is a contradiction; the pair test
-- reports it and this table stays free of rows with epoch defaults.
having countIf(event_type = 'FAULT_RAISED') >= 1
