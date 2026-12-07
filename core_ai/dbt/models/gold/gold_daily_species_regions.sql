{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_date', 'species', 'device_id']
    )
}}

with latest_analysis_per_event as (
    select
        event_id,
        argMax(species, tuple(completed_at, written_at)) as species,
        argMax(analysis_status, tuple(completed_at, written_at)) as analysis_status,
        argMax(identity_status, tuple(completed_at, written_at)) as identity_status
    from {{ source('core_ai', 'silver_analysis_results') }}
    where analysis_run_id != 0
    group by event_id
)

select
    assumeNotNull(
        toDate(observation.first_seen_at, '{{ var("reporting_timezone") }}')
    ) as observed_date,
    observation.device_id as device_id,
    analysis.species,
    analysis.analysis_status,
    analysis.identity_status,
    round(observation.latitude, 2) as latitude_grid,
    round(observation.longitude, 2) as longitude_grid,
    count() as observation_count,
    uniqExactIf(observation.event_id, analysis.identity_status in ('MATCHED', 'NEW'))
        as identified_observation_count
from latest_analysis_per_event as analysis
inner join {{ ref('silver_observations') }} as observation using (event_id)
where observation.first_seen_at is not null
  and observation.latitude is not null
  and observation.longitude is not null
group by 1, 2, 3, 4, 5, 6, 7
