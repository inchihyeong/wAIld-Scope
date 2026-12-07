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
        argMax(analysis_status, tuple(completed_at, written_at)) as analysis_status,
        argMax(species, tuple(completed_at, written_at)) as species,
        argMax(species_confidence, tuple(completed_at, written_at)) as species_confidence,
        argMax(identity_status, tuple(completed_at, written_at)) as identity_status,
        argMax(identity_similarity, tuple(completed_at, written_at)) as identity_similarity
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
    count() as observation_count,
    sum(toFloat64(analysis.species_confidence)) as species_confidence_sum,
    count() as species_confidence_count,
    avg(analysis.species_confidence) as average_species_confidence,
    sumIf(
        toFloat64(analysis.identity_similarity),
        analysis.identity_status in ('MATCHED', 'UNCERTAIN')
    ) as identity_similarity_sum,
    countIf(
        analysis.identity_status in ('MATCHED', 'UNCERTAIN')
    ) as identity_similarity_count,
    avgIf(analysis.identity_similarity, analysis.identity_status in ('MATCHED', 'UNCERTAIN'))
        as average_identity_similarity,
    countIf(analysis.identity_status = 'MATCHED') as matched_count,
    countIf(analysis.identity_status = 'NEW') as new_count,
    countIf(analysis.identity_status = 'UNCERTAIN') as uncertain_count
from latest_analysis_per_event as analysis
inner join {{ ref('silver_observations') }} as observation using (event_id)
where observation.first_seen_at is not null
group by 1, 2, 3, 4, 5
