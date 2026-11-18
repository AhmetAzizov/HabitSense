---
name: Prediction evaluation harness
overview: Add a pure-Kotlin walk-forward evaluator that scores every habit predictor on the same samples with metrics that expose constant classifiers (balanced accuracy, AUC, Brier), plus an on-device multi-seed run that produces the baseline-vs-TFLite table.
todos:
  - id: metrics
    content: Add PredictionMetrics (accuracy, balanced accuracy, tie-aware AUC, Brier, predicted-complete share) and MetricSummary in domain/ai/evaluation, with hand-computed JVM tests
    status: completed
  - id: evaluator
    content: Add HabitPredictionEvaluator (walk-forward, identical samples for all predictors, fallbackDays) and HistoricalRateHabitPredictor, with JVM tests on a hand-built timeline
    status: completed
  - id: device-run
    content: "Add PredictionEvaluationInstrumentedTest: seeds 101-110 through Room, evaluate HistoricalRate / MovingAverage / TFLite, log per-seed and summary tables under HabitSenseEval, structural assertions only"
    status: completed
  - id: verify-report
    content: Run JVM and instrumented suites, report the before-retrain table, and add a short Evaluation section to docs/PIPELINE_OVERVIEW.md
    status: completed
isProject: false
---

# Prediction evaluation harness (step 2, part 1)

## Why

The only quality check today is `accuracy > 0.55` in `StrategyPipelineInstrumentedTest`. With a completion base rate around 0.83, a predictor that always answers "complete" passes it, and that is exactly what the current TFLite model does. Step 3 (retrain) needs a measurement that can tell a real improvement from that.

## Scope

Prediction only. Correlation and clustering evaluation gets its own plan before step 4, and the performance-logging part of step 2 follows this one. Reasons are at the bottom.

## Design

```mermaid
flowchart LR
    Generator[SyntheticDataGenerator] --> Room[(Room)]
    Room --> Repo[DailyDataRepository]
    Repo --> Evaluator[HabitPredictionEvaluator]
    Predictors[HistoricalRate, MovingAverage, TFLite] --> Evaluator
    Evaluator --> Metrics[PredictionMetrics per predictor]
    Metrics --> Summary[Mean and SD across seeds]
```

All new production code goes in a new package `app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/`, with no Android imports, so the Insights screen can reuse it later.

**1. `PredictionMetrics.kt`** - pure functions over labels and probabilities:

- `sampleCount`, `baseRate` (this is also the accuracy of always answering "complete")
- `accuracy` at the existing 0.5 threshold
- `balancedAccuracy`: mean of recall on completed and recall on missed. Any constant answer scores exactly 0.5.
- `auc`: rank-based with tie handling (moving average produces many tied scores); `null` if only one class is present
- `brier`: mean squared error of the probability
- `predictedCompleteShare`: 1.0 flags a constant classifier at a glance

**2. `HabitPredictionEvaluator.kt`** - walk-forward over ascending `DailyData`:

```kotlin
fun evaluate(
    predictors: List<HabitPredictor>,
    dailyDataAscending: List<DailyData>,
    habitIds: List<Long>,
    evaluationStartDate: String
): List<PredictorEvaluation>
```

- For each target day from `evaluationStartDate`, history is strictly the days before it, the same rule as `HabitPredictionDatasetBuilder`.
- A habit that is not active on the target day produces no sample (`completionFor` is `null`).
- Every predictor is scored on the identical set of samples.
- `PredictorEvaluation` carries strategy name, version, metrics and `fallbackDays`: the number of days where the returned insight's `strategyName` differs from the predictor's own. That catches TFLite silently answering as `TfliteHabitPredictor(Fallback)`.

**3. `HistoricalRateHabitPredictor.kt`** - a reference predictor: the habit's completion rate over all history so far, 0.5 if there is none. It is the fair "no model" reference for AUC and Brier. It is not added to `StrategyFactory` or `StrategyMode`.

**4. `MetricSummary`** (small helper in the same package) - mean, standard deviation, min and max of a metric across seeds, plus in how many seeds one predictor beat another.

## Tests

JVM, in `app/src/test/java/com/azizov/habitsense/domain/ai/evaluation/`:

- Metrics against hand-computed cases: perfect ranking gives AUC 1, all-tied scores give 0.5, a mixed case with ties, a constant classifier gives balanced accuracy 0.5 and complete-share 1, single-class input gives `null` AUC, a known Brier value.
- Evaluator on a small hand-built timeline: no samples for a habit before it exists, history never includes the target day (checked with a recording fake predictor), equal sample counts for all predictors, start date respected, fallback days counted.
- `HistoricalRateHabitPredictor` ignores days before the habit existed.

On device, a new `app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt` (TFLite cannot run in JVM unit tests):

- Seeds 101-110, ENRICHED defaults, 2026-01-01 to 2026-12-31, each seeded through the real generator into in-memory Room and read back through `DailyDataRepository`. None of these seeds was used to train the model.
- Evaluates `HistoricalRate`, `MovingAverage` and `TfliteHabitPredictor` from day 8 onward.
- Prints one row per seed and a summary table to Logcat under the tag `HabitSenseEval`.
- Asserts only structure: model loaded, zero fallback days, equal sample counts, metrics within valid ranges.

There is deliberately no "TFLite must beat X" assertion yet. The checked-in model is stale after step 1, so any threshold set now would be arbitrary; step 3 adds one after retraining. The existing `> 0.55` test is left untouched until then.

## Verification

- `./gradlew :app:testDebugUnitTest` with `JAVA_HOME` set to the Android Studio JBR.
- `./gradlew :app:connectedDebugAndroidTest` on the attached phone, then read the table with `adb logcat -d -s HabitSenseEval`.
- I will report the resulting table as the "before retrain" reference for step 3.

## Docs

Add a short "Evaluation" section to [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md) saying what the harness measures and how to run it. That file currently states there are no baseline-vs-complex tables.

## Not in this plan

- **Correlation and clustering evaluation.** It needs a decision on what counts as "detecting" a planted effect for two methods with different outputs (a coefficient versus a rule with lift), and a control run with the effect switched off. From reading `sampleExpenses`, setting `expenseLowMoodBoost = 0` would cap every expense amount at 0, so that control needs a small generator fix first.
- **Per-habit fallback inside TFLite.** `TfliteHabitPredictor` also swallows a failed inference for a single habit and substitutes the moving average with no trace. `fallbackDays` cannot see that; it belongs to the logging part.
- **Python trainer metrics.** `train_habit_predictor.py` still prints only accuracy and F1. That is changed together with the retrain in step 3.