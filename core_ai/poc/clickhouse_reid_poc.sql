-- ClickHouse Re-ID vector-search compatibility POC
--
-- This is intentionally separate from Bronze/Silver/Gold production tables.
-- It uses 10,000 deterministic, unit-normalized 2,152-D Float32 vectors to
-- validate the MiewID storage shape and compare exact search with HNSW.

DROP TABLE IF EXISTS core_ai.reid_poc_exact;
DROP TABLE IF EXISTS core_ai.reid_poc_hnsw;

CREATE TABLE core_ai.reid_poc_exact
(
    animal_id String,
    species LowCardinality(String),
    model_version LowCardinality(String),
    embedding Array(Float32),
    CONSTRAINT embedding_dimension CHECK length(embedding) = 2152
)
ENGINE = MergeTree
PARTITION BY (species, model_version)
ORDER BY (species, animal_id);

CREATE TABLE core_ai.reid_poc_hnsw
(
    animal_id String,
    species LowCardinality(String),
    model_version LowCardinality(String),
    embedding Array(Float32),
    CONSTRAINT embedding_dimension CHECK length(embedding) = 2152,
    -- ClickHouse 25.8 accepts the three-argument form. Newer releases expose
    -- optional HNSW quantization parameters as additional arguments.
    INDEX reid_hnsw embedding TYPE vector_similarity('hnsw', 'L2Distance', 2152)
)
ENGINE = MergeTree
PARTITION BY (species, model_version)
ORDER BY (species, animal_id);

-- Deterministic normalized vectors are sufficient for a storage/index POC.
-- The later quality POC must replace these rows with labelled real MiewID vectors.
INSERT INTO core_ai.reid_poc_exact
WITH
    arrayMap(i -> toFloat32(sin(toFloat64(number) * 0.017 + toFloat64(i) * 0.013)), range(2152)) AS raw,
    sqrt(arraySum(x -> x * x, raw)) AS norm
SELECT
    concat('DOG_', leftPad(toString(number), 6, '0')) AS animal_id,
    'dog' AS species,
    'conservationxlabs/miewid-msv2' AS model_version,
    arrayMap(x -> x / norm, raw) AS embedding
FROM numbers(10000);

INSERT INTO core_ai.reid_poc_hnsw
SELECT * FROM core_ai.reid_poc_exact;

-- Exact baseline: this is the reference result for recall measurement.
WITH (SELECT embedding FROM core_ai.reid_poc_exact WHERE animal_id = 'DOG_000000') AS query_embedding
SELECT animal_id, L2Distance(embedding, query_embedding) AS distance
FROM core_ai.reid_poc_exact
WHERE species = 'dog' AND model_version = 'conservationxlabs/miewid-msv2'
ORDER BY distance ASC
LIMIT 3;

-- ANN result: execution plans should show `Skip` / `vector_similarity`.
WITH (SELECT embedding FROM core_ai.reid_poc_hnsw WHERE animal_id = 'DOG_000000') AS query_embedding
SELECT animal_id, L2Distance(embedding, query_embedding) AS distance
FROM core_ai.reid_poc_hnsw
WHERE species = 'dog' AND model_version = 'conservationxlabs/miewid-msv2'
ORDER BY distance ASC
LIMIT 3
SETTINGS vector_search_with_rescoring = 1;

EXPLAIN indexes = 1
WITH (SELECT embedding FROM core_ai.reid_poc_hnsw WHERE animal_id = 'DOG_000000') AS query_embedding
SELECT animal_id
FROM core_ai.reid_poc_hnsw
WHERE species = 'dog' AND model_version = 'conservationxlabs/miewid-msv2'
ORDER BY L2Distance(embedding, query_embedding) ASC
LIMIT 3;
