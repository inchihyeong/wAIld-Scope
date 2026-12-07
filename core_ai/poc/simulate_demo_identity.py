"""시연의 개체 판정 두 장면을 실제 임계값과 실제 판정 코드로 돌려 본다.

벤치마크는 쌍 단위 유사도 분포까지만 말해 준다. 시연에서 실제로 중요한 것은
`decide_identity` 가 무엇을 내놓느냐다 — 패널 A 는 MATCHED, 패널 B 는 NEW 가
떠야 장면이 성립한다. 임계값·마진·top-k 집계가 모두 걸리는 지점이라 분포만
보고는 알 수 없다.

갤러리 점수는 `app/clickhouse.py:find_reid_candidates` 와 같은 방식으로 만든다.
개체별로 query 프레임 x gallery 프레임 코사인 유사도를 전부 구하고, 상위
REID_TOP_K_FRAMES 개의 평균을 그 개체의 점수로 쓴다.

    docker run --rm --gpus all -v "$PWD:/work" -w /work <이미지> \
      python poc/simulate_demo_identity.py --crop-dir test_images_crop/leopard_cat
"""

import argparse
import itertools
from pathlib import Path

from app.config import get_settings
from app.reid import IdentityCandidate, decide_identity

# 파일명 접두사가 개체다. embedding-benchmark.leopard-cat-crop.csv 와 같은 규칙.
INDIVIDUAL_OF = {"1": "A", "2": "B", "3": "C", "4": "D", "5": "E"}


def individual(name: str) -> str:
    return INDIVIDUAL_OF[name.split(".")[0].split("-")[0]]


def embed_all(crop_dir: Path) -> dict[str, list[float]]:
    import timm
    import torch
    from PIL import Image

    settings = get_settings()
    model_id = "hf-hub:BVRA/MegaDescriptor-L-384"
    model = timm.create_model(model_id, pretrained=True, num_classes=0).cuda().eval()
    config = timm.data.resolve_model_data_config(model)
    preprocess = timm.data.create_transform(**config, is_training=False)

    paths = sorted(crop_dir.iterdir())
    batch = torch.stack([preprocess(Image.open(p).convert("RGB")) for p in paths]).cuda()
    with torch.inference_mode():
        vectors = torch.nn.functional.normalize(model(batch), p=2, dim=1)
    del settings
    return {p.name: v.tolist() for p, v in zip(paths, vectors.float().cpu(), strict=True)}


def cosine(a: list[float], b: list[float]) -> float:
    return sum(x * y for x, y in zip(a, b, strict=True))


def score_gallery(
    query: list[str], gallery: dict[str, list[str]], vectors: dict[str, list[float]], top_k: int
) -> list[IdentityCandidate]:
    """clickhouse.find_reid_candidates 와 같은 집계: 상위 top_k 쌍의 평균."""
    candidates = []
    for animal_id, frames in gallery.items():
        pairs = sorted(
            (cosine(vectors[q], vectors[g]) for q, g in itertools.product(query, frames)),
            reverse=True,
        )
        best = pairs[:top_k]
        candidates.append(IdentityCandidate(animal_id, sum(best) / len(best)))
    return sorted(candidates, key=lambda c: c.similarity, reverse=True)


def report(label: str, expected: str, candidates: list[IdentityCandidate]) -> bool:
    settings = get_settings()
    decision = decide_identity(candidates)
    ok = decision.status == expected
    print(f"\n{label}")
    print(f"  후보 (상위 4):")
    for c in candidates[:4]:
        print(f"    {c.animal_id:<12} {c.similarity:.4f}")
    if len(candidates) >= 2:
        print(f"  마진 {candidates[0].similarity - candidates[1].similarity:.4f}"
              f"  (필요 {settings.min_candidate_margin})")
    print(f"  판정 {decision.status}  (기대 {expected})  {'OK' if ok else '<-- 불일치'}")
    return ok


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--crop-dir", type=Path, required=True)
    args = parser.parse_args()

    settings = get_settings()
    print(f"MATCH {settings.match_similarity_threshold} · NEW {settings.new_similarity_threshold}"
          f" · MARGIN {settings.min_candidate_margin} · TOP_K {settings.reid_top_k_frames}")

    vectors = embed_all(args.crop_dir)
    by_individual: dict[str, list[str]] = {}
    for name in vectors:
        by_individual.setdefault(individual(name), []).append(name)

    # 개체 C 를 시연 주인공 X 로 쓴다. 무늬가 가장 선명하고 사진이 8장이라
    # gallery 와 query 를 갈라 쓸 수 있는 유일한 개체다.
    c_frames = sorted(by_individual["C"])
    panel_a = c_frames[:2]           # 패널 A 로 인쇄해 촬영한다고 가정
    c_gallery = c_frames[2:]         # gallery 에 등록된 X 의 다른 사진들

    gallery = {f"leopard_cat_{k}": v for k, v in by_individual.items() if k in ("A", "B", "D")}
    gallery["leopard_cat_C"] = c_gallery

    print(f"\ngallery: " + ", ".join(f"{k}({len(v)}장)" for k, v in sorted(gallery.items())))
    print(f"패널 A query: {panel_a}  -> 정답 leopard_cat_C")
    print(f"패널 B query: {sorted(by_individual['E'])}  -> gallery 미등록")

    results = [
        report("[장면 2] 패널 A — 등록된 개체", "MATCHED",
               score_gallery(panel_a, gallery, vectors, settings.reid_top_k_frames)),
        report("[장면 4] 패널 B — 미등록 개체", "NEW",
               score_gallery(sorted(by_individual["E"]), gallery, vectors,
                             settings.reid_top_k_frames)),
    ]
    print("\n" + ("두 장면 모두 성립" if all(results) else "임계값 재조정 필요"))


if __name__ == "__main__":
    main()
