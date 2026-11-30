---
name: Step 4b clustering correlation evaluation
overview: "Step 4b: measure how well the baseline and complex clustering and correlation methods work. Correlation methods are scored on recovering two planted generator effects (mood -> habit completion, low mood -> spending), with a control run per effect where it is switched off. Clustering methods share a silhouette score computed in one standardized feature space, plus label shares and K-Means diagnostics. Spearman pairs gain a p-value. Everything is logged through StrategyExecutor and exported as CSV from a new seed-based device test."
todos:
  - id: phase-a
    content: "Phase A: Statistics.normalCdf/spearmanPValue, CorrelationPair.pValue, Spearman sets pValue (v2.1); tests"
    status: pending
  - id: phase-b
    content: "Phase B: ClusteringQuality (silhouette in standardized space, label shares) + toQualityMetrics; tests"
    status: pending
  - id: phase-c
    content: "Phase C: PlantedEffectEvaluator for Spearman and Apriori + toQualityMetrics; tests"
    status: pending
  - id: phase-d
    content: "Phase D: shared ExperimentRunExport helper; ClusteringCorrelationEvaluationInstrumentedTest with 3 scenarios x seeds 101-110"
    status: pending
  - id: phase-e
    content: "Phase E: run JVM, device, lint; confirm prediction numbers unchanged; record HabitSenseEval4 summary"
    status: pending
  - id: phase-f
    content: "Phase F: PIPELINE_OVERVIEW evaluation section with measured table, rule file update"
    status: pending
isProject: false
---

# Clustering and correlation evaluation (step 4b of 5)

## Rules for the implementer

- Do not edit this plan file. Touch only the files listed here.
- **Do not run `git commit`, `git push`, `git add`, `git stash`, `git reset` or any other command that changes git state.** Leave everything uncommitted. When done, list the changed and new files and suggest a commit message without `.idea/`*.
- Do not change thresholds, seeds, generator defaults or method logic to make results look better. If something fails for a reason this plan didn't anticipate, stop and report.
- Prefer the smallest change that meets each item. No abstractions beyond those named here.
- Gradle needs `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`. Run JVM tests with `--offline`. Run lint without `--offline`.
- Work in phase order. Each phase ends with a check that must pass before the next phase starts.

## Agreed decisions

- **Planted effects that get scored:**
  - `MOOD_COMPLETION`: mood raises completion of every habit.
  - `LOW_MOOD_SPEND`: low mood raises daily spending.
- **Control runs, one per effect:**
  - `moodLinkedCompletionStrength = 0f` switches off `MOOD_COMPLETION`.
  - `expenseLowMoodBoost = 0f` switches off `LOW_MOOD_SPEND`; this works since 4a.
  - Changing these values does not change how many random draws the generator makes, so seeds stay comparable.
- **Out of reach, documented as a limitation:** the weekday and streak effects. Neither method has a weekday or previous-day variable.
- **Detection rules:**
  - Spearman detects an effect when the pair has the expected sign and `pValue < 0.05`. The p-value uses Fisher's z with the Spearman variance correction `1.06/(n-3)`, under a normal approximation.
  - Apriori detects an effect when the default analyzer (minSupport 0.15, minConfidence 0.6, minLift 1.1) returns a rule linking the two items in the expected direction, in either order.
- **Clustering quality, the same for both methods:**
  - silhouette in the standardized 4-feature space (`ClusteringFeatureBuilder.buildStandardized`);
  - per-label day shares and the largest label share;
  - K-Means iterations and inertia, which are already in `outputSummaryJson`.
- **Heuristic labels:** report the distribution only. No rule changes and no quality gate.
- **No quality gates in this step.** Effect sizes are unknown until the first run; assertions are structural only, like Step 2 before the retrain.
- **Seeds and calendar:** 101..110, 2026-01-01..2026-12-31, ENRICHED, the same as the prediction evaluation.
- **Out of scope:** weekday and streak variables, method changes other than the Spearman p-value, Room and `ExperimentRunEntity` changes, and Step 5 items.

```mermaid
flowchart LR
    Gen["Generator: full / no-mood-completion / no-low-mood-spend"] --> Range[DailyData range]
    Range --> Spearman --> PlantedEval[PlantedEffectEvaluator]
    Range --> Apriori --> PlantedEval
    Range --> Heuristic --> ClusterEval[ClusteringQuality]
    Range --> KMeans --> ClusterEval
    PlantedEval --> Exec["StrategyExecutor qualityOf"]
    ClusterEval --> Exec
    Exec --> Csv[cluster_correlation_runs.csv]
```

---

## Phase A: Spearman p-value

### A1. New [app/src/main/java/com/azizov/habitsense/domain/ai/Statistics.kt](app/src/main/java/com/azizov/habitsense/domain/ai/Statistics.kt)

```kotlin
package com.azizov.habitsense.domain.ai

object Statistics {
    /** Standard normal CDF via the Abramowitz-Stegun 7.1.26 erf approximation (abs error < 1.5e-7). */
    fun normalCdf(x: Double): Double

    /**
     * Two-sided p-value for a Spearman coefficient [rho] over [n] pairs:
     * z = atanh(|rho|) * sqrt((n - 3) / 1.06), p = 2 * (1 - normalCdf(z)), clamped to [0, 1].
     * Returns null when n < 4 or rho is NaN; returns 0.0 when |rho| >= 1.
     */
    fun spearmanPValue(rho: Double, n: Int): Double?
}
```

- erf constants:
  - `p = 0.3275911`
  - `a1 = 0.254829592`, `a2 = -0.284496736`, `a3 = 1.421413741`, `a4 = -1.453152027`, `a5 = 1.061405429`
- Compute `normalCdf(x) = 0.5 * (1 + erf(x / sqrt(2)))`, with `erf(-y) = -erf(y)`.

### A2. [app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt](app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt)

`CorrelationPair` gets a new last parameter `val pValue: Double? = null`.

### A3. [app/src/main/java/com/azizov/habitsense/domain/ai/baseline/BaselineStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/baseline/BaselineStrategies.kt), `SpearmanCorrelationAnalyzer`

- `strategyVersion = "2.1"`: the output gains a field, and the coefficients are unchanged.
- When building each `CorrelationPair`, set `pValue = Statistics.spearmanPValue(coefficient.toDouble(), sharedDates.size)`.

### A4. JVM tests

- New `app/src/test/java/com/azizov/habitsense/domain/ai/StatisticsTest.kt`:
  - `normalCdf(0.0)` is 0.5 within 1e-7.
  - `normalCdf(1.96)` is 0.9750 within 1e-4.
  - `normalCdf(-1.96)` is 0.0250 within 1e-4.
  - `spearmanPValue(0.5, 28)` is 0.0077 within 1e-3.
  - `spearmanPValue(0.0, 50)` is 1.0 within 1e-9.
  - `spearmanPValue(-0.5, 28)` equals `spearmanPValue(0.5, 28)`.
  - `spearmanPValue(0.3, 3)` is null.
  - `spearmanPValue(1.0, 20)` is 0.0.
- [BaselineAndComplexStrategyTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/baseline/BaselineAndComplexStrategyTest.kt), `spearman_detectsMonotonicRelationship`: additionally assert that `moodExpense.pValue` is not null and below 0.05, and that every pair's `pValue` is between 0 and 1.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase B: Clustering quality

### B1. New [app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/ClusteringQuality.kt](app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/ClusteringQuality.kt)

```kotlin
data class ClusteringQualityResult(
    val dayCount: Int,
    /** Distinct cluster ids actually used by the assignments. */
    val clusterCount: Int,
    /** Mean silhouette in standardized ClusteringFeatureSchema space; null when fewer than 2 or as many clusters as days. */
    val silhouette: Double?,
    /** label -> share of days, sums to 1. */
    val labelShares: Map<String, Double>,
    val largestLabelShare: Double
)

object ClusteringQuality {
    fun evaluate(
        insight: DayClusterInsight,
        dailyData: List<DailyData>,
        featureBuilder: ClusteringFeatureBuilder = ClusteringFeatureBuilder()
    ): ClusteringQualityResult

    internal fun silhouette(vectors: List<FloatArray>, clusterIds: IntArray): Double?
}

fun ClusteringQualityResult.toQualityMetrics(): Map<String, Double>
```

- `**evaluate`:**
  - Require that `insight.assignments.map { it.dateString } == dailyData.map { it.dateString }`, so the order and size match (`IllegalArgumentException` otherwise).
  - Compute `vectors = featureBuilder.buildStandardized(dailyData)` and use `assignments[i].clusterId` as the cluster id.
  - Empty input gives `dayCount` 0, `clusterCount` 0, `silhouette` null, empty shares and `largestLabelShare` 0.0.
- `**silhouette`:**
  - Euclidean distances in Double. For each point, `a` is the mean distance to the other members of its cluster and `b` is the minimum, over the other clusters, of the mean distance to that cluster.
  - `s = (b - a) / max(a, b)`. A point alone in its cluster gets `s = 0`, and so does `max(a, b) == 0`.
  - Return the mean of `s`, or null when the number of distinct clusters is below 2 or equals the number of points.
- `**toQualityMetrics**` keys: `dayCount`, `clusterCount`, `largestLabelShare`, and `silhouette` (omitted when null).

### B2. JVM tests: new `app/src/test/java/com/azizov/habitsense/domain/ai/evaluation/ClusteringQualityTest.kt`

- `silhouette`, called directly:
  - Two tight, far-apart groups (for example `[0,0,0,0]` x3 and `[10,10,10,10]` x3) score above 0.9.
  - All points in one cluster give null.
  - In 3 points with clusters `[0, 0, 1]`, the singleton contributes 0: compare against a hand-computed value.
- `evaluate`:
  - A `DayClusterInsight` whose dates don't match the input throws `IllegalArgumentException`.
  - `labelShares` sums to 1.0 within 1e-9, and `largestLabelShare` is correct for labels A, A, B (2/3).
- `toQualityMetrics` omits `silhouette` when it is null.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase C: Planted-effect scoring

### C1. New [app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/PlantedEffectEvaluator.kt](app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/PlantedEffectEvaluator.kt)

```kotlin
enum class PlantedEffect { MOOD_COMPLETION, LOW_MOOD_SPEND }

data class EffectDetectionResult(
    val effect: PlantedEffect,
    /** One entry per planted pair: "habit_<id>" for MOOD_COMPLETION, "expense_total" for LOW_MOOD_SPEND. */
    val detectedByTarget: Map<String, Boolean>
) {
    val plantedCount: Int get() = detectedByTarget.size
    val detectedCount: Int get() = detectedByTarget.count { it.value }
}

object PlantedEffectEvaluator {
    const val ALPHA = 0.05

    fun scoreSpearman(insight: CorrelationInsight, habitIds: List<Long>): Map<PlantedEffect, EffectDetectionResult>
    fun scoreApriori(insight: CorrelationInsight, habitIds: List<Long>): Map<PlantedEffect, EffectDetectionResult>
}

fun Map<PlantedEffect, EffectDetectionResult>.toQualityMetrics(): Map<String, Double>
```

- **Spearman.** Pairs are matched regardless of order, so `variableA`/`variableB` may be swapped.
  - `MOOD_COMPLETION`, for each `habitId`: the target is `"habit_$habitId"`. It counts as detected when the pair `{mood, habit_<id>}` exists, its `coefficient > 0`, and its `pValue` is not null and below `ALPHA`. A missing pair counts as not detected.
  - `LOW_MOOD_SPEND`: the target is `"expense_total"`, using the pair `{mood, expense_total}` with `coefficient < 0` and `pValue < ALPHA`.
- **Apriori.** A match is a rule whose item set `setOf(antecedent.first(), consequent.first())` equals the expected set.
  - `MOOD_COMPLETION`, per habit: `{mood_high, habit_<id>_done}` or `{mood_low, habit_<id>_miss}`.
  - `LOW_MOOD_SPEND`: `{mood_low, spend_high}` or `{mood_high, spend_low}`.
- `**toQualityMetrics**` keys:
  - `moodCompletionDetected`, `moodCompletionPlanted`
  - `lowMoodSpendDetected` (0.0 or 1.0), `lowMoodSpendPlanted` (1.0)

### C2. JVM tests: new `app/src/test/java/com/azizov/habitsense/domain/ai/evaluation/PlantedEffectEvaluatorTest.kt`

All use hand-built `CorrelationInsight`s with `habitIds = listOf(1L, 2L)`.

- **Spearman:**
  - `mood`/`habit_1` with coefficient 0.3 and p 0.01 is detected.
  - The same pair with p 0.2 is not detected, and neither is coefficient -0.3 with p 0.01.
  - `habit_2` with no pair is not detected, so `moodCompletionDetected` is 1.0 and `moodCompletionPlanted` is 2.0.
  - The swapped order (`variableA = "habit_1"`, `variableB = "mood"`) is detected.
  - `mood`/`expense_total` with coefficient -0.2 and p 0.001 sets `lowMoodSpendDetected` to 1.0.
  - A pair with `pValue == null` is not detected.
- **Apriori:**
  - `mood_high → habit_1_done` and the reverse `habit_1_done → mood_high` are both detected.
  - `mood_high → habit_1_miss` is not detected.
  - `spend_high → mood_low` gives `LOW_MOOD_SPEND` detected.
  - An empty rule list detects nothing.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase D: Device evaluation test

### D1. New [app/src/androidTest/java/com/azizov/habitsense/support/ExperimentRunExport.kt](app/src/androidTest/java/com/azizov/habitsense/support/ExperimentRunExport.kt)

Move the body of `PredictionEvaluationInstrumentedTest.exportExperimentRunsCsv()` (lines ~267-281) here, so both evaluation tests share it:

```kotlin
object ExperimentRunExport {
    /**
     * Writes "<baseName>.csv" to experiment_exports and a timestamped copy to the phone's Downloads/HabitSense
     * (that copy survives the uninstall at the end of connectedDebugAndroidTest). Logs both paths under [tag].
     */
    fun export(context: Context, runs: List<ExperimentRunEntity>, baseName: String, tag: String)
}
```

- Keep the existing comment about why the copy gets a unique timestamped name, and keep the delete-after-copy behaviour.
- [PredictionEvaluationInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt): `exportExperimentRunsCsv()` becomes `ExperimentRunExport.export(context, database.experimentRunDao().getAllChronological(), "experiment_runs", TAG)`. File names and log lines must stay the same as today.

### D2. New [app/src/androidTest/java/com/azizov/habitsense/ClusteringCorrelationEvaluationInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/ClusteringCorrelationEvaluationInstrumentedTest.kt)

`setUp` and `tearDown` work like `PredictionEvaluationInstrumentedTest`: in-memory Room, `DailyDataRepository`, `SyntheticDataGenerator`, and `StrategyExecutor(dao, PerformanceProbe(AndroidMemorySampler))`. The tag is `"HabitSenseEval4"`.

Scenarios (a private data class `Scenario(name: String, configure: (SyntheticDataConfig) -> SyntheticDataConfig)`):

| name | config change |
|---|---|
| `full` | none |
| `no-mood-completion` | `moodLinkedCompletionStrength = 0f` |
| `no-low-mood-spend` | `expenseLowMoodBoost = 0f` |

Test `clusteringAndCorrelationTables_logPlantedEffectRecovery`, for each scenario and each seed in 101..110:

1. Generate data with `SyntheticDataConfig(seed, "2026-01-01", "2026-12-31", profile = ENRICHED, clearExistingData = true)` passed through `scenario.configure`. Then take `habitIds = getHabitIds()` and `dailyRange = buildDailyDataRange(...)`.
2. **Correlation,** for both analyzers: `SpearmanCorrelationAnalyzer()` (mode `BASELINE`) and `AprioriCorrelationAnalyzer()` (mode `COMPLEX`). Call `executeAndLog` with:
   - `ExperimentContext(task = CORRELATION, strategyName/Version from the analyzer, mode, featureSchemaVersion = 0, inputStartDate = "2026-01-01", inputEndDate = dailyRange.last().dateString, inputDayCount = dailyRange.size, habitCount = habitIds.size, parameters = mapOf("scenario" to name, "moodLinkedCompletionStrength" to ..., "expenseLowMoodBoost" to ...), runLabel = "corr-$name-seed-$seed")`;
   - `qualityOf` = `PlantedEffectEvaluator.scoreSpearman` or `scoreApriori`, then `.toQualityMetrics()`.
   - Keep each score map in memory for the summary.
3. **Clustering,** only for the `full` scenario: `HeuristicDayClusterer()` (`BASELINE`, schema 0) and `KMeansDayClusterer()` (`COMPLEX`, schema `ClusteringFeatureSchema.VERSION`).
   - Call `executeAndLog` with task `DAY_CLUSTERING`, `runLabel = "cluster-seed-$seed"`, and `qualityOf = { ClusteringQuality.evaluate(it, dailyRange).toQualityMetrics() }`.
   - Keep each `ClusteringQualityResult` and the K-Means `iterations`/`converged` for the summary.

Logging under `HabitSenseEval4`:

- One line per seed, scenario and method: detected/planted counts per effect. For clustering: silhouette, largest label share, the label shares, and for K-Means its iterations.
- **Correlation summary:** one line per scenario and method.
  - `MOOD_COMPLETION`: total detected / total planted over the 10 seeds.
  - `LOW_MOOD_SPEND`: the number of seeds where it was detected, out of 10.
  - Lines from the `full` scenario read as detection rates. The control line for the switched-off effect reads as a false-detection rate.
- **Clustering summary:** one line per method, with mean and SD of silhouette (`MetricSummaries.summarize` on floats), the mean largest label share, and the mean share of each heuristic label. For K-Means also the mean iterations and how many runs converged, out of 10.

Assertions, structural only:

- `getByTask("CORRELATION").size == 60` (3 scenarios x 10 seeds x 2 methods).
- `getByTask("DAY_CLUSTERING").size == 20`.
- Every row has `fallbackUsed == false`, `executionTimeNs > 0` and non-null `qualityMetricsJson`.
- Every silhouette that isn't null lies in [-1, 1].
- Every K-Means run has `converged == true`.

Export after the assertions, with `ExperimentRunExport.export(context, getAllChronological(), "cluster_correlation_runs", TAG)`.

**Check:** `./gradlew :app:compileDebugAndroidTestKotlin --offline` passes and the JVM tests still pass.

---

## Phase E: Run and record

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:connectedDebugAndroidTest --offline
adb logcat -d -s HabitSenseEval4
adb logcat -d -s HabitSenseEval
./gradlew :app:lintDebug
```

- All JVM and device tests pass.
- Lint reports only the existing `NewApi` error in `DownloadsDatasetExporter.kt` (step 5).
- The `HabitSenseEval` prediction summary must still match Step 3 exactly (TFLite 0.6496 / 0.6793 / 0.1371), which confirms the export refactor changed nothing else.
- Record the `HabitSenseEval4` summary lines for the docs.

## Phase F: Docs

- [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md): add a section "Evaluation (clustering and correlation)" containing:
  - the three scenarios, and that the detection rules give a false-detection rate in the control runs;
  - the detection rules, with Spearman's p-value method;
  - the clustering metrics, all computed in the same standardized space;
  - the limitation that weekday and streak effects are not representable by either method;
  - the run command and the `cluster_correlation_runs_<timestamp>.csv` location in the phone's Downloads;
  - the measured summary table from Phase E.
- Update the "What androidTest proves today" text, which still says clustering and correlation have no quality tables.
- [.cursor/rules/habitsense-thesis-project.mdc](.cursor/rules/habitsense-thesis-project.mdc): extend the Evaluation bullet. Clustering is scored by silhouette in the shared standardized space. Correlation is scored by planted-effect recovery with control runs, and Spearman pairs carry `pValue` and `sampleSize`.