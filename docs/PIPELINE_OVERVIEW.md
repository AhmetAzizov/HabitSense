# HabitSense — how data and AI fit together

Use this as a map before building UI. The UI will **only read/write Room** and call the same repositories/strategies tested in `StrategyPipelineInstrumentedTest`.

## Layers (bottom → top)

```
Room (habits, logs, mood, expenses, experiment_runs)
        ↓
DailyDataRepository  →  one DailyData per dateString (active habits, mood, expenses)
        ↓
┌───────────────────────────────────────────────────────────────┐
│  Consumers (Today, Domains, Insights)                         │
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

**No log = missed.** For an active habit, a day without a `habit_logs` row is `false` (missed), not `null`. Synthetic data logs every active habit every day, so this only shows up with real usage: today before the user logs, and days the app was not opened, count as misses. Insights should therefore predict with history strictly before the target day, and clustering/correlation ranges should end yesterday (or the UI should say today is partial).

`buildDailyDataRange(start, end)` returns one contiguous entry per calendar day (empty days included) and throws if `start > end`. Use `DateStringUtils.format(LocalDate.now())` for today's `dateString` (device local time).

## Room tables (DB version 2)

| Table | Key / constraint | Notes |
|-------|------------------|-------|
| `habits` | `id` autogen | `name`, `createdAtDateString` |
| `habit_logs` | unique `habitId + dateString`; FK → `habits.id` CASCADE | `completed: Boolean` |
| `mood_logs` | unique `dateString` | `mood` 1..5 (not enforced by Room; `DailyDataRepository.setMood` rejects other values) |
| `expense_logs` | `id` autogen, index on `dateString` | many rows per day; `amount` > 0 (enforced by `DailyDataRepository.addExpense`), optional `note` |
| `experiment_runs` | `id` autogen | one row per `StrategyExecutor` run |

App wiring: `HabitSenseApplication` exposes `database`, `dailyDataRepository`, `strategyFactory`, `strategyExecutor`. `InsightsViewModel` builds its own `InsightsPipeline(strategyFactory, strategyExecutor)`; the application does not hold one. `SyntheticDataGenerator` and `HabitPredictionDatasetRepository` are built only inside instrumented tests. Reactive screens get Flows from `DailyDataRepository.observe*`, which wraps the DAO `observe*` queries.

## Data-layer rules (for UI)

The UI goes through `DailyDataRepository` (`addHabit`, `setHabitCompletion`, `setMood`, `addExpense`, `deleteExpense`); it does not call DAOs directly.

| Action | Repository call | DAO call underneath |
|--------|-----------------|---------------------|
| Create habit | `addHabit(name, createdAtDateString)` — trims name, rejects blank name / invalid date | `HabitDao.insert` (new row; autogenerate id) |
| Edit habit name / metadata | not yet in repository | `HabitDao.update` — never re-`insert` with an existing id |
| Remove habit | not yet in repository | `HabitDao.deleteById` — habit_logs CASCADE away |
| Set a day's completion | `setHabitCompletion(habitId, dateString, completed)` — rejects unknown habit and dates before `createdAtDateString` | `HabitLogDao.insert` with REPLACE on `habitId + dateString` |
| Set a day's mood | `setMood(dateString, mood)` — rejects mood outside 1..5 | `MoodLogDao.insert` with REPLACE on `dateString` |
| Add expense | `addExpense(dateString, amount, note)` — rejects amount ≤ 0, NaN, infinity; blank note stored as `null` | `ExpenseLogDao.insert` (new row each time) |
| Delete expense | `deleteExpense(expenseId)` — `false` if the id does not exist | `ExpenseLogDao.deleteById` |
| TFLite predictor | — | One instance cached in `StrategyFactory`; call `strategyFactory.close()` only at app/process teardown — do not close predictors returned by `habitPredictor` |

All repository writes also reject an invalid `dateString` and throw `IllegalArgumentException` on bad input; the ViewModel catches it and shows a field error. The repository never reads the clock: the caller passes `DateStringUtils.format(LocalDate.now())`.

**Missing DAO operations the UI will need:** there is no delete for a single habit log or mood log, and no expense update. Add them as plain `@Query DELETE ... WHERE id = :id` / `@Update` methods when the Today tab needs undo/edit.

**Schema changes wipe data.** `DatabaseProvider` uses `fallbackToDestructiveMigration`, so any entity change (and the version bump it needs) drops all tables. That is fine for synthetic data; before collecting real-user data, add a Room `Migration` instead.

**Synthetic seeding clears the database it is given.** `SyntheticDataConfig.clearExistingData = true` deletes habits and habit/mood/expense logs (not `experiment_runs`) on that database. Instrumented tests pass an in-memory database, so they do not touch the on-device `habitsense.db`. Do not wire `SyntheticDataGenerator` into the product UI, and do not point a test at `DatabaseProvider`. `connectedDebugAndroidTest` also leaves the debug app installed (`android.injected.androidTest.leaveApksInstalledAfterRun`), so the test run does not uninstall the app and delete its data.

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

**Strategy call shape** (implemented by `InsightsPipeline.run` in `domain/ai/InsightsPipeline.kt`; `InsightsInput` rejects an empty range and a target date that is not after the last history day):

1. `dailyRange` = `buildDailyDataRange(start, end)` (or trailing window).
2. `habitIds` = `getHabitIds()` (Insights uses `getHabits().map { it.id }`, the same list, because it also needs names).
3. **Predict:** `history` = days strictly before `targetDateString` (TFLite needs at least 7 prior days or it falls back to moving average); `habitPredictor.predict(history, targetDateString, habitIds)`.
4. **Cluster:** `dayClusterer.cluster(dailyRange, habitIds)` (clusterers use fixed daily features; `habitIds` is for API consistency).
5. **Correlate:** `correlationAnalyzer.analyze(dailyRange, habitIds)` (inactive days skipped via `completionFor`).
6. **Describe day types:** `DayTypeSummarizer.summarize(clusters, dailyRange)` → `InsightsResult.dayTypes` (raw per-cluster means plus `DayTrait`s; not a strategy, not measured, assignments unchanged).

**Threading.** Strategies are plain synchronous functions; call them from `Dispatchers.Default`, never Main. `StrategyExecutor.executeAndLog` runs `block` on the caller's dispatcher and calls `Runtime.gc()` first, so wrap it in `withContext(Dispatchers.Default)` too. The cached TFLite `Interpreter` is not thread-safe, so `TfliteHabitPredictor.predict` and `close` are `@Synchronized`: concurrent COMPLEX predictions queue instead of crashing.

**Strategy names and outputs (what Insights renders)**

| Strategy (`strategyName` / version) | Output details |
|-------------------------------------|----------------|
| `MovingAverage` 1.0 | `probabilityComplete` = completion rate over the last 7 history days where the habit was active (0.5 if none); `predictedComplete` at ≥ 0.5 |
| `TfliteHabitPredictor` 2.0 | Probability from the model; `predictedComplete` at the metadata `decisionThreshold` (0.79). With < 7 history days or a missing/incompatible model, returns `TfliteHabitPredictor(Fallback)` (moving average, 0.5 cut) and lists every habit in `fallbackHabitIds` |
| `HeuristicRules` 2.0 | Labels checked in order: `BalancedDay` (mood ≥ 4, not high spend, completion ≥ 0.7), `StressedSpendingDay` (mood ≤ 2 or high spend), `ProductiveDay` (completion ≥ 0.8), else `MixedDay`. Missing mood counts as 3. `distanceToCentroid` is always 0 |
| `KMeans` 2.0 | Labels are `Cluster0..3` with no meaning attached; interpret them from `centroids` (standardized mood, expense total, expense count, completion rate). Exposes `inertia`, `iterations`, `converged`. Insights shows trait-based names ("Great days", …) from `DayTypeSummarizer`; raw labels appear only in debug builds |
| `SpearmanRank` 2.1 | Variables `mood`, `expense_total`, `expense_count`, `habit_completion_rate`, `habit_<id>` (needs ≥ 3 active days). Needs ≥ 3 days in range and ≥ 3 shared days per pair; `pValue` is null below 4 pairs. `strengthLabel`: Strong ≥ 0.7, Moderate ≥ 0.4, Weak ≥ 0.2, else Negligible |
| `AprioriRuleMining` 2.0 | Items `habit_<id>_done/_miss`, `mood_high` (≥ 4) / `mood_mid` / `mood_low` (≤ 2), `spend_high/_low`. Defaults: minSupport 0.15, minConfidence 0.6, minLift 1.1. Rules sorted by lift; `pairwiseCorrelations` is empty |
| `HistoricalRate` 1.0 | Evaluation-only reference, not in `StrategyFactory` |

"High spend" is `expenseTotal` strictly above the median daily total of the input range (days with no expenses count as 0). If most days have no expenses (median 0), the threshold falls back to the median of days with expenses, so a sparse spender's every purchase is not high spend. Synthetic data has expenses on ~75% of days, so the fallback never triggers in the evaluation runs.

**Experiment logging** (`domain/ai/experiment/`): wrap a strategy call in `StrategyExecutor.executeAndLog(ExperimentContext(...), qualityOf = { … }) { … }`. Build `ExperimentContext` with `StrategyTask`, `StrategyMode` (or `null` for reference predictors), `featureSchemaVersion` (`HabitPredictionFeatureSchema.VERSION` for TFLite, `ClusteringFeatureSchema.VERSION` for K-Means, `0` for every baseline and for both correlation analyzers; see the Insights logging table), date range, `inputDayCount`, `habitCount`, and optional `runLabel` for grouped exports.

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

### Ablation: decision threshold and schema v2 retrain (commit `3721eccb`)

**What changed in `3721eccb`.** `TfliteHabitPredictor` used `predictedComplete = probability >= 0.5f`. It now uses `probability >= decisionThreshold`, read from `habit_predictor_metadata.json` (0.79). The training script picks that threshold by maximizing balanced accuracy on the validation dates (grid 0.05..0.95, step 0.01, ties go to the value closest to 0.5). The same commit also retrained the model: schema v2 adds a target-weekday one-hot (42 → 49 inputs), requires 7 days of history in training/eval/app, trains on seeds 1–20 with a 60/20/20 date split, and replaces the 0.55 accuracy gate with quality gates. The on-device before/after tables therefore mix two changes; the threshold-only effect is isolated by the training-report table below.

**Before** (`experiment_runs_20261123_012022.csv`: v1 model, 42 inputs, fixed 0.5 threshold), means over seeds 101–110:

| Seeds 101–110 | Balanced acc. | AUC | Brier |
|---|---|---|---|
| HistoricalRate | 0.5024 | 0.5418 | 0.1471 |
| MovingAverage | 0.5359 | 0.6488 | 0.1541 |
| TFLite | 0.5000 | 0.6530 | 0.1405 |
| TFLite better than MovingAverage (seeds) | 0 of 10 | 6 of 10 | 10 of 10 |

**After** (`experiment_runs_20261123_203155.csv`: v2 model, 49 inputs, threshold 0.79), mean ± SD over seeds 101–110, 1369 habit-day samples per seed, eval from `2026-01-08`, no fallback days:

| Seeds 101–110 | Balanced acc. | AUC | Brier |
|---|---|---|---|
| HistoricalRate | 0.5024 ± 0.0065 | 0.5418 ± 0.0245 | 0.1471 ± 0.0172 |
| MovingAverage | 0.5359 ± 0.0124 | 0.6488 ± 0.0183 | 0.1541 ± 0.0177 |
| TFLite | 0.6496 ± 0.0165 | 0.6793 ± 0.0164 | 0.1371 ± 0.0141 |
| TFLite better than MovingAverage (seeds) | 10 of 10 | 10 of 10 | 10 of 10 |

Same runs, other metrics: base rate 0.823; raw accuracy HistoricalRate 0.822, MovingAverage 0.794, TFLite 0.677; predicted-complete share 0.996 / 0.920 / 0.637. Baselines are identical before and after (same data, same code), which confirms that the comparison is fair.

**Threshold-only effect** (`tools/reports/habit_predictor_training_report.json`, same v2 model, seeds 1–20 held-out dates):

| v2 model | Split | Balanced acc. | Accuracy | AUC | Brier | Predicted-complete share |
|---|---|---|---|---|---|---|
| threshold 0.5 | validation | 0.5069 | 0.8186 | 0.6909 | 0.1374 | 0.994 |
| threshold 0.79 | validation | 0.6595 | 0.6835 | 0.6909 | 0.1374 | 0.639 |
| threshold 0.5 | test | 0.5038 | 0.8165 | 0.6694 | 0.1409 | 0.995 |
| threshold 0.79 | test | 0.6404 | 0.6707 | 0.6694 | 0.1409 | 0.637 |
| MovingAverage at 0.5 | test | 0.5455 | 0.7917 | 0.6487 | 0.1573 | 0.916 |

**Interpretation.**
- AUC and Brier depend only on the probabilities, not on the cut, so the threshold cannot change them. Their gain (AUC 0.6530 → 0.6793, Brier 0.1405 → 0.1371) comes from the retrain and the weekday feature.
- Balanced accuracy depends only on the cut. About 82% of labels are "complete", so a probability-calibrated model (one trained with log loss) gives almost every sample p > 0.5. At 0.5 it predicts "complete" for 99.5% of samples, so specificity is ≈ 0 and balanced accuracy is ≈ 0.5, even though the model ranks samples better than MovingAverage. Moving the cut to 0.79, near the base rate, makes the model say "miss" for the lowest-ranked 36% of samples. That turns its ranking ability into true negatives: balanced accuracy rises from 0.504 to 0.640 on the test dates with the same weights.
- Raw accuracy drops (0.82 → 0.68) because the model now gives up majority-class hits to catch misses. That is the intended trade-off for an imbalanced target; raw accuracy rewards the trivial "always complete" rule (HistoricalRate 0.822).
- No leakage: the threshold was chosen on seeds 1–20 validation dates; seeds 101–110 are separate timelines used only for evaluation.

Export + train + eval on device:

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

Room **resets destructively** when the DB schema version bumps (currently v2). Re-run the instrumented tests to re-seed and regenerate rows; each test seeds its own synthetic data.

Each run copies a timestamped CSV to the phone at `Downloads/HabitSense/experiment_runs_<yyyyMMdd_HHmmss>.csv`. The debug app stays installed after `connectedDebugAndroidTest`, so both that copy and the app-private one remain. Pull the private copy only if you need that exact path:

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

## JVM unit tests (`app/src/test`)

| Test | Covers |
|------|--------|
| `DayTypeSummarizerTest` | Raw per-cluster means (mood over logged days, completion over active-habit days, spend over all days), `DayTrait` at ≥ 0.5 population SD from the window mean, no trait when SD is 0 or the mean is missing, profiles sorted by day count |
| `InsightsLabelsTest` | Fixed heuristic names, trait-based K-Means names, duplicate handling (next trait, then a number), `dayTypeDescription` wording, `calendarWeeks` Monday padding and empty input |

Run with `./gradlew :app:testDebugUnitTest`.

## What androidTest proves today

| Level | Meaning |
|-------|--------|
| **Smoke** | Strategies run; TFLite loads; experiment row inserted. |
| **Correctness** | Dataset labels match Room; moving average matches hand calculation; heuristic rules match days that satisfy them; on a short seeded dataset, moving-average accuracy is above 0.55 and TFLite is not constant (predicted-complete share < 1, balanced accuracy > 0.5); TFLite falls back until 7 days of history; a habit created later stays inactive on earlier dates even if a log exists. Quality claims still come from `PredictionEvaluationInstrumentedTest`. |
| **Data-layer safety** (`DataLayerSafetyInstrumentedTest`) | `HabitDao.update` keeps logs; `insert` with an existing id fails and keeps logs; `deleteById` cascades only that habit's logs; same-day habit/mood inserts replace in one row; `StrategyFactory` caches one TFLite predictor, a closed predictor fails fast, and a new one is created after `close()`. |
| **Repository writes** (`DailyDataRepositoryWriteInstrumentedTest`) | `addHabit` trims and rejects blank names / invalid dates; `setHabitCompletion` keeps one row per habit-day and rejects unknown habits and dates before creation; `setMood` rejects 0 and 6 and replaces same-day; `addExpense` rejects 0, negative, NaN and allows many per day; `deleteExpense` returns true then false; `observe*` throws on `start > end` before collection; `observeDailyDataRange` equals `buildDailyDataRange` for the same range; `getEarliestDateString` is `null` on an empty DB and the minimum across earliest habit creation, mood, and expense dates otherwise. |
| **Insights pipeline** (`InsightsPipelineInstrumentedTest`) | Baseline `run` returns predictions, clusters, correlations, and day types (counts sum to the window length, sorted largest first) without writing `experiment_runs`; `runAndLog` inserts three rows with `runLabel = insights-manual` and per-task `featureSchemaVersion` (complex prediction/clustering use schema versions, correlation always `0`); invalid `InsightsInput` (target not after history) throws. |
| **`DebugDayScreenInstrumentedTest`** | Drives the debug screen against an in-memory database and covers day arrows, creation date, per-day completion, mood, expense entry and delete, rejected input, draft clearing, and the Today entry button. It does not open `DatabaseProvider` or launch `MainActivity`. |

androidTest is a **safety net** for pipeline semantics. Numerical baseline-vs-complex tables: habit prediction (`PredictionEvaluationInstrumentedTest`, Logcat `HabitSenseEval`) and clustering/correlation planted-effect recovery (`ClusteringCorrelationEvaluationInstrumentedTest`, Logcat `HabitSenseEval4`).

## ViewModels (one per tab)

`TodayViewModel`, `DomainsViewModel`, and `InsightsViewModel` are the three tabs. Debuggable builds also have `DebugDayViewModel` for the `debug_day` route, which is not a bottom-bar destination. There is no app-wide ViewModel. Shared rows come from Room: a log written on Today or on the debug day screen appears on the other tabs because their queries see the new row.

The composable reads one `var state by mutableStateOf(...) private set`. It never collects a Flow and never calls a DAO. User actions are a `sealed class` handled by one `onEvent`; the ViewModel updates state with `copy` and sets loading and errors itself.

**Flow versus a one-shot query**

| Call | Behavior | Use it for |
|------|----------|------------|
| DAO `suspend` (`getAll`, `getBetweenDates`) and `DailyDataRepository.buildDailyDataRange`, `getHabits`, `getEarliestDateString` | One result, then done | Insights snapshot |
| DAO `observe*` (`observeAll`, `observeBetweenDates`) and `DailyDataRepository.observeDailyDataRange` | Current rows, then a new list every time that table changes. Room queries off the main thread; collect from `viewModelScope` | Today (per-table `observe*`); Domains (`observeDailyDataRange`) |

`DailyDataRepository` exposes:

- `observeHabits()` and `observeHabitLogs`, `observeMoodLogs`, `observeExpenses` (each takes `startDate, endDate`) — wrap the DAO `observe*` queries; the ViewModel depends on the repository.
- `observeDailyDataRange(startDate, endDate)` — one `DailyData` per calendar day, built with the same `buildDailyDataFromRaw` logic as `buildDailyDataRange`; re-emitted when any of the four tables changes.
- `getHabits()`, `getEarliestDateString()`, `buildDailyDataRange`, `getHabitIds()` — one-shot suspend APIs for Insights snapshots. `getEarliestDateString()` is the minimum of the earliest habit `createdAtDateString`, `MoodLogDao.getEarliestDate()`, and `ExpenseLogDao.getEarliestDate()` (`SELECT MIN(dateString)`, no schema change), or `null` on an empty database. Habit logs are not checked because `setHabitCompletion` rejects logs before a habit's creation date.
- Writes validate on the way in (mood 1..5, amount > 0, valid `dateString`, no habit log before `createdAtDateString`) and throw `IllegalArgumentException` on bad input.

**Today tab** combines the four repository `observe*` Flows in the ViewModel for `(today, today)`, mapping to a content snapshot, then `.collect { state = state.copy(<content fields>, isLoading = false) }` inside `init` (or after a date switch). Content fields are replaced on each emission; draft text and field errors are kept via `copy`, so typing isn't erased when Room emits. After a `suspend` insert, Room emits the new list. The event handler does not also edit the saved list. Text the user is still typing is not a database change: `onEvent` updates drafts with `state = state.copy(...)` until they save.

**Today tab (detail)** shows only habits with `createdAtDateString <= today`; a habit with no log shows as unchecked (missed). Writes go through validated repository functions; `IllegalArgumentException` becomes `habitNameError`, `expenseAmountError`, or `errorMessage`. The expense amount draft accepts `,` or `.` as the decimal separator. Each write uses the `dateString` captured when its event arrives. `TodayScreen` sends `ScreenResumed` from `LifecycleResumeEffect`; if `DateStringUtils.format(LocalDate.now())` changed, the ViewModel clears the content fields, shows loading, and restarts collection for the new day, keeping drafts. So reopening the app after midnight logs to the new day. Known limit: the check runs only on resume, so if the screen stays in the foreground across midnight, writes still go to the previous day until the next resume (returning to the Today tab or to the app both trigger it, because the lifecycle owner is the tab's back stack entry).

**Debug day screen** (`debug_day` route): shown only in debuggable builds via a Today `Debug day` button; it is not a `TopLevelDestination`. `DebugDayViewModel` observes one selected day at a time (`observe*` for `(dateString, dateString)`), including days before or after today. Day arrows use `DateStringUtils.plusDays` with no clamp. `addHabit` passes the creation-date draft captured when Add is pressed; that draft starts as the selected day and is reset to the selected day when the day changes. A day change during an in-flight add does not change the creation date already passed to `addHabit`. Changing day clears drafts and restarts collection; there is no resume snap to today. Habit and expense saves use the same `isSaving` guard as Today. All writes go through `DailyDataRepository`. `SyntheticDataGenerator` remains test-only. `DebugDayScreenInstrumentedTest` drives this screen against an in-memory database.

**Domains tab** collects `observeDailyDataRange(start, yesterday)` in `DomainsViewModel`. The repository runs `combine` over the four DAO flows and reuses `buildDailyDataFromRaw`, so active-habit and no-log-means-missed rules stay in one place and the ViewModel only maps `DailyData` to chart points. Range chips (shared `ui/common/ChoiceChipRow`, also used for the Insights mode chips): 7 / 30 / 90 days, default 30. The window ends yesterday, so a partially logged today does not lower the completion line and future rows written from the debug day screen are excluded; `ScreenResumed` moves the window after midnight. Selecting a range or a date change cancels the previous collection and starts a new one.

| Chart | Value per day | Days without a value |
|-------|---------------|----------------------|
| Habit completion (line, y 0..100) | `activeHabitCompletionRate() * 100` | Days with no active habit get no point (not 0) |
| Mood (line, y 1..5) | `mood` | Days without a mood log get no point |
| Daily spend (columns, y from 0) | `expenseTotal` | Plotted as 0, the same convention as `DailyData` and the high-spend threshold |

Missing points are not drawn, but the line connects the neighbouring points across them. A card shows its own empty message when it has no points (the spend card when the window has no expenses at all); the whole tab shows "No history yet" only when all three are empty. Charts use **Vico 1.16.0** (`compose`, `compose-m3`; the 1.x `Chart(chart, model)` API) through shared `ui/common/TrendChart`: the x range is fixed to the whole window, `getXStep = 1f` keeps one slot per day even when points are sparse, and scroll and zoom are off so 90 days fit the card. Do not move to Vico 3.x without upgrading Kotlin and Compose (it is Compose Multiplatform and needs Kotlin 2.4 / Compose 1.12). Past dates for testing are entered on the debug day screen.

Habit and expense saves share one `isSaving` flag, set before the coroutine starts, so a double tap does not insert twice. Habit toggles, mood, and expense deletes are not gated: each is a REPLACE on its own row or an idempotent delete. Only `IllegalArgumentException` is caught; a Room/SQLite failure is not swallowed.

Collection starts when the ViewModel is created and stops when it is cleared. Bottom navigation must keep each tab's back stack entry (`saveState` / `restoreState`), so switching tabs does not cancel that collection or drop the screen state.

**Insights tab** does not collect a Flow. It takes one snapshot when the ViewModel is created, when the user changes Baseline/Complex or the range chips (shared `ChoiceChipRow`: 30 / 90 / 180 / All, default 90), on **Refresh**, and on `ScreenResumed` only if yesterday's date changed. A plain tab visit does not re-run the strategies, so data written later (for example past days from the debug day screen) appears after Refresh. Every window ends yesterday and predictions target today. Range **All** starts at `getEarliestDateString()`; if that is null or after yesterday, the tab shows "Not enough data".

The snapshot (`getHabits`, `buildDailyDataRange(start, yesterday)`, then `InsightsPipeline.run`) runs inside `withContext(Dispatchers.Default)`. A new snapshot cancels the previous job, and its result is dropped when `withContext` returns. If no day in the window has an active habit, a mood log, or an expense, the strategies are not run and the tab shows "Not enough data". A habit that exists but was never logged counts as activity, with all its days missed (no log = missed). Starting a new snapshot clears the previous error. If a snapshot throws, the tab also clears the previous results and the saved input before showing the error, so it never shows one mode's results under the other mode's chip, and **Log thesis run** cannot log that failed input. Cancellation is rethrown; any other exception becomes `errorMessage`. This is broader than Today's `IllegalArgumentException`-only catch because a TFLite/native failure must not crash the tab.

| Card | Source | Display rule |
|------|--------|--------------|
| Today's outlook | `HabitPredictionInsight` for `targetDateString = today`, history strictly before it | Habits with `createdAtDateString <= today` only, sorted by `probabilityComplete` (least likely first). Each row shows only the strategy's own `predictedComplete` as a "Likely"/"Unlikely" badge, never re-thresholded. The probability is not displayed in any build: MovingAverage cuts at 0.5 and TFLite at 0.79, so a percentage next to the verdict reads as a contradiction (e.g. 73% "Unlikely"). TFLite probabilities also sit high on sparse real usage, because the training data has an ~82% completion base rate. A non-empty `fallbackHabitIds` shows "Some habits use your recent average until there are 7 days of history" (with 30+ day windows this usually means the model failed to load; with **All** it can be a short history) |
| Your day types | `InsightsResult.dayTypes` (`DayTypeSummarizer`) and `DayClusterInsight.assignments` | One profile per cluster, largest first: name, share, a stacked share bar, a one-line description, and raw means (mood over logged days, completion over days with an active habit, spend over all days). Heuristic labels map to fixed names (`BalancedDay` → "Balanced days" and so on). K-Means `Cluster0..3` are named from `DayTrait`s: a trait is set when the cluster mean is at least 0.5 population SD from the run mean of that feature (e.g. high mood + high completion → "Great days"); duplicate names get the next trait, then a number. A calendar grid (weeks as columns, Monday..Sunday rows) colors each day by type; tapping a day (`SelectCalendarDay`) shows its date and type, and tapping it again clears it. `dayTypes` is computed after the measured blocks in `runAndLog`, so `experiment_runs` still measures only the strategies |
| Patterns | `CorrelationInsight` | Baseline: top 5 Spearman pairs by abs(ρ), as a plain sentence (strength, direction, and "It may be chance." when p ≥ 0.05 or p is null; "No clear link" when Negligible). Complex: top 5 Apriori rules (already sorted by lift), as "A → B" with confidence as a percent and lift as "×N more often than usual". Each item has a strength bar (|ρ| or confidence; tertiary colour for negative ρ). Variable and item ids become readable names via `ui/insights/InsightsLabels.kt`; a deleted habit shows as `Habit #<id>` |

Debuggable builds (`InsightsScreen(showDebugDetails = ...)`) also show the strategy name and version on each card, K-Means `k`/iterations/convergence, each day type's raw cluster label, and raw statistics (ρ, p, n; support, confidence, lift, n). The modes are labelled **Baseline** (`BASELINE`) and **Complex** (`COMPLEX`), each with a one-line explanation under the chips.

`DayTypeSummarizer` (`domain/ai/DayTypeSummarizer.kt`) only describes clusters after the fact. It does not change assignments, it is not part of the strategy output that `runAndLog` measures, and it does not touch `experiment_runs`. Window statistics use only the days that have an assignment. Naming and wording (`dayTypeNames`, `dayTypeDescription`, `calendarWeeks`) live in `ui/insights/InsightsLabels.kt`. The share bar, calendar grid, and `StrengthBar` are stateless composables in `ui/insights/DayTypeCharts.kt`, which share one 4-colour palette indexed by the type's position (largest first), so bar and calendar colours match.

The ViewModel only formats these outputs; scoring, thresholds, and feature building stay in the strategies.

**Thesis logging from the app.** `InsightsPipeline.run` is synchronous and writes nothing. `InsightsPipeline.runAndLog(input, runLabel)` calls `StrategyExecutor.executeAndLog` three times (predict, cluster, correlate) and returns the three `runId`s. Every context gets the strategy's own name and version, `mode`, the input date range, `inputDayCount`, and `habitCount`; prediction also gets `parameters = {targetDate}`. No `qualityOf` is passed, because there is no ground truth on device. `featureSchemaVersion` follows the evaluation tests:

| Task | Baseline | Complex |
|------|----------|---------|
| `HABIT_PREDICTION` | `0` (MovingAverage) | `HabitPredictionFeatureSchema.VERSION` (TFLite; a fallback still logs this version, and `outputSummaryJson.fallbackUsed` records it) |
| `DAY_CLUSTERING` | `0` (HeuristicRules) | `ClusteringFeatureSchema.VERSION` (K-Means) |
| `CORRELATION` | `0` (Spearman) | `0` (Apriori) |

Only debuggable builds show **Log thesis run** (same `FLAG_DEBUGGABLE` gate as the debug day button, passed as `InsightsScreen(showDebugDetails = ...)`). It is the only app path that writes `experiment_runs`.
- It re-runs the strategies on the exact `InsightsInput` behind the displayed results; it does not re-read Room. It is ignored while a snapshot is loading or a log is in progress (`isLogging`).
- It writes 3 rows with `runLabel = insights-manual` and shows their ids.
- These rows go to the on-device `habitsense.db`, not to an in-memory test database. The app has no CSV export for them; `ExperimentRunCsvExporter` is only called from androidTest. Filter by `runLabel` to keep them apart from evaluation runs.

## Typical real-user flow (what UI will mirror)

1. User logs habits/mood/expenses (Today tab → Room).
2. Insights loads `getHabits()`, `buildDailyDataRange(start, yesterday)`, and runs all three strategies for the selected mode.
3. User switches Baseline vs Complex or the date range to compare methods on the same snapshot.
4. Optional (debug): **Log thesis run** writes three `experiment_runs` rows via `InsightsPipeline.runAndLog`.

Synthetic data is generated only by instrumented tests (`SyntheticDataGenerator`); the app itself has no seed path. Past dates are written from the debug day screen with the same repository calls.
