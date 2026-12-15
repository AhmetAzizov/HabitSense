#!/usr/bin/env python3
"""
Evaluation only: analyse the CSVs exported by the real-data tests (DaylioEvaluationInstrumentedTest,
DeviceDataEvaluationInstrumentedTest). Pick the dataset with --dataset (default daylio); it sets the
re-tune label and the default report path tools/reports/<dataset>_threshold_report.json.

- Correlation links: Benjamini-Hochberg q-values per window for Spearman, and a split-half stability
  flag (significant in both halves with the same sign for Spearman; rule present in both halves for Apriori).
- Thresholds (with --samples): each predictor's threshold is re-chosen with habit_metrics.choose_threshold
  on the first 30% of target dates, and both the deployed and re-tuned decisions are scored on the
  remaining 70% ("re-tuned on <dataset> (evaluation only)"). Nothing here is written to the model or its metadata.

The samples CSV rebuilds per-day data and stays local (docs/results/local/, gitignored).

Usage:
  python3 tools/real_data_report.py --links docs/results/daylio_links_<stamp>.csv \
      [--samples docs/results/local/daylio_prediction_samples.csv]
  python3 tools/real_data_report.py --dataset device --links docs/results/device_links_<stamp>.csv \
      [--samples docs/results/local/device_prediction_samples_<stamp>.csv]
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np

from habit_metrics import choose_threshold, prediction_metrics

REPO_ROOT = Path(__file__).resolve().parents[1]
REPORTS_DIR = REPO_ROOT / "tools" / "reports"
DATASET_NAMES = {"daylio": "Daylio", "device": "device data"}
DEFAULT_DATASET = "daylio"
ALPHA = 0.05
WINDOWS = ("full", "half1", "half2")
SPEARMAN = "SpearmanRank"
APRIORI = "AprioriRuleMining"


def retune_label(dataset: str = DEFAULT_DATASET) -> str:
    """"re-tuned on Daylio (evaluation only)" for daylio; other datasets use their display name."""
    return f"re-tuned on {DATASET_NAMES.get(dataset, dataset)} (evaluation only)"


def default_report_path(dataset: str = DEFAULT_DATASET) -> Path:
    return REPORTS_DIR / f"{dataset}_threshold_report.json"


def load_csv(path: Path) -> list[dict]:
    if not path.exists():
        raise FileNotFoundError(f"missing results file: {path}")
    with path.open(newline="", encoding="utf-8") as handle:
        return list(csv.DictReader(handle))


def benjamini_hochberg(pvalues: list[float]) -> list[float]:
    """BH q-values in input order (step-up, monotone, capped at 1)."""
    m = len(pvalues)
    if m == 0:
        return []
    order = sorted(range(m), key=lambda i: pvalues[i])
    q = [0.0] * m
    running = 1.0
    for rank in range(m, 0, -1):
        index = order[rank - 1]
        running = min(running, pvalues[index] * m / rank)
        q[index] = min(running, 1.0)
    return q


def split_dates(dates, tune_fraction: float = 0.3) -> tuple[list[str], list[str]]:
    """Sorted unique dates: the first round(n * fraction) tune, the rest evaluate."""
    unique = sorted(set(dates))
    cut = round(len(unique) * tune_fraction)
    if cut < 1 or cut >= len(unique):
        raise ValueError("tune fraction leaves an empty split")
    return unique[:cut], unique[cut:]


def _arrays(rows: list[dict]) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    labels = np.array([int(r["label"]) for r in rows], dtype=bool)
    probs = np.array([float(r["probability"]) for r in rows], dtype=np.float64)
    predicted = np.array([int(r["predicted"]) for r in rows], dtype=bool)
    return labels, probs, predicted


def retune(samples_rows: list[dict], tune_fraction: float = 0.3, dataset: str = DEFAULT_DATASET) -> dict:
    tune_dates, eval_dates = split_dates([r["targetDate"] for r in samples_rows], tune_fraction)
    tune_set = set(tune_dates)
    by_predictor: dict[str, list[dict]] = defaultdict(list)
    for row in samples_rows:
        by_predictor[row["strategyName"]].append(row)

    predictors = {}
    for name, rows in by_predictor.items():
        tune_rows = [r for r in rows if r["targetDate"] in tune_set]
        eval_rows = [r for r in rows if r["targetDate"] not in tune_set]
        t_labels, t_probs, _ = _arrays(tune_rows)
        e_labels, e_probs, e_predicted = _arrays(eval_rows)
        all_labels, all_probs, all_predicted = _arrays(rows)
        threshold = choose_threshold(t_labels, t_probs)
        predictors[name] = {
            "fullSample": prediction_metrics(all_labels, all_probs, all_predicted),
            "deployed": prediction_metrics(e_labels, e_probs, e_predicted),
            "retuned": {
                "threshold": threshold,
                **prediction_metrics(e_labels, e_probs, e_probs >= threshold),
            },
        }
    return {
        "label": retune_label(dataset),
        "tuneFraction": tune_fraction,
        "thresholdSelection": "habit_metrics.choose_threshold (max balanced accuracy, grid 0.05..0.95)",
        "splitDates": {
            "tune": [tune_dates[0], tune_dates[-1], len(tune_dates)],
            "evaluation": [eval_dates[0], eval_dates[-1], len(eval_dates)],
        },
        "predictors": predictors,
    }


def link_tables(links_rows: list[dict]) -> dict:
    """Full-window links of both methods, each with a split-half stability flag."""
    spearman: dict[str, dict[frozenset, dict]] = {w: {} for w in WINDOWS}
    apriori: dict[str, dict[frozenset, list[dict]]] = {w: defaultdict(list) for w in WINDOWS}

    for window in WINDOWS:
        rows = [r for r in links_rows if r["window"] == window and r["method"] == SPEARMAN and r["pValue"]]
        qvalues = benjamini_hochberg([float(r["pValue"]) for r in rows])
        for row, q in zip(rows, qvalues):
            key = frozenset((row["variableA"], row["variableB"]))
            spearman[window][key] = {
                "a": row["variableA"],
                "b": row["variableB"],
                "rho": float(row["rho"]),
                "p": float(row["pValue"]),
                "q": q,
                "n": int(row["sampleSize"]),
                "significant": q < ALPHA,
            }
        for row in links_rows:
            if row["window"] == window and row["method"] == APRIORI:
                key = frozenset((row["variableA"], row["variableB"]))
                apriori[window][key].append({
                    "antecedent": row["variableA"],
                    "consequent": row["variableB"],
                    "support": float(row["support"]),
                    "confidence": float(row["confidence"]),
                    "lift": float(row["lift"]),
                    "n": int(row["sampleSize"]),
                })

    def spearman_stable(key: frozenset) -> bool:
        h1, h2 = spearman["half1"].get(key), spearman["half2"].get(key)
        if not h1 or not h2:
            return False
        return h1["significant"] and h2["significant"] and np.sign(h1["rho"]) == np.sign(h2["rho"]) != 0

    spearman_out = []
    for key, link in spearman["full"].items():
        spearman_out.append({
            **link,
            "half1": {k: spearman["half1"][key][k] for k in ("rho", "q")} if key in spearman["half1"] else None,
            "half2": {k: spearman["half2"][key][k] for k in ("rho", "q")} if key in spearman["half2"] else None,
            "stable": spearman_stable(key),
        })
    spearman_out.sort(key=lambda x: x["p"])

    apriori_out = []
    for key, rules in apriori["full"].items():
        in_h1, in_h2 = key in apriori["half1"], key in apriori["half2"]
        for rule in rules:
            apriori_out.append({**rule, "inHalf1": in_h1, "inHalf2": in_h2, "stable": in_h1 and in_h2})
    apriori_out.sort(key=lambda x: -x["lift"])

    return {
        "spearman": spearman_out,
        "apriori": apriori_out,
        "counts": {
            window: {
                "spearmanPairs": len(spearman[window]),
                "spearmanSignificant": sum(v["significant"] for v in spearman[window].values()),
                "aprioriRules": sum(len(v) for v in apriori[window].values()),
            }
            for window in WINDOWS
        },
    }


def print_links(tables: dict) -> None:
    print("--- link counts per window (Spearman significant = BH q < 0.05)")
    for window, c in tables["counts"].items():
        print(f"{window:6s} spearmanPairs={c['spearmanPairs']} significant={c['spearmanSignificant']} "
              f"aprioriRules={c['aprioriRules']}")
    print("--- Spearman, full window")
    for link in tables["spearman"]:
        halves = " ".join(
            f"{h}=" + (f"{link[h]['rho']:+.3f}/q{link[h]['q']:.3g}" if link[h] else "n/a") for h in ("half1", "half2")
        )
        print(f"{link['a']:>12s} ~ {link['b']:<12s} rho={link['rho']:+.3f} p={link['p']:.3g} q={link['q']:.3g} "
              f"n={link['n']} sig={link['significant']} stable={link['stable']} | {halves}")
    print("--- Apriori, full window")
    if not tables["apriori"]:
        print("(no rules)")
    for rule in tables["apriori"]:
        print(f"{rule['antecedent']:>18s} -> {rule['consequent']:<18s} support={rule['support']:.3f} "
              f"conf={rule['confidence']:.3f} lift={rule['lift']:.3f} stable={rule['stable']}")


def print_retune(report: dict) -> None:
    split = report["splitDates"]
    print(f"--- thresholds: tune {split['tune']} / evaluation {split['evaluation']}")
    width = max(38, len(report["label"]))
    for name, entry in report["predictors"].items():
        for row_name, label in (("deployed", "deployed"), ("retuned", report["label"])):
            m = entry[row_name]
            t = f" t={m['threshold']:.2f}" if "threshold" in m else ""
            print(f"{name:22s} {label:{width}s}{t} auc={m['auc']:.4f} brier={m['brier']:.4f} "
                  f"balAcc={m['balancedAccuracy']:.4f} acc={m['accuracy']:.4f} "
                  f"pComplete={m['predictedCompleteShare']:.4f} base={m['baseRate']:.4f}")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Real-data links/stability and evaluation-only threshold re-tune.")
    parser.add_argument("--dataset", default=DEFAULT_DATASET,
                        help="dataset name: sets the re-tune label and the default report path (daylio, device)")
    parser.add_argument("--links", type=Path, required=True)
    parser.add_argument("--samples", type=Path, default=None)
    parser.add_argument("--report", type=Path, default=None,
                        help="default: tools/reports/<dataset>_threshold_report.json")
    parser.add_argument("--tune-fraction", type=float, default=0.3)
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    print_links(link_tables(load_csv(args.links)))
    if args.samples is not None:
        report = retune(load_csv(args.samples), args.tune_fraction, args.dataset)
        report_path = args.report or default_report_path(args.dataset)
        report_path.parent.mkdir(parents=True, exist_ok=True)
        report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print_retune(report)
        print(f"wrote {report_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
