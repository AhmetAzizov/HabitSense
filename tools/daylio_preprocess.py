#!/usr/bin/env python3
"""
Turn the raw Daylio export (Kaggle "Daylio Mood Tracker", Daylio_Abid.csv) into a clean per-day
dataset for DaylioEvaluationInstrumentedTest. Evaluation only.

The raw file and the clean output are never committed (license): the output goes to the gitignored
app/src/androidTest/assets/daylio/ folder. The JSON report holds aggregates only.

Standard library only, so it can run isolated on the downloaded file:
  python3 -I tools/daylio_preprocess.py --input ~/Downloads/Daylio_Abid.csv
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import math
import sys
from collections import Counter, defaultdict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_OUTPUT = REPO_ROOT / "app" / "src" / "androidTest" / "assets" / "daylio" / "daylio_clean.csv"
DEFAULT_REPORT = REPO_ROOT / "tools" / "reports" / "daylio_preprocess_report.json"
DEFAULT_HABITS = "meditation,prayer,writing,reading,cleaning"
MOOD_MAP = {"awful": 1, "bad": 2, "normal": 3, "good": 4, "amazing": 5}


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Clean the Daylio export into a per-day dataset.")
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--report", type=Path, default=DEFAULT_REPORT)
    parser.add_argument("--start", default="2019-10-28")
    parser.add_argument("--end", default="2021-04-16")
    parser.add_argument("--habits", default=DEFAULT_HABITS, help="Comma-separated activity names")
    return parser.parse_args()


def parse_mood(raw: str) -> int:
    key = raw.strip().lower()
    if key not in MOOD_MAP:
        raise ValueError(f"unknown mood {raw!r}")
    return MOOD_MAP[key]


def parse_activities(raw: str) -> set[str]:
    return {part.strip().lower() for part in raw.split("|") if part.strip()}


def merge_day(entries: list[tuple[int, set[str]]]) -> tuple[int, set[str]]:
    """Mood = mean rounded half up; activities = union of all entries that day."""
    if not entries:
        raise ValueError("no entries")
    mean = sum(mood for mood, _ in entries) / len(entries)
    mood = int(math.floor(mean + 0.5))
    activities: set[str] = set()
    for _, acts in entries:
        activities |= acts
    return mood, activities


def rate(values: list[bool]) -> float | None:
    return sum(values) / len(values) if values else None


def main() -> int:
    args = parse_args()
    start = dt.date.fromisoformat(args.start)
    end = dt.date.fromisoformat(args.end)
    if end < start:
        sys.exit("end is before start")
    habits = [h.strip().lower() for h in args.habits.split(",") if h.strip()]
    if not habits or len(set(habits)) != len(habits):
        sys.exit("habits must be a non-empty list without duplicates")

    entries_by_day: dict[dt.date, list[tuple[int, set[str]]]] = defaultdict(list)
    with args.input.open(newline="", encoding="utf-8") as handle:
        for row in csv.DictReader(handle):
            day = dt.datetime.strptime(row["full_date"].strip(), "%d/%m/%Y").date()
            if start <= day <= end:
                entries_by_day[day].append((parse_mood(row["mood"]), parse_activities(row["activities"])))

    days = [start + dt.timedelta(days=i) for i in range((end - start).days + 1)]
    missing = [d.isoformat() for d in days if d not in entries_by_day]
    if missing:
        sys.exit(f"window has {len(missing)} day(s) without entries, e.g. {missing[:5]}")

    merged = {d: merge_day(entries_by_day[d]) for d in days}
    created_at: dict[str, dt.date] = {}
    for habit in habits:
        first = next((d for d in days if habit in merged[d][1]), None)
        if first is None:
            sys.exit(f"habit {habit!r} never appears in the window")
        created_at[habit] = first

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle, lineterminator="\n")
        writer.writerow(["date", "mood", *habits])
        for d in days:
            mood, acts = merged[d]
            cells = ["" if d < created_at[h] else ("1" if h in acts else "0") for h in habits]
            writer.writerow([d.isoformat(), mood, *cells])

    half_size = len(days) // 2
    first_half, second_half = set(days[:half_size]), set(days[half_size:])
    midpoint = days[half_size]
    habit_report = {}
    warnings = []
    for habit in habits:
        active = [d for d in days if d >= created_at[habit]]
        done = {d: habit in merged[d][1] for d in active}
        h1 = [done[d] for d in active if d in first_half]
        h2 = [done[d] for d in active if d in second_half]
        overall = rate(list(done.values()))
        habit_report[habit] = {
            "createdAt": created_at[habit].isoformat(),
            "activeDays": len(active),
            "rate": overall,
            "rateHalf1": rate(h1),
            "rateHalf2": rate(h2),
        }
        if overall > 0.85 or overall < 0.10:
            warnings.append(f"{habit}: rate after creation {overall:.2f} is outside 0.10..0.85")
        for name, half in (("half1", h1), ("half2", h2)):
            if len(set(half)) < 2:
                warnings.append(f"{habit}: no variance in {name}")
        if created_at[habit] >= midpoint:
            warnings.append(f"{habit}: created {created_at[habit]} on/after midpoint {midpoint}")

    activity_counts = Counter(a for d in days for a in merged[d][1])
    report = {
        "window": [start.isoformat(), end.isoformat()],
        "dayCount": len(days),
        "multiEntryDays": sum(len(entries_by_day[d]) > 1 for d in days),
        "halves": {
            "half1": [days[0].isoformat(), days[half_size - 1].isoformat(), half_size],
            "half2": [days[half_size].isoformat(), days[-1].isoformat(), len(days) - half_size],
        },
        "moodDistribution": {str(m): c for m, c in sorted(Counter(merged[d][0] for d in days).items())},
        "habits": habit_report,
        "activityBaseRates": {
            a: round(c / len(days), 4) for a, c in sorted(activity_counts.items(), key=lambda x: (-x[1], x[0]))
        },
    }
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"window {start}..{end}: {len(days)} days, {report['multiEntryDays']} multi-entry days")
    print(f"mood distribution: {report['moodDistribution']}")
    for habit, info in habit_report.items():
        print(
            f"{habit:12s} createdAt={info['createdAt']} rate={info['rate']:.2f} "
            f"half1={info['rateHalf1']:.2f} half2={info['rateHalf2']:.2f}"
        )
    for warning in warnings:
        print(f"WARNING {warning}")
    print(f"wrote {args.output}")
    print(f"wrote {args.report}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
