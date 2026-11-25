---
name: Retrain TFLite predictor
overview: "Step 3: move the habit-prediction schema to v2 (42 history values plus a one-hot of the target weekday, 49 inputs), apply one 7-day minimum-history rule in training, evaluation and the app, export training data from seeds 1-20, retrain with a date-based train/validation/test split and a validation-chosen threshold stored next to the model, and replace the trivial accuracy assertion with real quality gates."
todos:
  - id: phase-a-kotlin
    content: "Phase A: schema v2, feature builder, dataset builder, exporter timelines, HabitPredictorModelMetadata, TfliteHabitPredictor"
    status: pending
  - id: phase-a-jvm-tests
    content: "Phase A: update and add JVM tests; testDebugUnitTest and compileDebugAndroidTestKotlin pass"
    status: pending
  - id: phase-b-python
    content: "Phase B: tools/habit_metrics.py, tools/tests/test_habit_metrics.py, trainer rewrite, stub generator to 49 inputs"
    status: pending
  - id: phase-c-device-tests
    content: "Phase C: training export instrumented test, pipeline test changes, eval test quality gates (compile only)"
    status: pending
  - id: phase-d-run
    content: "Phase D: export seeds 1-20 on device, train, replace asset + metadata + report, run device suites and evaluation"
    status: pending
  - id: phase-e-docs
    content: "Phase E: update PIPELINE_OVERVIEW (with measured after-retrain table), TRAINING.md, assets README, project rule"
    status: pending
isProject: false
---

# Retrain TFLite habit predictor (step 3 of 5)

## Rules for the implementer

- Do not edit this plan file.
- Touch only the files listed here.
- Do not change seeds, date ranges, thresholds, gate conditions or model architecture to make a test pass. If a gate fails, stop and report the numbers.
- **Do not run `git commit`, `git push`, `git add`, `git stash`, `git reset` or any other command that changes git state.** Leave every change uncommitted in the working tree. The user reviews and commits.
- When you finish, list the changed and new files, and give a suggested commit message without `.idea/*` files.
- Gradle needs `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`. Run JVM tests with `--offline`. Run lint without `--offline`.
- Work in the phase order below. Each phase ends with a check that must pass before the next phase starts.

## Agreed decisions

- **Training data:** ENRICHED defaults, seeds 1..20, 2026-01-01..2026-12-31, one combined CSV with a `timeline_id` column. Evaluation uses seeds 101..110 over the same calendar (2026-01-01..2026-12-31, scored from 2026-01-08). The seeds keep training and evaluation data separate; sharing the calendar means every weekday falls on the same dates in both.
- **Schema v2:** the existing 42 history values, then a 7-value one-hot of the target day's ISO weekday (Mon..Sun), so 49 inputs. `HabitPredictionFeatureSchema.VERSION` becomes 2.
- **Minimum history:** 7 calendar days, applied in three places:
  - the dataset builder drops target days with fewer than 7 earlier days;
  - `TfliteHabitPredictor` uses its moving-average fallback (named `TfliteHabitPredictor(Fallback)`, `fallbackHabitIds = habitIds`) whenever `history.size < 7`;
  - evaluation already starts on 2026-01-08, which has exactly 7 days of history.
  - `MovingAverageHabitPredictor` and `HistoricalRateHabitPredictor` are unchanged.
- **Threshold:** chosen on validation, stored in `app/src/main/assets/habit_predictor_metadata.json`, read by `TfliteHabitPredictor`, and used for `predictedComplete`.
- **Training export:** a new instrumented test, built like `PredictionEvaluationInstrumentedTest`. `MainActivity` is not changed.
- **Side effect:** with no padded rows, a range that starts in the middle of Room data (for example `buildExamples("2026-01-15", ...)`) no longer produces padded history.
- **Room:** no entity or database version change.

```mermaid
flowchart LR
    ExportTest["TrainingExportInstrumentedTest (seeds 1-20)"] --> Csv["habit_prediction_train.csv + _metadata.json"]
    Csv --> Trainer[train_habit_predictor.py]
    Trainer --> Model[habit_predictor.tflite]
    Trainer --> Meta[habit_predictor_metadata.json]
    Trainer --> Report[habit_predictor_training_report.json]
    Model --> Predictor[TfliteHabitPredictor]
    Meta --> Predictor
    Predictor --> EvalTest["PredictionEvaluationInstrumentedTest (seeds 101-110)"]
```

---

## Phase A: Kotlin production code

### A1. [app/src/main/java/com/azizov/habitsense/domain/model/FeatureSchema.kt](app/src/main/java/com/azizov/habitsense/domain/model/FeatureSchema.kt)

Replace `HabitPredictionFeatureSchema` with the following. `ClusteringFeatureSchema` stays unchanged.

```kotlin
object HabitPredictionFeatureSchema {
    const val VERSION = 2
    const val WINDOW_DAYS = 7
    const val FEATURES_PER_DAY = 6
    const val MIN_HISTORY_DAYS = WINDOW_DAYS
    const val MOOD_MAX = 5f
    const val EXPENSE_TOTAL_NORMALIZER = 500.0

    val FEATURE_NAMES_PER_DAY = listOf(/* unchanged 6 names */)

    /** One-hot of the target day's ISO weekday, Monday first. */
    val TARGET_FEATURE_NAMES = listOf(
        "target_weekday_mon", "target_weekday_tue", "target_weekday_wed", "target_weekday_thu",
        "target_weekday_fri", "target_weekday_sat", "target_weekday_sun"
    )
    const val TARGET_FEATURE_COUNT = 7

    const val HISTORY_DIMENSION = WINDOW_DAYS * FEATURES_PER_DAY // 42
    const val DIMENSION = HISTORY_DIMENSION + TARGET_FEATURE_COUNT // 49

    fun featureNames(): List<String> =
        (0 until WINDOW_DAYS).flatMap { dayIndex ->
            FEATURE_NAMES_PER_DAY.map { name -> "d${dayIndex}_$name" }
        } + TARGET_FEATURE_NAMES
}
```

### A2. [app/src/main/java/com/azizov/habitsense/domain/ai/feature/HabitPredictionFeatureBuilder.kt](app/src/main/java/com/azizov/habitsense/domain/ai/feature/HabitPredictionFeatureBuilder.kt)

New signature. The old two-argument `build` is removed, not overloaded.

```kotlin
/**
 * [history] must be contiguous calendar days ending the day before [targetDateString]
 * (as produced by DailyDataRepository.buildDailyDataRange). Only the last [windowDays] are used.
 */
fun build(history: List<DailyData>, targetHabitId: Long, targetDateString: String): FloatArray
```

- Array size is `windowDays * FEATURES_PER_DAY + TARGET_FEATURE_COUNT`, which equals `DIMENSION` when `windowDays == WINDOW_DAYS`.
- The history loop and left padding stay exactly as they are now.
- After the history values, write the one-hot at `index + (DateStringUtils.parse(targetDateString).dayOfWeek.value - 1)`, with every other weekday slot at 0. An invalid date throws `DateTimeParseException` from `parse`. Do not catch it.

### A3. [app/src/main/java/com/azizov/habitsense/domain/ai/dataset/HabitPredictionDatasetBuilder.kt](app/src/main/java/com/azizov/habitsense/domain/ai/dataset/HabitPredictionDatasetBuilder.kt)

```kotlin
class HabitPredictionDatasetBuilder(
    private val featureBuilder: HabitPredictionFeatureBuilder = HabitPredictionFeatureBuilder(),
    private val minHistoryDays: Int = HabitPredictionFeatureSchema.MIN_HISTORY_DAYS
) {
    init { require(minHistoryDays >= 0) { "minHistoryDays must be >= 0" } }
```

- In `build`, put `if (targetIndex < minHistoryDays) return@forEachIndexed` before the habit loop.
- Call `featureBuilder.build(history, habitId, targetDay.dateString)`.
- Update the class KDoc: "target days with fewer than [minHistoryDays] earlier days in the input are skipped".
- `HabitPredictionTrainingExample` needs no change, because it reads `DIMENSION` and `VERSION` from the schema.

### A4. [app/src/main/java/com/azizov/habitsense/data/export/HabitPredictionDatasetFileExporter.kt](app/src/main/java/com/azizov/habitsense/data/export/HabitPredictionDatasetFileExporter.kt)

Add this to the same file:

```kotlin
data class DatasetTimeline(
    val timelineId: String,
    val examples: List<HabitPredictionTrainingExample>
) {
    init {
        require(timelineId.isNotBlank()) { "timelineId must not be blank" }
        require(timelineId.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "timelineId must not contain comma, quote or newline"
        }
    }
}
```

In `HabitPredictionDatasetFileExporter`:

```kotlin
fun exportTimelines(
    timelines: List<DatasetTimeline>,
    outputDirectory: File,
    fileBaseName: String = "habit_prediction_dataset",
    format: HabitPredictionDatasetFormat = HabitPredictionDatasetFormat.CSV_AND_JSONL
): HabitPredictionDatasetExportResult
```

- Require `timelines` to be non-empty and timeline IDs to be unique (`IllegalArgumentException`). A timeline with no examples is allowed.
- Keep the existing `fileBaseName` and directory checks.
- `rowCount` is the sum of the examples across all timelines.
- The existing `export(examples, outputDirectory, fileBaseName, format)` keeps its signature and delegates with `listOf(DatasetTimeline("default", examples))`. `HabitPredictionDatasetRepository` and `MainActivity` stay unchanged.
- **CSV header:** `target_date,timeline_id,habit_id,label,` followed by the 49 `featureNames()`. Rows are written in timeline order, then example order. A row looks like `2026-07-02,default,1,1,<49 values with %.6f, Locale.US>`.
- **JSONL keys, in this order:** `targetDateString`, `timelineId`, `habitId`, `label`, `featureSchemaVersion`, `features`.
- **Metadata:** `buildMetadataJson(timelineIds: List<String>)` adds the following and keeps the existing keys:
  - `"minHistoryDays": 7`
  - `"targetFeatureNames": [...]`
  - `"timelineColumn": "timeline_id"`
  - `"timelineIds": [...]`
  - `featureNames` now has 49 entries, `featureSchemaVersion` is 2 and `featureDimension` is 49.
  - Replace `historySemantics` with: `"Features use the 7 calendar days strictly before targetDateString plus a one-hot of the target weekday; target days with fewer than 7 earlier days in the exported range are not exported"`.

### A5. New [app/src/main/java/com/azizov/habitsense/domain/ai/complex/HabitPredictorModelMetadata.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/HabitPredictorModelMetadata.kt)

No Android or `org.json` imports, so it can be tested on the JVM.

```kotlin
data class HabitPredictorModelMetadata(
    val featureSchemaVersion: Int,
    val featureDimension: Int,
    val minHistoryDays: Int,
    val decisionThreshold: Float
) {
    /** null when the model matches the app's HabitPredictionFeatureSchema; otherwise a human-readable reason. */
    fun incompatibilityReason(): String? = when {
        featureSchemaVersion != HabitPredictionFeatureSchema.VERSION ->
            "featureSchemaVersion $featureSchemaVersion != ${HabitPredictionFeatureSchema.VERSION}"
        featureDimension != HabitPredictionFeatureSchema.DIMENSION ->
            "featureDimension $featureDimension != ${HabitPredictionFeatureSchema.DIMENSION}"
        minHistoryDays != HabitPredictionFeatureSchema.MIN_HISTORY_DAYS ->
            "minHistoryDays $minHistoryDays != ${HabitPredictionFeatureSchema.MIN_HISTORY_DAYS}"
        !decisionThreshold.isFinite() || decisionThreshold <= 0f || decisionThreshold >= 1f ->
            "decisionThreshold $decisionThreshold not in (0, 1)"
        else -> null
    }
}
```

### A6. [app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt), `TfliteHabitPredictor` only

Constructor and fields:

```kotlin
class TfliteHabitPredictor(
    context: Context,
    private val modelAssetPath: String = "habit_predictor.tflite",
    private val metadataAssetPath: String = "habit_predictor_metadata.json",
    private val windowDays: Int = HabitPredictionFeatureSchema.WINDOW_DAYS,
    private val featureBuilder: HabitPredictionFeatureBuilder = HabitPredictionFeatureBuilder(windowDays)
) : HabitPredictor, AutoCloseable {
    override val strategyName: String = "TfliteHabitPredictor"
    override val strategyVersion: String = "2.0"

    private data class LoadResult(
        val interpreter: Interpreter?,
        val metadata: HabitPredictorModelMetadata?,
        val failureReason: String?
    )

    init { require(windowDays == HabitPredictionFeatureSchema.WINDOW_DAYS) { "windowDays must match the model schema" } }

    private val loadResult: LoadResult = load(context)
    private val interpreter: Interpreter? = loadResult.interpreter
    val isModelLoaded: Boolean get() = interpreter != null
    /** Decision threshold from metadata; null when the model is not loaded. */
    val decisionThreshold: Float? = loadResult.metadata?.decisionThreshold?.takeIf { interpreter != null }
    /** Why the model is not used, for diagnostics; null when loaded. */
    val loadFailureReason: String? = loadResult.failureReason
```

The `init` block must come before the `loadResult` initialiser. Kotlin runs initialisers in declaration order.

`private fun load(context: Context): LoadResult`, in this order, returning at the first failure with `interpreter = null`:

1. Read `context.assets.open(metadataAssetPath).bufferedReader().use { it.readText() }` and parse it with `org.json.JSONObject`: `getInt("featureSchemaVersion")`, `getInt("featureDimension")`, `getInt("minHistoryDays")`, `getDouble("decisionThreshold").toFloat()`. Wrap this in `runCatching`. On failure the reason is `"metadata unreadable: ${e.message}"`; this covers a missing file, a missing key and invalid JSON.
2. If `metadata.incompatibilityReason()` is not null, fail with `"metadata incompatible: $reason"`.
3. Create `Interpreter(FileUtil.loadMappedFile(context, modelAssetPath))` inside `runCatching`. On failure the reason is `"model unreadable: ${e.message}"`.
4. Check `interpreter.getInputTensor(0).shape()`. If it is not equal to `intArrayOf(1, HabitPredictionFeatureSchema.DIMENSION)` (use `contentEquals`), call `interpreter.close()` and fail with `"model input shape ${shape.contentToString()} != [1, ${DIMENSION}]"`.
5. Otherwise return `LoadResult(interpreter, metadata, null)`.

`predict`:

- Use `history.size < HabitPredictionFeatureSchema.MIN_HISTORY_DAYS` (count `history`, not `trailing`). If that is true or `model == null`, return `fallbackMovingAverage(trailing, targetDateString, habitIds)`. The fallback is unchanged: threshold 0.5, `(Fallback)` name, `fallbackHabitIds = habitIds`.
- Inference: `featureBuilder.build(trailing, habitId, targetDateString)`.
- Decision: `val threshold = requireNotNull(decisionThreshold)`, read once before the habit loop, then `predictedComplete = probability >= threshold`.
- The per-habit `runCatching` fallback, `fallbackProbability` and `close()` are unchanged. `KMeansDayClusterer` and `AprioriCorrelationAnalyzer` are not touched.

---

## Phase A: JVM tests (`app/src/test/java/com/azizov/habitsense/...`)

Edits to existing tests:

- [domain/model/DailyDataFeatureVectorTest.kt](app/src/test/java/com/azizov/habitsense/domain/model/DailyDataFeatureVectorTest.kt), lines 48-49: add the third argument `"2026-07-03"`.
- [domain/ai/StaggeredHabitFeatureTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/StaggeredHabitFeatureTest.kt):
  - Line 64: add `targetDateString = "2026-07-03"`.
  - Line 69: expect `HabitPredictionFeatureSchema.FEATURES_PER_DAY * 2 + HabitPredictionFeatureSchema.TARGET_FEATURE_COUNT`.
  - Line 142: use `HabitPredictionDatasetBuilder(minHistoryDays = 0)`.
- [domain/ai/dataset/HabitPredictionDatasetBuilderTest.kt](app/src/test/java/com/azizov/habitsense/domain/ai/dataset/HabitPredictionDatasetBuilderTest.kt):
  - `private val builder = HabitPredictionDatasetBuilder(minHistoryDays = 0)`.
  - Line 53: `featureBuilder.build(daily.subList(0, 1), 1L, "2026-07-02")`.
- [data/export/HabitPredictionDatasetFileExporterTest.kt](app/src/test/java/com/azizov/habitsense/data/export/HabitPredictionDatasetFileExporterTest.kt):
  - Expect a header starting with `"target_date,timeline_id,habit_id,label,"` and a row containing `"2026-07-02,default,1,1,"`.
  - The header has `4 + HabitPredictionFeatureSchema.DIMENSION` columns.

New tests:

- `HabitPredictionDatasetBuilderTest`:
  - `build_defaultSkipsTargetDaysWithoutFullWeekOfHistory`: 8 days from 2026-07-01 to 2026-07-08, each with `mapOf(1L to true)`, using the default builder. Expect exactly 1 example, for `2026-07-08`.
  - `build_rejectsNegativeMinHistoryDays`: `@Test(expected = IllegalArgumentException::class)`.
- New `domain/model/HabitPredictionFeatureSchemaTest.kt`:
  - `VERSION == 2`, `DIMENSION == 49`, `HISTORY_DIMENSION == 42`.
  - `featureNames()` has 49 entries, all distinct, and its last 7 equal `TARGET_FEATURE_NAMES`.
  - `MIN_HISTORY_DAYS == WINDOW_DAYS`.
- New `domain/ai/feature/HabitPredictionFeatureBuilderTest.kt`:
  - Target `2026-07-01` (a Wednesday): the last 7 values are `[0,0,1,0,0,0,0]`.
  - Target `2026-07-05` (a Sunday): the last value is 1 and the other six are 0.
  - The first 42 values are identical for targets `2026-07-01` and `2026-07-04` with the same history.
  - `"2026-13-01"` throws: `@Test(expected = java.time.format.DateTimeParseException::class)`.
- New `domain/ai/complex/HabitPredictorModelMetadataTest.kt`:
  - `(2, 49, 7, 0.6f)` returns null.
  - Each of these returns non-null: version 1, dimension 42, `minHistoryDays` 6, and thresholds `0f`, `1f`, `-0.1f` and `Float.NaN`.
- `HabitPredictionDatasetFileExporterTest`:
  - Two timelines, `seed-1` and `seed-2`: the CSV contains `",seed-1,"` and `",seed-2,"`, `rowCount` is the sum, and the metadata text contains `"minHistoryDays": 7` and `"seed-1"`.
  - Each of these throws `IllegalArgumentException`: duplicate IDs, a blank ID, an ID containing a comma, and an empty list.

**Check:** `./gradlew :app:testDebugUnitTest --offline` passes. `./gradlew :app:compileDebugAndroidTestKotlin --offline` fails until Phase C fixes the androidTest call sites; fix them in Phase C, not here.

---

## Phase B: Python tooling

### B1. New [tools/habit_metrics.py](tools/habit_metrics.py) (numpy only, no TensorFlow import)

```python
WINDOW_DAYS = 7
FEATURES_PER_DAY = 6
HISTORY_DIM = WINDOW_DAYS * FEATURES_PER_DAY  # 42

def rank_auc(labels: np.ndarray, scores: np.ndarray) -> float | None
def prediction_metrics(labels: np.ndarray, probabilities: np.ndarray, predicted: np.ndarray) -> dict
def choose_threshold(labels: np.ndarray, probabilities: np.ndarray) -> float
def moving_average_probability(x: np.ndarray) -> np.ndarray
def time_based_split(dates: np.ndarray, val_fraction: float, test_fraction: float) -> dict
```

- All inputs are flattened to 1-D. `labels` are 0/1 floats or bools.
- `**rank_auc`:** mirrors `PredictionMetrics.rankAuc`. Returns `None` if there are fewer than 2 samples or only one class. Uses average ranks for ties (stable `argsort`, then walk the runs of equal scores and assign `(i + j + 2) / 2`), and computes `(sum of positive ranks - P(P+1)/2) / (P*N)` in float64.
- `**prediction_metrics`:** mirrors `PredictionMetrics.compute`. Probabilities are clipped to [0, 1]. The threshold metrics use `predicted`.
  - Keys: `sampleCount`, `baseRate`, `accuracy`, `balancedAccuracy`, `auc` (may be `None`), `brier`, `predictedCompleteShare`.
  - Recall is 0 for a class with no samples, as in Kotlin.
  - Raise `ValueError` on an empty input.
- `**choose_threshold`:**
  - Grid: `np.round(np.arange(0.05, 0.951, 0.01), 2)`.
  - Pick the value that maximises balanced accuracy of `probabilities >= t`.
  - Ties (within `1e-12`) go to the smallest `abs(t - 0.5)`, then to the lower `t`.
  - Return a Python `float`.
- `**moving_average_probability`:** slice `h = x[:, :HISTORY_DIM]` first, then use `h[:, 0::6]` for completed and `h[:, 1::6]` for inactive (active means the inactive value is below 0.5). The result is the mean over active slots, or 0.5 when there are none. Returns a 1-D array. The first slice is required: without it, the stride picks up weekday columns 42 and 48.
- `**time_based_split`:**
  - Sorted unique dates `U` with `n = len(U)`. Require `n >= 10`, `val_fraction > 0`, `test_fraction > 0` and `val_fraction + test_fraction < 1`.
  - `n_test = max(1, round(n * test_fraction))`, `n_val = max(1, round(n * val_fraction))`, `n_train = n - n_val - n_test`, and require `n_train >= 1`.
  - Train is the first `n_train` dates, validation the next `n_val`, test the last `n_test`.
  - Return `{"train": mask, "validation": mask, "test": mask, "dates": {"train": [first, last, count], ...}}`.
  - With 2026 data starting on 2026-01-08 (358 dates) this gives 214 train, 72 validation and 72 test dates.

### B2. New [tools/tests/test_habit_metrics.py](tools/tests/test_habit_metrics.py) (unittest)

Start with `sys.path.insert(0, str(Path(__file__).resolve().parents[1]))`, then `from habit_metrics import ...`. Cases, with values identical to `PredictionMetricsTest`:

- Labels `[1,1,0,0]`, probabilities `[0.9,0.8,0.2,0.1]`, predicted `p >= 0.5`: AUC 1, accuracy 1.
- Four probabilities of 0.5: AUC 0.5.
- Labels `[1,1,0,0]`, probabilities `[0.7,0.7,0.3,0.7]`: AUC 0.75.
- Labels `[1,1,0]`, probabilities `[0.99]*3`, all predicted true: balanced accuracy 0.5, predicted-complete share 1, accuracy 2/3.
- Single-class labels: AUC is `None`.
- Labels `[1,0]`, probabilities `[0.8,0.6]`: Brier 0.2.
- `choose_threshold([1,0], [0.9,0.1])` returns 0.5. `choose_threshold([1,0], [0.3,0.2])` returns 0.30.
- `moving_average_probability`:
  - Row with all inactive values 0, completed values `[1,0,1,1,1,1,1]` and a weekday one-hot at column 48: 6/7.
  - Row with every inactive value 1: 0.5.
- `time_based_split` on 20 dates with 0.2/0.2: 12/4/4, no overlap, train before validation before test. Fewer than 10 dates raises `ValueError`.

### B3. Rewrite [tools/train_habit_predictor.py](tools/train_habit_predictor.py)

- **Constants:** `FEATURE_DIM = 49`, `EXPECTED_SCHEMA_VERSION = 2`, `MIN_HISTORY_DAYS = 7`, `ID_COLUMNS = ("target_date", "timeline_id", "habit_id", "label")`. Metric and split helpers are imported from `habit_metrics`.
- **Arguments:**
  - `--csv` (required)
  - `--metadata` (default: `<csv stem>_metadata.json` next to the CSV; now required, so exit 1 if not found)
  - `--output` (default: the app's tflite asset)
  - `--metadata-output` (default `app/src/main/assets/habit_predictor_metadata.json`)
  - `--report` (default `tools/reports/habit_predictor_training_report.json`)
  - `--val-fraction 0.2`, `--test-fraction 0.2`, `--epochs 60`, `--batch-size 64`, `--seed 42`, `--learning-rate 1e-3`
  - Remove `--val-date-fraction`.
- **Input validation** (exit 1 with a clear message on failure):
  - metadata `featureSchemaVersion == 2`, `featureDimension == 49` and `minHistoryDays == 7`;
  - the CSV feature columns equal metadata `featureNames` in the same order;
  - the CSV contains every `ID_COLUMNS` entry.
- **Determinism:** `tf.keras.utils.set_random_seed(seed)` and `tf.config.experimental.enable_op_determinism()`.
- **Model:** same architecture as now, with input size 49: Dense 64 relu, Dropout 0.1, Dense 32 relu, Dense 1 sigmoid. No class weights.
- **Training:** `EarlyStopping(monitor="val_loss", mode="min", patience=6, restore_best_weights=True)` on the validation split only. Record `epochsRun` and `bestEpoch = argmin(history["val_loss"]) + 1`.
- **Conversion and parity:**
  - Convert to bytes with `TFLiteConverter.from_keras_model`.
  - Check the input shape is `[1, 49]` and the output shape is `[1, 1]`.
  - `tflite_predict(model_bytes, x) -> np.ndarray` uses a fresh interpreter, calls `resize_tensor_input(input_index, [len(x), 49])` and `allocate_tensors()`, and returns a 1-D array.
  - Compare against `model.predict` on validation and test. If the maximum absolute difference is above `1e-4`, exit 1.
- **Threshold:** `choose_threshold(y_val, tflite_val_prob)`.
- **Metrics:** for both validation and test, using TFLite probabilities:
  - `tflite_at_threshold` (`predicted = prob >= threshold`)
  - `tflite_at_0.5`
  - `moving_average_at_0.5` (`moving_average_probability(x)` with `>= 0.5`)
- **Write files only after every check passes**, creating parent directories:
  - The `.tflite` file at `--output`.
  - `--metadata-output`, with exactly these keys:

```json
{
  "featureSchemaVersion": 2,
  "featureDimension": 49,
  "minHistoryDays": 7,
  "decisionThreshold": 0.0,
  "thresholdSelection": "max validation balanced accuracy, grid 0.05..0.95 step 0.01, tie -> closest to 0.5",
  "trainingTimelineIds": ["seed-1", "..."],
  "splitDates": {"train": ["first", "last", 0], "validation": ["first", "last", 0], "test": ["first", "last", 0]},
  "tensorflowVersion": "x.y.z",
  "stub": false
}
```

- `--report`: `args`, `rows` (per split), `dates` (per split), `baseRate` (per split), `epochsRun`, `bestEpoch`, `decisionThreshold`, `kerasTfliteMaxAbsDiff`, and `metrics.validation` / `metrics.test`, each holding the three rows above. Write JSON with `indent=2`, and write `None` as `null`.
- **Stdout:** row and date counts per split, the threshold, and one test-set line per row with balanced accuracy, AUC, Brier and predicted-complete share.

### B4. [tools/generate_habit_predictor_tflite.py](tools/generate_habit_predictor_tflite.py) (smoke-test stub)

- Set `INPUT_DIM = WINDOW_DAYS * FEATURES_PER_DAY + 7` and update the docstring contract to `[1, 49]`.
- After writing the model, also write `output_path.with_name("habit_predictor_metadata.json")` with `featureSchemaVersion` 2, `featureDimension` 49, `minHistoryDays` 7, `decisionThreshold` 0.5, `trainingTimelineIds` `[]`, `splitDates` `null` and `"stub": true`.

**Check:**

- `python3 -m unittest discover -s tools/tests` passes.
- `python3 -m py_compile tools/habit_metrics.py tools/train_habit_predictor.py tools/generate_habit_predictor_tflite.py` succeeds.

---

## Phase C: Device test code (compile only in this phase)

### C1. New [app/src/androidTest/java/com/azizov/habitsense/HabitPredictionTrainingExportInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/HabitPredictionTrainingExportInstrumentedTest.kt)

- `setUp` matches `PredictionEvaluationInstrumentedTest`: in-memory Room with `allowMainThreadQueries`, `DailyDataRepository` and `SyntheticDataGenerator`, plus `HabitPredictionDatasetRepository(dailyDataRepository)`. Close the database in `tearDown`.
- Test `exportTrainingTimelines_seeds1to20`:
  - Constants: `seeds = 1L..20L`, `startDate = "2026-01-01"`, `endDate = "2026-12-31"` (the same range as `PredictionEvaluationInstrumentedTest`), `evaluationSeeds = 101L..110L`.
  - `assertTrue(seeds.none { it in evaluationSeeds })`.
  - For each seed:
    - `generate(SyntheticDataConfig(seed = seed, startDate, endDate, profile = ENRICHED, clearExistingData = true))`;
    - `examples = datasetRepository.buildExamples(startDate, endDate)`;
    - assert that `examples` is non-empty, that `examples.all { it.targetDateString >= "2026-01-08" }`, and that every `features.size == HabitPredictionFeatureSchema.DIMENSION`;
    - add `DatasetTimeline("seed-$seed", examples)`.
  - `val dir = requireNotNull(context.getExternalFilesDir("ml_exports"))`.
  - `HabitPredictionDatasetFileExporter().exportTimelines(timelines, dir, "habit_prediction_train", HabitPredictionDatasetFormat.CSV)`.
  - Log the CSV path, the metadata path and `rowCount` with `Log.i("HabitSenseTrain", ...)`.

### C2. [app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt)

- `**complexStrategies_runIncludingTfliteModel` (line ~126):**
  - Change the load assertion message to `"habit_predictor.tflite should load: ${tflitePredictor.loadFailureReason}"`.
  - Add `assertNotNull(tflitePredictor.decisionThreshold)`.
- `**datasetBuilder_producesFixedSizeLabeledRows` (line ~93):** add `assertTrue(examples.all { it.targetDateString >= "2026-01-22" })`.
- `**insightsWorkflow_multiDayPrediction_beatsRandomOnEnrichedSeed` (line ~315):**
  - Rename it to `insightsWorkflow_multiDayPrediction_tfliteIsNotConstant`.
  - Keep the baseline accuracy accumulation and the baseline `> 0.55f` assertion.
  - For the complex predictor, collect `PredictionSample(label = actual, probability = p.probabilityComplete, predicted = p.predictedComplete)` for every habit where `targetDay.completionFor(habitId) != null`, then compute `PredictionMetrics.compute(samples)`.
  - Replace the TFLite `> 0.55f` assertion with:
    - `assertTrue("TFLite must not be constant (pComplete=${m.predictedCompleteShare})", m.predictedCompleteShare < 1f)`
    - `assertTrue("TFLite balanced accuracy must beat 0.5 (got ${m.balancedAccuracy})", m.balancedAccuracy > 0.5f)`
  - Keep `assertEquals(baseN, cxN)` and the sample-count check.
- **New `tflite_fallsBackUntilFullWeekOfHistory`:**
  - Call `seedShortEnrichedDataset()` and take `days = buildDailyDataRange("2026-01-01", "2026-01-08")`.
  - Use the predictor from `strategyFactory.habitPredictor(COMPLEX)`.
  - `predict(days.take(6), "2026-01-07", habitIds)`: `strategyName == "TfliteHabitPredictor(Fallback)"`, `fallbackHabitIds == habitIds`, and there is one prediction per habit.
  - `predict(days.take(7), "2026-01-08", habitIds)`: `strategyName == predictor.strategyName` and `fallbackHabitIds` is empty.
  - Close the predictor.
- `**repository_keepsLaterHabitsInactiveOnEarlierDates` (line ~391):** use `HabitPredictionDatasetBuilder(minHistoryDays = 0)`.

### C3. [app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt)

- Rename `multiSeedPredictionTable_logsBeforeRetrainReference` to `multiSeedPredictionTable_logsReferenceAndGatesTflite`.
- After `assertTrue(tflite.isModelLoaded)`, use `tflite.loadFailureReason` as the message. Then log `"tflite strategyVersion=${tflite.strategyVersion} threshold=${tflite.decisionThreshold}"`.
- Change the summary header to `"=== summary (seeds 101-110, eval from 2026-01-08) ==="`, without the word "before-retrain".
- In the `try` block, use this order: `logSummaryTable`, `assertExperimentRunsLogged`, `exportExperimentRunsCsv`, then the new `assertTfliteQualityGates(perSeedResults)`. The CSV is then exported even if a gate fails.
- `private fun assertTfliteQualityGates(perSeedResults: Map<Long, List<PredictorEvaluation>>)`:
  - `tfl` is the metrics of `TfliteHabitPredictor` per seed; `ma` is the metrics of `MovingAverage` per seed.
  - Assert the mean of `tfl.balancedAccuracy` is above 0.5.
  - Assert the mean of `tfl.predictedCompleteShare` is below 1.0.
  - `aucBetter` requires all 10 AUCs present for both predictors and TFLite's mean AUC above MovingAverage's.
  - `brierBetter` means TFLite's mean Brier is below MovingAverage's.
  - `assertTrue("TFLite must beat MovingAverage on mean AUC or mean Brier", aucBetter || brierBetter)`.
  - Every assertion message includes the means.

**Check:** `./gradlew :app:compileDebugAndroidTestKotlin --offline` passes and the JVM tests still pass. Device tests that need the model only pass after Phase D, because the old 42-input asset is now rejected with `loadFailureReason` set to "metadata unreadable".

---

## Phase D: Export, train and evaluate (needs the phone over adb)

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.azizov.habitsense.HabitPredictionTrainingExportInstrumentedTest com.azizov.habitsense.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train.csv ~/Downloads/
adb pull /sdcard/Android/data/com.azizov.habitsense/files/ml_exports/habit_prediction_train_metadata.json ~/Downloads/
pip install -r tools/requirements.txt
python3 tools/train_habit_predictor.py --csv ~/Downloads/habit_prediction_train.csv
./gradlew :app:connectedDebugAndroidTest --offline
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e class com.azizov.habitsense.PredictionEvaluationInstrumentedTest com.azizov.habitsense.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s HabitSenseEval
adb pull /sdcard/Android/data/com.azizov.habitsense/files/experiment_exports/experiment_runs.csv ~/Downloads/
./gradlew :app:lintDebug
```

- **Expected:**
  - About 27,000 training rows from 20 timelines.
  - `connectedDebugAndroidTest` all green.
  - Lint reports only the existing `NewApi` error in `DownloadsDatasetExporter.kt` (step 5).
- **Record:**
  - The trainer's test-set lines.
  - The new 10-seed means: balanced accuracy, AUC, Brier and predicted-complete share for HistoricalRate, MovingAverage and TFLite.
  - The seed-win counts.
  - The threshold.
  - Median and p90 latency.
- **Before-retrain reference:** TFLite balanced accuracy 0.5000, AUC 0.6530, Brier 0.1405, predicted-complete share 1.000; MovingAverage 0.5359 / 0.6488 / 0.1541 / 0.920.
- **Generated files to leave in the working tree for the user to commit** (do not commit them yourself):
  - `app/src/main/assets/habit_predictor.tflite`
  - `app/src/main/assets/habit_predictor_metadata.json`
  - `tools/reports/habit_predictor_training_report.json`
  - The training CSV stays in `~/Downloads/`. Do not copy it into the repository.

---

## Phase E: Docs

- **[docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md):**
  - Change `HabitPredictionFeatureSchema` (42-dim) to "(49-dim, v2: 42 history values + target weekday one-hot)".
  - In "Training vs on-device", make the CSV row say `HabitPredictionTrainingExportInstrumentedTest` (seeds 1-20, 2026, same calendar as evaluation) and add a row for `habit_predictor_metadata.json` (decision threshold, schema check).
  - In Evaluation, state the 7-day rule. Keep the before-retrain table, labelled as the v1 record, and add the measured after-retrain table plus the export command from Phase D.
- **[tools/TRAINING.md](tools/TRAINING.md):** describe the new export command, the required metadata, the 60/20/20 date split, that the threshold is chosen on validation and numbers are reported on test, the three output files, and the unittest command.
- **[app/src/main/assets/README.txt](app/src/main/assets/README.txt):** the input contract `float32[1, 49]`, the metadata file and its role, and that the model is rejected (falling back to the moving average) if the metadata is missing or incompatible.
- **[.cursor/rules/habitsense-thesis-project.mdc](.cursor/rules/habitsense-thesis-project.mdc):**
  - Change "labeled 42-dim rows" to "labeled 49-dim rows (schema v2)".
  - Extend the TFLite bullet: "schema v2 inputs (7-day history + target weekday one-hot); decision threshold from `habit_predictor_metadata.json`; falls back to moving average with fewer than 7 days of history".

## Out of scope

- Clustering and correlation (step 4).
- The interpreter leak in `StrategyFactory`, the DAO `REPLACE` inserts and the `NewApi` lint error (step 5).
- `MovingAverageHabitPredictor`, `HistoricalRateHabitPredictor`, `MainActivity` and Room schema changes.