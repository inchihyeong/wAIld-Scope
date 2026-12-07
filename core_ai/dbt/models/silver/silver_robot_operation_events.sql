with ranked_bronze_events as (
    select
        *,
        row_number() over (
            partition by event_id
            order by received_at asc
        ) as bronze_attempt_rank
    from {{ source('core_ai', 'bronze_robot_operation_events') }}
)

select
    event_id,
    occurred_at,
    received_at,
    device_id,
    event_type,
    mission_id,
    command_id,
    severity,
    JSONExtract(payload, 'mission_type', 'Nullable(String)') as mission_type,
    JSONExtract(payload, 'route_id', 'Nullable(String)') as route_id,
    JSONExtract(payload, 'planned_distance_m', 'Nullable(Float64)')
        as planned_distance_m,
    JSONExtract(payload, 'actual_distance_m', 'Nullable(Float64)')
        as actual_distance_m,
    JSONExtract(payload, 'duration_seconds', 'Nullable(UInt64)')
        as duration_seconds,
    JSONExtract(payload, 'failure_code', 'Nullable(String)') as failure_code,
    JSONExtract(payload, 'command_type', 'Nullable(String)') as command_type,
    JSONExtract(payload, 'latency_ms', 'Nullable(UInt64)') as command_latency_ms,
    JSONExtract(payload, 'battery_start_percent', 'Nullable(Float64)')
        as battery_start_percent,
    JSONExtract(payload, 'battery_end_percent', 'Nullable(Float64)')
        as battery_end_percent,
    JSONExtract(payload, 'fault_id', 'Nullable(String)') as fault_id,
    JSONExtract(payload, 'fault_code', 'Nullable(String)') as fault_code,
    JSONExtract(payload, 'fault_component', 'Nullable(String)') as fault_component,
    JSONExtract(payload, 'message', 'Nullable(String)') as fault_message,
    JSONExtract(payload, 'resolved', 'Nullable(Bool)') as fault_resolved
from ranked_bronze_events
where bronze_attempt_rank = 1
