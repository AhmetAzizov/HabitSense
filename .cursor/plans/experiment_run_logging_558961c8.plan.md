---
name: Experiment run logging
overview: "Make StrategyExecutor rows usable for the thesis cost comparison: nanosecond timing, used-heap and native-heap memory instead of heap capacity, task/mode/data-size/quality/fallback fields on ExperimentRunEntity (destructive Room reset to v2), visible per-habit TFLite fallback, CSV export, and an on-device latency table."
todos:
  - id: probe
    content: Add MemorySampler (JVM + Android), rewrite PerformanceProbe as a class with ns timing and signed used/native heap deltas, update PerformanceMetrics and StrategyExecutionResult.runId
    status: pending
  - id: fallback
    content: Add HabitPredictionInsight.fallbackHabitIds, populate it in TfliteHabitPredictor (partial and full fallback), and count it in HabitPredictionEvaluator
    status: pending
  - id: context-summary
    content: Add StrategyTask + validated ExperimentContext and ExperimentOutputSummarizer (no org.json)
    status: pending
  - id: room
    content: Replace ExperimentRunEntity fields, add DAO queries, bump DB to version 2 with fallbackToDestructiveMigration(dropAllTables = true)
    status: pending
  - id: executor
    content: Rewrite StrategyExecutor.executeAndLog(context, qualityOf, block) with JSON edge cases; wire AndroidMemorySampler in HabitSenseApplication; add PredictionMetricsResult.toQualityMetrics()
    status: pending
  - id: csv
    content: Add ExperimentRunCsvExporter with RFC 4180 quoting
    status: pending
  - id: jvm-tests
    content: "Add/extend JVM tests: PerformanceProbe, ExperimentContext, ExperimentOutputSummarizer, evaluator partial fallback, toQualityMetrics, CSV exporter"
    status: pending
  - id: device-tests
    content: Update StrategyPipelineInstrumentedTest executor test; extend PredictionEvaluationInstrumentedTest with latency and quality runs, CSV export and latency summary
    status: pending
  - id: docs-verify
    content: Update docs/PIPELINE_OVERVIEW.md, run JVM and device suites, confirm no executionTimeMs/memoryDeltaKb references remain
    status: pending
isProject: false
---

# Experiment run logging (step 2, part 2)

## Goal

Every `experiment_runs` row must say: which task, which strategy and mode, which strategy actually answered (fallback), how much data went in, how long it took in nanoseconds, how much memory it used, and (when known) how good the result was. Rows must be exportable as CSV, because the database is reset on schema changes.

## Decisions already made (do not revisit)

- **No Room migration.** Bump the database to version 2 with a destructive fallback. Thesis numbers come from reproducible synthetic runs, and exported CSV files are the record. Re-seed the phone afterwards with the existing `MainActivity` button.
- **Drop the old metric columns.** `executionTimeMs` and `memoryDeltaKb` are removed, not kept alongside the new ones.
- **Out of scope:** the TFLite interpreter leak in `StrategyFactory` (step 5), retraining (step 3), clustering/correlation quality (step 4), and `MainActivity` UI changes.

## Data flow

```mermaid
flowchart LR
    Caller[Caller or test] -->|"ExperimentContext + block"| Executor[StrategyExecutor]
    Executor --> Probe["PerformanceProbe (MemorySampler)"]
    Executor --> Summarizer[ExperimentOutputSummarizer]
    Executor --> Dao[ExperimentRunDao]
    Dao --> Csv[ExperimentRunCsvExporter]
```

## Checklist

### 1. Memory sampling and probe

- [ ] New file [app/src/main/java/com/azizov/habitsense/domain/ai/MemorySampler.kt](app/src/main/java/com/azizov/habitsense/domain/ai/MemorySampler.kt), no Android imports:

```kotlin
interface MemorySampler {
    /** Bytes currently used on the managed heap (total minus free). */
    fun usedHeapBytes(): Long
    /** Bytes allocated on the native heap, or null if the platform cannot report it. */
    fun nativeHeapBytes(): Long?
}

object JvmMemorySampler : MemorySampler {
    override fun usedHeapBytes(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    override fun nativeHeapBytes(): Long? = null
}
```

- [ ] New file [app/src/main/java/com/azizov/habitsense/data/platform/AndroidMemorySampler.kt](app/src/main/java/com/azizov/habitsense/data/platform/AndroidMemorySampler.kt): `object AndroidMemorySampler : MemorySampler`, same `usedHeapBytes()` as JVM, `nativeHeapBytes() = android.os.Debug.getNativeHeapAllocatedSize()`. Native heap matters because the TFLite interpreter allocates outside the managed heap.
- [ ] Rewrite [app/src/main/java/com/azizov/habitsense/domain/ai/PerformanceProbe.kt](app/src/main/java/com/azizov/habitsense/domain/ai/PerformanceProbe.kt) from `object` to a class:

```kotlin
class PerformanceProbe(private val memorySampler: MemorySampler = JvmMemorySampler) {
    fun <T> measure(block: () -> T): Pair<T, PerformanceMetrics>
}
```

  Order inside `measure`, exactly:

1. `Runtime.getRuntime().gc()`
2. read `usedHeapBytes()` and `nativeHeapBytes()` (before)
3. `val startNs = System.nanoTime()`
4. `val result = block()`
5. `val endNs = System.nanoTime()`
6. read both samplers again (after); no `gc()` here
7. deltas: `(after - before) / 1024` for each; native delta is `null` if either reading is `null`

   Edge cases:

- **Do not clamp deltas.** A negative used-heap delta means a GC ran during the block; clamping to 0 (as today) biases results. Keep the sign.
- **If `block` throws, rethrow** and return nothing; no metrics, no row.
- `executionTimeNs` is `endNs - startNs` with no division.

- [ ] In [app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt](app/src/main/java/com/azizov/habitsense/domain/ai/model/AiModels.kt) replace `PerformanceMetrics` with:

```kotlin
data class PerformanceMetrics(
    val executionTimeNs: Long,
    val usedHeapDeltaKb: Long,
    val nativeHeapDeltaKb: Long?
)
```

  and add `val runId: Long` to `StrategyExecutionResult<T>` (the inserted row id).

### 2. Visible TFLite fallback

- [ ] In `AiModels.kt` add to `HabitPredictionInsight` a last parameter `val fallbackHabitIds: List<Long> = emptyList()`. The default keeps all existing constructors compiling.
- [ ] In [app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt), `TfliteHabitPredictor`:
  - In `predict`, collect the IDs of habits whose `runCatching` inference failed (the `getOrElse` branch) and pass them as `fallbackHabitIds`. `strategyName` stays `TfliteHabitPredictor` for a partial fallback.
  - In `fallbackMovingAverage` (model missing or empty history), set `fallbackHabitIds = habitIds`. The existing `"$strategyName(Fallback)"` name stays.
  - Do not change probabilities, thresholds or the moving-average fallback logic.
- [ ] In [app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/HabitPredictionEvaluator.kt](app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/HabitPredictionEvaluator.kt), count a fallback day when `insight.strategyName != predictor.strategyName || insight.fallbackHabitIds.isNotEmpty()`. Still one count per day, not per habit.

### 3. Task enum and run context

- [ ] New file [app/src/main/java/com/azizov/habitsense/domain/ai/ExperimentContext.kt](app/src/main/java/com/azizov/habitsense/domain/ai/ExperimentContext.kt):

```kotlin
enum class StrategyTask { HABIT_PREDICTION, DAY_CLUSTERING, CORRELATION }

data class ExperimentContext(
    val task: StrategyTask,
    val strategyName: String,
    val strategyVersion: String,
    /** null for reference predictors outside StrategyFactory, e.g. HistoricalRate. */
    val mode: StrategyMode?,
    /** 0 when the strategy uses no feature builder (moving average, heuristic, Spearman, Apriori, HistoricalRate). */
    val featureSchemaVersion: Int,
    val inputStartDate: String,
    val inputEndDate: String,
    val inputDayCount: Int,
    val habitCount: Int,
    val parameters: Map<String, Any> = emptyMap(),
    /** Free-form grouping key, e.g. "eval-seed-101" or "latency-seed-101". */
    val runLabel: String? = null
)
```

  `init` block validation (`require`, so violations throw `IllegalArgumentException`):

- `strategyName` and `strategyVersion` not blank
- both dates pass `DateStringUtils.isValid`, and `inputStartDate <= inputEndDate`
- `inputDayCount >= 0`, `habitCount >= 0`, `featureSchemaVersion >= 0`
- `runLabel`, if not null, is not blank

### 4. Output summary

- [ ] New file [app/src/main/java/com/azizov/habitsense/domain/ai/ExperimentOutputSummarizer.kt](app/src/main/java/com/azizov/habitsense/domain/ai/ExperimentOutputSummarizer.kt), no `org.json` (it is a stub in JVM unit tests and throws there):

```kotlin
data class ExperimentOutputSummary(
    val resultType: String,
    val resolvedStrategyName: String,
    val fallbackUsed: Boolean,
    /** Values are String, Number, Boolean, or Map<String, Int>. */
    val details: Map<String, Any>
)

object ExperimentOutputSummarizer {
    fun summarize(strategyName: String, result: Any?): ExperimentOutputSummary
}
```

  Branches:

- `HabitPredictionInsight`: resolved = `result.strategyName`; fallback = resolved differs from `strategyName` or `fallbackHabitIds` not empty; details `targetDate`, `predictionCount`, `predictedCompleteCount`, `fallbackHabitCount`.
- `DayClusterInsight`: resolved = `result.strategyName`; fallback = resolved differs; details `assignmentCount`, `clusterCount`, `labelCounts` (label to count map).
- `CorrelationInsight`: resolved = `result.strategyName`; fallback = resolved differs; details `pairCount`, `ruleCount`.
- `PredictorEvaluation`: resolved = `result.strategyName`; fallback = `fallbackDays > 0`; details `sampleCount`, `fallbackDays`.
- `null`: `resultType = "null"`, resolved = `strategyName`, fallback false, empty details.
- anything else: `resultType = result::class.simpleName ?: "unknown"`, resolved = `strategyName`, fallback false, empty details.

### 5. Entity, DAO, database

- [ ] Replace [app/src/main/java/com/azizov/habitsense/data/local/entity/ExperimentRunEntity.kt](app/src/main/java/com/azizov/habitsense/data/local/entity/ExperimentRunEntity.kt) fields, in this order (the CSV uses the same order):

```kotlin
@PrimaryKey(autoGenerate = true) val id: Long = 0,
val taskType: String,              // StrategyTask.name
val strategyName: String,
val strategyVersion: String,
val strategyMode: String?,         // StrategyMode.name or null
val resolvedStrategyName: String,
val fallbackUsed: Boolean,
val featureSchemaVersion: Int,
val inputStartDate: String,
val inputEndDate: String,
val inputDayCount: Int,
val habitCount: Int,
val runLabel: String?,
val parametersJson: String,
val outputSummaryJson: String,
val qualityMetricsJson: String?,   // null when no quality metrics
val executionTimeNs: Long,
val usedHeapDeltaKb: Long,
val nativeHeapDeltaKb: Long?,
val timestamp: Long = System.currentTimeMillis()
```

- [ ] [app/src/main/java/com/azizov/habitsense/data/local/dao/ExperimentRunDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/ExperimentRunDao.kt): keep the existing methods and add

```kotlin
@Query("SELECT * FROM experiment_runs WHERE taskType = :taskType ORDER BY timestamp ASC, id ASC")
suspend fun getByTask(taskType: String): List<ExperimentRunEntity>

@Query("SELECT * FROM experiment_runs WHERE runLabel = :runLabel ORDER BY id ASC")
suspend fun getByRunLabel(runLabel: String): List<ExperimentRunEntity>

@Query("SELECT * FROM experiment_runs ORDER BY id ASC")
suspend fun getAllChronological(): List<ExperimentRunEntity>

@Query("DELETE FROM experiment_runs")
suspend fun deleteAll()
```

  Use `id` as the tie-breaker everywhere: many rows share the same millisecond `timestamp`.

- [ ] [app/src/main/java/com/azizov/habitsense/data/local/HabitSenseDatabase.kt](app/src/main/java/com/azizov/habitsense/data/local/HabitSenseDatabase.kt): `version = 2`, keep `exportSchema = false`.
- [ ] [app/src/main/java/com/azizov/habitsense/data/local/DatabaseProvider.kt](app/src/main/java/com/azizov/habitsense/data/local/DatabaseProvider.kt): add `.fallbackToDestructiveMigration(dropAllTables = true)` before `.build()`. Use this overload; the no-argument one is deprecated in Room 2.7.

### 6. StrategyExecutor

- [ ] Rewrite [app/src/main/java/com/azizov/habitsense/domain/ai/StrategyExecutor.kt](app/src/main/java/com/azizov/habitsense/domain/ai/StrategyExecutor.kt):

```kotlin
class StrategyExecutor(
    private val experimentRunDao: ExperimentRunDao,
    private val performanceProbe: PerformanceProbe = PerformanceProbe()
) {
    suspend fun <T> executeAndLog(
        context: ExperimentContext,
        qualityOf: (T) -> Map<String, Double> = { emptyMap() },
        block: () -> T
    ): StrategyExecutionResult<T>
}
```

  Steps: measure `block` with the probe, then `qualityOf(result)`, then `ExperimentOutputSummarizer.summarize(context.strategyName, result)`, then insert one row, then return `StrategyExecutionResult(result, metrics, runId)`.

  Edge cases:

- `**block` or `qualityOf` throws:** rethrow, insert nothing. Quality is computed outside the timed region.
- **Non-finite quality values** (NaN, infinity): drop those entries, because `JSONObject` rejects them. If nothing is left, `qualityMetricsJson = null`.
- **Parameter values:** before building `parametersJson`, map each value to itself if it is `String`, `Number` or `Boolean`, otherwise to `toString()`. Android's `JSONObject` silently drops values it cannot wrap (an enum would vanish).
- `**details` values** that are a `Map<String, Int>` (cluster `labelCounts`) go in as a nested `JSONObject`.
- JSON is built with `org.json.JSONObject` only inside `StrategyExecutor`, which is exercised on device.

- [ ] [app/src/main/java/com/azizov/habitsense/HabitSenseApplication.kt](app/src/main/java/com/azizov/habitsense/HabitSenseApplication.kt): `StrategyExecutor(database.experimentRunDao(), PerformanceProbe(AndroidMemorySampler))`.

### 7. Quality helper

- [ ] In [app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/PredictionMetrics.kt](app/src/main/java/com/azizov/habitsense/domain/ai/evaluation/PredictionMetrics.kt) add

```kotlin
fun PredictionMetricsResult.toQualityMetrics(): Map<String, Double>
```

  Keys: `sampleCount`, `baseRate`, `accuracy`, `balancedAccuracy`, `auc`, `brier`, `predictedCompleteShare`. Omit `auc` when it is `null`.

### 8. CSV export

- [ ] New file [app/src/main/java/com/azizov/habitsense/data/export/ExperimentRunCsvExporter.kt](app/src/main/java/com/azizov/habitsense/data/export/ExperimentRunCsvExporter.kt):

```kotlin
class ExperimentRunCsvExporter {
    fun buildCsv(runs: List<ExperimentRunEntity>): String
    fun export(runs: List<ExperimentRunEntity>, outputDirectory: File, fileBaseName: String = "experiment_runs"): File
}
```

- Header row is the entity field names in entity order; one row per run in the given order.
- **Quoting (RFC 4180):** wrap a field in double quotes if it contains a comma, a double quote, `\r` or `\n`, and double any embedded quote. The JSON columns always contain commas and quotes, so this is not optional.
- `null` becomes an empty field; `Boolean` becomes `true`/`false`; numbers use `toString()` (no locale formatting).
- Line separator `\n`, no trailing newline after the last row (matches `HabitPredictionDatasetFileExporter`).
- `export`: `require(fileBaseName.isNotBlank())`, create the directory if missing, `require(outputDirectory.isDirectory)`, write `"$fileBaseName.csv"`, return the file. An empty `runs` list writes a header-only file.

### 9. JVM unit tests

All in `app/src/test/java/com/azizov/habitsense/`:

- [ ] `domain/ai/PerformanceProbeTest.kt` with a fake `MemorySampler` that returns queued values:
  - before 1,000,000 / after 3,048,576 bytes gives `usedHeapDeltaKb == 2048`
  - after lower than before gives a negative delta (not clamped)
  - native `null` gives `nativeHeapDeltaKb == null`; native values give the right delta
  - a block that sleeps 5 ms gives `executionTimeNs >= 5_000_000`
  - a throwing block propagates the exception
- [ ] `domain/ai/ExperimentContextTest.kt`: valid context builds; each `require` rule throws `IllegalArgumentException` (blank name, invalid date, start after end, negative counts, blank `runLabel`).
- [ ] `domain/ai/ExperimentOutputSummarizerTest.kt`: every branch from section 4, including a partial TFLite fallback (name unchanged, `fallbackHabitIds` non-empty gives `fallbackUsed == true`) and a full fallback (name ends in `(Fallback)`).
- [ ] `domain/ai/evaluation/HabitPredictionEvaluatorTest.kt`: add a case where the predictor keeps its name but returns non-empty `fallbackHabitIds` on one of two days, giving `fallbackDays == 1`.
- [ ] `domain/ai/evaluation/PredictionMetricsTest.kt`: `toQualityMetrics()` contains the seven keys, and omits `auc` when it is `null`.
- [ ] `data/export/ExperimentRunCsvExporterTest.kt`: header matches entity order; a JSON value with commas and quotes round-trips through the quoting rules; `null` gives an empty field; empty list gives header only; `export` writes the file into a temp directory.

### 10. Instrumented tests

- [ ] [app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt), `strategyExecutor_logsExperimentRunForComplexPrediction`: switch to `ExperimentContext(task = HABIT_PREDICTION, mode = COMPLEX, featureSchemaVersion = HabitPredictionFeatureSchema.VERSION, inputDayCount = history.size, habitCount = habitIds.size, ...)`. Replace the `executionTimeMs >= 0` assertion with assertions on the logged row: `taskType`, `strategyMode`, `resolvedStrategyName == predictor.strategyName`, `fallbackUsed == false`, `executionTimeNs > 0`, `inputDayCount`, `habitCount`, `nativeHeapDeltaKb == null` (this test builds the executor with the default JVM sampler), and `runId == logged.id`. Also construct this test's executor with `PerformanceProbe(AndroidMemorySampler)` in a second small test and assert `nativeHeapDeltaKb != null`.
- [ ] [app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt): create `StrategyExecutor(database.experimentRunDao(), PerformanceProbe(AndroidMemorySampler))` in `setUp`. Per seed, after the existing evaluation (keep it and its assertions unchanged):
  - **Latency runs.** History = `dailyRange.dropLast(1)`, target = `dailyRange.last().dateString`. For each of the three predictors: 5 warm-up calls to `predict` that are not logged, then 20 calls through `executeAndLog` with `runLabel = "latency-seed-$seed"`. Modes: `null` for HistoricalRate, `BASELINE` for MovingAverage, `COMPLEX` for TFLite. Schema version `HabitPredictionFeatureSchema.VERSION` for TFLite, `0` for the other two.
  - **Quality runs.** For each predictor, one `executeAndLog` with `runLabel = "eval-seed-$seed"` whose block is `evaluator.evaluate(listOf(predictor), dailyRange, habitIds, "2026-01-08").single()` and `qualityOf = { it.metrics.toQualityMetrics() }`. Its time is a full year of walk-forward, including shared evaluator overhead, so compare it only between predictors.
  - **Seeds share one database**, and `clearExistingData` does not touch `experiment_runs`, so rows accumulate across seeds. That is intended.
  - After all seeds: assert `getByTask("HABIT_PREDICTION").size == 10 * 3 * (20 + 1)`, every row has `fallbackUsed == false` and `executionTimeNs > 0`, and each eval row has non-null `qualityMetricsJson`.
  - Export all rows with `ExperimentRunCsvExporter` to `context.getExternalFilesDir("experiment_exports")` and log the absolute path under `HabitSenseEval`. Fail the test if `getExternalFilesDir` returns `null`.
  - Log one summary line per predictor: median and 90th-percentile `executionTimeNs` over its latency rows, median `usedHeapDeltaKb`, median `nativeHeapDeltaKb`.

### 11. Docs

- [ ] [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md): update the "Experiment logging" line to the `ExperimentContext` call shape; add to the Evaluation section what the latency and eval rows are, that the database resets on schema bumps, and how to pull the CSV:

```bash
adb shell ls /sdcard/Android/data/com.azizov.habitsense/files/experiment_exports/
adb pull /sdcard/Android/data/com.azizov.habitsense/files/experiment_exports/experiment_runs.csv ~/Downloads/
```

## Verification

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest
adb logcat -d -s HabitSenseEval
```

- All existing tests must still pass (46 JVM, 11 instrumented before this change), plus the new ones.
- Confirm `grep -rn "executionTimeMs\|memoryDeltaKb" app/src` returns nothing.
- Pull the CSV and open it: 630 data rows, JSON columns intact in single cells.
- After installing on the phone, the app's database is wiped once; re-seed with the "Seed DB & export dataset" button.