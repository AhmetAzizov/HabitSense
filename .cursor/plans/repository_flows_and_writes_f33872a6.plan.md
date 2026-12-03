---
name: "Repository flows and writes"
overview: "Add Flow wrappers and validated write functions to DailyDataRepository so Today and Domains can read and write Room only through the repository. Add one DAO delete method for expenses and an in-memory instrumented test, then update the pipeline doc. No entity, schema version, strategy, feature, or UI changes."
todos:
  - id: "dao"
    content: "Add ExpenseLogDao.deleteById(expenseId): Int (no schema or version change)"
    status: pending
  - id: "flows"
    content: "Add observeHabits and range-based observeHabitLogs, observeMoodLogs, and observeExpenses to DailyDataRepository, with range validation"
    status: pending
  - id: "writes"
    content: "Add addHabit, setHabitCompletion, setMood, addExpense, and deleteExpense, plus the requireValidDate and requireValidRange helpers and MOOD_RANGE"
    status: pending
  - id: "test"
    content: "Create DailyDataRepositoryWriteInstrumentedTest (in-memory Room) covering the 8 listed cases"
    status: pending
  - id: "docs"
    content: "Update PIPELINE_OVERVIEW.md: data-layer rules table, the missing DAO operations paragraph, and the Flow note in the ViewModels section"
    status: pending
  - id: "verify"
    content: "Run assembleDebug, lintDebug, the new test, and DataLayerSafetyInstrumentedTest; confirm the diff touches only the scoped files"
    status: pending
isProject: false
---

# Step 1: repository Flows and validated writes

## Scope
- Files that change:
  - [app/src/main/java/com/azizov/habitsense/data/repository/DailyDataRepository.kt](app/src/main/java/com/azizov/habitsense/data/repository/DailyDataRepository.kt)
  - [app/src/main/java/com/azizov/habitsense/data/local/dao/ExpenseLogDao.kt](app/src/main/java/com/azizov/habitsense/data/local/dao/ExpenseLogDao.kt): one new method
  - New test `app/src/androidTest/java/com/azizov/habitsense/DailyDataRepositoryWriteInstrumentedTest.kt`
  - [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md)
- Must stay untouched:
  - All entities, `HabitSenseDatabase` (version stays 2), and `DatabaseProvider`
  - `HabitSenseApplication.kt` (the constructor is unchanged, so the wiring is unchanged)
  - Everything under `domain/` and `ui/`
  - Existing tests and `.cursor/rules/`
- Keep the existing functions `getHabitIds`, `buildDailyData`, `buildDailyDataRange`, `buildTrailingWindow`, and `buildDailyDataFromRaw` exactly as they are.
- A new `@Query` on a DAO does not change the Room schema, so do not bump the database version.

```mermaid
flowchart LR
    TodayVM["TodayViewModel (step 2)"] --> Repo[DailyDataRepository]
    DomainsVM["DomainsViewModel (step 3)"] --> Repo
    Repo -->|"observe* Flow"| Daos[DAOs]
    Repo -->|"validated suspend writes"| Daos
    Daos --> Room[(Room)]
```

## 1. DAO addition
In `ExpenseLogDao.kt`, add after `observeBetweenDates`:
```kotlin
@Query("DELETE FROM expense_logs WHERE id = :expenseId")
suspend fun deleteById(expenseId: Long): Int
```
Add no other DAO methods. Unchecking a habit writes `completed = false`, which means the same as having no log, and a mood change is a REPLACE, so neither needs a delete.

## 2. `DailyDataRepository`: read Flows
New imports:
- `com.azizov.habitsense.data.local.entity.MoodLogEntity`
- `com.azizov.habitsense.data.local.entity.ExpenseLogEntity`
- `kotlinx.coroutines.flow.Flow`

```kotlin
fun observeHabits(): Flow<List<HabitEntity>> = habitDao.observeAll()

fun observeHabitLogs(startDate: String, endDate: String): Flow<List<HabitLogEntity>>
fun observeMoodLogs(startDate: String, endDate: String): Flow<List<MoodLogEntity>>
fun observeExpenses(startDate: String, endDate: String): Flow<List<ExpenseLogEntity>>
```
- Each range function first calls `requireValidRange(startDate, endDate)`, then returns the matching `*Dao.observeBetweenDates(startDate, endDate)`.
- Today calls them with `(today, today)` and Domains with its own range. Do not add separate single-day variants.
- These are plain functions, not `suspend`. Room runs Flow queries off the main thread.
- Return entities unchanged. Do not add new domain models, and do not map, filter, or compute completion rates here. Active-habit logic stays in `buildDailyDataFromRaw` and the strategies.

## 3. `DailyDataRepository`: validated writes
All writes are `suspend` and report bad input by throwing `IllegalArgumentException` through `require` or `requireNotNull`, with a readable message. Step 2's ViewModel catches it and turns it into a field error. The repository never calls `LocalDate.now()`; callers pass the `dateString`.

```kotlin
suspend fun addHabit(name: String, createdAtDateString: String): Long
```
- Do `val trimmed = name.trim()`, then `require(trimmed.isNotEmpty()) { "Habit name must not be blank" }` and `requireValidDate(createdAtDateString)`.
- Return `habitDao.insert(HabitEntity(name = trimmed, createdAtDateString = createdAtDateString))`. Always use `insert` with `id = 0`; never `update` and never REPLACE.

```kotlin
suspend fun setHabitCompletion(habitId: Long, dateString: String, completed: Boolean)
```
- First `requireValidDate(dateString)`.
- Then `val habit = requireNotNull(habitDao.getById(habitId)) { "Habit $habitId does not exist" }`.
- Then `require(dateString >= habit.createdAtDateString) { "Cannot log habit $habitId before ${habit.createdAtDateString}" }`. This keeps the rule that a habit is never logged or treated as missed before it was created. String comparison is safe because both dates have passed `DateStringUtils.isValid` and are in `YYYY-MM-DD`.
- Finally `habitLogDao.insert(HabitLogEntity(habitId = habitId, dateString = dateString, completed = completed))`. REPLACE on `habitId + dateString` keeps exactly one row per habit per day.

```kotlin
suspend fun setMood(dateString: String, mood: Int)
```
- `requireValidDate(dateString)` and `require(mood in MOOD_RANGE) { "Mood must be 1..5" }`.
- Then `moodLogDao.insert(MoodLogEntity(dateString = dateString, mood = mood))`. REPLACE on `dateString` keeps one mood per day.

```kotlin
suspend fun addExpense(dateString: String, amount: Double, note: String?): Long
```
- `requireValidDate(dateString)` and `require(amount.isFinite() && amount > 0.0) { "Expense amount must be > 0" }`. This rejects `0.0`, negative values, `NaN`, and infinity.
- Normalize the note with `note?.trim()?.takeIf { it.isNotEmpty() }`.
- Return `expenseLogDao.insert(ExpenseLogEntity(dateString = dateString, amount = amount, note = normalizedNote))`. With `id = 0` the id is auto-generated, so every call adds a new row.

```kotlin
suspend fun deleteExpense(expenseId: Long): Boolean = expenseLogDao.deleteById(expenseId) > 0
```
- An id that doesn't exist returns `false` and does not throw.

Private helpers and constant at the bottom of the class:
```kotlin
private fun requireValidDate(dateString: String) =
    require(DateStringUtils.isValid(dateString)) { "Invalid dateString: $dateString" }

private fun requireValidRange(startDate: String, endDate: String) {
    requireValidDate(startDate)
    requireValidDate(endDate)
    require(startDate <= endDate) { "startDate must be <= endDate" }
}

companion object {
    val MOOD_RANGE = 1..5
}
```
Do not add habit rename or delete here; they come with the edit flow later.

## 4. Instrumented test
New file `app/src/androidTest/java/com/azizov/habitsense/DailyDataRepositoryWriteInstrumentedTest.kt`:
- Follow the setup in `DataLayerSafetyInstrumentedTest`: `Room.inMemoryDatabaseBuilder(...).allowMainThreadQueries().build()` in `@Before`, `database.close()` in `@After`, and `runBlocking` tests.
- Never use `DatabaseProvider` or `habitsense.db`.
- Build the repository from `database.habitDao()`, `habitLogDao()`, `moodLogDao()`, and `expenseLogDao()`.
- Read Flows with `kotlinx.coroutines.flow.first()`.

Test cases (one `@Test` each):
1. `addHabit` trims the name; `observeHabits().first()` contains exactly that habit.
2. `addHabit("   ", ...)` and `addHabit("Read", "2026-13-01")` both throw `IllegalArgumentException`, and no row is inserted.
3. Calling `setHabitCompletion` twice on the same day (true, then false) leaves exactly one row in `observeHabitLogs(d, d).first()`, with `completed == false`.
4. `setHabitCompletion` before `createdAtDateString` throws, and with an unknown `habitId` it throws. Neither writes a row.
5. `setMood` with 0 and with 6 throws. With 2, then 4, on the same day, `observeMoodLogs(d, d).first()` has exactly one row with mood 4.
6. `addExpense` with `0.0`, `-1.0`, and `Double.NaN` throws. Two valid adds on the same day give two rows. A note of `"  "` is stored as `null`.
7. `deleteExpense(id)` returns `true` and removes the row; calling it again with the same id returns `false`.
8. `observeExpenses("2026-01-02", "2026-01-01")` throws `IllegalArgumentException` when called, before any collection starts.

## 5. Docs
In [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md):
- Data-layer rules table: add a sentence above it saying the UI goes through `DailyDataRepository` (`addHabit`, `setHabitCompletion`, `setMood`, `addExpense`, `deleteExpense`). Then add an "Delete expense" row that uses `ExpenseLogDao.deleteById`.
- The "Missing DAO operations" paragraph: remove expense deletion from the missing list. Keep single habit log delete, mood log delete, and expense update listed as not yet added.
- In the ViewModels section, replace "`DailyDataRepository` does not expose Flows yet. Add repository functions that wrap the DAO `observe*` queries; the ViewModel depends on the repository." with a short list of the new functions:
  - `observeHabits()` and `observeHabitLogs`, `observeMoodLogs`, `observeExpenses` (each takes `startDate, endDate`)
  - The writes validate on the way in (mood 1..5, amount > 0, valid `dateString`, no habit log before `createdAtDateString`) and throw `IllegalArgumentException` on bad input.

## 6. Verification
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DailyDataRepositoryWriteInstrumentedTest
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DataLayerSafetyInstrumentedTest
```
- `git diff --stat` must list only the four files in Scope.
