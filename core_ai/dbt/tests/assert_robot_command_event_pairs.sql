-- A command that was sent but not yet acked is a normal in-flight state,
-- so this test only fails on true contradictions: duplicate sends, duplicate
-- terminal events, or an ack/failure without a send.
select
    command_id,
    countIf(event_type = 'COMMAND_SENT') as sent_count,
    countIf(event_type in ('COMMAND_ACKED', 'COMMAND_FAILED')) as terminal_count
from {{ ref('silver_robot_operation_events') }}
where command_id is not null and event_type like 'COMMAND_%'
group by command_id
having
    sent_count > 1
    or terminal_count > 1
    or (terminal_count = 1 and sent_count = 0)
