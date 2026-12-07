-- An encounter groups one or more tracks, so it can never contain fewer than one.
-- Fewer tracks than encounters would mean the grouping invented an encounter, and a
-- zero track_count would mean an encounter with no member event at all.
select
    observed_date,
    device_id,
    species,
    encounter_count,
    track_count
from {{ ref('gold_daily_encounter_metrics') }}
where track_count < encounter_count
   or encounter_count = 0
