---
name: Step 5 data layer safety
overview: "Step 5: make the data layer safe before the UI. Habit edits use @Update so they no longer delete-and-reinsert the habit (which cascaded away all its logs), and creating a habit with an existing id fails instead of replacing it. Log-table REPLACE upserts stay, documented and tested. StrategyFactory owns one cached TFLite predictor and closes it explicitly, and a closed predictor fails fast instead of silently falling back. The existing NewApi lint error is fixed with @RequiresApi. Habit archiving is out of scope and listed as future work."
todos:
  - id: phase-a
    content: "Phase A: HabitDao plain @Insert + @Update + deleteById; KDoc on log/mood REPLACE inserts"
    status: pending
  - id: phase-b
    content: "Phase B: TfliteHabitPredictor idempotent close + fail-fast predict; StrategyFactory caches predictor and is AutoCloseable; pipeline test closes factory"
    status: pending
  - id: phase-c
    content: "Phase C: @RequiresApi(Q) on copyViaMediaStore; lint 0 errors"
    status: pending
  - id: phase-d
    content: "Phase D: DataLayerSafetyInstrumentedTest (update keeps logs, insert conflict fails, delete cascades, day upserts, factory cache/close)"
    status: pending
  - id: phase-e
    content: "Phase E: JVM, device, lint; evaluation summaries unchanged"
    status: pending
  - id: phase-f
    content: "Phase F: PIPELINE_OVERVIEW data-layer rules + future work (archiving), project rule updates"
    status: pending
isProject: false
---

# Data-layer safety before UI (step 5 of 5)

## Rules for the implementer

- Do not edit this plan file. Touch only the files listed here.
- **Do not run `git commit`, `git push`, `git add`, `git stash`, `git reset` or any other command that changes git state.** Leave everything uncommitted. When done, list the changed and new files and suggest a commit message without `.idea/*`.
- If a test fails for a reason this plan didn't anticipate, stop and report. Do not weaken assertions.
- Prefer the smallest change that meets each item.
- Gradle needs `export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`. Run JVM tests with `--offline`. Run lint without `--offline`.
- Work in phase order. Each phase ends with a check that must pass before the next phase starts.

## Agreed decisions

- **No archiving.**
  - Deleting a habit deletes it, and its logs cascade away through the existing `HabitLogEntity` foreign key with `onDelete = CASCADE`.
  - Thesis results come from reproducible synthetic runs and exported CSVs, which deleting habits doesn't affect.
  - Archiving goes in the docs as future work.
- **Interpreter ownership:** `StrategyFactory` caches one `TfliteHabitPredictor`, implements `AutoCloseable`, and closes it in `close()`. Callers must not close predictors they get from the factory.
- **No Room schema change.** Entities and indices are unchanged, so the database version stays at 2; new `@Update` and `@Query` methods don't change the schema.
- **Why the bug exists:** `HabitDao.insert` uses `OnConflictStrategy.REPLACE`. When a habit with an existing id is inserted again (an "edit"), SQLite deletes the old row and inserts a new one, and the foreign-key cascade deletes every `habit_logs` row for it.
- **Out of scope:** UI, archiving, and any analytics or evaluation change.

---

## Phase A: DAOs

### A1. [app/src/main/java/com/azizov/habitsense/data/local/dao/HabitDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/HabitDao.kt)

```kotlin
@Dao
interface HabitDao {
    /** Creates a habit. Fails with SQLiteConstraintException if the id already exists; use [update] to edit. */
    @Insert
    suspend fun insert(habit: HabitEntity): Long

    @Insert
    suspend fun insertAll(habits: List<HabitEntity>): List<Long>

    /** Edits an existing habit in place; its logs are kept. Returns the number of rows updated (0 if the id does not exist). */
    @Update
    suspend fun update(habit: HabitEntity): Int

    /** Deletes the habit and, through the habit_logs foreign key (CASCADE), all of its logs. */
    @Query("DELETE FROM habits WHERE id = :habitId")
    suspend fun deleteById(habitId: Long): Int

    // getAll, observeAll, getById, deleteAll unchanged
}
```

- Remove the `OnConflictStrategy` import if it is no longer used, and add `androidx.room.Update`.
- `SyntheticDataGenerator.insertAll` (line ~186) inserts habits with `id = 0`, so autogenerate still works and no change is needed there.

### A2. [HabitLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/HabitLogDao.kt) and [MoodLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/MoodLogDao.kt)

- Keep `REPLACE` on `insert` and `insertAll`. It gives "set this day's value" semantics through the unique indices (`habitId + dateString` and `dateString`), and no table references these rows, so delete-then-insert loses nothing.
- Add a one-line KDoc above each `insert` saying exactly that. Make no code change.
- [ExpenseLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/ExpenseLogDao.kt): no change. Its `dateString` index is not unique, so `REPLACE` only applies on a primary-key clash, and nothing references expense rows.

**Check:** `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --offline` passes.

---

## Phase B: Predictor ownership

### B1. [app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt](app/src/main/java/com/azizov/habitsense/domain/ai/complex/ComplexStrategies.kt), `TfliteHabitPredictor` only

- Add `@Volatile private var closed = false`.
- `close()` is idempotent: `if (closed) return; closed = true; interpreter?.close()`.
- First line of `predict`: `check(!closed) { "TfliteHabitPredictor is closed" }`.
- **Why:** today, a call after `close()` throws inside the per-habit `runCatching`. Every habit then silently falls back to the moving average, which would corrupt evaluation numbers without any error.
- Nothing else changes: no loading, threshold or fallback rules.

### B2. [app/src/main/java/com/azizov/habitsense/domain/ai/StrategyFactory.kt](app/src/main/java/com/azizov/habitsense/domain/ai/StrategyFactory.kt)

```kotlin
/**
 * Owns the single TfliteHabitPredictor (and its native interpreter). Callers must not close predictors
 * returned by [habitPredictor]; call [close] on the factory instead.
 */
class StrategyFactory(private val context: Context) : AutoCloseable {
    private var tflitePredictor: TfliteHabitPredictor? = null

    @Synchronized
    fun habitPredictor(mode: StrategyMode): HabitPredictor = when (mode) {
        StrategyMode.BASELINE -> MovingAverageHabitPredictor()
        StrategyMode.COMPLEX -> tflitePredictor ?: TfliteHabitPredictor(context).also { tflitePredictor = it }
    }

    /** Closes the cached TFLite predictor; a later COMPLEX request creates a fresh one. */
    @Synchronized
    override fun close() {
        tflitePredictor?.close()
        tflitePredictor = null
    }

    // dayClusterer and correlationAnalyzer unchanged
}
```

- [HabitSenseApplication.kt](app/src/main/java/com/azizov/habitsense/HabitSenseApplication.kt) needs no code change; the factory lives for the whole process. Add one KDoc line on the `strategyFactory` property: "Process-lifetime owner of the TFLite interpreter."

### B3. [app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/StrategyPipelineInstrumentedTest.kt)

- Remove the five closes of factory-provided predictors, at lines ~151 (`tflitePredictor.close()`), ~206 and ~238 (`predictor.close()`), ~385 (`complexPredictor.close()`) and ~404 (`predictor.close()`).
- In `tearDown` (line ~77), call `strategyFactory.close()` before `database.close()`.
- [PredictionEvaluationInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/PredictionEvaluationInstrumentedTest.kt) builds its own `TfliteHabitPredictor(context)` and closes it in `finally`. That is correct and stays unchanged.

**Check:** `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin --offline` passes.

---

## Phase C: Lint error

### C1. [app/src/main/java/com/azizov/habitsense/data/export/DownloadsDatasetExporter.kt](app/src/main/java/com/azizov/habitsense/data/export/DownloadsDatasetExporter.kt)

- Annotate `private fun copyViaMediaStore(...)` (line ~47) with `@RequiresApi(Build.VERSION_CODES.Q)` and import `androidx.annotation.RequiresApi`.
- **Why:** its only caller already checks `Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q` (line ~25), but lint cannot see a guard in another function, so it reported `MediaStore.Downloads.EXTERNAL_CONTENT_URI` (line ~58) as `NewApi`.
- No behaviour change. `deleteExistingDownload` keeps its own early return.

**Check:** `./gradlew :app:lintDebug` finishes with **0 errors**, so the task succeeds. The 27 existing warnings are acceptable and their count must not go up.

---

## Phase D: Device tests

New [app/src/androidTest/java/com/azizov/habitsense/DataLayerSafetyInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/DataLayerSafetyInstrumentedTest.kt). It uses in-memory Room with `allowMainThreadQueries`, the same as the other tests, and `runBlocking`. Helper: `suspend fun logCount(habitId: Long)` counts `habitLogDao().getBetweenDates("2026-01-01", "2026-01-31")` rows for that habit.

- **`habitUpdate_keepsLogs`:**
  - Insert habit "Read" (created 2026-01-01) and logs on 01-01, 01-02 and 01-03.
  - `update(habit.copy(id = id, name = "Read more"))` returns 1.
  - `getById(id)!!.name == "Read more"` and `logCount(id) == 3`.
- **`habitInsert_withExistingId_failsAndKeepsLogs`:**
  - With the same setup, `insert(HabitEntity(id = id, name = "X", createdAtDateString = "2026-01-01"))` throws `android.database.sqlite.SQLiteConstraintException` (try/catch, `fail()` if nothing is thrown).
  - Afterwards `logCount(id) == 3` and the name is unchanged.
- **`habitDeleteById_cascadesLogs`:**
  - With the same setup, `deleteById(id)` returns 1, `getById(id)` is null and `logCount(id) == 0`.
  - A second habit's logs are untouched.
- **`habitLogInsert_sameDay_replacesValueInOneRow`:**
  - Insert a log on 01-01 with `completed = true`, then the same habit and date with `completed = false`.
  - `getByDate("2026-01-01")` has exactly 1 row for that habit, with `completed == false`, and the habit still exists.
- **`moodInsert_sameDay_keepsOneRow`:** mood 2 then mood 4 on 01-01; `getByDate` returns mood 4 and `getBetweenDates` holds 1 row.
- **`strategyFactory_cachesAndClosesTflitePredictor`:**
  - With `factory = StrategyFactory(context)`, two `habitPredictor(COMPLEX)` calls return the same instance (`assertSame`).
  - `factory.close()`, then calling `predict(...)` on that old instance throws `IllegalStateException`.
  - A new `habitPredictor(COMPLEX)` returns a different instance with `isModelLoaded == true`.
  - Close the factory at the end.

**Check:** `./gradlew :app:compileDebugAndroidTestKotlin --offline` passes.

---

## Phase E: Run

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:testDebugUnitTest --offline
./gradlew :app:connectedDebugAndroidTest --offline
adb logcat -d -s HabitSenseEval
adb logcat -d -s HabitSenseEval4
./gradlew :app:lintDebug
```

- All JVM and device tests pass. The device suite grows from 15 to 21 tests.
- Lint: 0 errors.
- **Regression check:** the evaluation summaries must still match.
  - `HabitSenseEval`: TFLite 0.6496 / 0.6793 / 0.1371.
  - `HabitSenseEval4`: Spearman MOOD_COMPLETION 17/40 and LOW_MOOD_SPEND 9/10; K-Means silhouette 0.2767.
  - Any difference means analytics changed. Stop and report.

## Phase F: Docs

- [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md):
  - Add a short "Data-layer rules (for UI)" section:
    - create a habit with `insert`, edit it with `update`;
    - `deleteById` cascades logs;
    - habit-log and mood inserts set that day's value;
    - `StrategyFactory` owns the TFLite predictor, so don't close predictors it returns.
  - Add a "Future work" line: habit archiving (an `archivedAtDateString` that keeps history and marks later days inactive).
- [.cursor/rules/habitsense-thesis-project.mdc](.cursor/rules/habitsense-thesis-project.mdc):
  - Under Implementation Rules add: "Edit habits with `HabitDao.update`, never re-insert (REPLACE would cascade-delete logs)".
  - Under Switching add: "`StrategyFactory` caches and owns the TFLite predictor; close the factory, not the predictor".