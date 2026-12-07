-- One row per observation event, carrying the encounter it was grouped into and the
-- species decided for that whole encounter.
--
-- Two species columns are kept deliberately. track_species is what a single track
-- claimed on its own, and species is what the encounter concluded once every track
-- was pooled. Keeping both is what makes it auditable how often pooling overrode a
-- confidently wrong track: BioCLIP 2.5 called one water deer track wild_boar at
-- 0.937 while seven frames of the same animal read water_deer above 0.99.

with latest_encounter_per_event as (
    select
        event_id,
        argMax(encounter_id, assigned_at) as encounter_id,
        argMax(device_id, assigned_at) as device_id,
        argMax(first_seen_at, assigned_at) as first_seen_at,
        argMax(last_seen_at, assigned_at) as last_seen_at,
        argMax(species, assigned_at) as track_species,
        argMax(species_confidence, assigned_at) as track_species_confidence,
        argMax(frame_count, assigned_at) as frame_count
    from {{ source('core_ai', 'core_ai_observation_encounters') }}
    group by event_id
),

latest_analysis_per_event as (
    select
        event_id,
        argMax(species, tuple(completed_at, written_at)) as species,
        argMax(species_status, tuple(completed_at, written_at)) as species_status,
        argMax(animal_id, tuple(completed_at, written_at)) as animal_id,
        argMax(identity_status, tuple(completed_at, written_at)) as identity_status,
        argMax(identity_mode, tuple(completed_at, written_at)) as identity_mode,
        argMax(analysis_status, tuple(completed_at, written_at)) as analysis_status,
        argMax(failure_reason, tuple(completed_at, written_at)) as failure_reason
    from {{ source('core_ai', 'silver_analysis_results') }}
    -- Legacy rows predate analysis_run_id and carry no encounter.
    where analysis_run_id != 0
    group by event_id
)

select
    encounter.event_id,
    encounter.encounter_id,
    encounter.device_id,
    encounter.first_seen_at,
    encounter.last_seen_at,
    encounter.frame_count,
    encounter.track_species,
    encounter.track_species_confidence,
    analysis.species,
    analysis.species_status,
    analysis.animal_id,
    analysis.identity_status,
    analysis.identity_mode,
    analysis.analysis_status,
    analysis.failure_reason,
    -- True when pooling the encounter changed the answer this track would have given
    -- on its own. Both must be present for the comparison to mean anything.
    encounter.track_species != '' and analysis.species != ''
        and encounter.track_species != analysis.species as species_overridden_by_encounter
from latest_encounter_per_event as encounter
inner join latest_analysis_per_event as analysis using (event_id)
