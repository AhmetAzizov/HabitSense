# HabitSense — how data and AI fit together

> **How to use this doc.** This is a working engineering note, kept in sync with the code, not a citable source.
> - **Numbers:** every result table was checked against its source file on 2026-12-09 (the Daylio tables on 2026-12-11, the device-data tables on 2026-12-14): the device tables against the CSVs in `docs/results/` with `tools/verify_results.py`, and the threshold tables against the JSON reports in `tools/reports/`. In the thesis, cite the source file, not this doc. If a number here disagrees with its file, the file wins.
> - **Inferences:** sentences marked "likely", "apparently" or "an inference" are hypotheses. Keep them labelled as hypotheses in the thesis.
> - **Statistical background:** claims such as Brier being minimized by the base rate for i.i.d. outcomes, the Fisher z correction, or AUC being threshold-free are standard results stated without sources. Cite literature for them, not this doc.
> - **Design rationale:** sections like "Why the app keeps MovingAverage at 0.5" record the author's decisions. They are arguments to defend, not findings.
> - **Code behaviour:** descriptions of the code can lag behind it. Check the code when a claim depends on it.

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
| Training report | `tools/reports/habit_predictor_training_report.json` (written by `train_habit_predictor.py`, which also overwrites the two asset files above; rerunning it can change the weights and invalidate the device tables) |
| Tuned MovingAverage report | `tools/reports/moving_average_threshold_report.json` (written by `tools/evaluate_moving_average_threshold.py`; evaluation only, never trains or touches the assets) |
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

`PredictionEvaluationInstrumentedTest` (`multiSeedPredictionTable_logsReferenceAndGatesTflite`) loops over the planted-effect scenarios in `data/synthetic/PredictionAblationScenarios.kt` (`full`, `no-weekday`, `no-streak`, `no-mood-completion`, `independent`). For each one it seeds Room with synthetic data (seeds 101–110), evaluates HistoricalRate / MovingAverage / TFLite from `2026-01-08`, and logs per-seed rows plus a summary. A closing `ablation` block compares the scenarios (see [Planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09)). `full` is the default ENRICHED config, the same data as the main results. `assertTfliteQualityGates` checks `full` only; no predictor can beat chance on `independent`. `assertBaseRatesMatched` fails if any scenario's mean base rate on seeds 101–110 is more than 0.02 from `full`'s, so stale calibration constants cannot produce a silently mismatched table.

### Ablation: decision threshold and schema v2 retrain (commit `3721eccb`)

**What changed in `3721eccb`.** `TfliteHabitPredictor` used `predictedComplete = probability >= 0.5f`. It now uses `probability >= decisionThreshold`, read from `habit_predictor_metadata.json` (0.79). The training script picks that threshold by maximizing balanced accuracy on the validation dates (grid 0.05..0.95, step 0.01, ties go to the value closest to 0.5). The same commit also retrained the model: schema v2 adds a target-weekday one-hot (42 → 49 inputs), requires 7 days of history in training/eval/app, trains on seeds 1–20 with a 60/20/20 date split, and replaces the 0.55 accuracy gate with quality gates. The on-device before/after tables therefore mix the threshold change with several model and training-data changes (see Interpretation); the threshold-only effect is isolated by the training-report table below.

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

**Threshold-only effect** (`tools/reports/habit_predictor_training_report.json`, same v2 model, seeds 1–20 held-out dates; the tuned MovingAverage rows come from `tools/reports/moving_average_threshold_report.json`, see below):

| v2 model | Split | Balanced acc. | Accuracy | AUC | Brier | Predicted-complete share |
|---|---|---|---|---|---|---|
| threshold 0.5 | validation | 0.5069 | 0.8186 | 0.6909 | 0.1374 | 0.994 |
| threshold 0.79 | validation | 0.6595 | 0.6835 | 0.6909 | 0.1374 | 0.639 |
| threshold 0.5 | test | 0.5038 | 0.8165 | 0.6694 | 0.1409 | 0.995 |
| threshold 0.79 | test | 0.6404 | 0.6707 | 0.6694 | 0.1409 | 0.637 |
| MovingAverage at 0.5 | validation | 0.5451 | 0.7905 | 0.6501 | 0.1574 | 0.914 |
| MovingAverage at 0.5 | test | 0.5455 | 0.7917 | 0.6487 | 0.1573 | 0.916 |
| MovingAverage at tuned 0.86 | validation | 0.6161 | 0.5104 | 0.6501 | 0.1574 | 0.408 |
| MovingAverage at tuned 0.86 | test | 0.6148 | 0.5056 | 0.6487 | 0.1573 | 0.401 |

**Interpretation.**
- AUC and Brier depend only on the probabilities, not on the cut, so the threshold cannot change them. Their gain (AUC 0.6530 → 0.6793, Brier 0.1405 → 0.1371) comes from replacing the model, but it cannot be attributed to the new inputs alone. The v1 model (committed 2026-10-16) was trained on a single exported timeline, before the generator fix of 2026-11-09 (`dbd9e9f`; until then ENRICHED mood never reached 4–5). The v2 model was trained on 20 timelines (seeds 1–20) from the fixed generator, with schema v2 inputs and changed training settings (7-day minimum history, date split, early stopping). No run separates these changes. The [planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09) show that the weekday signal accounts for only about 0.01 of the v2 model's AUC, so the target-weekday one-hot is unlikely to be the main source of the gain.
- Balanced accuracy depends only on the cut. About 82% of labels are "complete", so a probability-calibrated model (one trained with log loss) gives almost every sample p > 0.5. At 0.5 it predicts "complete" for 99.5% of samples, so specificity is ≈ 0 and balanced accuracy is ≈ 0.5, even though the model ranks samples better than MovingAverage. Moving the cut to 0.79, near the base rate, makes the model say "miss" for the lowest-ranked 36% of samples. That turns its ranking ability into true negatives: balanced accuracy rises from 0.504 to 0.640 on the test dates with the same weights.
- Raw accuracy drops (0.82 → 0.68) because the model now gives up majority-class hits to catch misses. That is the intended trade-off for an imbalanced target; raw accuracy rewards the trivial "always complete" rule (HistoricalRate 0.822).
- No leakage: the threshold was chosen on seeds 1–20 validation dates; seeds 101–110 are separate timelines used only for evaluation.
- **Fair-baseline check: MovingAverage with its own tuned threshold.** `tools/evaluate_moving_average_threshold.py` (evaluation only; it never trains or writes the model, its metadata, or the training report) uses the same split as the training script and the same `choose_threshold` on the validation dates. The split is identical: its MovingAverage at 0.5 rows reproduce the training report exactly. The tuned cut is 0.86, so MovingAverage predicts "complete" only when the habit was done on every active day of the last 7 (6/7 ≈ 0.857 falls below it). On the test dates its balanced accuracy rises from 0.5455 to 0.6148, still below TFLite at 0.79 (0.6404). Tuning the threshold closes most of the balanced-accuracy gap (0.095 → 0.026), but not all of it. At similar balanced accuracy TFLite keeps far more raw accuracy (0.671 vs 0.506), because MovingAverage, with only 8 possible values, says "miss" for 60% of samples to reach that balance. AUC and Brier do not depend on the threshold and are unchanged (TFLite 0.6694 / 0.1409 vs MovingAverage 0.6487 / 0.1573), so they remain the primary comparison. The on-device tables (seeds 101–110) keep MovingAverage at 0.5 as deployed.
  Rerun: `python3 tools/evaluate_moving_average_threshold.py --csv ~/Downloads/habit_prediction_train.csv`
- **Why the tuned cut is 0.86 and not 0.79.** Each predictor gets its own threshold from the same procedure (`choose_threshold` on validation dates), because a threshold only has meaning on that predictor's own output scale. TFLite outputs continuous probabilities. MovingAverage can only output the share of active days done in the last 7 (… 5/7 ≈ 0.71, 6/7 ≈ 0.857, 7/7 = 1), so every cut between two of those values gives the same predictions. Any cut in 0.72–0.857 (0.79 included) means "complete if done on at least 6 of 7 days", and any cut above 0.857 means "complete only if done on every active day". Validation preferred the second rule, and 0.86 is the first grid value that gives it. Applying 0.79 to MovingAverage would borrow TFLite's tuning, not tune MovingAverage.
- **Why the app keeps MovingAverage at 0.5 despite the better tuned score.**
  1. *It is the baseline.* Its role is the naive reference: "done on most recent days, so likely tomorrow". Choosing a decision threshold on validation data is part of the complex pipeline, which trains a probabilistic model on imbalanced data. At 0.5 a calibrated model trained on an ~82% base rate says "complete" for almost every sample (balanced accuracy 0.504), so TFLite needs a tuned cut. MovingAverage has no training step, and 0.5 is its natural majority rule.
  2. *0.86 is fitted to the synthetic base rate.* It pays off when ~82% of habit-days are completions. A real user with a lower completion rate rarely has a perfect week, so at 0.86 MovingAverage would predict "Unlikely" on nearly every day. 0.5 means the same thing for any user. TFLite's 0.79 has the same dependence on the base rate (see the real-data caveat in the INDEPENDENT control below); on real data both cuts would need per-user tuning.
  3. *It trades accuracy for balance.* At 0.86 a user who did a habit 6 of the last 7 days is told "Unlikely", and raw accuracy falls to 0.51. A higher balanced accuracy alone does not make it the better rule for the app.
  4. *Changing it would change every device table.* Before/After and all five ablation scenarios use MovingAverage at 0.5, so switching would need a new device run and would tie the baseline to synthetic data, for a gain on one metric.
- **How to report it.** Primary comparison: AUC and Brier (threshold-free). Balanced accuracy is shown "as deployed" (MovingAverage 0.5, TFLite 0.79), with the tuned-MovingAverage row as a fairness check: TFLite still leads (0.640 vs 0.615 on test dates), by much less than at 0.5.

### Control: INDEPENDENT generator profile, unmatched base rate (2026-12-08)

This is the earlier, single-profile control, run by editing the test by hand before the scenario loop existed. Its base rate was not matched (0.651 vs 0.823). The base-rate-matched `independent` scenario in [Planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09) supersedes it as the control. This run is kept because it shows how the fixed 0.79 threshold miscalibrates when the base rate shifts.

**Why.** TFLite is trained on seeds 1–20 of the same ENRICHED generator it is evaluated on (seeds 101–110), so its lead over the baselines could reflect the generator rather than learnable behaviour. This control re-runs the same evaluation with `SyntheticDataProfile.INDEPENDENT` (legacy i.i.d. completion: no mood persistence, mood-linked completion, streak bonus, or weekday offsets). Everything else is unchanged: seeds 101–110, the 2026 calendar, eval from `2026-01-08`, the same v2 model (trained on ENRICHED) and threshold 0.79, and MovingAverage at 0.5. If TFLite's lead comes from learned structure, it should disappear here.

**Result** (`experiment_runs_independent_20261208_220942.csv`), mean ± SD over seeds 101–110, 1369 habit-day samples per seed, no fallback days:

| Seeds 101–110 | Balanced acc. | AUC | Brier |
|---|---|---|---|
| HistoricalRate | 0.5007 ± 0.0029 | 0.4843 ± 0.0112 | 0.2312 ± 0.0032 |
| MovingAverage | 0.4993 ± 0.0077 | 0.4974 ± 0.0092 | 0.2603 ± 0.0051 |
| TFLite | 0.4953 ± 0.0131 | 0.4940 ± 0.0113 | 0.2482 ± 0.0043 |
| TFLite better than MovingAverage (seeds) | 4 of 10 | 4 of 10 | 10 of 10 |

Same runs, other metrics: base rate 0.651; raw accuracy HistoricalRate 0.648, MovingAverage 0.592, TFLite 0.457; predicted-complete share 0.988 / 0.805 / 0.371.

**ENRICHED vs INDEPENDENT** (means, seeds 101–110):

| Predictor | AUC ENRICHED | AUC INDEPENDENT | Balanced acc. ENRICHED | Balanced acc. INDEPENDENT |
|---|---|---|---|---|
| HistoricalRate | 0.5418 | 0.4843 | 0.5024 | 0.5007 |
| MovingAverage | 0.6488 | 0.4974 | 0.5359 | 0.4993 |
| TFLite | 0.6793 | 0.4940 | 0.6496 | 0.4953 |

**Interpretation.**
- All three predictors drop to chance (AUC and balanced accuracy ≈ 0.50), and TFLite beats MovingAverage on 4 of 10 seeds, which is no better than a coin flip. With independent completions there is nothing to predict, and no method finds a signal that is not there. TFLite's ENRICHED advantage therefore comes from structure in the data, not from an artefact of the pipeline or the evaluator. The [planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09) below show that this structure is mostly the streak effect, not the mood link or weekday offsets.
- Brier follows theory for i.i.d. outcomes: the best forecast is the long-run rate, so HistoricalRate wins (0.2312) and the noisy 7-day MovingAverage is worst (0.2603). TFLite sits between them and beats MovingAverage on all 10 seeds, apparently because its output is smoother than a 7-day average; this is not evidence of a learned signal.
- **Caveat: two things change at once.** INDEPENDENT also lowers the base rate (0.651 vs 0.823). The 0.79 threshold was tuned for an ~82% base rate, so TFLite predicts "complete" for only 37% of samples and its raw accuracy falls to 0.457. AUC does not depend on the base rate, so the AUC drop (0.6793 → 0.4940) is the clean evidence that the advantage needs structure. Balanced accuracy at the fixed threshold mixes in the base-rate shift.
- Consequence for real-user data: if a user's completion rate differs from ~82%, TFLite's yes/no verdicts at 0.79 will be biased. Report AUC and Brier as the primary real-data metrics and treat balanced accuracy at the fixed threshold as secondary.
- Latency rows from this run (TFLite median ≈ 0.16 ms vs ≈ 0.31 ms on ENRICHED) differ by device noise; take latency figures from one profile only.

### Planted-effect ablations, base-rate matched (2026-12-09)

**Why.** The INDEPENDENT control shows that TFLite's lead needs structure in the data. It does not show *which* structure, and it also moved the base rate. Each scenario here switches off one planted effect of the ENRICHED generator (or all of them) and keeps the base rate of `full`, so AUC, Brier, and the threshold metrics are comparable across scenarios. Every scenario evaluates the deployed v2 model at threshold 0.79 (the model trained on `full` data), MovingAverage at 0.5, and HistoricalRate. The v1 model appears only in the threshold ablation above.

| Scenario | Switched off | Config |
|---|---|---|
| `full` | nothing (default ENRICHED) | defaults (`habitCompletionProbability` 0.65) |
| `no-weekday` | weekday offsets | `weekdayEffectScale = 0`, p 0.65 |
| `no-streak` | streak bonus | `streakBonusPerDay = 0`, p 0.8132 |
| `no-mood-completion` | mood-linked completion | `moodLinkedCompletionStrength = 0`, p 0.6446 |
| `independent` | everything (i.i.d., `SyntheticDataProfile.INDEPENDENT`) | p 0.8170 |

**Base-rate matching.** `habitCompletionProbability` per scenario was found by bisection so that the mean base rate (completed / active habit-days from `2026-01-08`) on **seeds 1–20** equals `full`'s 0.8170. Those are the training seeds, never the evaluation seeds 101–110. `PredictionBaseRateCalibrationTest` (JVM) checks every constant to ±0.005 and prints a recalibrated value if a generator change breaks it. `no-weekday` needs no change (the offsets roughly cancel out). Removing the mood link *raises* the rate above `full`'s at the default p because the sigmoid is concave above 0.5, so its p goes down. `weekdayEffectScale` (default 1) only scales offsets after they are drawn, so `full` reproduces the earlier ENRICHED data exactly.

**Results** (`experiment_runs_scenarios_20261209_210106.csv`, Logcat lines `ablation scenario=…`), means over seeds 101–110, eval from `2026-01-08`, no fallback days. `full` reproduces the "After" table exactly.

| Scenario | Base rate | AUC HR / MA / TFLite | Brier HR / MA / TFLite | Balanced acc. HR / MA / TFLite | ΔAUC TFLite−MA | TFLite > MA seeds (balAcc / AUC / Brier) |
|---|---|---|---|---|---|---|
| `full` | 0.823 | 0.5418 / 0.6488 / 0.6793 | 0.1471 / 0.1541 / 0.1371 | 0.5024 / 0.5359 / 0.6496 | +0.0304 | 10 / 10 / 10 |
| `no-weekday` | 0.816 | 0.5312 / 0.6434 / 0.6694 | 0.1516 / 0.1595 / 0.1419 | 0.5028 / 0.5356 / 0.6459 | +0.0260 | 10 / 10 / 10 |
| `no-mood-completion` | 0.819 | 0.5440 / 0.6451 / 0.6725 | 0.1493 / 0.1571 / 0.1399 | 0.5026 / 0.5345 / 0.6456 | +0.0274 | 10 / 10 / 10 |
| `no-streak` | 0.817 | 0.4999 / 0.5090 / 0.5182 | 0.1516 / 0.1704 / 0.1592 | 0.5002 / 0.5020 / 0.5090 | +0.0093 | 7 / 7 / 10 |
| `independent` | 0.822 | 0.4775 / 0.4949 / 0.4904 | 0.1491 / 0.1679 / 0.1590 | 0.5003 / 0.5001 / 0.4973 | −0.0045 | 4 / 5 / 10 |

Same runs, TFLite predicted-complete share: 0.637 / 0.629 / 0.629 / 0.584 / 0.595 (table order); raw accuracy 0.677 / 0.671 / 0.670 / 0.560 / 0.560.

**Interpretation.**
- **The streak effect carries almost all the predictable signal.** Without it, every predictor is close to chance (AUC 0.50–0.52), even though weekday offsets and the mood link are still present. Removing weekday offsets or the mood link costs TFLite only about 0.01 AUC each.
- **TFLite's lead over MovingAverage comes from the streak, not from the weekday one-hot.** The lead barely changes without weekdays (+0.030 → +0.026) or without the mood link (+0.027), and it shrinks to +0.009 (7 of 10 seeds) without the streak. A likely reason: the streak bonus depends on the *order* of recent days (the length of the current run), which TFLite sees in its 7-day sequence and a 7-day average discards. This is an inference from the ablation pattern, not a direct test.
- **`independent` confirms the earlier control with the base rate held fixed.** AUC and balanced accuracy are at chance for all three predictors, and TFLite beats MovingAverage on 4–5 of 10 seeds. With the base rate matched, TFLite's predicted-complete share is 0.595 instead of 0.371 in the unmatched run, so the earlier extreme verdict bias came from the base-rate shift.
- **Brier is not evidence of learned signal.** TFLite beats MovingAverage on Brier on 10 of 10 seeds in every scenario, including `independent`, because its output is smoother than a 7-day average. HistoricalRate has the best Brier whenever the streak is gone (`no-streak`, `independent`), as theory predicts for outcomes with no usable history signal.
- **Threshold metrics stay comparable.** Base rates stay within 0.816–0.823 on the evaluation seeds, so balanced accuracy at the fixed 0.79 cut can be compared across scenarios. In `no-streak` and `independent`, TFLite's raw accuracy falls to 0.560 because the model still says "miss" for about 40% of samples when there is nothing to rank.
- Caveat: TFLite was trained on `full` data only. The ablations ask how much of the *deployed* model's lead depends on each effect; they do not say what a model retrained on each scenario could learn.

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
| `latency-seed-*` | 20 timed single-day predictions per predictor (nanoseconds + heap deltas; compare latency across predictors). `full` scenario only |
| `eval-<scenario>-seed-*` | One full walk-forward eval per predictor and scenario with `qualityMetricsJson` from `toQualityMetrics()`; `parametersJson` holds `scenario`, `profile`, `habitCompletionProbability`. Runs before 2026-12-09 used `eval-seed-*` (ENRICHED, or INDEPENDENT for the unmatched control) |

Room **resets destructively** when the DB schema version bumps (currently v2). Re-run the instrumented tests to re-seed and regenerate rows; each test seeds its own synthetic data.

Each run copies one timestamped CSV with all scenarios to the phone at `Downloads/HabitSense/experiment_runs_scenarios_<yyyyMMdd_HHmmss>.csv`. Older files are `experiment_runs_<yyyyMMdd_HHmmss>.csv` (ENRICHED, before 2026-12-08) and `experiment_runs_<enriched|independent>_<yyyyMMdd_HHmmss>.csv` (2026-12-08). The debug app stays installed after `connectedDebugAndroidTest`, so both that copy and the app-private one remain. Pull the private copy only if you need that exact path:

```bash
adb pull /sdcard/Android/data/com.azizov.habitsense/files/experiment_exports/experiment_runs_scenarios.csv ~/Downloads/
```

**Archived result CSVs.** Every CSV named in this doc is copied from the phone into `docs/results/`: the four `experiment_runs_*` files above, `cluster_correlation_runs_20261210_173015.csv`, the Daylio aggregates `daylio_runs_20261211_125534.csv` and `daylio_links_20261211_125534.csv`, and the device-data aggregates `device_runs_20261212_220241.csv` and `device_links_20261212_220241.csv`. The per-sample CSVs stay in the gitignored `docs/results/local/`; see [Real-world evaluation](#real-world-evaluation-daylio-2026-12-11) and [Real-world evaluation (this phone's data)](#real-world-evaluation-this-phones-data). For both real-data runs the script also re-runs the threshold re-tune from the local per-sample CSV and asserts it reproduces the committed `tools/reports/<dataset>_threshold_report.json` and the pooled `<dataset>-eval` metrics (skipped when the local file is missing). `python3 tools/verify_results.py` recomputes every table in this doc from that folder (means ± sample SD, seed wins, base rates, predicted-complete shares, latency medians, detection counts, silhouettes). All numbers in this doc were checked against it on 2026-12-09 (Daylio on 2026-12-11, device data on 2026-12-14). After a new device run, copy its CSV into `docs/results/`, add the file name to the list at the bottom of the script, and compare before updating a table.

`StrategyExecutor` records **runtime and memory** per run; the harness records **prediction quality**. They complement each other.

## Evaluation (clustering and correlation)

`ClusteringCorrelationEvaluationInstrumentedTest` scores baseline and complex clustering and correlation on the same ENRICHED calendar as habit prediction (seeds 101–110, `2026-01-01`..`2026-12-31`).

**Planted effects** (in the synthetic generator):

| Effect | Meaning | Control scenario |
|--------|---------|------------------|
| `MOOD_COMPLETION` | Higher mood raises habit completion | `no-mood-completion` (`moodLinkedCompletionStrength = 0`) |
| `LOW_MOOD_SPEND` | Lower mood raises daily spending | `no-low-mood-spend` (`expenseLowMoodBoost = 0`) |

Weekday offset and streak bonuses exist in the generator but are **not scored**: neither Spearman nor Apriori exposes weekday or previous-day variables.

These scenarios are defined inside this test and are **not base-rate matched**: `no-mood-completion` here only sets `moodLinkedCompletionStrength = 0` and keeps `habitCompletionProbability` at 0.65. The prediction scenario with the same name (`PredictionAblationScenarios.NO_MOOD_COMPLETION`) also sets p to 0.6446, so the two produce different data.

**Detection rules**

- **Spearman** (v2.1, Fisher *z* on |ρ| with variance correction `1.06/(n−3)`, two-sided normal approximation): effect detected when coefficient has the expected sign and `pValue < 0.05`.
- **Apriori** (default thresholds): rule items match the expected pair in either direction (`mood_high`↔`habit_*_done`, `mood_low`↔`habit_*_miss`, or `mood_low`↔`spend_high` / `mood_high`↔`spend_low`).

**Where the Apriori thresholds come from.** The defaults (`AprioriCorrelationAnalyzer`: support 0.15, confidence 0.6, lift 1.1) are conventional round values chosen when the analyzer was written. They are not taken from a specific reference, and they were not tuned on any result:
- support 0.15 and confidence 0.6 are in the first version (`ac9a85f`, 2026-08-23), months before any evaluation existed;
- lift ≥ 1.1 was added in `86c951c` (2026-11-27) to keep only positive associations, three days before the planted-effect evaluation (`2a30baa`, 2026-11-30);
- none of them has changed since, so the synthetic, Daylio and device-data results all use values fixed before those results were seen.

They do shape what Apriori can find. Support 0.15 is what blocks mood rules on Daylio (`mood_low` is on about 8% of days), and lift 1.1 limits MOOD_COMPLETION on synthetic data (see below).

In the `full` scenario, summary lines are **detection rates**. In a control scenario, the switched-off effect’s line is a **false-detection rate** (e.g. `LOW_MOOD_SPEND seeds=0/10` under `no-low-mood-spend`).

**Clustering quality** (Heuristic + K-Means, `full` only): mean silhouette in the shared standardized 4-D space (`ClusteringFeatureBuilder.buildStandardized`), label shares, largest label share; K-Means iterations and convergence from `outputSummaryJson`.

**Latency** (`full` only, added 2026-12-10): per seed, each of the four methods gets 5 untimed warm-up calls and 20 timed `executeAndLog` calls (`runLabel = latency-seed-*`, no `qualityMetricsJson`), the same pattern as prediction, so all six methods have 200 warm samples. Logcat prints `p50Ns` / `p90Ns` per method. The quality rows are unchanged (60 correlation, 20 clustering), and the strategies keep no state between calls (K-Means seeds its own `Random` per call), so the detection and silhouette numbers must reproduce the 2026-11-28 run exactly. They did: all 80 quality rows of the 2026-12-10 run (quality metrics and output summaries) are identical to the 2026-11-28 run, which was then removed from `docs/results/` (it remains in git history). Compare latency only within a task (MovingAverage vs TFLite, HeuristicRules vs K-Means, Spearman vs Apriori): prediction times one single-day forecast, clustering and correlation time a whole 365-day window. The 2026-11-28 CSV had only one cold run per method and seed (the first seed was 2–8× slower); do not use its timings.

**On device (Mac):**

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.ClusteringCorrelationEvaluationInstrumentedTest
adb logcat -d -s HabitSenseEval4
```

Export: timestamped `Downloads/HabitSense/cluster_correlation_runs_<yyyyMMdd_HHmmss>.csv` (plus app-private `experiment_exports/cluster_correlation_runs.csv`). The run behind the tables below is archived as `docs/results/cluster_correlation_runs_20261210_173015.csv` and checked by `tools/verify_results.py`.

**Measured summary (2026-12-10 device run; quality numbers identical to the first run on 2026-11-28)**

| Method | MOOD_COMPLETION (full) | LOW_MOOD_SPEND seeds (full) | MOOD_COMPLETION (no-mood-completion) | LOW_MOOD_SPEND (no-low-mood-spend) | Silhouette mean ± SD | Largest label share |
|--------|------------------------|-----------------------------|--------------------------------------|-----------------------------------|----------------------|---------------------|
| SpearmanRank | 17/40 | 9/10 | 1/40 (control) | 0/10 (control) | — | — |
| AprioriRuleMining | 8/40 | 7/10 | 1/40 (control) | 0/10 (control) | — | — |
| HeuristicRules | — | — | — | — | 0.1076 ± 0.0273 | 0.6014 |
| KMeans | — | — | — | — | 0.2767 ± 0.0133 | 0.3614 (converged 10/10, mean 9.4 iter) |

**Reading the table.**
- **MOOD_COMPLETION is counted per habit: 40 = 4 habits × 10 seeds.** The planted effect is small for each habit. Each habit's logit moves by 0.34–0.56 (`moodLinkedCompletionStrength` 0.45 × a per-habit factor of 0.75–1.25) between mood 3 and mood 5, so 0.17–0.28 per mood point. At the ~82% completion rate that the streak bonus produces, that is about 2.5–4 percentage points per mood point, which works out to a Spearman ρ of only about 0.07–0.12 between mood and one habit. Each habit has about 275–310 days with a mood (habits start 14 days apart, and mood is logged on 85% of days). At that sample size, p < 0.05 needs ρ above about 0.12, so the expected effect lies at or just below the limit of what the test can detect, and detecting it on 17 of 40 habit-seeds is what an effect this size should give. It is a weak effect, not a failing method.
- **Apriori finds fewer (8/40) because its thresholds cut where the effect lives.** `mood_high → habit_done` needs lift ≥ 1.1, meaning completion on high-mood days ≥ 1.1 × the habit's base rate; at a base rate near 0.82 that is ≥ 0.90, which the planted effect reaches only for some habits. The other direction, `mood_low → habit_miss`, fails on support: `mood_low` (mood ≤ 2) is on about a third of days and misses on about a fifth, so the pair covers roughly 0.06–0.08 of days, under the 0.15 minimum. Spearman uses every mood level and has no support floor, which is why it detects more.
- **Silhouette favours K-Means by design.** Silhouette is computed with Euclidean distance in the same standardized 4-D space (`ClusteringFeatureBuilder.buildStandardized`) in which K-Means minimizes within-cluster distance. K-Means is therefore optimizing almost the quantity it is scored on. The heuristic rules assign product labels from thresholds on raw mood, spend and completion, and were never built to make days compact in that space. A higher K-Means silhouette, on synthetic data, Daylio and the device data alike, shows that K-Means produces more compact groups in feature space. It does not show that its groups are more meaningful or more useful than the heuristic's labelled day types, which silhouette does not measure.

**Latency, all six methods** (warm, 200 timed runs each: 20 per seed × seeds 101–110, after 5 warm-up calls; same device). Prediction rows come from `experiment_runs_scenarios_20261209_210106.csv` (`full`), clustering and correlation rows from `cluster_correlation_runs_20261210_173015.csv`. Compare baseline vs complex within a task only; the tasks do different amounts of work per call.

| Task (work per call) | Baseline: median / p90 | Complex: median / p90 |
|---|---|---|
| Habit prediction (one day, 4 habits, 364-day history) | MovingAverage 0.028 / 0.062 ms | TFLite 0.327 / 0.469 ms |
| Day clustering (365 days) | HeuristicRules 0.624 / 1.793 ms | KMeans 3.863 / 6.681 ms |
| Correlation (365 days) | SpearmanRank 11.738 / 14.591 ms | AprioriRuleMining 34.154 / 36.398 ms |

HistoricalRate (evaluation-only reference): 0.231 / 0.460 ms. In every task the complex method is slower (about 12×, 6× and 3× by median), and every method stays well under 50 ms per call on the device, so none of them is a cost problem for an on-device Insights snapshot.

## Real-world evaluation (Daylio, 2026-12-11)

**Why.** Every table above uses synthetic data, and TFLite was trained on that same generator. This external validity check runs the same six methods, unchanged, on one real person's Daylio mood and activity log. It is evaluation only: nothing was retrained, and the model, its metadata, the deployed thresholds and the app are unchanged.

**Data and license.** Kaggle "Daylio Mood Tracker" (Abid Ali Awan), `Daylio_Abid.csv`: one user, 940 entries. The data may not be redistributed, so three files stay local and are gitignored:
- the raw CSV;
- the cleaned asset, `app/src/androidTest/assets/daylio/`;
- the per-sample prediction CSV, `docs/results/local/`.

Only aggregates are committed:
- `docs/results/daylio_runs_20261211_125534.csv` (the `experiment_runs` rows)
- `docs/results/daylio_links_20261211_125534.csv` (correlation statistics)
- `tools/reports/daylio_preprocess_report.json`
- `tools/reports/daylio_threshold_report.json`

**Preprocessing** (`tools/daylio_preprocess.py`, standard library only):
- **Window.** 2019-10-28..2021-04-16, 537 contiguous days. Before this window the log has gaps of 38–94 days. 6 days have more than one entry.
- **Merging a day's entries.** Mood (Awful..Amazing → 1..5) is the mean, rounded half up. An activity counts as done if any entry that day lists it (trimmed, lower-case).
- **Mood distribution.** 1: 21, 2: 22, 3: 95, 4: 260, 5: 139, so 74% of days are Good or Amazing. Mood falls between the halves: mean 4.18 → 3.59, and days with mood 1–2 go from 9 to 34.
- **Habits.** A habit is a Daylio activity, and its `createdAtDateString` is its first appearance in the window. From that day on, every day is written explicitly as done or not done. There are no expenses.

| Habit | Created | Rate from creation | First half → second half |
|---|---|---|---|
| meditation | 2019-10-28 | 0.79 | 0.91 → 0.68 |
| prayer | 2019-11-01 | 0.62 | 0.59 → 0.65 |
| writing | 2019-10-31 | 0.59 | 0.34 → 0.84 |
| reading | 2019-10-28 | 0.42 | 0.25 → 0.58 |
| cleaning | 2019-12-12 | 0.36 | 0.08 → 0.59 |

The halves are 2019-10-28..2020-07-21 (268 days) and 2020-07-22..2021-04-16 (269 days). Excluded activities:
- youtube, streaming, reddit: done on 95–100% of days.
- coding: a step from 0.01 to 0.88 between the halves.
- cooking: first appears 2020-08-27, after the midpoint, then 0.92.
- language learning: 0.89 after its first appearance.
- rare activities.

**Test.** `DaylioEvaluationInstrumentedTest` (Logcat `HabitSenseDaylio`):
- **Loading.** It loads the asset into in-memory Room through the repository (`addHabit`, `setHabitCompletion`, `setMood`).
- **Code paths.** It runs the same paths as the synthetic tests: `HabitPredictionEvaluator`, `ClusteringQuality`, and the two correlation analyzers.
- **Rows and exports.** It writes 11 `experiment_runs` rows: `daylio-eval` ×3, `daylio-cluster` ×2, and `daylio-corr-<full|half1|half2>` ×6. It exports `daylio_runs`, `daylio_links` and `daylio_prediction_samples`.
- **Checks.** There are no quality gates, because there is no ground truth. It asserts structure only:
  - 537 days and the same sample count for every predictor;
  - no fallbacks and silhouettes in range;
  - expense pairs have ρ = 0 and no `spend_*` rule appears.
- **No latency rows.** Latency comes from the synthetic runs.
- **Missing asset.** The test is skipped (`Assume`) when the asset is missing.

**Code change.** `HabitPredictionEvaluator.collectSamples` returns each predictor's samples with `targetDate` and `habitId`. `evaluate` is now `PredictionMetrics.compute` over those samples. Nothing changes for existing results:
- the JVM test `collectSamples_matchesEvaluate_andCarriesDateAndHabit` covers the equivalence;
- `tools/verify_results.py` prints the same output for every synthetic CSV before and after the change.

### Habit prediction on Daylio

The walk-forward runs from 2019-11-04 (the first day with 7 days of history) to 2021-04-16: 530 target days and 2612 habit-day samples (cleaning 492, every other habit 530). The base rate is 0.560 and there are no fallback days. Thresholds are as deployed: HistoricalRate and MovingAverage at 0.5, TFLite at 0.79.

| Predictor | AUC (pooled) | Macro AUC (5 habits) | Brier | Balanced acc. | Accuracy | Predicted-complete share |
|---|---|---|---|---|---|---|
| HistoricalRate | 0.7763 | 0.7435 | 0.2251 | 0.6600 | 0.6443 | 0.388 |
| MovingAverage | **0.8719** | **0.8531** | **0.1439** | **0.7950** | **0.7982** | 0.562 |
| TFLite | 0.7947 | 0.7706 | 0.2423 | 0.7804 | 0.7707 | 0.452 |

Per habit (HR = HistoricalRate, MA = MovingAverage):

| Habit | Base rate | AUC HR / MA / TFLite | Brier MA / TFLite | Balanced acc. MA / TFLite |
|---|---|---|---|---|
| meditation | 0.791 | 0.7164 / 0.8729 / 0.8482 | 0.1117 / 0.1294 | 0.7486 / 0.7960 |
| prayer | 0.623 | 0.5612 / 0.8095 / 0.7213 | 0.1707 / 0.2267 | 0.7255 / 0.7026 |
| writing | 0.594 | 0.8547 / 0.8691 / 0.8068 | 0.1424 / 0.2283 | 0.7965 / 0.7798 |
| reading | 0.419 | 0.8055 / 0.8898 / 0.8129 | 0.1283 / 0.2954 | 0.8241 / 0.8118 |
| cleaning | 0.358 | 0.7797 / 0.8244 / 0.6636 | 0.1680 / 0.3385 | 0.7447 / 0.6924 |

**Thresholds re-tuned on Daylio (evaluation only).** `tools/real_data_report.py` (default `--dataset daylio`; `--dataset device` runs it on the phone export) reads the local samples CSV and picks each predictor's threshold with `habit_metrics.choose_threshold`, the function that chose TFLite's 0.79. It tunes on the first 30% of target dates (2019-11-04..2020-04-10, 159 days) and scores on the remaining 70% (2020-04-11..2021-04-16, 371 days, base rate 0.644). The re-tuned thresholds are not written to the model metadata or the app.

| Predictor | Row (last 70% of dates) | Threshold | AUC | Brier | Balanced acc. | Accuracy | Predicted-complete share |
|---|---|---|---|---|---|---|---|
| HistoricalRate | deployed | 0.50 | 0.6449 | 0.2745 | 0.5823 | 0.5606 | 0.449 |
| HistoricalRate | re-tuned | 0.26 | 0.6449 | 0.2745 | 0.6544 | 0.7003 | 0.704 |
| MovingAverage | deployed | 0.50 | 0.8099 | 0.1708 | 0.7250 | 0.7536 | 0.664 |
| MovingAverage | re-tuned | 0.40 | 0.8099 | 0.1708 | 0.6902 | 0.7520 | 0.769 |
| TFLite | deployed | 0.79 | 0.7638 | 0.2099 | 0.7342 | 0.7191 | 0.515 |
| TFLite | re-tuned | 0.78 | 0.7638 | 0.2099 | 0.7350 | 0.7224 | 0.524 |

**Interpretation.**
- **The synthetic ranking reverses.** On synthetic `full` data TFLite beats MovingAverage on AUC by +0.030. On Daylio, MovingAverage wins on every threshold-free measure:
  - pooled AUC 0.872 vs 0.795, and macro AUC 0.853 vs 0.771;
  - Brier 0.144 vs 0.242;
  - per-habit AUC for all five habits.

  TFLite's learned advantage does not transfer to this user. Two causes are likely:
  - **Habit structure.** Real habits come in long runs and change level over time, and a 7-day share follows that well. The synthetic streak structure that TFLite learned does not match it.
  - **Inputs TFLite never saw in training.** `expense_total_norm` is 0 every day, mood is always logged, and mood is skewed high.
- **TFLite is miscalibrated, but it still ranks.** Its mean predicted probability is 0.77 against a base rate of 0.56: 0.70 on missed habit-days and 0.83 on completed ones. That gives it the worst Brier of the three, worse even than HistoricalRate, while its AUC is 0.79. Its outputs stay compressed near the synthetic ~82% base rate.

  These means come from the local samples CSV and cannot be recomputed from the committed files.
- **The 0.79 cut still works for TFLite.** Re-tuning on Daylio picks 0.78, and balanced accuracy at the deployed cuts is close (MovingAverage 0.795, TFLite 0.780). The earlier caveat was that 0.79 would be biased on a user with a different base rate (see the INDEPENDENT control above). Here that bias shows up in Brier, not in the yes/no verdicts. The reason is that TFLite's output scale does not follow the user's base rate.
- **Re-tuning on early data does not help MovingAverage.** Its balanced accuracy falls from 0.725 to 0.690. The habits drift: writing and cleaning were much rarer in the tuning period, so a cut fitted there (0.40) predicts "complete" too often later.

  HistoricalRate gains from re-tuning (0.582 → 0.654), because its rate over all history lags rising habits: its mean probability is 0.43 against a base rate of 0.56. Under drift, tuning a per-user threshold on early data is not reliable. AUC and Brier remain the primary metrics, as on synthetic data.
- **Short-term persistence is the main signal.** Both history-window models beat HistoricalRate. Prayer has the most stable rate, so its long-run rate ranks almost at chance (AUC 0.56), while its last 7 days still rank well (0.81).
- **Pooled AUC flatters HistoricalRate.** Pooled AUC is 0.776 but macro AUC is 0.744, because pooling rewards knowing which habit is more frequent. Report both.

### Day clustering on Daylio

| Method | Silhouette | Largest share | Days per label |
|---|---|---|---|
| HeuristicRules | 0.3837 | 0.613 | MixedDay 329, BalancedDay 126, StressedSpendingDay 43, ProductiveDay 39 |
| KMeans | 0.4122 | 0.380 | 204 / 164 / 115 / 54; converged in 3 iterations |

**Interpretation.**
- **Zero-variance expense columns are already handled.** `ClusteringFeatureBuilder.buildStandardized` maps a column with SD 0 to all 0, so there are no NaNs and no code change was needed.
- **Both methods effectively cluster in 2-D.** The remaining features are mood (5 values) and completion rate (a few values with 4–5 habits), so days collapse onto a coarse grid of a few dozen points. That grid is part of why both silhouettes are higher than on synthetic data (0.11 / 0.28). Compare the methods only within this dataset.
- **K-Means still leads.** It beats the heuristic, as on synthetic data, but by much less (0.03 vs 0.17). Silhouette favours K-Means by design, so this is about compactness, not usefulness (see [Evaluation (clustering and correlation)](#evaluation-clustering-and-correlation)).
- **On this data, "StressedSpendingDay" means a low-mood day.** The heuristic rule is `mood <= 2 || high spend`. With no expenses, `SpendThreshold` is 0 and no day is high spend. The 43 days are exactly the mood 1–2 days (21 + 22), so the label name is misleading here. The product label is left as it is.

### Correlation on Daylio

**Setup.**
- **Spearman.** 15 pairs per window: mood and the 5 habits. Expense pairs (ρ = 0, p = 1) and `habit_completion_rate` are left out. A pair is significant when its Benjamini–Hochberg q < 0.05, computed within each window over its 15 tests.
- **Apriori.** Default thresholds: support 0.15, confidence 0.6, lift 1.1.
- **Split-half stability.** A link is stable when it is significant in both halves with the same sign (Spearman), or when a rule on the same item pair appears in both halves (Apriori). All five habits exist in both halves.
- **No ground truth.** Unlike the planted-effect tables, these are descriptive results.

| Window | Spearman significant / pairs | Apriori rules |
|---|---|---|
| full | 11 / 15 | 12 |
| half1 | 6 / 15 | 7 |
| half2 | 6 / 15 | 12 |

Spearman, full window (p < 1e-15 is printed as 0 by the normal approximation):

| Pair | ρ full | q full | ρ half1 | ρ half2 | Stable |
|---|---|---|---|---|---|
| writing ~ reading | +0.446 | < 1e-15 | +0.403 | +0.277 | **yes** |
| writing ~ cleaning | +0.358 | 6.7e-15 | +0.265 | +0.080 | no |
| meditation ~ prayer | +0.276 | 1.3e-09 | +0.112 | +0.443 | no |
| reading ~ cleaning | +0.216 | 9.4e-06 | +0.154 | +0.043 | no |
| prayer ~ writing | +0.200 | 1.8e-05 | +0.327 | +0.028 | no |
| mood ~ writing | −0.196 | 2.2e-05 | −0.163 | +0.169 | no |
| meditation ~ cleaning | −0.175 | 3.0e-04 | +0.100 | −0.090 | no |
| mood ~ meditation | +0.163 | 4.2e-04 | +0.198 | −0.002 | no |
| prayer ~ reading | +0.142 | 0.0023 | +0.285 | −0.008 | no |
| mood ~ cleaning | −0.126 | 0.0087 | −0.097 | +0.156 | no |
| meditation ~ writing | −0.125 | 0.0074 | −0.026 | +0.075 | no |
| mood ~ reading | −0.067 | 0.165 (n.s.) | −0.081 | +0.182 | no |
| meditation ~ reading | −0.055 | 0.249 (n.s.) | +0.030 | +0.056 | no |
| prayer ~ cleaning | −0.054 | 0.260 (n.s.) | +0.107 | −0.150 | no |
| mood ~ prayer | −0.004 | 0.926 (n.s.) | +0.086 | −0.043 | no |

Apriori, full window: 12 rules, all habit↔habit. Lift runs from 1.11 to 1.45. The strongest rules:

| Rule | Support | Confidence | Lift | Stable |
|---|---|---|---|---|
| writing_miss → reading_miss | 0.346 | 0.849 | 1.452 | no |
| reading_done → writing_done | 0.354 | 0.851 | 1.439 | **yes** |
| cleaning_done → writing_done | 0.309 | 0.864 | 1.366 | no |
| writing_miss → cleaning_miss | 0.319 | 0.867 | 1.351 | no |
| meditation_done ↔ prayer_done | 0.546 | 0.690 / 0.879 | 1.110 | no |

(The other 6 rules have lift 1.13–1.15 and are not stable; `python3 tools/verify_results.py` prints all 12.)

**Interpretation.**
- **Only one link is stable, and both methods find it.** That link is writing ↔ reading (Spearman ρ +0.45 overall, +0.40 / +0.28 by half; Apriori `reading_done → writing_done`, lift 1.44, in both halves). Ten of the 11 significant Spearman links fail the split-half check.
- **Many full-window links come from shared trends.** Between the halves writing, reading and cleaning rise, meditation falls, and mood falls (4.18 → 3.59). Two variables that both move between the halves correlate over the whole window, even if they do not move together from day to day within each period.

  The clearest case is mood ~ writing: −0.20 overall, but −0.16 in the first half and +0.17 in the second. The overall sign comes from the change between the halves, not from co-movement within either half. For a single non-stationary user, a full-window correlation is weak evidence without a split-half or detrended check.
- **There is no stable mood ↔ habit link.** The mood links are weak (|ρ| ≤ 0.20) and change sign between halves. The kind of effect planted as MOOD_COMPLETION in the synthetic data has no reliable counterpart in this user's log.
- **Apriori cannot find mood rules here.** `mood_low` is on about 8% of days, below the 0.15 minimum support. `mood_high` is on 74% of days, so its lift with any habit stays below 1.1. On this data Apriori only measures habit co-occurrence.
- **LOW_MOOD_SPEND cannot be tested.** There are no expenses, so every day is `spend_low` with lift 1.0 and no spend rule can pass.

### Limitations (Daylio)
- **One user, 537 days.** Nothing here generalises across users.
- **Logged, not attempted.** Daylio records activities that were logged, not habits that were attempted. A missing entry counts as "not done".
- **Creation dates are inferred.** Each creation date is a first appearance, and meditation and reading are already present on the first day of the window. The label on a creation day is always 1, which affects 1 evaluated sample per predictor (cleaning on 2019-12-12).
- **Mood is skewed toward Good and drifts downward**, which limits mood-based rules and correlations.
- **No expenses.** LOW_MOOD_SPEND cannot be tested. TFLite gets `expense_total_norm` = 0 every day, an input it never saw in training. The heuristic high-spend condition never fires. Clustering uses only mood and completion rate.
- **The habits drift.** Their rates change over time and they come in long runs. The prediction results mostly measure short-term persistence, and full-window correlations mix in time trends.
- **Pooled metrics mix habits** with different base rates. Macro and per-habit numbers are reported next to them.

**Rerun.**

```bash
python3 -I tools/daylio_preprocess.py --input ~/Downloads/Daylio_Abid.csv   # writes the gitignored asset + preprocess report
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DaylioEvaluationInstrumentedTest
adb logcat -d -s HabitSenseDaylio
```

Then copy files from the phone's `Downloads/HabitSense`:
- `daylio_runs_<stamp>.csv` and `daylio_links_<stamp>.csv` to `docs/results/`;
- `daylio_prediction_samples_<stamp>.csv` to `docs/results/local/daylio_prediction_samples.csv` (gitignored).

Then run:

```bash
python3 tools/real_data_report.py --links docs/results/daylio_links_<stamp>.csv \
  --samples docs/results/local/daylio_prediction_samples.csv
python3 tools/verify_results.py
```

Without the local samples file, `verify_results.py` prints every Daylio table except the re-tune check, and says that check was skipped.

## Real-world evaluation (this phone's data)

**Why, and how much weight it carries.** A small case study for the evaluation chapter, not evidence. The data is the author's own HabitSense log: the author is the user. It has expenses (unlike Daylio), so all six methods run end to end on data entered through the app itself. It is evaluation only: same six methods, same deployed thresholds, nothing retrained.

**Most days were back-filled, not logged on the day.** Because of time constraints, the author entered every day from 2026-09-01 to 2026-11-27 (88 of 102 days) afterwards through the debug day screen; only the last 14 days, 2026-11-28..2026-12-11, were logged on the day. Nothing in the export records when a day was entered, so this split rests on the author's statement. The 14 days are too few for a separate on-the-day check (n = 14), so every result below runs over all 102 days and is dominated by back-filled ones. Retrospective entry means recall bias cannot be ruled out, and a day's mood may have been set with that day's habits in view, which can create or strengthen mood ↔ habit links. The results below therefore describe this one dataset and are not used as evidence for or against the methods. The real-world evidence comes from [Daylio](#real-world-evaluation-daylio-2026-12-11), logged in the moment, and the controlled evidence from the [planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09).

**How it works (export, then test).** Instrumented tests must not open `habitsense.db`, so the data leaves the app as a file first:
1. **Export.** In a debuggable build, Insights → **Export device data** (`InsightsEvent.ExportDeviceData`, under **Log thesis run**). `data/export/DeviceDataExporter` reads earliest day (`getEarliestDateString()`) to yesterday through the repository and writes `device_data.csv` and `device_data_summary.json` to the app's external files dir (`device_exports/`, overwritten each time), plus timestamped copies in `Downloads/HabitSense`. It runs no analytics and writes no `experiment_runs` rows; the selected Insights range and mode do not matter.
2. **Copy into the project.** `adb pull` the export into the gitignored `app/src/androidTest/assets/device/`, as the Daylio test reads `assets/daylio/`. Either the fixed-name pair from `device_exports/` or exactly one timestamped pair from `Downloads/HabitSense` (`device_data_<stamp>.csv` + `device_data_summary_<stamp>.json`) works; more than one timestamped pair fails the test. The frozen file in the project, not whatever is on the phone, is the input to every rerun.
3. **Evaluate.** `DeviceDataEvaluationInstrumentedTest` (Logcat `HabitSenseDevice`) reads that asset, loads it into in-memory Room through the repository, and checks that the reloaded `DailyData` matches the export's fingerprint before running anything. It is skipped when the asset is missing.

**Format** (`data/export/DeviceDataCsv.kt`, format version 1, JVM-tested in `DeviceDataCsvTest`): one row per calendar day, contiguous.

| Column | Meaning |
|---|---|
| `date` | `YYYY-MM-DD` |
| `has_log` | 1 if the day has any `habit_logs` row, a mood or an expense. Separates "logged, not done" from days the app was not used, since an active habit with no log counts as missed |
| `mood` | 1..5 or empty |
| `expense_count`, `expense_total`, `expense_amounts` | amounts in insertion order, `;`-separated |
| one column per habit | empty before `createdAtDateString`, else 1 (done) or 0 (missed or no log). Habits created after the last day are left out. Names have commas, quotes and line breaks replaced by spaces; duplicates get ` (2)` |

The summary JSON holds counts and a SHA-256 `fingerprint` over what the strategies see (per day: date, mood, expense count, expense total to 6 decimals, each habit's `completionFor` by column position). Habit ids change on reload, so ids are not exported.

**Test.** `DeviceDataEvaluationInstrumentedTest` uses the same steps as the Daylio test, which now live in `androidTest/support/RealDataEvaluation.kt` (prediction walk-forward from day 8, clustering quality, correlation on full / half1 / half2). It writes 11 rows (`device-eval` ×3, `device-cluster` ×2, `device-corr-<window>` ×6) and exports `device_runs`, `device_prediction_samples` and `device_links`. Spearman pairs with `expense_total` / `expense_count` are exported when the data has expenses (the Daylio output is unchanged: its links CSV and all non-timing columns of its runs CSV reproduce the archived files exactly). Checks are structural only: more than 14 days, matching fingerprint, equal sample counts, no fallbacks, metrics and silhouettes in range.

**Privacy and sharing.** The repo will be shared, so the raw export stays out of git (the asset folder is gitignored, like Daylio's), and so does the per-sample CSV (`docs/results/local/`). Commit only `device_runs`, `device_links` and the summary JSON (counts and fingerprint, no daily values) to `docs/results/`, plus `tools/reports/device_threshold_report.json`: they pin the results to one exact dataset without revealing it. An examiner who needs to rerun gets the CSV separately and drops it into the asset folder; the fingerprint check confirms it is the same data.

**Caveats to report.** One user, who is the author. Every day up to 2026-11-27 (88 of 102) was back-filled through the debug day screen; only 2026-11-28..2026-12-11 (14 days) were logged on the day (see above). Days without any log count every active habit as missed; `has_log` allows a sensitivity check on logged days only (join the per-sample CSV on `targetDate`).

### Results (2026-12-12 run)

Case study only: every number below describes one mostly back-filled dataset (see **Why** above), and the interpretations say what the data shows, not what it proves.

**Data.** One export (`device_data_summary_20261212_212156.json`, fingerprint `309464c0…`): 2026-09-01..2026-12-11, 102 contiguous days, every day with an entry (`has_log` = 1 on all 102, as expected when 88 of them were back-filled, so the logged-days-only check cannot change anything). Mood on 100 days (1: 1, 2: 7, 3: 23, 4: 42, 5: 27; mean 3.87), 91 expenses on 84 days. Halves for the split-half checks: 2026-09-01..2026-10-21 and 2026-10-22..2026-12-11 (51 days each).

| Habit | Created | Samples (from 2026-09-08) | Base rate | Done after a done day | Done after a missed day |
|---|---|---|---|---|---|
| gym | 2026-09-01 | 95 | 0.579 | 0.36 | 0.88 |
| sleep early | 2026-10-01 | 72 | 0.583 | 0.55 | 0.62 |
| studying | 2026-11-01 | 41 | 0.707 | 0.62 | 0.91 |

The last two columns are transition rates over all days from creation. They come from the local export and cannot be recomputed from the committed files. Unlike Daylio, the data has no drift: mood is 3.88 vs 3.86 in the two halves, and gym and sleep early keep about the same rate in both halves.

#### Habit prediction on device data

Walk-forward from 2026-09-08, 208 habit-day samples, base rate 0.606, no fallback days. Thresholds as deployed: HistoricalRate and MovingAverage 0.5, TFLite 0.79 (`predictedComplete` equals `probability >= threshold` on all 208 samples of each predictor).

| Predictor | AUC (pooled) | Macro AUC (3 habits) | Brier | Balanced acc. | Accuracy | Predicted-complete share |
|---|---|---|---|---|---|---|
| HistoricalRate | 0.3657 | 0.2141 | **0.2528** | **0.4960** | **0.6010** | 0.995 |
| MovingAverage | **0.3888** | **0.3287** | 0.2709 | 0.4667 | 0.5577 | 0.923 |
| TFLite | 0.2865 | 0.2693 | 0.3006 | 0.3373 | 0.3029 | 0.303 |

Per habit (HR = HistoricalRate, MA = MovingAverage):

| Habit | Base rate | AUC HR / MA / TFLite | Brier MA / TFLite | Balanced acc. MA / TFLite |
|---|---|---|---|---|
| gym | 0.579 | 0.2473 / 0.3566 / 0.1982 | 0.2737 / 0.3150 | 0.4739 / 0.2841 |
| sleep early | 0.583 | 0.2413 / 0.3206 / 0.3627 | 0.2841 / 0.3006 | 0.4286 / 0.3976 |
| studying | 0.707 | 0.1537 / 0.3089 / 0.2471 | 0.2412 / 0.2672 | 0.5000 / 0.2974 |

**Thresholds re-tuned on device data (evaluation only).** The tables above use the deployed thresholds; this is a secondary check of whether a per-user threshold would help. `tools/real_data_report.py --dataset device` tunes on the first 30% of target dates (2026-09-08..2026-10-05, 28 days) and scores on the rest (2026-10-06..2026-12-11, 67 days, base rate 0.606). Source: `tools/reports/device_threshold_report.json`.

| Predictor | Row (last 70% of dates) | Threshold | AUC | Brier | Balanced acc. | Accuracy | Predicted-complete share |
|---|---|---|---|---|---|---|---|
| HistoricalRate | deployed | 0.50 | 0.3717 | 0.2475 | 0.5000 | 0.6057 | 1.000 |
| HistoricalRate | re-tuned | 0.33 | 0.3717 | 0.2475 | 0.5000 | 0.6057 | 1.000 |
| MovingAverage | deployed | 0.50 | 0.4082 | 0.2662 | 0.4699 | 0.5600 | 0.920 |
| MovingAverage | re-tuned | 0.33 | 0.4082 | 0.2662 | 0.4953 | 0.6000 | 0.994 |
| TFLite | deployed | 0.79 | 0.3089 | 0.2995 | 0.3480 | 0.3143 | 0.309 |
| TFLite | re-tuned | 0.50 | 0.3089 | 0.2995 | 0.5025 | 0.6057 | 0.989 |

**Interpretation.**
- **Every predictor ranks below chance on this dataset, and the pattern in the data explains why.** The habits alternate instead of running in streaks: gym is done on 88% of days after a missed day and on 36% after a done day, and the longest run of done days is 3. All three predictors assume persistence (a habit done recently is likely tomorrow), so on anti-persistent habits their ranking is inverted and AUC falls below 0.5, not just to 0.5. In the local samples the predicted probability is lower on days the habit was done than on missed days: TFLite 0.69 vs 0.77, MovingAverage 0.59 vs 0.64 (an inference from the local per-sample CSV, not recomputable from committed files). Whether the alternation is the user's real behaviour or comes from reconstructing the days afterwards cannot be told from mostly back-filled data.
- **TFLite is hit hardest.** It has the lowest pooled AUC (0.287) and the worst Brier (0.301). The [planted-effect ablations](#planted-effect-ablations-base-rate-matched-2026-12-09) show its lead on synthetic data comes almost entirely from the streak effect, so a model that learned "streaks continue" should be the most wrong on habits that alternate. This dataset is consistent with that; the evidence for it is the ablation, not this case. Its outputs also stay high (mean 0.72 against a base rate of 0.61), as on Daylio.
- **The opposite of Daylio.** Daylio's habits came in long runs, and the history-window models beat HistoricalRate (MovingAverage AUC 0.872). Here the same models fail. This fits the ablation finding that the history-window models depend on persistence, but it does not establish it.
- **Re-tuning cannot fix an inverted ranking.** With AUC below 0.5, the best threshold on the tuning dates is one that predicts "complete" almost always (predicted-complete share ≈ 0.99), which brings balanced accuracy to chance (≈ 0.50) and no further. The threshold is not the problem; the persistence assumption is.
- **HistoricalRate has the best Brier** (0.253). Without a usable history signal, a long-run rate is the safest probability, as in the synthetic `no-streak` and `independent` scenarios.
- **Small sample.** 208 samples, 41 for studying. Rely on gym (95 samples) and the pooled numbers; treat per-habit AUCs for studying and sleep early as indicative.

#### Day clustering on device data

| Method | Silhouette | Largest share | Days per label |
|---|---|---|---|
| HeuristicRules | 0.1502 | 0.520 | StressedSpendingDay 53, BalancedDay 26, MixedDay 23 |
| KMeans | 0.4121 | 0.343 | 35 / 30 / 21 / 16; converged in 9 iterations |

**Interpretation.**
- **K-Means leads clearly** (0.41 vs 0.15), a gap close to the synthetic one (0.28 vs 0.11) and much larger than on Daylio (0.41 vs 0.38). With expenses all four features vary, so this is the only non-synthetic case where clustering uses the full feature space. As everywhere, silhouette favours K-Means by design (see [Evaluation (clustering and correlation)](#evaluation-clustering-and-correlation)). Silhouette measures how well the days separate, not whether the entered values are accurate, so back-filling limits what the clusters mean more than the comparison between the two methods.
- **"StressedSpendingDay" is mostly a spending label here.** High spend means above the run's median daily total, so by construction about half the days qualify, and any such day gets the label whatever the mood. That is why it covers 52% of days. The label rule is unchanged in the product.

#### Correlation on device data

Same setup as Daylio: Spearman pairs among mood, habits and the two expense variables (expense pairs are exported because the data has expenses), BH q < 0.05 within each window, split-half stability; Apriori at default thresholds. Studying starts in the second half, so half1 has 10 Spearman pairs instead of 15.

| Window | Spearman significant / pairs | Apriori rules |
|---|---|---|
| full | 4 / 15 | 19 |
| half1 | 3 / 10 | 12 |
| half2 | 4 / 15 | 17 |

Spearman, full window:

| Pair | ρ full | q full | ρ half1 | ρ half2 | Stable |
|---|---|---|---|---|---|
| mood ~ gym | +0.650 | 1.9e-12 | +0.675 | +0.626 | **yes** |
| mood ~ sleep early | +0.687 | 1.1e-10 | +0.784 | +0.641 | **yes** |
| expense_total ~ expense_count | +0.593 | 2.2e-10 | +0.574 | +0.605 | **yes** |
| mood ~ studying | +0.688 | 1.6e-06 | n/a | +0.688 | no (second half only) |
| expense_total ~ gym | −0.240 | 0.055 (n.s.) | −0.256 | −0.216 | no |
| studying ~ gym | +0.295 | 0.172 (n.s.) | n/a | +0.295 | no |
| studying ~ sleep early | +0.255 | 0.255 (n.s.) | n/a | +0.255 | no |
| mood ~ expense_count | −0.140 | 0.312 (n.s.) | −0.127 | −0.153 | no |
| expense_total ~ sleep early | −0.151 | 0.312 (n.s.) | −0.162 | −0.150 | no |
| expense_total ~ studying | −0.198 | 0.312 (n.s.) | n/a | −0.198 | no |
| expense_count ~ sleep early | −0.146 | 0.312 (n.s.) | −0.403 | −0.055 | no |
| mood ~ expense_total | −0.120 | 0.312 (n.s.) | −0.081 | −0.153 | no |
| sleep early ~ gym | +0.119 | 0.388 (n.s.) | +0.113 | +0.121 | no |
| expense_count ~ gym | −0.075 | 0.504 (n.s.) | +0.064 | −0.218 | no |
| expense_count ~ studying | −0.050 | 0.766 (n.s.) | n/a | −0.050 | no |

Apriori, full window: 19 rules, 9 of them stable. The stable rules:

| Rule | Support | Confidence | Lift |
|---|---|---|---|
| mood_mid → gym_miss | 0.190 | 0.826 | 2.015 |
| mood_mid → sleep early_miss | 0.183 | 0.812 | 1.923 |
| mood_high ↔ sleep early_done | 0.535 | 0.776 / 0.927 | 1.343 |
| sleep early_miss → spend_high | 0.278 | 0.667 | 1.333 |
| gym_done ↔ mood_high | 0.540 | 0.915 / 0.783 | 1.326 |
| sleep early_done ↔ spend_low | 0.361 | 0.619 / 0.722 | 1.238 |

(The other 10 rules are not stable: 8 involve studying, which exists only in the second half, and 2 link gym to spending; `python3 tools/verify_results.py` prints all 19.)

**Interpretation.**
- **Strong mood ↔ habit links, which cannot be taken as a finding.** Mood rises with gym (ρ +0.65) and sleep early (+0.69), significant after BH correction and in both halves with similar strength. Both methods agree: mood_high co-occurs with gym and sleep early done (lift 1.33), and a mid mood (3) goes with misses (lift 1.9–2.0). This is exactly the pattern back-filling could produce: if mood was set with the day's habits in view, the link is partly or wholly made by the entry. So it is not presented as a real-world counterpart of the planted MOOD_COMPLETION effect; Daylio, logged in the moment, has no stable mood ↔ habit link. Even taken at face value, the data cannot tell the direction (a good day may lead to the gym, or the gym to a better mood).
- **The split-half check cannot rule out entry bias.** On Daylio it separated co-movement from drift between the halves. Here neither mood nor the habit rates drift, and the links hold within each half, so they are not a trend artefact. But a consistent way of entering days would also hold in both halves, so passing the check says nothing about recall bias.
- **LOW_MOOD_SPEND is not seen in this dataset.** Mood ~ spending is weak and not significant (ρ −0.12 to −0.14). The only stable spend rules link spending to a missed early night (`sleep early_miss → spend_high`, lift 1.33), not to mood.
- **expense_total ~ expense_count** is trivial: more purchases mean more spending.

#### Limitations (device data)
- **One user, 102 days, 3 habits.** Nothing here generalises across users, and per-habit numbers rest on 41–95 samples.
- **Back-filled by the author.** The author is the user. Because of time constraints, every day up to 2026-11-27 (88 of 102) was entered afterwards through the debug day screen; only 2026-11-28..2026-12-11 (14 days) were logged on the day, too few to analyse separately. Recall bias cannot be ruled out, and mood may have been set with the habits in view. This is why the dataset is a small case study and not evidence; the evidence comes from Daylio and the synthetic ablations.
- **Habits start at different dates**, so studying is missing from the first half and from all split-half checks.
- **Pooled metrics mix habits** with different base rates; macro and per-habit numbers are reported next to them.

**Rerun.**

```bash
# 1. On the phone (debug build): Insights → Export device data
adb pull /sdcard/Android/data/com.azizov.habitsense/files/device_exports/. app/src/androidTest/assets/device/
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DeviceDataEvaluationInstrumentedTest
adb logcat -d -s HabitSenseDevice
```

Then copy from the phone's `Downloads/HabitSense`: `device_runs_<stamp>.csv` and `device_links_<stamp>.csv` to `docs/results/`, `device_prediction_samples_<stamp>.csv` to `docs/results/local/`, and the asset's `device_data_summary.json` to `docs/results/device_data_summary_<stamp>.json`. Then run the same report script as Daylio with `--dataset device` (BH q-values, split-half stability, evaluation-only threshold re-tune; writes `tools/reports/device_threshold_report.json`, aggregates only):

```bash
python3 tools/real_data_report.py --dataset device --links docs/results/device_links_<stamp>.csv \
  --samples docs/results/local/device_prediction_samples_<stamp>.csv
```

Then add the run to the `report_real_data("device", ...)` call at the bottom of `tools/verify_results.py` (runs, links and local samples file names) and run `python3 tools/verify_results.py`. The archived run is `device_runs_20261212_220241` / `device_links_20261212_220241` / `device_prediction_samples_20261212_220240`.

## JVM unit tests (`app/src/test`)

Selected tests below; `app/src/test` holds more (feature builders, metrics, evaluators, exporters, strategies). Python metric helpers are tested in `tools/tests` (`cd tools && python3 -m unittest discover -s tests`).

| Test | Covers |
|------|--------|
| `DayTypeSummarizerTest` | Raw per-cluster means (mood over logged days, completion over active-habit days, spend over all days), `DayTrait` at ≥ 0.5 population SD from the window mean, no trait when SD is 0 or the mean is missing, profiles sorted by day count |
| `PredictionBaseRateCalibrationTest` | Each `PredictionAblationScenarios` constant gives `full`'s base rate on seeds 1–20 (±0.005; failure prints the recalibrated p); `weekdayEffectScale = 0` zeroes only the weekday offsets and leaves every other random draw (base-logit jitter, mood sensitivity, later habits) unchanged |
| `DeviceDataCsvTest` | Device export: habits created after the window dropped, `has_log`, expense-count check, build/parse round trip, header sanitizing and de-duplication, fingerprint stable under summation rounding but sensitive to values and column order |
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
| **`DebugDayScreenInstrumentedTest`** | Drives the debug screen against an in-memory database and covers day arrows, the Today button, creation date, per-day completion, mood, expense entry and delete, rejected input, draft clearing, and the Today entry button. It does not open `DatabaseProvider` or launch `MainActivity`. |

androidTest is a **safety net** for pipeline semantics. Numerical baseline-vs-complex tables come from three tests:
- habit prediction: `PredictionEvaluationInstrumentedTest`, Logcat `HabitSenseEval`;
- clustering/correlation planted-effect recovery: `ClusteringCorrelationEvaluationInstrumentedTest`, Logcat `HabitSenseEval4`;
- the real-data check on one Daylio user: `DaylioEvaluationInstrumentedTest`, Logcat `HabitSenseDaylio`. It checks structure only (no quality gates) and is skipped when the local asset is missing;
- the real-data check on this phone's own export: `DeviceDataEvaluationInstrumentedTest`, Logcat `HabitSenseDevice`. Same steps (`support/RealDataEvaluation.kt`), structure checks only, skipped when the gitignored `assets/device/` export is missing.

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

**Debug day screen** (`debug_day` route): shown only in debuggable builds via a Today `Debug day` button; it is not a `TopLevelDestination`. `DebugDayViewModel` observes one selected day at a time (`observe*` for `(dateString, dateString)`), including days before or after today. Day arrows use `DateStringUtils.plusDays` with no clamp; on any other day a header **Today** button (`JumpToToday`) returns to today. Its habits, mood and expense cards are the shared `ui/common/DayEditor` that Today also uses (habit progress line, one-line add row, mood word labels, expense total); only the header and the debug "created on" field differ. `addHabit` passes the creation-date draft captured when Add is pressed; that draft starts as the selected day and is reset to the selected day when the day changes. A day change during an in-flight add does not change the creation date already passed to `addHabit`. Changing day clears drafts and restarts collection; there is no resume snap to today. Habit and expense saves use the same `isSaving` guard as Today. All writes go through `DailyDataRepository`. `SyntheticDataGenerator` remains test-only. `DebugDayScreenInstrumentedTest` drives this screen against an in-memory database.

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

Only debuggable builds show **Log thesis run** (same `FLAG_DEBUGGABLE` gate as the debug day button, passed as `InsightsScreen(showDebugDetails = ...)`). It is the only app path that writes `experiment_runs`. The debug **Export device data** button below it writes files only (see [Real-world evaluation (this phone's data)](#real-world-evaluation-this-phones-data)).
- It re-runs the strategies on the exact `InsightsInput` behind the displayed results; it does not re-read Room. It is ignored while a snapshot is loading or a log is in progress (`isLogging`).
- It writes 3 rows with `runLabel = insights-manual` and shows their ids.
- These rows go to the on-device `habitsense.db`, not to an in-memory test database. The app has no CSV export for them; `ExperimentRunCsvExporter` is only called from androidTest. Filter by `runLabel` to keep them apart from evaluation runs.

## Typical real-user flow (what UI will mirror)

1. User logs habits/mood/expenses (Today tab → Room).
2. Insights loads `getHabits()`, `buildDailyDataRange(start, yesterday)`, and runs all three strategies for the selected mode.
3. User switches Baseline vs Complex or the date range to compare methods on the same snapshot.
4. Optional (debug): **Log thesis run** writes three `experiment_runs` rows via `InsightsPipeline.runAndLog`.

Synthetic data is generated only by instrumented tests (`SyntheticDataGenerator`); the app itself has no seed path. Past dates are written from the debug day screen with the same repository calls.
