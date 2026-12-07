-- The readiness verdict is what an operator acts on when promoting a species to
-- AUTO_REID, so it must never disagree with the numbers printed beside it.
-- A future edit to the multiIf thresholds that forgets one branch would
-- otherwise ship a green light with no evidence behind it.
select
    observed_date,
    species,
    embedding_model,
    positive_pair_count,
    negative_pair_count,
    separation_margin,
    readiness
from {{ ref('gold_reid_separation_daily') }}
where
    (readiness = 'SEPARATED' and not (separation_margin > 0.05))
    or (readiness = 'MARGINAL' and not (separation_margin > 0 and separation_margin <= 0.05))
    or (readiness = 'OVERLAPPING' and not (separation_margin <= 0))
    or (readiness = 'INSUFFICIENT_DATA' and separation_margin is not null)
    or (readiness != 'INSUFFICIENT_DATA' and separation_margin is null)
