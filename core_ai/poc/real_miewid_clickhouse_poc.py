"""Compare ClickHouse exact/HNSW search with real MiewID image embeddings.

Run this script inside the GPU image with the test image directory mounted. It
intentionally writes only to `core_ai.reid_real_poc_*` tables, never to the
production Bronze/Silver/Gold tables.
"""

from __future__ import annotations

import argparse
import json
import math
from pathlib import Path

import httpx
from PIL import Image

from app.config import get_settings
from app.model_runner import MiewIdEmbedder

MODEL_VERSION = "conservationxlabs/miewid-msv2"
POC_TABLES = ("core_ai.reid_real_poc_exact", "core_ai.reid_real_poc_hnsw")
IMAGE_NAMES = (
    "same_dog_01.png",
    "same_dog_02.png",
    "different_dog_01.png",
    "different_dog_02.jpg",
)


def execute(client: httpx.Client, url: str, query: str) -> str:
    response = client.post(url, params={"query": query})
    response.raise_for_status()
    return response.text


def select_json(client: httpx.Client, url: str, query: str) -> list[dict[str, object]]:
    response = client.post(url, params={"query": f"{query} FORMAT JSON"})
    response.raise_for_status()
    return json.loads(response.text)["data"]


def cosine(left: list[float], right: list[float]) -> float:
    return sum(a * b for a, b in zip(left, right, strict=True))


def decision(
    similarity: float,
    second_similarity: float,
    *,
    match_threshold: float,
    new_threshold: float,
    min_margin: float,
) -> str:
    if similarity >= match_threshold and similarity - second_similarity >= min_margin:
        return "MATCHED"
    if similarity < new_threshold:
        return "NEW"
    return "UNCERTAIN"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--images", type=Path, default=Path("/test_images"))
    parser.add_argument("--clickhouse-url", default="http://host.docker.internal:8123")
    parser.add_argument("--match-threshold", type=float, default=0.85)
    parser.add_argument("--new-threshold", type=float, default=0.65)
    parser.add_argument("--min-candidate-margin", type=float, default=0.10)
    args = parser.parse_args()

    missing = [name for name in IMAGE_NAMES if not (args.images / name).is_file()]
    if missing:
        raise FileNotFoundError(f"missing test images: {', '.join(missing)}")

    settings = get_settings()
    model = MiewIdEmbedder(settings, settings.gpu_device)
    images = []
    for name in IMAGE_NAMES:
        with Image.open(args.images / name) as image:
            images.append(image.convert("RGB"))
    embeddings = model.embeddings(images)

    rows = [
        {
            "animal_id": name.rsplit(".", maxsplit=1)[0],
            "species": "dog",
            "model_version": MODEL_VERSION,
            "embedding": embedding,
        }
        for name, embedding in zip(IMAGE_NAMES, embeddings, strict=True)
    ]
    create_columns = """
        animal_id String,
        species LowCardinality(String),
        model_version LowCardinality(String),
        embedding Array(Float32),
        CONSTRAINT embedding_dimension CHECK length(embedding) = 2152
    """
    hnsw_columns = f"{create_columns}, INDEX reid_hnsw embedding TYPE vector_similarity('hnsw', 'L2Distance', 2152)"

    with httpx.Client(timeout=120) as client:
        for table in POC_TABLES:
            execute(client, args.clickhouse_url, f"DROP TABLE IF EXISTS {table}")
        execute(
            client,
            args.clickhouse_url,
            f"CREATE TABLE {POC_TABLES[0]} ({create_columns}) ENGINE = MergeTree "
            "PARTITION BY (species, model_version) ORDER BY (species, animal_id)",
        )
        execute(
            client,
            args.clickhouse_url,
            f"CREATE TABLE {POC_TABLES[1]} ({hnsw_columns}) ENGINE = MergeTree "
            "PARTITION BY (species, model_version) ORDER BY (species, animal_id)",
        )
        payload = "\n".join(json.dumps(row) for row in rows)
        for table in POC_TABLES:
            response = client.post(
                args.clickhouse_url,
                params={"query": f"INSERT INTO {table} FORMAT JSONEachRow"},
                content=payload,
                headers={"Content-Type": "application/json"},
            )
            response.raise_for_status()

        comparisons: list[dict[str, object]] = []
        for row in rows:
            query_id = str(row["animal_id"])
            statement = """
                WITH (SELECT embedding FROM {table} WHERE animal_id = '{query_id}') AS query_embedding
                SELECT animal_id, L2Distance(embedding, query_embedding) AS distance
                FROM {table}
                WHERE species = 'dog' AND model_version = '{model_version}'
                ORDER BY distance ASC
                LIMIT 3
            """
            exact = select_json(
                client,
                args.clickhouse_url,
                statement.format(table=POC_TABLES[0], query_id=query_id, model_version=MODEL_VERSION),
            )
            hnsw = select_json(
                client,
                args.clickhouse_url,
                statement.format(table=POC_TABLES[1], query_id=query_id, model_version=MODEL_VERSION),
            )
            exact_ids = [str(item["animal_id"]) for item in exact]
            hnsw_ids = [str(item["animal_id"]) for item in hnsw]
            non_self = [item for item in exact if item["animal_id"] != query_id]
            best = non_self[0]
            second = non_self[1] if len(non_self) > 1 else {"distance": math.sqrt(2)}
            best_similarity = 1 - float(best["distance"]) ** 2 / 2
            second_similarity = 1 - float(second["distance"]) ** 2 / 2
            comparisons.append(
                {
                    "query": query_id,
                    "exact_top3": exact_ids,
                    "hnsw_top3": hnsw_ids,
                    "top3_equal": exact_ids == hnsw_ids,
                    "best_other": best["animal_id"],
                    "best_other_similarity": round(best_similarity, 6),
                    "decision_without_self": decision(
                        best_similarity,
                        second_similarity,
                        match_threshold=args.match_threshold,
                        new_threshold=args.new_threshold,
                        min_margin=args.min_candidate_margin,
                    ),
                }
            )

    same_pair_similarity = cosine(embeddings[0], embeddings[1])
    print(
        json.dumps(
            {
                "embedding_dimension": len(embeddings[0]),
                "same_dog_pair_similarity": round(same_pair_similarity, 6),
                "comparisons": comparisons,
            },
            ensure_ascii=False,
            indent=2,
        )
    )


if __name__ == "__main__":
    main()
