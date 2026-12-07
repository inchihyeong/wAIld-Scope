select
    observed_date,
    device_id,
    species,
    analysis_status,
    identity_status
from {{ ref('gold_daily_species_metrics') }}
group by
    observed_date,
    device_id,
    species,
    analysis_status,
    identity_status
having count() > 1
