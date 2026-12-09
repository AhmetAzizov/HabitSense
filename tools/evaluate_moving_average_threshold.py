#!/usr/bin/env python3
"""
Evaluation only: give MovingAverage the same validation-tuned decision threshold that TFLite gets.

Reads the training export CSV, uses the same date split as train_habit_predictor.py
(time_based_split, 60/20/20), computes MovingAverage from the 7-day history columns, picks its
threshold on the validation dates with choose_threshold (the function that picked TFLite's 0.79),
and reports test metrics at 0.5 and at the tuned threshold.

It never trains and never writes the model, its metadata, or the training report. No TensorFlow needed.

Usage: python3 tools/evaluate_moving_average_threshold.py --csv ~/Downloads/habit_prediction_train.csv
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from pathlib import Path

import numpy as np

from habit_metrics import choose_threshold, moving_average_probability, prediction_metrics, time_based_split

ID_COLUMNS = ("target_date", "timeline_id", "habit_id", "label")
REPO_ROOT = Path(__file__).resolve().parents[1]
DEFAULT_REPORT = REPO_ROOT / "tools" / "reports" / "moving_average_threshold_report.json"


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Tune MovingAverage's threshold on validation dates.")
    parser.add_argument("--csv", type=Path, required=True)
    parser.add_argument("--metadata", type=Path, default=None, help="Default: *_metadata.json next to CSV")
    parser.add_argument("--report", type=Path, default=DEFAULT_REPORT)
    parser.add_argument("--val-fraction", type=float, default=0.2)
    parser.add_argument("--test-fraction", type=float, default=0.2)
    return parser.parse_args()


def load_dataset(csv_path: Path, feature_names: list[str]) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    with csv_path.open(newline="", encoding="utf-8") as handle:
        reader = csv.DictReader(handle)
        header = [name for name in (reader.fieldnames or []) if name not in ID_COLUMNS]
        if header != feature_names:
            sys.exit("CSV feature columns do not match metadata featureNames")
        features, labels, dates = [], [], []
        for row in reader:
            dates.append(row["target_date"])
            labels.append(float(row["label"]))
            features.append([float(row[name]) for name in feature_names])
    return np.asarray(features, dtype=np.float32), np.asarray(labels), np.asarray(dates)


def main() -> int:
    args = parse_args()
    metadata_path = args.metadata or args.csv.with_name(args.csv.stem + "_metadata.json")
    metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    x, y, dates = load_dataset(args.csv, metadata["featureNames"])

    split = time_based_split(dates, args.val_fraction, args.test_fraction)
    val_m, test_m = split["validation"], split["test"]
    ma_val = moving_average_probability(x[val_m])
    ma_test = moving_average_probability(x[test_m])

    threshold = choose_threshold(y[val_m], ma_val)

    def at(labels: np.ndarray, probs: np.ndarray, t: float) -> dict:
        return prediction_metrics(labels, probs, probs >= t)

    report = {
        "source": "evaluate_moving_average_threshold.py (evaluation only, no training)",
        # File name only: an absolute path would put the local home directory into a committed report.
        "csv": args.csv.name,
        "dates": split["dates"],
        "tunedThreshold": threshold,
        "distinctMovingAverageValues": sorted({round(float(v), 4) for v in ma_val}),
        "metrics": {
            "validation": {
                "moving_average_at_0.5": at(y[val_m], ma_val, 0.5),
                "moving_average_at_tuned": at(y[val_m], ma_val, threshold),
            },
            "test": {
                "moving_average_at_0.5": at(y[test_m], ma_test, 0.5),
                "moving_average_at_tuned": at(y[test_m], ma_test, threshold),
            },
        },
    }
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(f"tunedThreshold={threshold}")
    for split_name, rows in report["metrics"].items():
        for name, m in rows.items():
            print(
                f"{split_name:10s} {name:24s} balAcc={m['balancedAccuracy']:.4f} acc={m['accuracy']:.4f} "
                f"auc={m['auc']:.4f} brier={m['brier']:.4f} pComplete={m['predictedCompleteShare']:.3f} "
                f"n={m['sampleCount']}"
            )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
