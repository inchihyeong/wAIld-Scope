"""Evaluate Core AI MATCHED/NEW/UNCERTAIN thresholds against labelled Top-K rows.

Input CSV columns:
    query_id,species,rank,animal_id,similarity,is_true_identity

Each query must include every candidate returned by the evaluated gallery search.
``is_true_identity`` is true only for a candidate representing the same real
animal. A query with no true candidate is a genuine NEW case for this gallery.
"""

import argparse
import csv
import json
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class Candidate:
    rank: int
    animal_id: str
    similarity: float
    is_true_identity: bool


def parse_bool(value: str) -> bool:
    normalized = value.strip().lower()
    if normalized in {"1", "true", "yes"}:
        return True
    if normalized in {"0", "false", "no"}:
        return False
    raise ValueError(f"is_true_identity must be true/false or 1/0, got {value!r}")


def load_queries(path: Path) -> dict[tuple[str, str], list[Candidate]]:
    required = {"query_id", "species", "rank", "animal_id", "similarity", "is_true_identity"}
    grouped: dict[tuple[str, str], list[Candidate]] = defaultdict(list)
    with path.open(newline="", encoding="utf-8") as file:
        reader = csv.DictReader(file)
        if reader.fieldnames is None or not required.issubset(reader.fieldnames):
            raise ValueError(f"CSV must contain columns: {', '.join(sorted(required))}")
        for line_number, row in enumerate(reader, start=2):
            try:
                key = (row["species"].strip(), row["query_id"].strip())
                candidate = Candidate(
                    rank=int(row["rank"]),
                    animal_id=row["animal_id"].strip(),
                    similarity=float(row["similarity"]),
                    is_true_identity=parse_bool(row["is_true_identity"]),
                )
            except (KeyError, TypeError, ValueError) as error:
                raise ValueError(f"Invalid CSV row {line_number}") from error
            if not key[0] or not key[1] or not candidate.animal_id:
                raise ValueError(f"species, query_id, and animal_id are required on row {line_number}")
            grouped[key].append(candidate)
    if not grouped:
        raise ValueError("CSV contains no candidates")
    for key, candidates in grouped.items():
        ranks = [candidate.rank for candidate in candidates]
        if len(ranks) != len(set(ranks)):
            raise ValueError(f"Duplicate candidate rank for species/query {key}")
        if min(ranks) != 1:
            raise ValueError(f"Candidate ranks must start at 1 for species/query {key}")
        candidates.sort(key=lambda candidate: candidate.rank)
    return grouped


def decide(candidates: list[Candidate], *, match_threshold: float, new_threshold: float, min_margin: float) -> str:
    if not candidates:
        return "NEW"
    first = candidates[0]
    second_similarity = candidates[1].similarity if len(candidates) > 1 else 0.0
    if first.similarity >= match_threshold and first.similarity - second_similarity >= min_margin:
        return "MATCHED"
    if first.similarity < new_threshold:
        return "NEW"
    return "UNCERTAIN"


def evaluate(
    queries: dict[tuple[str, str], list[Candidate]],
    *,
    match_threshold: float,
    new_threshold: float,
    min_margin: float,
) -> dict[str, object]:
    if not 0 <= new_threshold <= match_threshold <= 1:
        raise ValueError("Thresholds must satisfy 0 <= new_threshold <= match_threshold <= 1")
    if not 0 <= min_margin <= 1:
        raise ValueError("min_margin must be between 0 and 1")

    decisions = Counter()
    outcome = Counter()
    per_species: dict[str, Counter] = defaultdict(Counter)
    for (species, _), candidates in queries.items():
        decision = decide(
            candidates,
            match_threshold=match_threshold,
            new_threshold=new_threshold,
            min_margin=min_margin,
        )
        expected = "NEW" if not any(candidate.is_true_identity for candidate in candidates) else "MATCHED"
        top_is_true = candidates[0].is_true_identity
        correct = (decision == "MATCHED" and top_is_true) or (decision == "NEW" and expected == "NEW")
        decisions[decision] += 1
        per_species[species][decision] += 1
        if decision == "UNCERTAIN":
            outcome["REVIEW_REQUIRED"] += 1
        elif correct:
            outcome[f"CORRECT_{decision}"] += 1
        else:
            outcome[f"INCORRECT_{decision}"] += 1

    def precision(decision: str) -> float | None:
        total = decisions[decision]
        if total == 0:
            return None
        return round(outcome[f"CORRECT_{decision}"] / total, 4)

    total = sum(decisions.values())
    return {
        "query_count": total,
        "policy": {
            "match_similarity_threshold": match_threshold,
            "new_similarity_threshold": new_threshold,
            "min_candidate_margin": min_margin,
        },
        "decisions": dict(decisions),
        "outcomes": dict(outcome),
        "auto_match_precision": precision("MATCHED"),
        "auto_new_precision": precision("NEW"),
        "review_rate": round(decisions["UNCERTAIN"] / total, 4),
        "per_species_decisions": {species: dict(values) for species, values in sorted(per_species.items())},
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv_path", type=Path)
    parser.add_argument("--match-threshold", type=float, default=0.85)
    parser.add_argument("--new-threshold", type=float, default=0.65)
    parser.add_argument("--min-margin", type=float, default=0.10)
    args = parser.parse_args()
    report = evaluate(
        load_queries(args.csv_path),
        match_threshold=args.match_threshold,
        new_threshold=args.new_threshold,
        min_margin=args.min_margin,
    )
    print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
