#!/usr/bin/env python3
"""
Recompute the result tables in docs/PIPELINE_OVERVIEW.md from the device CSVs in docs/results/.

Read-only: prints per-scenario means +/- SD (sample SD, as MetricSummaries), seed wins (strictly
better, Brier lower), base rates, predicted-complete shares, latency medians, and the clustering /
correlation detection summary. Compare the output with the doc after every new device run.

Usage: python3 tools/verify_results.py [results_dir]   (default: docs/results)
"""
import csv
import json
import statistics as st
import sys
from collections import defaultdict
from pathlib import Path

RES = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1] / "docs" / "results"
ORDER = ["HistoricalRate", "MovingAverage", "TfliteHabitPredictor"]


def load(name):
    return list(csv.DictReader(open(RES / f"{name}.csv", encoding="utf-8")))


def sd(xs):
    return st.stdev(xs) if len(xs) > 1 else 0.0


def eval_groups(rows):
    """scenario -> strategy -> list of (seed, metrics)"""
    out = defaultdict(lambda: defaultdict(list))
    for r in rows:
        lab = r["runLabel"]
        if not lab.startswith("eval-"):
            continue
        prefix, seed = lab.rsplit("-seed-", 1)
        scenario = prefix[len("eval-"):] or "(none)"
        if prefix == "eval":
            scenario = "(none)"
        out[scenario][r["strategyName"]].append((int(seed), json.loads(r["qualityMetricsJson"])))
    return out


def wins(a, b, key, lower_better=False):
    da = {s: m[key] for s, m in a}
    db = {s: m[key] for s, m in b}
    seeds = sorted(da)
    if lower_better:
        return sum(da[s] < db[s] for s in seeds), len(seeds)
    return sum(da[s] > db[s] for s in seeds), len(seeds)


def is_latency(r):
    return r["runLabel"].startswith("latency-")


def latency(rows):
    """strategy -> (n, median ms, p90 ms), same index rule as the instrumented tests."""
    by = defaultdict(list)
    for r in rows:
        if is_latency(r):
            by[r["strategyName"]].append(int(r["executionTimeNs"]))
    out = {}
    for k, v in by.items():
        v = sorted(v)
        out[k] = (len(v), round(v[len(v) // 2] / 1e6, 3), round(v[int((len(v) - 1) * 0.9)] / 1e6, 3))
    return out


def report_prediction(name):
    rows = load(name)
    print(f"\n######## {name}  rows={len(rows)}  fallbackUsed={sum(r['fallbackUsed']=='true' for r in rows)}")
    print("latency (n, median ms, p90 ms):", latency(rows))
    for scenario, by in eval_groups(rows).items():
        print(f"--- scenario {scenario}")
        for s in ORDER:
            ms = [m for _, m in by[s]]
            f = lambda k: [m[k] for m in ms]
            print(
                f"{s:22s} n_seeds={len(ms)} samples={sorted(set(f('sampleCount')))} "
                f"balAcc={st.mean(f('balancedAccuracy')):.4f}±{sd(f('balancedAccuracy')):.4f} "
                f"auc={st.mean(f('auc')):.4f}±{sd(f('auc')):.4f} "
                f"brier={st.mean(f('brier')):.4f}±{sd(f('brier')):.4f} "
                f"base={st.mean(f('baseRate')):.4f} acc={st.mean(f('accuracy')):.4f} "
                f"pComplete={st.mean(f('predictedCompleteShare')):.4f}"
            )
        t, m = by["TfliteHabitPredictor"], by["MovingAverage"]
        dauc = st.mean(x["auc"] for _, x in t) - st.mean(x["auc"] for _, x in m)
        print(
            f"TFLite>MA seeds balAcc={wins(t, m, 'balancedAccuracy')} auc={wins(t, m, 'auc')} "
            f"brier={wins(t, m, 'brier', lower_better=True)}  dAUC={dauc:+.4f}"
        )


def report_clustering(name):
    all_rows = load(name)
    print(f"\n######## {name}  rows={len(all_rows)}")
    print("latency (n, median ms, p90 ms):", latency(all_rows) or "none (single cold run per seed only)")
    rows = [r for r in all_rows if not is_latency(r)]
    det = defaultdict(lambda: [0, 0, 0, 0])
    for r in rows:
        if r["taskType"] != "CORRELATION":
            continue
        sc = r["runLabel"].rsplit("-seed-", 1)[0].replace("corr-", "")
        q = json.loads(r["qualityMetricsJson"])
        d = det[(sc, r["strategyName"])]
        d[0] += q["moodCompletionDetected"]; d[1] += q["moodCompletionPlanted"]
        d[2] += q["lowMoodSpendDetected"]; d[3] += q["lowMoodSpendPlanted"]
    for (sc, s), d in sorted(det.items()):
        print(f"{sc:20s} {s:18s} MOOD_COMPLETION={d[0]}/{d[1]} LOW_MOOD_SPEND={d[2]}/{d[3]}")
    cl = defaultdict(list)
    for r in rows:
        if r["taskType"] == "DAY_CLUSTERING":
            cl[r["strategyName"]].append((json.loads(r["qualityMetricsJson"]), json.loads(r["outputSummaryJson"])["details"]))
    for s, items in cl.items():
        sil = [q["silhouette"] for q, _ in items]
        lls = [q["largestLabelShare"] for q, _ in items]
        extra = ""
        if "iterations" in items[0][1]:
            its = [d["iterations"] for _, d in items]
            conv = sum(bool(d.get("converged")) for _, d in items)
            extra = f" converged={conv}/{len(items)} meanIter={st.mean(its):.1f}"
        print(f"{s:15s} silhouette={st.mean(sil):.4f}±{sd(sil):.4f} largestShare={st.mean(lls):.4f}{extra}  details_keys={list(items[0][1])}")


for n in ["experiment_runs_20261123_012022", "experiment_runs_20261123_203155",
          "experiment_runs_independent_20261208_220942", "experiment_runs_scenarios_20261209_210106"]:
    report_prediction(n)
report_clustering("cluster_correlation_runs_20261210_173015")
