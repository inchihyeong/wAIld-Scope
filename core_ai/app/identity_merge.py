"""Controlled CLI for enqueueing and applying append-only Re-ID identity merges."""

import argparse
import json
import logging
import uuid

from app.clickhouse import ClickHouseWriter


def _event_ids(values: list[str]) -> list[uuid.UUID]:
    return [uuid.UUID(value) for value in values]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)
    for command in ("request", "merge"):
        action = subparsers.add_parser(command)
        action.add_argument("--source", required=True, help="Duplicate/provisional animal_id")
        action.add_argument("--target", required=True, help="Canonical animal_id")
        action.add_argument("--actor", required=True, help="Operator or service identity")
        action.add_argument("--reason", required=True)
        action.add_argument("--evidence-event-id", action="append", default=[])
        if command == "merge":
            action.add_argument("--request-id", help="Optional approved merge request UUID")
    args = parser.parse_args()
    clickhouse = ClickHouseWriter()
    evidence = _event_ids(args.evidence_event_id)
    if args.command == "request":
        result_id = clickhouse.queue_identity_merge(
            source_animal_id=args.source,
            target_animal_id=args.target,
            requested_by=args.actor,
            reason=args.reason,
            evidence_event_ids=evidence,
        )
        print(json.dumps({"request_id": str(result_id), "status": "PENDING"}))
        return
    result_id = clickhouse.merge_identities(
        source_animal_id=args.source,
        target_animal_id=args.target,
        merged_by=args.actor,
        reason=args.reason,
        evidence_event_ids=evidence,
        queue_request_id=uuid.UUID(args.request_id) if args.request_id else None,
    )
    print(json.dumps({"merge_batch_id": str(result_id), "status": "MERGED"}))


if __name__ == "__main__":
    logging.basicConfig(level="INFO")
    main()
