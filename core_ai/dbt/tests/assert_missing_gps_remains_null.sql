select
    observation.event_id
from {{ ref('silver_observations') }} as observation
inner join {{ source('core_ai', 'bronze_observation_events') }} as bronze using (event_id)
where lower(JSONExtractRaw(bronze.payload, 'gps')) in ('', 'null')
  and (observation.latitude is not null or observation.longitude is not null)
