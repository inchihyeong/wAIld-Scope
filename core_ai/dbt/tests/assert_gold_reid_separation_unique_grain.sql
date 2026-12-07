select
    observed_date,
    species,
    embedding_model
from {{ ref('gold_reid_separation_daily') }}
group by
    observed_date,
    species,
    embedding_model
having count() > 1
