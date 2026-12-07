"""Compare candidate ReID embedding models on a labelled image set.

Input CSV columns:
    image,individual_id,species,scene_id

Every pair of images is derived from those labels, so adding an image or a model
never requires editing a pair list by hand:

    POSITIVE          same individual_id
    NEGATIVE_SAME_SP  different individual, same species  <- decides the threshold
    NEGATIVE_CROSS_SP different species

A model is only useful for Re-ID if POSITIVE scores separate from
NEGATIVE_SAME_SP. Mean positive similarity on its own says nothing: a species
classifier maps every water deer to nearly the same point by construction, and
scores it high whether or not it is the same animal. This script therefore
refuses to rank models until enough same-species negatives exist, and reports a
scene-confound check so a model that is really scoring the background cannot be
mistaken for one that is scoring the animal.

Run inside the GPU service container, which already has torch and pybioclip:

    docker cp poc gpu_service-gpu-inference-1:/tmp/poc
    docker cp test_images gpu_service-gpu-inference-1:/tmp/test_images
    docker exec -e PYTHONPATH=/service -w /service gpu_service-gpu-inference-1 \
        python /tmp/poc/benchmark_embedding_models.py \
        --manifest /tmp/poc/embedding-benchmark.example.csv \
        --image-dir /tmp/test_images --models megadescriptor,miewid3

Point --image-dir at crops, not full frames. Production scores one crop per track
(CORE_AI_SYNC.md 4.3), and on full frames a model that reads the background scores
better than it deserves. poc/crop_with_megadetector.py produces them.
"""

import argparse
import csv
import json
from collections.abc import Sequence
from dataclasses import dataclass
from itertools import combinations
from pathlib import Path

from PIL import Image

POSITIVE = "POSITIVE"
NEGATIVE_SAME_SPECIES = "NEGATIVE_SAME_SPECIES"
NEGATIVE_CROSS_SPECIES = "NEGATIVE_CROSS_SPECIES"


@dataclass(frozen=True)
class LabelledImage:
    path: Path
    individual_id: str
    species: str
    scene_id: str


@dataclass(frozen=True)
class Pair:
    left: LabelledImage
    right: LabelledImage
    relation: str
    same_scene: bool


def load_manifest(manifest: Path, image_dir: Path) -> list[LabelledImage]:
    required = {"image", "individual_id", "species", "scene_id"}
    rows: list[LabelledImage] = []
    with manifest.open(newline="", encoding="utf-8") as handle:
        # '#' lines carry provenance, such as how an individual_id was established.
        reader = csv.DictReader(line for line in handle if not line.lstrip().startswith("#"))
        if reader.fieldnames is None or not required.issubset(reader.fieldnames):
            raise ValueError(f"manifest must contain columns: {', '.join(sorted(required))}")
        for line_number, row in enumerate(reader, start=2):
            path = image_dir / row["image"].strip()
            if not path.is_file():
                raise ValueError(f"row {line_number}: image not found: {path}")
            item = LabelledImage(
                path=path,
                individual_id=row["individual_id"].strip(),
                species=row["species"].strip(),
                scene_id=row["scene_id"].strip(),
            )
            if not item.individual_id or not item.species or not item.scene_id:
                raise ValueError(
                    f"row {line_number}: individual_id, species, and scene_id are required"
                )
            rows.append(item)
    if len(rows) < 2:
        raise ValueError("manifest needs at least two images")
    return rows


def build_pairs(images: Sequence[LabelledImage]) -> list[Pair]:
    pairs = []
    for left, right in combinations(images, 2):
        if left.individual_id == right.individual_id:
            relation = POSITIVE
        elif left.species == right.species:
            relation = NEGATIVE_SAME_SPECIES
        else:
            relation = NEGATIVE_CROSS_SPECIES
        pairs.append(Pair(left, right, relation, left.scene_id == right.scene_id))
    return pairs


def cosine(left: Sequence[float], right: Sequence[float]) -> float:
    return sum(a * b for a, b in zip(left, right, strict=True))


def roc_auc(positive: Sequence[float], negative: Sequence[float]) -> float | None:
    """Mann-Whitney U statistic: P(a random positive outranks a random negative)."""
    if not positive or not negative:
        return None
    ranked = sorted(
        [(score, 1) for score in positive] + [(score, 0) for score in negative],
        key=lambda item: item[0],
    )
    rank_sum = 0.0
    index = 0
    while index < len(ranked):
        stop = index
        while stop + 1 < len(ranked) and ranked[stop + 1][0] == ranked[index][0]:
            stop += 1
        average_rank = (index + stop) / 2 + 1
        for position in range(index, stop + 1):
            if ranked[position][1] == 1:
                rank_sum += average_rank
        index = stop + 1
    count_positive = len(positive)
    u_statistic = rank_sum - count_positive * (count_positive + 1) / 2
    return u_statistic / (count_positive * len(negative))


def threshold_at_false_positive_rate(
    negative: Sequence[float], rate: float
) -> float | None:
    """Lowest score that admits at most `rate` of the negatives."""
    if not negative:
        return None
    allowed = int(len(negative) * rate)
    ordered = sorted(negative, reverse=True)
    return round(ordered[allowed], 4) if allowed < len(ordered) else None


def summarize(scores: Sequence[float]) -> dict | None:
    if not scores:
        return None
    ordered = sorted(scores)
    return {
        "count": len(ordered),
        "min": round(ordered[0], 4),
        "mean": round(sum(ordered) / len(ordered), 4),
        "max": round(ordered[-1], 4),
    }


class BioClipBackend:
    """BioCLIP image tower. Trained for taxonomy, so treat high scores with suspicion."""

    def __init__(self, model_id: str, device: str) -> None:
        from bioclip.predict import CustomLabelsClassifier

        # The label list is irrelevant here; only the image tower is used.
        self.classifier = CustomLabelsClassifier(
            cls_ary=["animal"], model_str=model_id, device=device
        )

    def embed(self, images: Sequence[Image.Image]) -> list[list[float]]:
        features = self.classifier.create_image_features(list(images), normalize=True)
        return features.detach().float().cpu().tolist()


class MiewIdBackend:
    """MiewID-msv2/msv3: trained to identify individuals, not species."""

    def __init__(self, model_id: str, device: str) -> None:
        import torch
        import torchvision.transforms as transforms
        from transformers import AutoModel

        self.torch = torch
        self.device = device
        self.model = AutoModel.from_pretrained(model_id, trust_remote_code=True).to(device).eval()
        self.preprocess = transforms.Compose(
            [
                transforms.Resize((440, 440)),
                transforms.ToTensor(),
                transforms.Normalize(
                    mean=[0.485, 0.456, 0.406], std=[0.229, 0.224, 0.225]
                ),
            ]
        )

    def embed(self, images: Sequence[Image.Image]) -> list[list[float]]:
        batch = self.torch.stack([self.preprocess(image) for image in images]).to(self.device)
        with self.torch.inference_mode():
            output = self.torch.nn.functional.normalize(self.model(batch), p=2, dim=1)
        return output.float().cpu().tolist()


class TimmBackend:
    """Any timm feature extractor, for example DINOv2/v3 or MegaDescriptor."""

    def __init__(self, model_id: str, device: str) -> None:
        import timm
        import torch

        self.torch = torch
        self.device = device
        self.model = timm.create_model(model_id, pretrained=True, num_classes=0).to(device).eval()
        config = timm.data.resolve_model_data_config(self.model)
        self.preprocess = timm.data.create_transform(**config, is_training=False)

    def embed(self, images: Sequence[Image.Image]) -> list[list[float]]:
        batch = self.torch.stack([self.preprocess(image) for image in images]).to(self.device)
        with self.torch.inference_mode():
            output = self.torch.nn.functional.normalize(self.model(batch), p=2, dim=1)
        return output.float().cpu().tolist()


# Add a model here to include it in every future run. The key is the --models name.
BACKENDS = {
    "bioclip": (BioClipBackend, "hf-hub:imageomics/bioclip-2.5-vith14"),
    "bioclip2": (BioClipBackend, "hf-hub:imageomics/bioclip-2"),
    "miewid": (MiewIdBackend, "conservationxlabs/miewid-msv2"),
    "miewid3": (MiewIdBackend, "conservationxlabs/miewid-msv3"),
    "dinov2": (TimmBackend, "vit_base_patch14_dinov2.lvd142m"),
    "megadescriptor": (TimmBackend, "hf-hub:BVRA/MegaDescriptor-L-384"),
    # BVRA's 2025 MegaDescriptor variants, named after their backbone. Same
    # CC BY-NC-4.0 as L-384, so none of them changes the licensing question.
    #
    # All three ship a single pytorch_model.bin holding non-tensor objects, so
    # timm's loader rejects them under torch's weights_only=True default. Forcing
    # weights_only=False loads them, but TimmBackend then produces garbage for two
    # of the three - measured on the 18-crop leopard cat set, 2026-08-03:
    #
    #   CLIP-336     AUC 0.9891  margin -0.118   plausible, still below L-384
    #   T-CNN-288    AUC 0.6982  margin -1.564   BROKEN - a cosine margin of -1.5
    #                means opposed vectors; config.json still says num_classes=1000,
    #                so num_classes=0 likely leaves the embedding head unwired
    #   DINOv2-518   AUC 0.4848  gap 0.0000      BROKEN - every image collapses to
    #                the same vector (POS mean == NEG mean == 0.9997)
    #
    # Treat the two BROKEN rows as a loader mismatch, not as model quality. Loading
    # them properly needs BVRA's own wildlife-tools loader rather than plain timm.
    # L-384 (safetensors, loads cleanly) remains the best MegaDescriptor here.
    "megadescriptor_clip": (TimmBackend, "hf-hub:BVRA/MegaDescriptor-CLIP-336"),
    # BROKEN under TimmBackend - see above before trusting any number from these.
    "megadescriptor_tcnn": (TimmBackend, "hf-hub:BVRA/MegaDescriptor-T-CNN-288"),
    "megadescriptor_dinov2": (TimmBackend, "hf-hub:BVRA/MegaDescriptor-DINOv2-518"),
}


def release_backend(backend: object, device: str) -> None:
    """Free a model's VRAM before the next one loads.

    Several of these models are multi-gigabyte, so a benchmark run over four of them
    would otherwise exhaust an 8 GB laptop GPU that is already hosting the service.
    """
    del backend
    if not device.startswith("cuda"):
        return
    import gc

    import torch

    gc.collect()
    torch.cuda.empty_cache()


def score_stats(scores: Sequence[float]) -> tuple[float, float]:
    mean = sum(scores) / len(scores)
    variance = sum((score - mean) ** 2 for score in scores) / len(scores)
    return mean, variance**0.5


def evaluate_fusion(
    members: Sequence[str],
    scores_by_model: dict[str, list[float]],
    pairs: Sequence[Pair],
    min_negatives: int,
) -> dict | None:
    """Combine models at the score level, never by averaging embedding vectors.

    Each model occupies its own space with its own dimension and its own similarity
    scale, so vectors cannot be averaged. Standardising each model's scores across
    the evaluated pairs puts them on a comparable axis first. No labels are used, but
    the statistics do come from the evaluation set, so a gain measured on a small set
    is optimistic until it is reproduced on held-out data.
    """
    standardised: list[list[float]] = []
    for name in members:
        scores = scores_by_model[name]
        mean, deviation = score_stats(scores)
        if deviation == 0:
            return None
        standardised.append([(score - mean) / deviation for score in scores])

    fused = [sum(column) / len(column) for column in zip(*standardised, strict=True)]
    positives = [
        score for score, pair in zip(fused, pairs, strict=True) if pair.relation == POSITIVE
    ]
    negatives = [
        score
        for score, pair in zip(fused, pairs, strict=True)
        if pair.relation == NEGATIVE_SAME_SPECIES
    ]
    if len(negatives) < min_negatives or not positives:
        return None
    return {
        "members": list(members),
        "separation_auc": round(roc_auc(positives, negatives) or 0.0, 4),
        # In standard deviations, so it is comparable across fusions but not with
        # the raw cosine margins of a single model.
        "margin_in_sd": round(min(positives) - max(negatives), 4),
    }


def evaluate_model(
    name: str,
    model_id: str,
    images: Sequence[LabelledImage],
    pairs: Sequence[Pair],
    device: str,
    min_negatives: int,
    dump_all_pairs: bool = False,
) -> tuple[dict, list[float]]:
    backend_class, default_id = BACKENDS[name]
    backend = backend_class(model_id or default_id, device)
    loaded = [Image.open(item.path).convert("RGB") for item in images]
    vectors = backend.embed(loaded)
    dimension = len(vectors[0])
    release_backend(backend, device)
    by_path = {item.path: vector for item, vector in zip(images, vectors, strict=True)}

    grouped: dict[str, list[float]] = {
        POSITIVE: [],
        NEGATIVE_SAME_SPECIES: [],
        NEGATIVE_CROSS_SPECIES: [],
    }
    same_scene_negatives: list[float] = []
    cross_scene_negatives: list[float] = []
    raw_scores: list[float] = []
    for pair in pairs:
        score = cosine(by_path[pair.left.path], by_path[pair.right.path])
        raw_scores.append(score)
        grouped[pair.relation].append(score)
        if pair.relation != POSITIVE:
            (same_scene_negatives if pair.same_scene else cross_scene_negatives).append(score)

    positives = grouped[POSITIVE]
    hard_negatives = grouped[NEGATIVE_SAME_SPECIES]

    scored = sorted(
        (
            {
                "pair": f"{pair.left.path.name} <-> {pair.right.path.name}",
                "score": round(score, 4),
                "same_scene": pair.same_scene,
                "relation": pair.relation,
            }
            for pair, score in zip(pairs, raw_scores, strict=True)
        ),
        key=lambda row: row["score"],
        reverse=True,
    )
    report: dict = {
        "model": model_id or default_id,
        "dimension": dimension,
        "score_groups": {key: summarize(value) for key, value in grouped.items()},
        # The pairs a threshold would get wrong first, in both directions.
        "hardest_negatives": [
            row for row in scored if row["relation"] == NEGATIVE_SAME_SPECIES
        ][:5],
        "weakest_positives": [row for row in scored if row["relation"] == POSITIVE][-5:],
    }
    if dump_all_pairs:
        # Every pair, so the labels can be corrected and re-read without re-running
        # the models. Useful when individual_id is still a hypothesis.
        report["all_pairs"] = scored

    if len(hard_negatives) < min_negatives:
        report["verdict"] = "INSUFFICIENT_NEGATIVES"
        report["reason"] = (
            f"{len(hard_negatives)} same-species negative pairs available, "
            f"{min_negatives} required. Positive similarity alone cannot distinguish "
            "individual identity from species and scene similarity."
        )
        report["separation_auc"] = None
        return report, raw_scores

    report["verdict"] = "RANKED"
    report["separation_auc"] = round(roc_auc(positives, hard_negatives) or 0.0, 4)
    report["threshold_at_1pct_fpr"] = threshold_at_false_positive_rate(hard_negatives, 0.01)
    report["threshold_at_5pct_fpr"] = threshold_at_false_positive_rate(hard_negatives, 0.05)
    report["margin_min_positive_minus_max_negative"] = round(
        min(positives) - max(hard_negatives), 4
    )
    # If negatives sharing a scene score far above negatives that do not, the
    # similarity is tracking the background rather than the animal.
    report["scene_confound_auc"] = (
        round(auc, 4)
        if (auc := roc_auc(same_scene_negatives, cross_scene_negatives)) is not None
        else None
    )
    return report, raw_scores


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--image-dir", type=Path, required=True)
    parser.add_argument(
        "--models",
        # The deployed backend first, then the fallback it has to beat. The previous
        # default was "bioclip,miewid", which silently benchmarked MiewID msv2 - the
        # weakest model measured and not the one in production since 2026-08-03.
        # Add "dinov2" when a result looks too good: a general-purpose backbone that
        # beats the Re-ID models is usually scoring the background, not the animal.
        default="megadescriptor,miewid3",
        help=f"comma-separated subset of: {', '.join(sorted(BACKENDS))}",
    )
    parser.add_argument("--model-id", default="", help="override the id of a single --models entry")
    parser.add_argument("--device", default="cuda")
    parser.add_argument(
        "--min-negatives",
        type=int,
        default=10,
        help="same-species negative pairs required before models are ranked",
    )
    parser.add_argument(
        "--dump-all-pairs",
        action="store_true",
        help="emit every pair score, so provisional labels can be revised without re-running",
    )
    parser.add_argument(
        "--fusion",
        action="store_true",
        help="also score every combination of the selected models, standardised and averaged",
    )
    parser.add_argument(
        "--output",
        type=Path,
        help=(
            "write the JSON report here. Some model backends print load banners to "
            "stdout, so piping stdout into a JSON parser is not reliable."
        ),
    )
    args = parser.parse_args()

    names = [name.strip() for name in args.models.split(",") if name.strip()]
    unknown = [name for name in names if name not in BACKENDS]
    if unknown:
        raise SystemExit(f"unknown models: {', '.join(unknown)}")
    if args.model_id and len(names) != 1:
        raise SystemExit("--model-id applies to exactly one --models entry")

    images = load_manifest(args.manifest, args.image_dir)
    pairs = build_pairs(images)
    counts = {
        relation: sum(1 for pair in pairs if pair.relation == relation)
        for relation in (POSITIVE, NEGATIVE_SAME_SPECIES, NEGATIVE_CROSS_SPECIES)
    }
    models: dict[str, dict] = {}
    scores_by_model: dict[str, list[float]] = {}
    for name in names:
        # Sequential, not batched: only one model is resident at a time.
        models[name], scores_by_model[name] = evaluate_model(
            name,
            args.model_id,
            images,
            pairs,
            args.device,
            args.min_negatives,
            args.dump_all_pairs,
        )
    report = {
        "image_count": len(images),
        "individual_count": len({item.individual_id for item in images}),
        "pair_counts": counts,
        "min_negatives_required": args.min_negatives,
        "models": models,
    }
    if args.fusion and len(names) > 1:
        # Size 1 is included so single models appear on the same standardised axis as
        # the fusions. Comparing a fusion's SD margin against a raw cosine margin
        # would be meaningless.
        combinations_to_try = [
            subset
            for size in range(1, len(names) + 1)
            for subset in combinations(names, size)
        ]
        fusions = [
            result
            for subset in combinations_to_try
            if (result := evaluate_fusion(subset, scores_by_model, pairs, args.min_negatives))
        ]
        report["score_fusions"] = sorted(
            fusions,
            key=lambda row: (row["separation_auc"], row["margin_in_sd"]),
            reverse=True,
        )
    # AUC saturates at 1.0 as soon as the sets are separable at all, so ties are
    # common and must be broken by margin: the model with more headroom between the
    # weakest positive and the strongest negative is the one a threshold can survive.
    ranked = {
        name: (
            result["separation_auc"],
            result["margin_min_positive_minus_max_negative"],
        )
        for name, result in report["models"].items()
        if result["verdict"] == "RANKED"
    }
    report["ranking_by_separation_then_margin"] = (
        sorted(ranked, key=lambda name: ranked[name], reverse=True) if ranked else None
    )
    rendered = json.dumps(report, ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(rendered, encoding="utf-8")
        print(f"report written to {args.output}")
    else:
        print(rendered)


if __name__ == "__main__":
    main()
