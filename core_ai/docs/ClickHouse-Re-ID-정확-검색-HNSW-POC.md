# ClickHouse Re-ID 벡터 검색 POC

이 POC는 한 가지를 검증한다. ClickHouse가 Core AI가 쓰는 2,152차원 L2 정규화 MiewID 벡터를 저장하고 검색할 수 있는가? 동물 개체 식별 품질 자체를 측정하지는 않는다. 그것은 라벨된 실제 이미지 쌍이 있어야 검증할 수 있다.

## 실행

```bash
docker compose exec -T clickhouse clickhouse-client --multiquery < poc/clickhouse_reid_poc.sql
```

아래 두 개의 격리된 POC 테이블을 만든다.

- `reid_poc_exact`: 정확한 `L2Distance` 기준 검색 테이블
- `reid_poc_hnsw`: 동일 벡터에 `vector_similarity('hnsw', 'L2Distance', 2152)` index를 둔 테이블

벡터는 L2 정규화되어 있으므로 L2와 cosine distance는 같은 순위를 낸다. 쿼리는 `species`와 `model_version`으로 필터하며, 이 값들은 partition key이기도 하다.

## 통과 기준

1. 두 테이블 모두 2,152개 원소 벡터를 수용한다.
2. HNSW Top-3가 결정적인 POC 쿼리의 exact Top-3와 일치한다.
3. `EXPLAIN indexes = 1`이 HNSW 쿼리에 대해 `vector_similarity`를 보고한다.
4. 라벨된 실제 MiewID 임베딩으로 exact 검색을 기준 삼아 Recall@3를 측정하고, 자동 개체 판단에 HNSW를 쓰기 전에 최소 99%를 요구한다.

시연 규모 gallery에서는 ClickHouse exact 검색을 pgvector의 초기 대체 수단으로 쓴다. gallery 크기 때문에 exact 검색이 latency SLO를 넘을 때만 HNSW를 추가한다.

## 실제 MiewID 이미지 확인

`test_images/`를 준비한 뒤, 저장소 루트에서 실제 이미지 검증을 실행한다.

```bash
docker compose -f gpu_service/docker-compose.yml stop gpu-inference
docker compose -f gpu_service/docker-compose.yml run --rm --no-deps \
  -v "${PWD}/test_images:/test_images:ro" \
  -v "${PWD}/poc:/poc:ro" \
  gpu-inference python /poc/real_miewid_clickhouse_poc.py
docker compose -f gpu_service/docker-compose.yml up -d gpu-inference
```

스크립트는 로컬 `same_dog_*`, `different_dog_*` 사진을 실제 MiewID 모델로 평가하고 `reid_real_poc_exact`, `reid_real_poc_hnsw` 테이블에만 기록한다. ClickHouse exact/HNSW의 Top-3 결과가 일치하는지 보고한다. 또한 query 이미지 자신을 제외한 경우 현재 Core AI의 `MATCHED`/`NEW`/`UNCERTAIN` 결정을 함께 보고한다.

기본 정책값은 MATCH `0.85`, NEW `0.65`, 후보 margin `0.10`이다. 제안한 보정값을 시험하려면 해당 스크립트 option을 전달한다.
