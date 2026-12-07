select
    observed_date,
    device_id,
    species,
    analysis_status,
    identity_status,
    latitude_grid,
    longitude_grid
from {{ ref('gold_daily_species_regions') }}
group by
    observed_date,
    device_id,
    species,
    analysis_status,
    identity_status,
    latitude_grid,
    longitude_grid
having count() > 1
