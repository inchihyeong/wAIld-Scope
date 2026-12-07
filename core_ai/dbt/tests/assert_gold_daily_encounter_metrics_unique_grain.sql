select
    observed_date,
    device_id,
    species,
    species_status,
    identity_mode
from {{ ref('gold_daily_encounter_metrics') }}
group by
    observed_date,
    device_id,
    species,
    species_status,
    identity_mode
having count() > 1
