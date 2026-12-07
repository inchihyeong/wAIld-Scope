{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_date', 'device_id']
    )
}}

with daily as (
    select
        toDate(occurred_at, '{{ var("reporting_timezone") }}') as observed_date,
        device_id,
        countIf(event_type = 'MISSION_STARTED') as mission_started_count,
        countIf(event_type = 'MISSION_COMPLETED') as mission_completed_count,
        countIf(event_type = 'MISSION_FAILED') as mission_failed_count,
        countIf(event_type = 'COMMAND_SENT') as command_sent_count,
        countIf(event_type = 'COMMAND_ACKED') as command_acked_count,
        countIf(event_type = 'COMMAND_FAILED') as command_failed_count,
        avgIf(command_latency_ms, event_type = 'COMMAND_ACKED') as average_command_latency_ms,
        countIf(event_type = 'CHARGING_COMPLETED') as charging_session_count,
        sumIf(duration_seconds, event_type = 'CHARGING_COMPLETED') / 60.0
            as charging_duration_minutes,
        sumIf(actual_distance_m, event_type = 'MISSION_COMPLETED')
            as completed_mission_distance_m,
        countIf(event_type = 'FAULT_RAISED') as fault_raised_count,
        countIf(event_type = 'FAULT_RAISED' and severity = 'CRITICAL')
            as critical_fault_count,
        countIf(event_type = 'FAULT_CLEARED') as fault_cleared_count,
        countIf(event_type = 'EMERGENCY_STOP') as emergency_stop_count
    from {{ ref('silver_robot_operation_events') }}
    group by 1, 2
)

select
    *,
    if(
        mission_completed_count + mission_failed_count = 0,
        null,
        mission_completed_count
            / (mission_completed_count + mission_failed_count)
    ) as mission_success_rate,
    if(
        command_acked_count + command_failed_count = 0,
        null,
        command_acked_count
            / (command_acked_count + command_failed_count)
    ) as command_success_rate
from daily
