{{
    config(
        materialized='table',
        engine='MergeTree()',
        order_by=['observed_date', 'species', 'embedding_model']
    )
}}

-- Can this species' individuals be told apart by embedding at all?
--
-- No species has a validated similarity threshold, which is why every species
-- sits in SHADOW or ENCOUNTER_ONLY. Setting one needs labelled pairs, and two
-- kinds are available without any human labelling:
--
--   positive  the candidate IS the query's own encounter. One encounter is one
--             animal at one camera (time gap + bbox continuity), so a sibling
--             track scoring against it is a same-animal pair. The gallery search
--             excludes only the query event, never its encounter, so these pairs
--             appear on their own.
--   negative  the candidate's encounter overlaps the query in time on a
--             DIFFERENT device. One animal cannot be in two places at once.
--
-- A different encounter at a different time is neither: it may be the same
-- animal returning, which is precisely the question. Those pairs are dropped
-- rather than guessed - counting them as negatives would manufacture the
-- separation this model exists to measure.
--
-- Read the output as: positive_similarity_p10 is how low a true match scores,
-- negative_similarity_p90 is how high a false one scores. A positive margin
-- between them means a threshold exists; AUTO_REID is only defensible for a
-- species that holds a positive margin over several days.

with latest_assignment as (
    select
        event_id,
        argMax(encounter_id, assigned_at) as encounter_id,
        argMax(device_id, assigned_at) as device_id,
        argMax(first_seen_at, assigned_at) as first_seen_at,
        argMax(last_seen_at, assigned_at) as last_seen_at
    from {{ source('core_ai', 'core_ai_observation_encounters') }}
    group by event_id
),

encounter_window as (
    -- An encounter belongs to exactly one device, so any(device_id) is unambiguous.
    select
        encounter_id,
        any(device_id) as device_id,
        min(first_seen_at) as started_at,
        max(last_seen_at) as ended_at
    from latest_assignment
    group by encounter_id
),

candidate_encounter as (
    select distinct
        animal_id,
        encounter_id
    from {{ source('core_ai', 'reid_embeddings') }}
),

pair as (
    -- One row per (query event, candidate identity). A candidate identity can
    -- span several encounters once merges happen, so the labels are aggregated
    -- with max(): overlapping elsewhere even once proves a different animal.
    select
        assumeNotNull(toDate(score.recorded_at, '{{ var("reporting_timezone") }}'))
            as observed_date,
        score.species as species,
        score.embedding_model as embedding_model,
        score.event_id as event_id,
        score.candidate_animal_id as candidate_animal_id,
        argMax(score.similarity, score.recorded_at) as similarity,
        max(score.encounter_id = candidate_encounter.encounter_id) as is_positive,
        max(
            candidate_window.device_id != query_window.device_id
            and query_window.started_at <= candidate_window.ended_at
            and candidate_window.started_at <= query_window.ended_at
        ) as overlaps_other_device
    from {{ source('core_ai', 'reid_shadow_scores') }} as score
    inner join encounter_window as query_window
        on query_window.encounter_id = score.encounter_id
    left join candidate_encounter
        on candidate_encounter.animal_id = score.candidate_animal_id
    left join encounter_window as candidate_window
        on candidate_window.encounter_id = candidate_encounter.encounter_id
    group by observed_date, species, embedding_model, event_id, candidate_animal_id
),

daily as (
    select
        observed_date,
        species,
        embedding_model,
        countIf(is_positive = 1) as positive_pair_count,
        countIf(is_positive = 0 and overlaps_other_device = 1) as negative_pair_count,
        countIf(is_positive = 0 and overlaps_other_device = 0) as unlabelled_pair_count,
        avgIf(similarity, is_positive = 1) as raw_positive_avg,
        quantileIf(0.10)(similarity, is_positive = 1) as raw_positive_p10,
        avgIf(similarity, is_positive = 0 and overlaps_other_device = 1)
            as raw_negative_avg,
        quantileIf(0.90)(similarity, is_positive = 0 and overlaps_other_device = 1)
            as raw_negative_p90
    from pair
    group by observed_date, species, embedding_model
)

select
    observed_date,
    species,
    embedding_model,
    positive_pair_count,
    negative_pair_count,
    unlabelled_pair_count,
    -- An aggregate over zero rows is NaN in ClickHouse; null says "not measured"
    -- without the consumer having to test for NaN.
    if(positive_pair_count = 0, null, raw_positive_avg) as positive_similarity_avg,
    if(positive_pair_count = 0, null, raw_positive_p10) as positive_similarity_p10,
    if(negative_pair_count = 0, null, raw_negative_avg) as negative_similarity_avg,
    if(negative_pair_count = 0, null, raw_negative_p90) as negative_similarity_p90,
    if(
        positive_pair_count < {{ var("reid_separation_min_pairs") }}
        or negative_pair_count < {{ var("reid_separation_min_pairs") }},
        null,
        raw_positive_p10 - raw_negative_p90
    ) as separation_margin,
    multiIf(
        positive_pair_count < {{ var("reid_separation_min_pairs") }}
        or negative_pair_count < {{ var("reid_separation_min_pairs") }},
        'INSUFFICIENT_DATA',
        -- 0.05 keeps a margin that is merely positive from reading as a green
        -- light: day-to-day noise on this many pairs is worth more than that.
        raw_positive_p10 - raw_negative_p90 > 0.05, 'SEPARATED',
        raw_positive_p10 - raw_negative_p90 > 0, 'MARGINAL',
        'OVERLAPPING'
    ) as readiness
from daily
