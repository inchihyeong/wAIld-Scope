{{
    config(
        materialized='table',
        engine='ReplacingMergeTree(last_event_at)',
        order_by=['device_id']
    )
}}

-- Current operational state per robot, complementing the telemetry-based
-- gold_robot_latest_status. Finished work lives in gold_robot_mission_history
-- and gold_robot_fault_history; this table answers "what is the robot doing
-- right now": the mission it is on, whether it is charging, and which faults
-- are still open. In-flight work therefore has a first-class surface instead
-- of leaking into the history tables as half-filled rows.
--
-- ClickHouse left joins fill non-matching rows with type defaults rather than
-- nulls, so every joined column is made Nullable inside its CTE.

with device_last_event as (
    select
        device_id,
        max(occurred_at) as last_event_at,
        argMax(event_type, occurred_at) as last_event_type
    from {{ ref('silver_robot_operation_events') }}
    group by device_id
),

open_missions as (
    select
        device_id,
        argMax(mission_id, started_at) as current_mission_id,
        toNullable(max(started_at)) as current_mission_started_at,
        argMax(mission_type, started_at) as current_mission_type,
        argMax(route_id, started_at) as current_mission_route_id
    from (
        select
            mission_id,
            device_id,
            minIf(occurred_at, event_type = 'MISSION_STARTED') as started_at,
            argMinIf(
                mission_type, occurred_at, event_type = 'MISSION_STARTED'
            ) as mission_type,
            argMinIf(
                route_id, occurred_at, event_type = 'MISSION_STARTED'
            ) as route_id
        from {{ ref('silver_robot_operation_events') }}
        where mission_id is not null and event_type like 'MISSION_%'
        group by mission_id, device_id
        having
            countIf(event_type = 'MISSION_STARTED') >= 1
            and countIf(
                event_type in ('MISSION_COMPLETED', 'MISSION_FAILED')
            ) = 0
    )
    group by device_id
),

open_charging as (
    select
        device_id,
        toNullable(max(started_at)) as charging_started_at
    from (
        select
            command_id,
            device_id,
            minIf(occurred_at, event_type = 'CHARGING_STARTED') as started_at
        from {{ ref('silver_robot_operation_events') }}
        where command_id is not null and event_type like 'CHARGING_%'
        group by command_id, device_id
        having
            countIf(event_type = 'CHARGING_STARTED') >= 1
            and countIf(event_type = 'CHARGING_COMPLETED') = 0
    )
    group by device_id
),

open_faults as (
    select
        device_id,
        count() as open_fault_count,
        toNullable(argMax(fault_id, raised_at)) as latest_open_fault_id,
        argMax(fault_code, raised_at) as latest_open_fault_code,
        toNullable(argMax(severity, raised_at)) as latest_open_fault_severity,
        toNullable(max(raised_at)) as latest_open_fault_raised_at
    from {{ ref('gold_robot_fault_history') }}
    where is_open
    group by device_id
)

select
    device_last_event.device_id as device_id,
    device_last_event.last_event_at as last_event_at,
    device_last_event.last_event_type as last_event_type,
    open_missions.current_mission_id is not null as is_on_mission,
    open_missions.current_mission_id as current_mission_id,
    open_missions.current_mission_started_at as current_mission_started_at,
    open_missions.current_mission_type as current_mission_type,
    open_missions.current_mission_route_id as current_mission_route_id,
    open_charging.charging_started_at is not null as is_charging,
    open_charging.charging_started_at as charging_started_at,
    open_faults.open_fault_count as open_fault_count,
    open_faults.latest_open_fault_id as latest_open_fault_id,
    open_faults.latest_open_fault_code as latest_open_fault_code,
    open_faults.latest_open_fault_severity as latest_open_fault_severity,
    open_faults.latest_open_fault_raised_at as latest_open_fault_raised_at
from device_last_event
left join open_missions using (device_id)
left join open_charging using (device_id)
left join open_faults using (device_id)
