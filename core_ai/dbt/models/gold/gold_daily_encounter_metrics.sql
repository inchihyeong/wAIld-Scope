{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_date', 'species', 'device_id']
    )
}}

-- Daily counts at encounter grain, alongside the track counts the other Gold models
-- report. gold_daily_species_metrics counts observation events, and an edge tracker
-- emits several events for one animal, so that count answers "how many tracks" rather
-- than "how many animals". This model answers the second question.
--
-- Added as a separate table rather than as columns on gold_daily_species_metrics,
-- because encounter grain would change that model's grain, its uniqueness test, and
-- the Java Gold delivery contract.

with encounter_span as (
    select
        encounter_id,
        any(device_id) as device_id,
        min(first_seen_at) as started_at,
        max(last_seen_at) as ended_at,
        -- Named to avoid colliding with the outer query's output aliases:
        -- ClickHouse substitutes same-name aliases into later expressions, so
        -- reusing track_count here turns sum(track_count) into sum(sum(...)).
        count() as encounter_track_count,
        sum(frame_count) as encounter_frame_count,
        -- One encounter resolves to one species and one animal, so any() is safe here
        -- and argMax over a per-event timestamp would only add noise.
        any(species) as species,
        any(species_status) as species_status,
        any(identity_mode) as identity_mode,
        anyIf(animal_id, animal_id != '') as animal_id,
        maxIf(1, species_overridden_by_encounter) as had_species_override
    from {{ ref('silver_observation_encounters') }}
    group by encounter_id
)

select
    assumeNotNull(
        toDate(started_at, '{{ var("reporting_timezone") }}')
    ) as observed_date,
    device_id,
    species,
    species_status,
    identity_mode,
    uniqExact(encounter_id) as encounter_count,
    sum(encounter_track_count) as track_count,
    sum(encounter_frame_count) as frame_count,
    uniqExactIf(animal_id, animal_id != '') as animal_count,
    -- How much track fragmentation the encounter grouping absorbed. A value above 1
    -- means the edge tracker was splitting animals; at 1 it was not.
    round(sum(encounter_track_count) / uniqExact(encounter_id), 3) as tracks_per_encounter,
    -- Encounters where pooling the tracks changed the species answer. A rising value
    -- means single tracks are increasingly unreliable on their own.
    countIf(had_species_override = 1) as species_override_count,
    round(avg(dateDiff('second', started_at, ended_at)), 1) as average_duration_seconds
from encounter_span
where started_at is not null
group by 1, 2, 3, 4, 5
