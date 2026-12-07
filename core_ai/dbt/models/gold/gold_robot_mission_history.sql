{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['mission_started_at', 'device_id', 'mission_id']
    )
}}

select
    assumeNotNull(mission_id) as mission_id,
    device_id,
    minIf(occurred_at, event_type = 'MISSION_STARTED') as mission_started_at,
    maxIf(
        occurred_at,
        event_type in ('MISSION_COMPLETED', 'MISSION_FAILED')
    ) as mission_ended_at,
    argMaxIf(
        event_type,
        occurred_at,
        event_type in ('MISSION_COMPLETED', 'MISSION_FAILED')
    ) as mission_status,
    argMax(mission_type, occurred_at) as mission_type,
    argMax(route_id, occurred_at) as route_id,
    argMax(planned_distance_m, occurred_at) as planned_distance_m,
    argMax(actual_distance_m, occurred_at) as actual_distance_m,
    argMax(duration_seconds, occurred_at) as duration_seconds,
    argMax(failure_code, occurred_at) as failure_code
from {{ ref('silver_robot_operation_events') }}
where
    mission_id is not null
    and event_type in ('MISSION_STARTED', 'MISSION_COMPLETED', 'MISSION_FAILED')
group by mission_id, device_id
-- This table documents finished missions only. An in-flight mission has no
-- terminal event yet; emitting it here would produce epoch timestamps and an
-- empty status from the *If aggregates, so it stays out until it ends.
having
    countIf(event_type = 'MISSION_STARTED') >= 1
    and countIf(event_type in ('MISSION_COMPLETED', 'MISSION_FAILED')) >= 1
