---
name: "Step 4: Insights tab"
overview: "Insights takes one snapshot (habits plus buildDailyDataRange ending yesterday) for a 30/90/180/All range and runs predict, cluster, and correlate for the selected mode on Dispatchers.Default through a new InsightsPipeline. It shows predictions for today, day-type shares, and the top relationships. A debug-only \"Log thesis run\" button sends the same inputs through StrategyExecutor (3 rows, runLabel insights-manual). No Room schema, strategy, or feature-builder changes."
todos:
  - id: "repo"
    content: "Add MoodLogDao/ExpenseLogDao getEarliestDate, plus DailyDataRepository getHabits and getEarliestDateString, with one repository test"
    status: pending
  - id: "pipeline"
    content: "Create domain/ai/InsightsPipeline.kt with InsightsInput, InsightsResult, run, and runAndLog using the per-task featureSchemaVersion"
    status: pending
  - id: "vm"
    content: "Rewrite InsightsViewModel: range enum, state, events, load() on Dispatchers.Default, mapping, and the LogThesisRun guard"
    status: pending
  - id: "labels"
    content: "Create ui/insights/InsightsLabels.kt with variableLabel and itemLabel"
    status: pending
  - id: "screen"
    content: "Rewrite InsightsScreen with chips, caption and Refresh, three SectionCards, and the debug-only log button; pass showLogRun from HabitSenseApp"
    status: pending
  - id: "test"
    content: "Create InsightsPipelineInstrumentedTest with the 4 cases"
    status: pending
  - id: "docs"
    content: "Update PIPELINE_OVERVIEW.md: Insights paragraph, pipeline and logging, repository list, androidTest row"
    status: pending
  - id: "verify"
    content: "Run build, lint, the two instrumented test classes, and the manual device checks; confirm a scoped diff"
    status: pending
isProject: false
---

# Step 4: Insights tab

## Scope
- Files that change:
  - [MoodLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/MoodLogDao.kt), [ExpenseLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/ExpenseLogDao.kt): one `MIN` query each, no schema change
  - [DailyDataRepository.kt](app/src/main/java/com/azizov/habitsense/data/repository/DailyDataRepository.kt): `getHabits`, `getEarliestDateString`
  - New `app/src/main/java/com/azizov/habitsense/domain/ai/InsightsPipeline.kt`
  - [InsightsViewModel.kt](app/src/main/java/com/azizov/habitsense/ui/insights/InsightsViewModel.kt), [InsightsScreen.kt](app/src/main/java/com/azizov/habitsense/ui/insights/InsightsScreen.kt), new `ui/insights/InsightsLabels.kt`
  - [HabitSenseApp.kt](app/src/main/java/com/azizov/habitsense/ui/navigation/HabitSenseApp.kt): pass `showLogRun = isDebuggable`
  - New `app/src/androidTest/java/com/azizov/habitsense/InsightsPipelineInstrumentedTest.kt`; one case added to `DailyDataRepositoryWriteInstrumentedTest`
  - [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md)
- Must stay untouched:
  - Entities and `HabitSenseDatabase` (version 2)
  - All strategy classes, `StrategyFactory`, `StrategyExecutor`, `ExperimentContext`, feature builders, `FeatureSchema.kt`
  - `HabitSenseApplication.kt`, Today, Domains, the debug day screen, and `ui/common`
- Strategies and `executeAndLog` run only inside `withContext(Dispatchers.Default)`. `StrategyExecutor` runs only from the debug button, never on screen open, range change, or mode change.

```mermaid
flowchart LR
    VM[InsightsViewModel] -->|"getHabits, getEarliestDateString, buildDailyDataRange"| Repo[DailyDataRepository]
    VM -->|"Dispatchers.Default"| Pipe[InsightsPipeline]
    Pipe -->|"run"| Factory["StrategyFactory strategies"]
    Pipe -->|"runAndLog, debug button only"| Exec[StrategyExecutor]
    Exec --> Runs[(experiment_runs)]
    VM -->|"state = state.copy"| Screen[InsightsScreen]
```

## 1. DAO and repository
- `MoodLogDao`: `@Query("SELECT MIN(dateString) FROM mood_logs") suspend fun getEarliestDate(): String?`
- `ExpenseLogDao`: `@Query("SELECT MIN(dateString) FROM expense_logs") suspend fun getEarliestDate(): String?`
- `DailyDataRepository`:
```kotlin
suspend fun getHabits(): List<HabitEntity> = habitDao.getAll()

suspend fun getEarliestDateString(): String? = listOfNotNull(
    habitDao.getAll().minOfOrNull { it.createdAtDateString },
    moodLogDao.getEarliestDate(),
    expenseLogDao.getEarliestDate()
).minOrNull()
```
- Habit logs are not checked: `setHabitCompletion` rejects logs before the habit's creation date, so the habits' minimum covers them. Returns `null` on an empty database.
- Add test `getEarliestDateString_returnsMinAcrossTables` to `DailyDataRepositoryWriteInstrumentedTest`: `null` when empty; with habit `2026-01-05`, mood `2026-01-03`, and expense `2026-01-04`, it returns `2026-01-03`.

## 2. `domain/ai/InsightsPipeline.kt`
```kotlin
data class InsightsInput(
    val mode: StrategyMode,
    val dailyData: List<DailyData>,
    val habitIds: List<Long>,
    val targetDateString: String
) {
    init {
        require(dailyData.isNotEmpty()) { "dailyData must not be empty" }
        require(dailyData.last().dateString < targetDateString) { "history must end before targetDateString" }
    }
    val startDate: String get() = dailyData.first().dateString
    val endDate: String get() = dailyData.last().dateString
}

data class InsightsResult(
    val prediction: HabitPredictionInsight,
    val clusters: DayClusterInsight,
    val correlations: CorrelationInsight
)

data class LoggedInsightsResult(val result: InsightsResult, val runIds: List<Long>)

class InsightsPipeline(
    private val strategyFactory: StrategyFactory,
    private val strategyExecutor: StrategyExecutor
) {
    fun run(input: InsightsInput): InsightsResult
    suspend fun runAndLog(input: InsightsInput, runLabel: String): LoggedInsightsResult
}
```
- `run` uses the strategy call shape from the doc:
  - `strategyFactory.habitPredictor(mode).predict(dailyData, targetDateString, habitIds)`
  - `strategyFactory.dayClusterer(mode).cluster(dailyData, habitIds)`
  - `strategyFactory.correlationAnalyzer(mode).analyze(dailyData, habitIds)`
  - It is synchronous and writes nothing.
- `runAndLog` makes three `strategyExecutor.executeAndLog(context) { <same call> }` calls in the order predict, cluster, correlate, and returns their `runId`s in that order. Every `ExperimentContext` gets:
  - `strategyName` and `strategyVersion` from the strategy instance, and `mode = input.mode`
  - `inputStartDate = startDate`, `inputEndDate = endDate`, `inputDayCount = dailyData.size`, `habitCount = habitIds.size`
  - `runLabel` as passed in
  - for prediction only, `parameters = mapOf("targetDate" to targetDateString)`
  - no `qualityOf`, since there is no ground truth on device
- `featureSchemaVersion` must match the existing evaluation tests:
  - `HABIT_PREDICTION`: `HabitPredictionFeatureSchema.VERSION` if COMPLEX, else `0`. A TFLite fallback still logs the schema version; `ExperimentOutputSummarizer` records `fallbackUsed`.
  - `DAY_CLUSTERING`: `ClusteringFeatureSchema.VERSION` if COMPLEX (K-Means), else `0`.
  - `CORRELATION`: `0` for both modes.
- Never close the predictor; `StrategyFactory` owns it.

## 3. `InsightsViewModel.kt`
Constructor and `Factory` are unchanged. Remove the `@Suppress`. Add `private val pipeline = InsightsPipeline(strategyFactory, strategyExecutor)`.
```kotlin
enum class InsightsRange(val days: Int?, val label: String) {
    DAYS_30(30, "30 days"), DAYS_90(90, "90 days"), DAYS_180(180, "180 days"), ALL(null, "All")
}

data class PredictionItem(val habitName: String, val probabilityPercent: Int, val predictedComplete: Boolean)
data class DayTypeItem(val label: String, val dayCount: Int, val sharePercent: Int)
data class RelationshipItem(val title: String, val detail: String)

data class InsightsState(
    val strategyMode: StrategyMode = StrategyMode.BASELINE,
    val range: InsightsRange = InsightsRange.DAYS_90,
    val startDate: String = "",
    val endDate: String = "",
    val targetDate: String = "",
    val hasData: Boolean = false,
    val predictionStrategy: String = "",
    val predictionUsedFallback: Boolean = false,
    val predictions: List<PredictionItem> = emptyList(),
    val clusterStrategy: String = "",
    val clusterDetail: String? = null,
    val dayTypes: List<DayTypeItem> = emptyList(),
    val correlationStrategy: String = "",
    val relationships: List<RelationshipItem> = emptyList(),
    val isLoading: Boolean = true,
    val isLogging: Boolean = false,
    val logMessage: String? = null,
    val errorMessage: String? = null
)

sealed class InsightsEvent {
    data class SelectStrategyMode(val mode: StrategyMode) : InsightsEvent()
    data class SelectRange(val range: InsightsRange) : InsightsEvent()
    data object Refresh : InsightsEvent()
    data object ScreenResumed : InsightsEvent()
    data object LogThesisRun : InsightsEvent()
    data object DismissError : InsightsEvent()
}
```
Private fields, which are not UI state: `loadJob: Job?`, plus `lastInput: InsightsInput?` and `lastHabitNames: Map<Long, String>` holding the inputs behind what is shown.

`init { load() }`.

`private fun load()`:
1. `val today = DateStringUtils.format(LocalDate.now())`, `val end = DateStringUtils.minusDays(today, 1)`.
2. `state = state.copy(isLoading = true, endDate = end, targetDate = today, logMessage = null)`, then `loadJob?.cancel()`.
3. In `loadJob = viewModelScope.launch { ... }`, put all work in `withContext(Dispatchers.Default)`:
   - `val habits = dailyDataRepository.getHabits()`.
   - `start`: for `ALL`, `getEarliestDateString()?.takeIf { it <= end }`; otherwise `DateStringUtils.minusDays(end, range.days - 1L)`.
   - If `start == null`, the result is "no data".
   - Else `val days = buildDailyDataRange(start, end)`. If `days.none { it.activeHabitIds.isNotEmpty() || it.mood != null || it.expenseCount > 0 }`, the result is "no data", and strategies are not run on empty days.
   - Else `val input = InsightsInput(state.strategyMode, days, habits.map { it.id }, today)` and `pipeline.run(input)`.
4. Back on Main:
   - "No data": `state.copy(isLoading = false, hasData = false, startDate = start ?: end, predictions = emptyList(), dayTypes = emptyList(), relationships = emptyList())` and `lastInput = null`.
   - Otherwise: `lastInput = input`, `lastHabitNames = habits.associate { it.id to it.name }`, then `state.copy` with the mapped fields from step 5, `hasData = true`, and `isLoading = false`.
5. Catch `CancellationException` and rethrow it. Catch any other `Exception` and set `isLoading = false, errorMessage = e.message ?: "Could not run insights"`. This is broader than Today because TFLite or native failures must not crash the tab.
6. Cancelling `loadJob` drops stale results, because `withContext` checks cancellation when it returns.

Mapping (private functions in the VM; formatting only, no scoring):
- Predictions:
  - Keep only habits with `createdAtDateString <= today`, using the names map.
  - `PredictionItem(name, (probabilityComplete * 100).roundToInt(), predictedComplete)`, sorted by `probabilityPercent` ascending so the least likely habits come first.
  - Use `predictedComplete` exactly as the strategy returned it; never re-threshold.
  - `predictionStrategy = "${insight.strategyName} ${insight.strategyVersion}"` and `predictionUsedFallback = insight.fallbackHabitIds.isNotEmpty()`.
- Day types:
  - Group `assignments` by `label` into `DayTypeItem(label, count, count * 100 / total)`, sorted by count descending.
  - For K-Means: `clusterDetail = "k = ${clusterCount}, iterations = $iterations, converged = $converged"`. For heuristic: `null`.
- Relationships, at most 5:
  - Spearman: `pairwiseCorrelations` sorted by `abs(coefficient)` descending, then `take(5)`. Title: `"${variableLabel(a)} ↔ ${variableLabel(b)}"`. Detail: `"${strengthLabel}, ρ = %.2f, p = %.3f, n = $sampleSize"`, with `p = n/a` when `pValue == null`.
  - Apriori: `associationRules.take(5)` (already sorted by lift). Title: `"${antecedent.joinToString { itemLabel(it) }} → ${consequent.joinToString { itemLabel(it) }}"`. Detail: `"support %.2f, confidence %.2f, lift %.2f"`.
  - `correlationStrategy` is the name plus version.

`onEvent`:
- `SelectStrategyMode`: if it's the same mode, return; otherwise `copy(strategyMode = mode)` and `load()`.
- `SelectRange`: if it's the same range, return; otherwise `copy(range = range)` and `load()`.
- `Refresh`: `load()`.
- `ScreenResumed`: if `DateStringUtils.minusDays(DateStringUtils.format(LocalDate.now()), 1) != state.endDate`, `load()`. Otherwise nothing happens, so ordinary tab visits do not re-run the strategies.
- `LogThesisRun`:
  - If `state.isLogging || state.isLoading`, return. Also return if `lastInput == null`.
  - Set `copy(isLogging = true, logMessage = null)`, then launch.
  - Run `withContext(Dispatchers.Default) { pipeline.runAndLog(input, RUN_LABEL) }` with `RUN_LABEL = "insights-manual"`.
  - On success: `logMessage = "Logged ${runIds.size} runs: ${runIds.joinToString()}"`.
  - On error (same catch rules as `load`): `errorMessage`.
  - In `finally`: `isLogging = false`.
  - Displayed results are not replaced.
- `DismissError`: `copy(errorMessage = null)`.

## 4. `ui/insights/InsightsLabels.kt`
Pure display helpers, marked `internal`:
```kotlin
internal fun variableLabel(variable: String, habitNames: Map<Long, String>): String
internal fun itemLabel(item: String, habitNames: Map<Long, String>): String
```
- `variableLabel` mapping:
  - `mood` becomes "Mood", `expense_total` becomes "Daily spend", `expense_count` becomes "Purchases", `habit_completion_rate` becomes "Habit completion".
  - `habit_<id>` becomes the habit's name, or "Habit #<id>" if it was deleted.
  - Anything else is returned unchanged.
- `itemLabel` mapping:
  - `habit_<id>_done` becomes "<name> done", and `habit_<id>_miss` becomes "<name> missed".
  - `mood_high`, `mood_mid`, and `mood_low` become "High mood", "Medium mood", and "Low mood".
  - `spend_high` and `spend_low` become "High spend" and "Low spend".
  - Anything else is returned unchanged.
- The VM calls these with `lastHabitNames`.

## 5. `InsightsScreen.kt`
- Signature: `fun InsightsScreen(modifier: Modifier = Modifier, showLogRun: Boolean = false, viewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.Factory))`.
- `HabitSenseApp.kt`: `InsightsScreen(showLogRun = isDebuggable)`.
- `LifecycleResumeEffect(Unit) { viewModel.onEvent(InsightsEvent.ScreenResumed); onPauseOrDispose { } }`.
- Layout: `Column(verticalScroll, padding 16.dp, spacedBy(16.dp))`.
  1. Error text with Dismiss, as now.
  2. Mode `ChoiceChipRow` (existing) and range `ChoiceChipRow(InsightsRange.entries, state.range, { it.label }) { onEvent(SelectRange(it)) }`.
  3. Caption `"${state.startDate} – ${state.endDate}"`, plus a `TextButton("Refresh")` that sends `Refresh`.
  4. If `isLoading`: a `CircularProgressIndicator`. The chips stay visible above it.
  5. Else if `!hasData`: `EmptyState("Not enough data", "Insights use days up to yesterday. Log a few days first.")`.
  6. Else three `SectionCard`s:
     - "Today's predictions": the `predictionStrategy` caption, plus "Fallback: fewer than 7 days of history" when `predictionUsedFallback`. Then one row per item: name, `"$probabilityPercent%"`, and "Likely" or "Unlikely". If the list is empty: `EmptyState("No habits", "Add a habit on Today.")`.
     - "Day types": the `clusterStrategy` caption and `clusterDetail` if present. Then rows of "label: dayCount days (sharePercent%)".
     - "Relationships": the `correlationStrategy` caption. Then rows with `title` (bodyMedium) and `detail` (bodySmall). If the list is empty: `EmptyState("No relationships found", "Try a longer range.")`.
  7. If `showLogRun`: `OutlinedButton("Log thesis run", enabled = state.hasData && !state.isLoading && !state.isLogging)` sending `LogThesisRun`, then `logMessage` text if set.
- The screen imports only `StrategyMode` from `domain/ai`. No Room, `DailyData`, strategy classes, or `LocalDate`.

## 6. Instrumented test: `InsightsPipelineInstrumentedTest`
- Setup:
  - In-memory Room, built like `DataLayerSafetyInstrumentedTest`. `StrategyFactory(context)` is closed in `@After`, and `StrategyExecutor(database.experimentRunDao())`.
  - Seed through the repository: 2 habits created `2026-01-01`. For 30 days (`01-01`..`01-30`), alternate completion, set mood `(day % 5) + 1`, and add an expense on even days.
  - `days = buildDailyDataRange("2026-01-01", "2026-01-30")`, `target = "2026-01-31"`.
- Tests:
  1. `run_baseline_returnsAllThreeAndWritesNothing`:
     - `prediction.targetDateString == target` with 2 predictions.
     - `clusters.assignments.size == 30`.
     - Strategy names are `MovingAverage`, `HeuristicRules`, `SpearmanRank`.
     - `experimentRunDao().getAll()` is empty.
  2. `runAndLog_complex_logsThreeRowsWithSchemaVersions`:
     - 3 `runIds`, 3 rows, all with `runLabel == "insights-manual"` and `strategyMode == "COMPLEX"`.
     - `featureSchemaVersion` by `taskType`: `HabitPredictionFeatureSchema.VERSION`, `ClusteringFeatureSchema.VERSION`, and `0`.
  3. `runAndLog_baseline_logsSchemaZero`: all three rows have `featureSchemaVersion == 0`.
  4. `input_targetNotAfterHistory_throws`: target `2026-01-30` throws `IllegalArgumentException`.

## 7. Docs ([docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md))
- Add an **Insights tab** paragraph covering:
  - The range chips 30 / 90 / 180 / All (default 90). All starts at `getEarliestDateString()`, and every window ends yesterday.
  - One snapshot (`getHabits`, `buildDailyDataRange`) runs on `Dispatchers.Default` on open, on mode or range change, on Refresh, and after midnight on resume. It does not re-run on every tab visit.
  - Predictions are for today, with history strictly before it, and show the strategy's own `predictedComplete`. A TFLite fallback is flagged.
  - Day types are label shares; K-Means also shows k, iterations, and convergence.
  - Relationships are the top 5 Spearman pairs by |ρ| or the top 5 Apriori rules by lift.
  - When no day in the window has a habit, mood, or expense, nothing runs.
- Document `InsightsPipeline` (`run` writes nothing; `runAndLog` writes 3 rows), plus the `featureSchemaVersion` per task and mode.
- Document the debug-only "Log thesis run" button (`runLabel = insights-manual`). It is the only app path that writes `experiment_runs`.
- Add `getHabits` and `getEarliestDateString` to the repository list.
- Add an `InsightsPipelineInstrumentedTest` row to "What androidTest proves today".

## 8. Verification
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.InsightsPipelineInstrumentedTest,com.azizov.habitsense.DailyDataRepositoryWriteInstrumentedTest
./gradlew :app:installDebug
```
Manual checks on device, adding past data with the debug day screen:
1. An empty database shows "Not enough data", and the chips still work.
2. With about 10 past days logged, all three cards appear. Switching to Complex shows TFLite (no fallback once there are 7 or more days in the window), K-Means detail, and Apriori rules.
3. Switching tabs and coming back does not show the spinner or re-run anything. Refresh does.
4. "Log thesis run" adds exactly 3 rows. Pull `experiment_runs` or check the message ids. A second tap during logging does nothing.
5. With All selected, the caption starts at the earliest logged date.
- `git diff --stat` lists only the files in Scope.
