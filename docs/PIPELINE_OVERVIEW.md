# HabitSense — how data and AI fit together

Use this as a map before building UI. The UI will **only read/write Room** and call the same repositories/strategies tested in `StrategyPipelineInstrumentedTest`.

## Layers (bottom → top)

```
Room (habits, logs, mood, expenses, experiment_runs)
        ↓
DailyDataRepository  →  one DailyData per dateString (active habits, mood, expenses)
        ↓
┌───────────────────────────────────────────────────────────────┐
│  Consumers (today + future Insights)                          │
│  • HabitPredictionDatasetRepository → CSV / training rows     │
│  • StrategyFactory (BASELINE | COMPLEX) → analytics insights   │
│  • StrategyExecutor → timing/memory → experiment_runs         │
└───────────────────────────────────────────────────────────────┘
```

## DailyData rules (must not break in UI)

| Rule | Meaning |
|------|--------|
| `dateString` | Primary key for grouping (`YYYY-MM-DD`). |
| `activeHabitIds` | Habit exists only if `HabitEntity.createdAtDateString <= date`. |
| `completionFor(habitId)` | `null` = not active that day; `false` = active but not done. |

`DailyDataRepository` builds `activeHabitIds` per day from habit creation dates; it does not embed a global habit ordering.

## Data-layer rules (for UI)

| Action | DAO call |
|--------|----------|
| Create habit | `HabitDao.insert` (new row; autogenerate id) |
| Edit habit name / metadata | `HabitDao.update` — never re-`insert` with an existing id |
| Remove habit | `HabitDao.deleteById` — habit_logs CASCADE away |
| Set today's completion | `HabitLogDao.insert` with REPLACE on `habitId + dateString` |
| Set today's mood | `MoodLogDao.insert` with REPLACE on `dateString` |
| TFLite predictor | One instance cached in `StrategyFactory`; call `strategyFactory.close()` only at app/process teardown — do not close predictors returned by `habitPredictor` |

**Future work:** habit archiving via an `archivedAtDateString` (keep history, mark inactive after that date without deleting logs).

## Habit IDs vs active habits

| API | Role |
|-----|------|
| `getHabitIds()` | All habit IDs currently in Room (`habitDao.getAll()`). Used to loop “which habits exist in the app.” Order is not part of the ML contract. |
| `DailyData.activeHabitIds` | Per-day subset that existed on that `dateString`. Used for misses vs not-created-yet and for active-aware rates/features. |

Feature vectors come from **method-specific builders** (`HabitPredictionFeatureBuilder`, `ClusteringFeatureBuilder`), not from a single all-habits vector on `DailyData`. Schemas live in `FeatureSchema.kt` as `HabitPredictionFeatureSchema` (49-dim, v2: 42 history values + target weekday one-hot) and `ClusteringFeatureSchema` (4-dim, v2: mood, expense total, expense count, active-habit completion rate; z-scored per run for K-Means).

## Six strategies (same inputs, different algorithms)

| Task | BASELINE | COMPLEX |
|------|----------|---------|
| Tomorrow habit completion | Moving average (7-day window) | TFLite on 49-dim v2 features (`habit_predictor.tflite` + `habit_predictor_metadata.json`) |
| Day “types” | Fixed rules (`BalancedDay`, …); high spend = above median daily spend in range | K-Means (k=4, seeded k-means++) on 4 standardized behaviour features (ClusteringFeatureSchema v2) |
| Relationships | Spearman rank correlations (pairwise deletion for mood; skips `habit_completion_rate` vs individual habits) | Apriori 1-to-1 rules with per-rule denominators (only days both variables observed), `minLift` 1.1; high spend uses same median as heuristic |

**Strategy call shape (what Insights will do):**

1. `dailyRange` = `buildDailyDataRange(start, end)` (or trailing window).
2. `habitIds` = `getHabitIds()`.
3. **Predict:** `history` = days strictly before `targetDateString` (TFLite needs at least 7 prior days or it falls back to moving average); `habitPredictor.predict(history, targetDateString, habitIds)`.
4. **Cluster:** `dayClusterer.cluster(dailyRange, habitIds)` (clusterers use fixed daily features; `habitIds` is for API consistency).
5. **Correlate:** `correlationAnalyzer.analyze(dailyRange, habitIds)` (inactive days skipped via `completionFor`).

**Experiment logging** (`domain/ai/experiment/`): wrap a strategy call in `StrategyExecutor.executeAndLog(ExperimentContext(...), qualityOf = { … }) { … }`. Build `ExperimentContext` with `StrategyTask`, `StrategyMode` (or `null` for reference predictors), `featureSchemaVersion` (`HabitPredictionFeatureSchema.VERSION` for TFLite, `0` for baselines), date range, `inputDayCount`, `habitCount`, and optional `runLabel` for grouped exports.

## Training vs on-device

| Piece | Where |
|-------|--------|
| Labeled CSV | `HabitPredictionTrainingExportInstrumentedTest` (seeds 1–20, 2026 calendar, same dates as evaluation) → `ml_exports/habit_prediction_train.csv` |
| Export metadata | `habit_prediction_train_metadata.json` (feature names, timelines, `minHistoryDays`) |
| TFLite weights | `app/src/main/assets/habit_predictor.tflite` |
| Model metadata | `app/src/main/assets/habit_predictor_metadata.json` (schema check, validation-chosen `decisionThreshold`) |
| K-Means / Apriori / moving average | Run on device when user opens Insights (no extra training file) |

## Evaluation (habit prediction quality)

Walk-forward scoring lives in `domain/ai/evaluation/`:

| Piece | Role |
|-------|------|
| `HabitPredictionEvaluator` | Same calendar samples for every predictor; history excludes the target day |
| `PredictionMetrics` | Accuracy, balanced accuracy (exposes constant “complete”), tie-aware AUC, Brier |
| `HistoricalRateHabitPredictor` | Reference “no model” baseline (not in `StrategyFactory`) |
| `MetricSummaries` | Mean / SD across seeds for thesis tables |

**On device (Mac):** attach phone or emulator, then:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.PredictionEvaluationInstrumentedTest
adb logcat -d -s HabitSenseEval
```

`PredictionEvaluationInstrumentedTest` seeds Room with ENRICHED data (seeds 101–110), evaluates HistoricalRate / MovingAverage / TFLite from `2026-01-08`, and logs per-seed rows plus a summary.

**v1 before-retrain record.** The run on 2026-11-23 wrote `experiment_runs_20261123_012022.csv` (42-input model, fixed 0.5 threshold, always “complete”). Means (balAcc / AUC / Brier / pComplete): HistoricalRate 0.5024 / 0.5418 / 0.1471 / 0.996, MovingAverage 0.5359 / 0.6488 / 0.1541 / 0.920, TFLite 0.5000 / 0.6530 / 0.1405 / 1.000.

**v2 after-retrain (2026-11-23, seeds 101–110, eval from 2026-01-08, threshold 0.79).** Means: HistoricalRate 0.5024 / 0.5418 / 0.1471 / 0.996, MovingAverage 0.5359 / 0.6488 / 0.1541 / 0.920, TFLite 0.6496 / 0.6793 / 0.1371 / 0.637. TFLite beat MovingAverage on all 10 seeds (balAcc, AUC, Brier). Export + train + eval on device:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.azizov.habitsense.HabitPredictionTrainingExportInstrumentedTest com.azizov.habitsense.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train.csv ~/Downloads/
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train_metadata.json ~/Downloads/
python3 tools/train_habit_predictor.py --csv ~/Downloads/habit_prediction_train.csv
./gradlew :app:installDebug
adb shell am instrument -w -e class com.azizov.habitsense.PredictionEvaluationInstrumentedTest com.azizov.habitsense.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s HabitSenseEval
```

The same test also writes **experiment_runs** rows:

| `runLabel` | Meaning |
|------------|--------|
| `latency-seed-*` | 20 timed single-day predictions per predictor (nanoseconds + heap deltas; compare latency across predictors) |
| `eval-seed-*` | One full walk-forward eval per predictor with `qualityMetricsJson` from `toQualityMetrics()` |

Room **resets destructively** when the DB schema version bumps (currently v2). Re-seed the phone with **Seed DB & export dataset** in `MainActivity`, then re-run instrumented tests to regenerate rows.

Each run copies a timestamped CSV to the phone at `Downloads/HabitSense/experiment_runs_<yyyyMMdd_HHmmss>.csv`. That copy stays when `connectedDebugAndroidTest` uninstalls the app. The app-private copy does not; pull it only if you need that exact path:

```bash
adb pull /sdcard/Android/data/com.azizov.habitsense/files/experiment_exports/experiment_runs.csv ~/Downloads/
```

`StrategyExecutor` records **runtime and memory** per run; the harness records **prediction quality**. They complement each other.

## Evaluation (clustering and correlation)

`ClusteringCorrelationEvaluationInstrumentedTest` scores baseline and complex clustering and correlation on the same ENRICHED calendar as habit prediction (seeds 101–110, `2026-01-01`..`2026-12-31`).

**Planted effects** (in the synthetic generator):

| Effect | Meaning | Control scenario |
|--------|---------|------------------|
| `MOOD_COMPLETION` | Higher mood raises habit completion | `no-mood-completion` (`moodLinkedCompletionStrength = 0`) |
| `LOW_MOOD_SPEND` | Lower mood raises daily spending | `no-low-mood-spend` (`expenseLowMoodBoost = 0`) |

Weekday offset and streak bonuses exist in the generator but are **not scored**: neither Spearman nor Apriori exposes weekday or previous-day variables.

**Detection rules**

- **Spearman** (v2.1, Fisher *z* on |ρ| with variance correction `1.06/(n−3)`, two-sided normal approximation): effect detected when coefficient has the expected sign and `pValue < 0.05`.
- **Apriori** (default thresholds): rule items match the expected pair in either direction (`mood_high`↔`habit_*_done`, `mood_low`↔`habit_*_miss`, or `mood_low`↔`spend_high` / `mood_high`↔`spend_low`).

In the `full` scenario, summary lines are **detection rates**. In a control scenario, the switched-off effect’s line is a **false-detection rate** (e.g. `LOW_MOOD_SPEND seeds=0/10` under `no-low-mood-spend`).

**Clustering quality** (Heuristic + K-Means, `full` only): mean silhouette in the shared standardized 4-D space (`ClusteringFeatureBuilder.buildStandardized`), label shares, largest label share; K-Means iterations and convergence from `outputSummaryJson`.

**On device (Mac):**

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.ClusteringCorrelationEvaluationInstrumentedTest
adb logcat -d -s HabitSenseEval4
```

Export: timestamped `Downloads/HabitSense/cluster_correlation_runs_<yyyyMMdd_HHmmss>.csv` (plus app-private `experiment_exports/cluster_correlation_runs.csv`).

**Measured summary (2026-11-28, device run)**

| Method | MOOD_COMPLETION (full) | LOW_MOOD_SPEND seeds (full) | MOOD_COMPLETION (no-mood-completion) | LOW_MOOD_SPEND (no-low-mood-spend) | Silhouette mean ± SD | Largest label share |
|--------|------------------------|-----------------------------|--------------------------------------|-----------------------------------|----------------------|---------------------|
| SpearmanRank | 17/40 | 9/10 | 1/40 (control) | 0/10 (control) | — | — |
| AprioriRuleMining | 8/40 | 7/10 | 1/40 (control) | 0/10 (control) | — | — |
| HeuristicRules | — | — | — | — | 0.1076 ± 0.0273 | 0.6014 |
| KMeans | — | — | — | — | 0.2767 ± 0.0133 | 0.3614 (converged 10/10, mean 9.4 iter) |

## What androidTest proves today

| Level | Meaning |
|-------|--------|
| **Smoke** | Strategies run; TFLite loads; experiment row inserted. |
| **Correctness** | Dataset labels match Room; moving average matches hand calculation; heuristic rules match days that satisfy them; multi-day prediction accuracy is above 0.55 on seeded enriched data (a smoke check only: always predicting "complete" passes it, so quality claims come from `PredictionEvaluationInstrumentedTest`); a habit created later stays inactive on earlier dates even if a log exists. |

androidTest is a **safety net** for pipeline semantics. Numerical baseline-vs-complex tables: habit prediction (`PredictionEvaluationInstrumentedTest`, Logcat `HabitSenseEval`) and clustering/correlation planted-effect recovery (`ClusteringCorrelationEvaluationInstrumentedTest`, Logcat `HabitSenseEval4`).

## Typical real-user flow (what UI will mirror)

1. User logs habits/mood/expenses (Today tab → Room).
2. Insights loads `buildDailyDataRange(start, end)` and `getHabitIds()`.
3. User picks strategy mode (or app defaults): predict / cluster / correlate.
4. Optional: `StrategyExecutor` logs the run (with the appropriate `featureSchemaVersion`) for thesis metrics later.

Synthetic seed + export button in `MainActivity` is a **dev shortcut** for step 1–2 without full product UI.
