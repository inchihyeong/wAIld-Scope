with ranked_bronze_events as (
    select
        *,
        row_number() over (partition by event_id order by received_at asc) as bronze_attempt_rank
    from {{ source('core_ai', 'bronze_observation_events') }}
)

select
    event_id,
    received_at,
    device_id,
    track_id,
    processing_status,
    s3_keys,
    JSONExtractString(payload, 'species_candidate') as edge_species_candidate,
    JSONExtractFloat(payload, 'species_confidence') as edge_species_confidence,
    JSONExtractString(payload, 'edge_taxonomy_version') as edge_taxonomy_version,
    parseDateTime64BestEffortOrNull(JSONExtractString(payload, 'first_seen_at'), 3) as first_seen_at,
    parseDateTime64BestEffortOrNull(JSONExtractString(payload, 'last_seen_at'), 3) as last_seen_at,
    JSONExtractInt(payload, 'duration_ms') as duration_ms,
    JSONExtractInt(payload, 'frame_count') as frame_count,
    JSONExtractInt(payload, 'valid_frame_count') as valid_frame_count,
    JSONExtract(
        JSONExtractRaw(payload, 'gps'),
        'latitude',
        'Nullable(Float64)'
    ) as latitude,
    JSONExtract(
        JSONExtractRaw(payload, 'gps'),
        'longitude',
        'Nullable(Float64)'
    ) as longitude
from ranked_bronze_events
where bronze_attempt_rank = 1
