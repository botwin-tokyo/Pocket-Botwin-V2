"""Audit a stopped collector's SQLite working-copy snapshot, never a live phone DB.

Example: python scripts/health_trial_report.py --database PATH/working-copy/health.db
No network, device writes or database mutations. Keep reports with private captures.
"""
import argparse
from collections import Counter
from datetime import datetime, timezone
import json
from pathlib import Path
import sqlite3


def utc(value):
    return None if value is None else datetime.fromtimestamp(value / 1000, timezone.utc).isoformat()


def audit(database):
    path = Path(database).resolve(strict=True)
    with sqlite3.connect(path.as_uri() + "?mode=ro", uri=True) as db:
        integrity = [row[0] for row in db.execute("PRAGMA integrity_check")]
        runs = [json.loads(row[0]) for row in db.execute("SELECT payload FROM health_runs")]
        attempts = [json.loads(row[0]) for row in db.execute("SELECT payload FROM health_attempts ORDER BY dueAt,id")]
        events = {row[0]: (row[1], row[2], row[3]) for row in db.execute("SELECT id,payload,bpm,deleted FROM health_events")}
    issues = []
    seen = set()
    details = []
    for a in attempts:
        if a["runId"] is not None:
            key = (a["runId"], a["generation"], a["slotIndex"])
            if key in seen:
                issues.append(f"Duplicate slot: {key}")
            seen.add(key)
        lateness = None if a["startedElapsed"] is None else a["startedElapsed"] - a["dueElapsed"]
        receive = None
        if a["outcome"] == "SUCCESS":
            row = events.get(a["readingId"])
            if not row or row[2] or row[1] is None:
                issues.append(f"Success without saved reading: {a['id']}")
            else:
                event = json.loads(row[0])
                receive = event["receivedAt"]
                if event.get("protocolSession") != a["protocolSession"]:
                    issues.append(f"Session mismatch: {a['id']}")
        details.append(dict(id=a["id"], run=a["runId"], generation=a["generation"], slot=a["slotIndex"],
                            origin=a["origin"], outcome=a["outcome"], due_utc=utc(a["dueAt"]),
                            request_utc=utc(a["startedAt"]), receive_utc=utc(receive),
                            request_lateness_ms=lateness, reading_id=a["readingId"], reason=a["reason"]))
    reports = []
    for run in runs:
        slots = [a for a in details if a["run"] == run["id"] and a["origin"] == "automatic"]
        requested = [a for a in slots if a["request_lateness_ms"] is not None]
        reports.append(dict(id=run["id"], state=run["state"], interval_minutes=run["intervalMinutes"],
                            start_utc=utc(run["startedAt"]), last_checkpoint_utc=utc(run["updatedAt"]),
                            outcome_counts=dict(Counter(a["outcome"] for a in slots)),
                            requested_slots=len(requested),
                            starts_within_three_minutes=sum(0 <= a["request_lateness_ms"] <= 180_000 for a in requested),
                            successful_slots=sum(a["outcome"] == "SUCCESS" for a in slots)))
    return dict(integrity=integrity, issues=issues, runs=reports, attempts=details,
                limits=["Requested-slot timing excludes attempts that sent no request; every outcome is listed separately.",
                        "This report does not prove wear state, battery impact, continuous service uptime or 1/4/8-hour qualification.",
                        "Use a stopped collector snapshot; do not independently copy a live SQLite/WAL pair."])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True, type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    report = audit(args.database)
    text = json.dumps(report, indent=2) + "\n"
    if args.output:
        with args.output.open("x", encoding="utf-8") as output:
            output.write(text)
    else:
        print(text, end="")
    if report["integrity"] != ["ok"] or report["issues"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
