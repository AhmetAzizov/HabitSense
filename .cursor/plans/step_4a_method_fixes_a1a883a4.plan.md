---
name: Step 4a method fixes
overview: "Step 4a: correct the clustering and correlation methods before evaluating them in 4b. Apriori gets per-rule denominators over days where the rule's variables were observed and a minLift filter. Heuristic and Apriori share one run-median high-spend threshold. K-Means gets 4 standardized behaviour features (schema v2), seeded k-means++, a real convergence break, and exposes centroids, inertia and iteration count. Spearman uses pairwise deletion for missing mood and skips the inflated completion-rate pairs. The generator's expense cap is fixed so a boost-0 control run works, with identical data at the default config."
todos:
  - id: phase-a
    content: "Phase A: generator expense cap max(1, boost) + SpendThreshold helper + JVM tests"
    status: pending
  - id: phase-b
    content: "Phase B: Heuristic uses run-median spend; Apriori per-rule observed-day denominators, minLift 1.1, same-variable skip, sampleSize; tests"
    status: pending
  - id: phase-c
    content: "Phase C: Spearman pairwise deletion for mood, skip completion-rate vs habit pairs, sampleSize; tests"
    status: pending
  - id: phase-d
    content: "Phase D: ClusteringFeatureSchema v2 (4 dims), buildAll/buildStandardized, K-Means seeded k-means++, real break, centroids/inertia/iterations/converged; tests"
    status: pending
  - id: phase-e
    content: "Phase E: summarizer cluster details, pipeline device test update, docs and rule file"
    status: pending
  - id: phase-f
    content: "Phase F: JVM, device, lint; confirm Step 3 evaluation numbers unchanged"
    status: pending
isProject: false
---

# Clustering and correlation method fixes (step 4a of 5)

## Rules for the implementer

- Do not edit this plan file. Touch only the files listed here.
- **Do not run `git commit`, `git push`, `git add`, `git stash`, `git reset` or any other command that changes git state.** Leave everything uncommitted. When done, list the changed and new files and suggest a commit message without `.idea/*`.
- Do not change thresholds, seeds or test expectations to make a failing test pass. If a test fails for a reason this plan didn't anticipate, stop and report.
- Prefer the smallest change that meets each item. No new abstractions beyond those named here.
- Gradle needs `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`. Run JVM tests with `--offline`. Run lint without `--offline`.
- Work in phase order. Each phase ends with a check that must pass before the next phase starts.

## Agreed decisions

- **K-Means features (`ClusteringFeatureSchema` v2):** 4 behaviour features: mood, expense total, expense count, active-habit completion rate.
  - A missing mood is imputed with the run's mean logged mood, or 3 if no mood is logged in the run.
  - Features are z-score standardized per run.
  - `mood_missing` and `active_habit_count_norm` are dropped.
- **K-Means k:** fixed at 4 (default unchanged).
- **Apriori:** still mines 1-to-1 rules. New `minLift` filter, default 1.1.
- **High-spend threshold:** the median daily `expenseTotal` of the input range. Heuristic and Apriori share one helper, and high spend means `expenseTotal > median`.
- **Generator default output must not change.** The Step 3 training data and the evaluation table stay valid, and Phase F checks this.
- **Out of scope (4b):** planted-effect evaluation, control runs, silhouette, p-values, label-distribution calibration, on-device quality tables, `ExperimentRunEntity` changes. `MovingAverage`, `TfliteHabitPredictor`, `HistoricalRate` and Room are not touched.

---

## Phase A: Generator expense cap and shared spend threshold

### A1. [app/src/main/java/com/azizov/habitsense/data/synthetic/SyntheticBehaviorEngine.kt](app/src/main/java/com/azizov/habitsense/data/synthetic/SyntheticBehaviorEngine.kt), `sampleExpenses` (line ~89)

Replace the cap:

```kotlin
(raw * moodStress).coerceAtMost(config.maxExpenseAmount * maxOf(1f, config.expenseLowMoodBoost))
```

- **Why:** the old cap was `maxExpenseAmount * expenseLowMoodBoost`, so boost 0 gave a cap of 0 and zeroed every expense.
- **Edge cases:**
  - With the default boost of 1.35 the cap is unchanged at 337.5, and random draws are consumed in the same order, so default data is identical.
  - With boost 0, `moodStress` is 1 and the cap is 250, so expenses fall between `minExpenseAmount` and `maxExpenseAmount`.
- Do not change anything else in the engine.

### A2. New [app/src/main/java/com/azizov/habitsense/domain/ai/SpendThreshold.kt](app/src/main/java/com/azizov/habitsense/domain/ai/SpendThreshold.kt)

```kotlin
package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.model.DailyData

/** Shared high-spend rule for HeuristicDayClusterer and AprioriCorrelationAnalyzer. */
object SpendThreshold {
    /** Median of daily expenseTotal over [dailyData] (days with no expenses count as 0.0); 0.0 when empty. */
    fun highSpendThreshold(dailyData: List<DailyData>): Double

    /** A day is high-spend when its total is strictly above [threshold]. */
    fun isHighSpend(day: DailyData, threshold: Double): Boolean = day.expenseTotal > threshold
}
```

- Median: sort the totals; for an odd count take the middle value, for an even count the mean of the two middle values.
- A single-day input has median = its own total, so that day is never high-spend. Document this in the KDoc.

### A3. JVM tests

- New `app/src/test/java/com/azizov/habitsense/domain/ai/SpendThresholdTest.kt`:
  - empty list gives 0.0;
  - `[0, 100, 200]` gives 100.0;
  - `[0, 100, 200, 300]` gives 150.0;
  - `isHighSpend` is strict: a total equal to the threshold is false, threshold + 0.01 is true.
- [app/src/test/java/com/azizov/habitsense/data/synthetic/SyntheticBehaviorEngineTest.kt](app/src/test/java/com/azizov/habitsense/data/synthetic/SyntheticBehaviorEngineTest.kt): build the engine the way the existing helper `simulateMoodsWithEngine` does (empty habit list, `moodLogProbability = 1f`, `expenseDayProbability = 1f`, 365 days from 2026-01-01).
  - `enriched_zeroLowMoodBoost_keepsExpensesInConfiguredRange`: `expenseLowMoodBoost = 0f`. Every amount is between `minExpenseAmount` and `maxExpenseAmount`, and at least one amount is above 0.
  - `enriched_lowMood_raisesMeanDailySpend`: default boost, seeds 1..5. The mean daily total on mood <= 2 days is greater than on mood >= 3 days, for every seed.
  - `enriched_defaultBoost_capUnchanged`: default config. No single amount exceeds `maxExpenseAmount * 1.35`.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase B: Heuristic clusterer and Apriori

### B1. [app/src/main/java/com/azizov/habitsense/domain/ai/baseline/BaselineStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/baseline/BaselineStrategies.kt), `HeuristicDayClusterer`

- `strategyVersion = "2.0"`.
- At the start of `cluster`, compute `val spendThreshold = SpendThreshold.highSpendThreshold(dailyData)`.
- Rules, in the same order as today:
  - `BalancedDay`: `mood >= 4 && !SpendThreshold.isHighSpend(day, spendThreshold) && completionRate >= 0.7f`
  - `StressedSpendingDay`: `mood <= 2 || SpendThreshold.isHighSpend(day, spendThreshold)`
  - `ProductiveDay`: `completionRate >= 0.8f`
  - `MixedDay`: otherwise
- `mood = day.mood ?: 3` stays as it is for the heuristic.
- Update the KDoc: a day's label depends on the median spend of the input range.

### B2. [app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt](app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt)

- `AssociationRule`: add a last parameter `val sampleSize: Int = 0`, the number of days the rule was evaluated on.
- `CorrelationPair`: add a last parameter `val sampleSize: Int = 0`, the number of shared days.
- The defaults keep every existing constructor compiling.

### B3. [app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt), `AprioriCorrelationAnalyzer` (line ~262)

Constructor:

```kotlin
class AprioriCorrelationAnalyzer(
    private val minSupport: Float = 0.15f,
    private val minConfidence: Float = 0.6f,
    private val minLift: Float = 1.1f
) : CorrelationAnalyzer
```

Set `strategyVersion = "2.0"`.

Items and variables per day (`dayToItems(day, habitIds, spendThreshold)`):

| Item | Variable | Observed when |
|---|---|---|
| `habit_<id>_done` / `habit_<id>_miss` | `habit_<id>` | `completionFor(id) != null` |
| `mood_high` (>= 4) / `mood_mid` (3) / `mood_low` (<= 2) | `mood` | `day.mood != null` |
| `spend_high` / `spend_low` | `spend` | always |

- Spend items use `SpendThreshold.isHighSpend(day, spendThreshold)`, where `spendThreshold = SpendThreshold.highSpendThreshold(dailyData)`. This replaces the hard-coded `> 100`.
- Add `private fun variableOf(item: String): String`: `habit_<id>_done` and `habit_<id>_miss` give `habit_<id>`; `mood_*` gives `mood`; `spend_*` gives `spend`.

Algorithm (replaces the body after the empty check):

1. `transactions = dailyData.map { dayToItems(...) }`. Each day also gets the set of observed variables (`observedVariables(day, habitIds)`).
2. **Frequent items:** an item is frequent when `count(days containing item) / count(days where variableOf(item) is observed) >= minSupport`. Skip an item whose variable is never observed.
3. For each ordered pair `(antecedent, consequent)` of frequent items:
   - Skip the pair when `variableOf(antecedent) == variableOf(consequent)`. Same-variable items are mutually exclusive, for example `spend_low → spend_high`.
   - `base` = the days where both variables are observed, with `n = base.size`. Skip if `n == 0`.
   - Within `base`, count `a` (days with the antecedent), `c` (days with the consequent) and `ac` (days with both). Skip if `a == 0` or `c == 0`.
   - `support = ac / n`, `confidence = ac / a`, `lift = confidence / (c / n)`.
   - Keep the rule if `support >= minSupport && confidence >= minConfidence && lift >= minLift`, setting `sampleSize = n`.
4. Sort deterministically: `compareByDescending<AssociationRule> { it.lift }.thenBy { it.antecedent.first() }.thenBy { it.consequent.first() }`.

- `pairwiseCorrelations` stays empty.
- The KDoc should say: "mines 1-to-1 rules; support, confidence and lift use only days where both rule variables were observed".

### B4. JVM tests

- Existing Apriori tests need `minLift = 0f`; they would otherwise lose rules with lift <= 1:
  - [BaselineAndComplexStrategyTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/baseline/BaselineAndComplexStrategyTest.kt), line ~144: `AprioriCorrelationAnalyzer(minSupport = 0f, minConfidence = 0f, minLift = 0f)`.
  - [StaggeredHabitFeatureTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/StaggeredHabitFeatureTest.kt), line ~136: the same change.
- New tests in `BaselineAndComplexStrategyTest`:
  - `apriori_usesOnlyDaysWhereRuleHabitsWereActive`:
    - 4 days (2026-07-01..04), every `expenseTotal = 10.0`, so the median is 10 and every day is `spend_low`.
    - Habit 1 is active and done every day. Habit 2 is active only on days 3-4, and done on both.
    - With all thresholds 0, the rule `spend_low → habit_2_done` has support 1.0, confidence 1.0 and `sampleSize` 2.
    - The old all-days denominator would have given 0.5 and 0.5.
  - `apriori_skipsSameVariableRules`: with all thresholds 0 on mixed data, no rule has antecedent and consequent from the same variable.
  - `apriori_defaultMinLift_keepsOnlyPositiveAssociations`: with the default analyzer, every returned rule has `lift >= 1.1f`.
  - `apriori_spendItemsUseRunMedian`: 3 days with totals 0, 100 and 200 and all thresholds 0. Only the 200 day contributes a `spend_high` item. Check that `spend_high` appears only in rules whose day set supports it, or test `dayToItems` through a rule's support.
  - `heuristic_usesRunMedianSpendThreshold`:
    - 4 days with totals 0, 100, 200 and 300, mood 3, completion rate 0.5 (habit 1 done, habit 2 missed).
    - The median is 150, so the 200 and 300 days are `StressedSpendingDay` and the 0 and 100 days are `MixedDay`.
- The existing heuristic tests (`heuristicClusterer_assignsReadableLabels`, `heuristicClusterer_usesOnlyActiveHabitsForCompletionRate`, `heuristicClusterer_doesNotPenalizeADayForFutureHabits`) must pass unchanged.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase C: Spearman

### C1. [BaselineStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/baseline/BaselineStrategies.kt), `SpearmanCorrelationAnalyzer`

- `strategyVersion = "2.0"`.
- **Mood series (line ~150):** use only logged days, `dailyData.mapNotNull { day -> day.mood?.let { day.dateString to it.toFloat() } }.toMap()`. The existing `sharedDates` intersection then gives pairwise deletion.
- **Skip inflated pairs:** in the pair loop, skip when one name is `"habit_completion_rate"` and the other matches `Regex("habit_\\d+")`. Note that `"habit_completion_rate"` itself starts with `habit_`, so use the regex, not `startsWith`.
- **Sample size:** set `sampleSize = sharedDates.size` on every `CorrelationPair`.
- Everything else, including the `< 3` shared-days rule, stays as it is.

### C2. JVM tests (`BaselineAndComplexStrategyTest`)

- `spearman_usesPairwiseDeletionForMissingMood`: 10 days, with mood `null` on 3 of them. The `mood`/`expense_total` pair has `sampleSize == 7`.
- `spearman_skipsCompletionRateVsHabitPairs`: no pair combines `habit_completion_rate` with `habit_1` or `habit_2`. The `habit_1`/`habit_2` pair, if present, remains.
- `spearman_detectsMonotonicRelationship` (existing) still passes.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase D: Clustering features and K-Means

### D1. [app/src/main/java/com/azizov/habitsense/domain/model/FeatureSchema.kt](app/src/main/java/com/azizov/habitsense/domain/model/FeatureSchema.kt), `ClusteringFeatureSchema`

```kotlin
object ClusteringFeatureSchema {
    const val VERSION = 2
    const val DIMENSION = 4
    /** Imputed mood when no mood is logged anywhere in the run. */
    const val DEFAULT_MOOD = 3f

    val FEATURE_NAMES = listOf(
        "mood",
        "expense_total",
        "expense_count",
        "active_habit_completion_rate"
    )
}
```

- Remove `MOOD_MAX`, `EXPENSE_TOTAL_NORMALIZER`, `EXPENSE_COUNT_NORMALIZER` and `ACTIVE_HABIT_COUNT_NORMALIZER` from `ClusteringFeatureSchema` only. Their only remaining users are the tests updated in D4.
- `HabitPredictionFeatureSchema` is not touched.

### D2. [app/src/main/java/com/azizov/habitsense/domain/ai/feature/ClusteringFeatureBuilder.kt](app/src/main/java/com/azizov/habitsense/domain/ai/feature/ClusteringFeatureBuilder.kt)

Replace `build(day)` with:

```kotlin
class ClusteringFeatureBuilder {
    /**
     * Raw features per day in ClusteringFeatureSchema.FEATURE_NAMES order.
     * Missing mood is imputed with the mean logged mood of [days] (DEFAULT_MOOD if none is logged).
     */
    fun buildAll(days: List<DailyData>): List<FloatArray>

    /** buildAll, then z-score each column over [days] using population SD; a column with SD 0 becomes all 0f. */
    fun buildStandardized(days: List<DailyData>): List<FloatArray>
}
```

- Raw values per day:
  - `mood` (imputed), as Float;
  - `expenseTotal.toFloat()`;
  - `expenseCount.toFloat()`;
  - `activeHabitCompletionRate()`.
- An empty input returns an empty list.
- Do the mean and SD in Double, then convert to Float.

### D3. [ComplexStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt), `KMeansDayClusterer` (line ~160), plus [AiModels.kt](app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt)

`DayClusterInsight` gets these last parameters, with defaults so `HeuristicDayClusterer` stays unchanged:

```kotlin
/** Centroids in standardized feature space (ClusteringFeatureSchema order); empty for rule-based clusterers. */
val centroids: List<List<Float>> = emptyList(),
val inertia: Double? = null,
val iterations: Int? = null,
val converged: Boolean? = null
```

Constructor:

```kotlin
class KMeansDayClusterer(
    private val k: Int = 4,
    private val maxIterations: Int = 50,
    private val seed: Long = 42L,
    private val featureBuilder: ClusteringFeatureBuilder = ClusteringFeatureBuilder()
) : DayClusterer {
    init {
        require(k >= 1) { "k must be >= 1" }
        require(maxIterations >= 1) { "maxIterations must be >= 1" }
    }
```

Set `strategyVersion = "2.0"`.

`cluster`:

1. Empty input: return as today, plus `inertia = 0.0`, `iterations = 0`, `converged = true`.
2. `vectors = featureBuilder.buildStandardized(dailyData)`.
3. **Seeded k-means++ init** (`private fun initializeCentroids(vectors, k, random: Random): MutableList<FloatArray>`, with `random = Random(seed)` from `kotlin.random`):
   - The first centroid is `vectors[random.nextInt(vectors.size)]`.
   - Each next centroid is drawn with probability proportional to the squared distance to the nearest chosen centroid.
   - Stop early when the total squared distance is 0 (all remaining points duplicate a centroid). The effective `clusterCount` is then the number of centroids chosen.
   - Copy the vectors with `copyOf()`.
4. **Lloyd loop with a real break:**

```kotlin
val assignments = IntArray(vectors.size) { -1 }
var iterations = 0
var converged = false
for (iteration in 1..maxIterations) {
    iterations = iteration
    var changed = false
    // assign each vector to the nearest centroid; set changed if any assignment differs
    if (!changed) { converged = true; break }
    // recompute each centroid as the mean of its members; an empty cluster keeps its previous centroid
}
```

   - Because assignments start at -1, the first pass always counts as changed.
   - `iterations` is the number of assignment passes. `converged` is false only when `maxIterations` ran out while assignments were still changing.
5. `inertia` = the sum over days of the squared Euclidean distance to the assigned centroid, in Double.
6. Assignments: `label = "Cluster$clusterId"`, `distanceToCentroid` = Euclidean distance as now.
7. `clusterCount = centroids.size`, `centroids = centroids.map { it.toList() }`.

### D4. JVM tests

- [DailyDataFeatureVectorTest.kt](app/src/test/java/com/azizov/habitsense/domain/model/DailyDataFeatureVectorTest.kt), line ~63: `ClusteringFeatureBuilder().buildAll(listOf(day)).single()` has size `ClusteringFeatureSchema.DIMENSION`.
- [StaggeredHabitFeatureTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/StaggeredHabitFeatureTest.kt), `clusteringFeatures_ignoreHabitsThatDidNotExistYet` (line ~83):
  - Use `buildAll(timeline)`.
  - Keep the completion-rate assertions (1f for the first day, 0.5f for the second) using `cluster("active_habit_completion_rate")`.
  - Remove the `active_habit_count_norm` assertions.
  - Keep the `KMeansDayClusterer(k = 2)` assignment-count check.
- New `app/src/test/java/com/azizov/habitsense/domain/ai/feature/ClusteringFeatureBuilderTest.kt`:
  - Moods `[2, null, 4]` impute the missing one as 3.0.
  - All moods null impute `DEFAULT_MOOD`.
  - `buildStandardized`: every non-constant column has mean ~0 and population SD ~1, a constant column is all 0, and a single day gives all zeros.
- New K-Means tests in `BaselineAndComplexStrategyTest`, all with fixed seed defaults:
  - `kMeans_stopsAtConvergence`:
    - Two well-separated groups of 6 days each, k = 2.
    - `maxIterations = 2000` gives `converged == true` and `iterations < 10`.
    - The assignments equal those with `maxIterations = 50`.
  - `kMeans_isDeterministicForSameSeed`: two runs give identical assignments.
  - `kMeans_missingMoodDoesNotFormItsOwnCluster`:
    - Group A: mood 5, spend 10, all habits done. Group B: mood 1, spend 300, all missed. 8 days each, k = 2.
    - Mood is null on 2 days of each group.
    - Each cluster contains days from only one group.
  - `kMeans_duplicateVectorsReduceClusterCount`: 5 identical days with k = 4 give `clusterCount == 1`, every `clusterId == 0` and `inertia == 0.0`.
  - `kMeans_inertiaMatchesAssignedDistances`: `inertia` is approximately the sum of `distanceToCentroid²`, within 1e-3.
  - `kMeans_rejectsInvalidK`: `@Test(expected = IllegalArgumentException::class)` with `k = 0`.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes.

---

## Phase E: Run logging, device test and docs

### E1. [app/src/main/java/com/azizov/habitsense/domain/ai/experiment/ExperimentOutputSummarizer.kt](app/src/main/java/com/azizov/habitsense/domain/ai/experiment/ExperimentOutputSummarizer.kt), `DayClusterInsight` branch

- Add `"iterations"`, `"inertia"` and `"converged"` to `details`, but only when they are not null. These are Number and Boolean values, which `StrategyExecutor` already handles.
- Update [ExperimentOutputSummarizerTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/experiment/ExperimentOutputSummarizerTest.kt):
  - An insight with `iterations = 3`, `inertia = 1.5`, `converged = true` produces those three keys.
  - The heuristic-style insight, where they are null, does not.

### E2. [app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt), `heuristicClusterer_labelsMatchRuleDefinitions` (line ~276)

- Keep the two single-day checks.
- Replace the loop: cluster the whole `dailyRange` once and compute `threshold = SpendThreshold.highSpendThreshold(dailyRange)`. Assert that every day with `mood != null && mood >= 4 && !isHighSpend(day, threshold) && activeHabitCompletionRate() >= 0.7f` has the label `BalancedDay`.
- In `complexStrategies_runIncludingTfliteModel`, also assert `clusters.iterations != null && clusters.converged == true`.

### E3. Docs

- [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md):
  - In the strategies table, change "K-Means on 6-dim daily vector" to "K-Means (k=4, seeded k-means++) on 4 standardized behaviour features (ClusteringFeatureSchema v2)".
  - Describe Apriori as 1-to-1 rules with per-rule denominators and `minLift` 1.1.
  - State that high spend means above the median daily spend of the input range, shared by the heuristic and Apriori.
  - Describe Spearman's pairwise deletion and the skipped completion-rate pairs.
  - Change the `ClusteringFeatureSchema (6-dim)` mention to 4-dim v2.
- [.cursor/rules/habitsense-thesis-project.mdc](.cursor/rules/habitsense-thesis-project.mdc):
  - `ClusteringFeatureBuilder` now produces standardized 4-dim vectors (schema v2).
  - The K-Means bullet mentions seeded k-means++ and that iterations and inertia are exposed.
  - The Apriori bullet says denominators count only days where the rule's variables were observed.

---

## Phase F: Verification

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:compileDebugAndroidTestKotlin --offline
./gradlew :app:connectedDebugAndroidTest --offline
adb logcat -d -s HabitSenseEval
./gradlew :app:lintDebug
```

- All JVM and device tests pass.
- Lint reports only the existing `NewApi` error in `DownloadsDatasetExporter.kt` (step 5).
- **Regression check for the generator:** the `HabitSenseEval` summary must match the Step 3 numbers exactly:
  - TFLite balanced accuracy 0.6496, AUC 0.6793, Brier 0.1371, predicted-complete share 0.6367;
  - MovingAverage 0.5359 / 0.6488 / 0.1541;
  - HistoricalRate 0.5024 / 0.5418 / 0.1471.
  - Any difference means default synthetic data changed. Stop and report.
- Confirm `rg -n "EXPENSE_COUNT_NORMALIZER|ACTIVE_HABIT_COUNT_NORMALIZER|> 100\b" app/src` returns no clustering or Apriori hits.