"""Compare ways of scoring one observation against a stored identity.

Core AI currently collapses an observation's frames into a single quality-weighted
mean vector (``app.reid.aggregate_embedding``) and compares that against the gallery,
where ``find_reid_candidates`` takes ``max()`` over the identity's stored rows. The
query side is therefore lossy in a way the gallery side is not: an animal seen from
several viewpoints averages into a vector that resembles no viewpoint.

This script evaluates that choice directly. Every image is used as a query against
every identity, scored under each strategy, and judged on what production actually
depends on: does the correct identity come first, and how much separation is there.

    docker cp poc gpu_service-gpu-inference-1:/tmp/poc
    docker exec -e PYTHONPATH=/service -w /service gpu_service-gpu-inference-1 \
        python /tmp/poc/compare_matching_strategies.py \
        --manifest /tmp/poc/embedding-benchmark.wolf.csv \
        --image-dir /tmp/test_images --models miewid,miewid3
"""

import argparse
import json
from collections.abc import Sequence
from pathlib import Path

from benchmark_embedding_models import (
    BACKENDS,
    LabelledImage,
    cosine,
    load_manifest,
    release_backend,
    roc_auc,
    summarize,
)
from PIL import Image


def normalize(vector: Sequence[float]) -> list[float]:
    norm = sum(value * value for value in vector) ** 0.5
    if norm == 0:
        raise ValueError("cannot normalize a zero vector")
    return [value / norm for value in vector]


def mean_vector_score(query: Sequence[float], gallery: Sequence[Sequence[float]]) -> float:
    """What Core AI does today: collapse the set, then compare once."""
    merged = [sum(column) / len(gallery) for column in zip(*gallery, strict=True)]
    return cosine(query, normalize(merged))


def max_pair_score(query: Sequence[float], gallery: Sequence[Sequence[float]]) -> float:
    """Best matching viewpoint wins. Robust to an identity holding mixed poses."""
    return max(cosine(query, item) for item in gallery)


def top_k_mean_score(
    query: Sequence[float], gallery: Sequence[Sequence[float]], k: int
) -> float:
    """Compromise: needs several agreeing viewpoints, not one lucky frame."""
    scores = sorted((cosine(query, item) for item in gallery), reverse=True)
    chosen = scores[: min(k, len(scores))]
    return sum(chosen) / len(chosen)


STRATEGIES = {
    "mean_vector_current": mean_vector_score,
    "max_pair": max_pair_score,
    "top2_mean": lambda query, gallery: top_k_mean_score(query, gallery, 2),
    "top3_mean": lambda query, gallery: top_k_mean_score(query, gallery, 3),
}


def evaluate(
    images: Sequence[LabelledImage], vectors: Sequence[Sequence[float]]
) -> dict[str, dict]:
    by_individual: dict[str, list[int]] = {}
    for index, item in enumerate(images):
        by_individual.setdefault(item.individual_id, []).append(index)

    results: dict[str, dict] = {}
    for name, strategy in STRATEGIES.items():
        positives: list[float] = []
        negatives: list[float] = []
        rank1_hits = 0
        rank1_total = 0
        for index, item in enumerate(images):
            ranked: list[tuple[float, str]] = []
            for individual, member_indexes in by_individual.items():
                # A query never matches against itself; that would be a free win.
                gallery = [vectors[other] for other in member_indexes if other != index]
                if not gallery:
                    continue
                score = strategy(vectors[index], gallery)
                ranked.append((score, individual))
                if individual == item.individual_id:
                    positives.append(score)
                else:
                    negatives.append(score)
            # Rank-1 is only meaningful when the true identity was actually a
            # candidate, which needs at least one other frame of that individual.
            if any(individual == item.individual_id for _, individual in ranked):
                rank1_total += 1
                if max(ranked)[1] == item.individual_id:
                    rank1_hits += 1

        results[name] = {
            "positive": summarize(positives),
            "negative": summarize(negatives),
            "separation_auc": round(roc_auc(positives, negatives) or 0.0, 4),
            "margin_min_positive_minus_max_negative": (
                round(min(positives) - max(negatives), 4) if positives and negatives else None
            ),
            "rank1_accuracy": (
                round(rank1_hits / rank1_total, 4) if rank1_total else None
            ),
            "rank1_queries": rank1_total,
        }
    return results


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--image-dir", type=Path, required=True)
    parser.add_argument("--models", default="miewid,miewid3")
    parser.add_argument("--device", default="cuda")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()

    names = [name.strip() for name in args.models.split(",") if name.strip()]
    unknown = [name for name in names if name not in BACKENDS]
    if unknown:
        raise SystemExit(f"unknown models: {', '.join(unknown)}")

    images = load_manifest(args.manifest, args.image_dir)
    loaded = [Image.open(item.path).convert("RGB") for item in images]
    report: dict = {
        "image_count": len(images),
        "individual_count": len({item.individual_id for item in images}),
        "models": {},
    }
    for name in names:
        backend_class, default_id = BACKENDS[name]
        backend = backend_class(default_id, args.device)
        vectors = backend.embed(loaded)
        release_backend(backend, args.device)
        report["models"][name] = {"model": default_id, "strategies": evaluate(images, vectors)}

    rendered = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(rendered, encoding="utf-8")
        print(f"report written to {args.output}")
    else:
        print(rendered)


if __name__ == "__main__":
    main()
