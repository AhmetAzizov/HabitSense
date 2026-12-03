---
name: "Today tab live data"
overview: "Make the Today tab live. TodayViewModel combines the four DailyDataRepository Flows for today's dateString and maps them into one TodayState. The tab can add habits, toggle completion, set mood, and add or delete expenses through the validated repository writes, and it switches to the new day when the screen resumes after midnight. It reuses the shared ui/common components, and nothing in the data layer changes."
todos:
  - id: "dep"
    content: "Add the lifecycle-runtime-compose library to libs.versions.toml and app/build.gradle.kts"
    status: pending
  - id: "vm"
    content: "Rewrite TodayViewModel: new TodayState, the 10 TodayEvent cases, observe(dateString) with combine and copy, the write handlers, and the ScreenResumed date switch"
    status: pending
  - id: "screen"
    content: "Rewrite TodayScreen: LifecycleResumeEffect, scroll Column with Habits, Mood, and Expenses SectionCards reusing HabitRow, MoodPicker, and EmptyState, plus a private ExpenseRow"
    status: pending
  - id: "docs"
    content: "Update PIPELINE_OVERVIEW.md: fix the collect pattern (copy, not replace) and add the Today tab paragraph"
    status: pending
  - id: "verify"
    content: "Run assembleDebug and lintDebug, installDebug, the 6 manual device checks, and confirm the diff touches only the scoped files"
    status: pending
isProject: false
---

# Step 2: Today tab with live data

## Scope
- Files that change:
  - [gradle/libs.versions.toml](gradle/libs.versions.toml) and [app/build.gradle.kts](app/build.gradle.kts): one dependency
  - [app/src/main/java/com/azizov/habitsense/ui/today/TodayViewModel.kt](app/src/main/java/com/azizov/habitsense/ui/today/TodayViewModel.kt)
  - [app/src/main/java/com/azizov/habitsense/ui/today/TodayScreen.kt](app/src/main/java/com/azizov/habitsense/ui/today/TodayScreen.kt)
  - [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md)
- Must stay untouched:
  - `data/` (repository, DAOs, entities) and `domain/`
  - `HabitSenseApplication.kt` and `ui/navigation/`
  - `ui/domains/` and `ui/insights/`
  - The four `ui/common/*` components, which are reused as they are
  - All tests and `.cursor/rules/`
- No strategies, no `StrategyExecutor`, and no `Dispatchers.Default`. Room `suspend` and Flow calls are already main-safe.

```mermaid
flowchart LR
    Screen[TodayScreen] -->|onEvent| VM[TodayViewModel]
    VM -->|"validated suspend writes"| Repo[DailyDataRepository]
    Repo --> Room[(Room)]
    Room -->|"observe* Flows"| Repo
    Repo -->|"combine 4 flows"| VM
    VM -->|"state = state.copy(content)"| Screen
```

## 1. Dependency (for `LifecycleResumeEffect`)
- `libs.versions.toml` `[libraries]`: add
  `androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycleRuntimeKtx" }`
- `app/build.gradle.kts`: add `implementation(libs.androidx.lifecycle.runtime.compose)` next to `lifecycle.viewmodel.compose`. Declare it directly rather than relying on Compose to pull it in.

## 2. `TodayViewModel.kt`

### UI models and state (same file)
```kotlin
data class TodayHabitItem(val habitId: Long, val name: String, val completed: Boolean)
data class TodayExpenseItem(val id: Long, val amount: Double, val note: String?)

data class TodayState(
    val dateString: String = "",
    val habits: List<TodayHabitItem> = emptyList(),
    val mood: Int? = null,
    val expenses: List<TodayExpenseItem> = emptyList(),
    val habitNameDraft: String = "",
    val habitNameError: String? = null,
    val expenseAmountDraft: String = "",
    val expenseNoteDraft: String = "",
    val expenseAmountError: String? = null,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null
)
```
- Remove the old `isEmpty` field. The screen uses `habits.isEmpty()` and `expenses.isEmpty()` instead.

### Events
```kotlin
sealed class TodayEvent {
    data class UpdateHabitNameDraft(val name: String) : TodayEvent()
    data object AddHabit : TodayEvent()
    data class ToggleHabit(val habitId: Long, val completed: Boolean) : TodayEvent()
    data class UpdateMood(val mood: Int) : TodayEvent()
    data class UpdateExpenseAmountDraft(val amount: String) : TodayEvent()
    data class UpdateExpenseNoteDraft(val note: String) : TodayEvent()
    data object SaveExpense : TodayEvent()
    data class DeleteExpense(val expenseId: Long) : TodayEvent()
    data object ScreenResumed : TodayEvent()
    data object DismissError : TodayEvent()
}
```

### Class
- Keep the constructor `TodayViewModel(private val dailyDataRepository: DailyDataRepository)` and remove `@Suppress("unused")`.
- Keep the companion `Factory` unchanged.
- Add a field `private var observeJob: Job? = null`.
- `init`: `val today = DateStringUtils.format(LocalDate.now())`, then `state = state.copy(dateString = today)` and `observe(today)`.

`private fun observe(dateString: String)`:
```kotlin
observeJob?.cancel()
observeJob = viewModelScope.launch {
    combine(
        dailyDataRepository.observeHabits(),
        dailyDataRepository.observeHabitLogs(dateString, dateString),
        dailyDataRepository.observeMoodLogs(dateString, dateString),
        dailyDataRepository.observeExpenses(dateString, dateString)
    ) { habits, logs, moods, expenses ->
        val completedById = logs.associate { it.habitId to it.completed }
        TodayContent(
            habits = habits
                .filter { it.createdAtDateString <= dateString }
                .map { TodayHabitItem(it.id, it.name, completedById[it.id] ?: false) },
            mood = moods.firstOrNull()?.mood,
            expenses = expenses.sortedBy { it.id }.map { TodayExpenseItem(it.id, it.amount, it.note) }
        )
    }
        .catch { e -> state = state.copy(isLoading = false, errorMessage = e.message ?: "Could not load today") }
        .collect { content ->
            state = state.copy(
                habits = content.habits,
                mood = content.mood,
                expenses = content.expenses,
                isLoading = false
            )
        }
}
```
- Add `private data class TodayContent(val habits: List<TodayHabitItem>, val mood: Int?, val expenses: List<TodayExpenseItem>)` at file level.
- Always use `copy` on content fields, never `state = content`, so unsaved draft text and field errors survive each Room emission.
- Habits whose `createdAtDateString` is after today are not shown, so they can't be toggled. A habit with no log today shows as unchecked (missed), which matches the `DailyData` rules.

### `onEvent` (one `when`)
- `UpdateHabitNameDraft` sets `habitNameDraft = event.name` and clears `habitNameError`.
- `AddHabit`:
  - If `state.isSaving`, return.
  - Capture `name = state.habitNameDraft` and `date = state.dateString`.
  - Set `state = state.copy(isSaving = true)` synchronously. Setting it before `launch` blocks a quick double tap from adding two habits.
  - In `viewModelScope.launch`, call `dailyDataRepository.addHabit(name, date)`.
  - On success, set `habitNameDraft = ""` and `habitNameError = null`.
  - Catch `IllegalArgumentException` and set `habitNameError = e.message`.
  - In `finally`, set `isSaving = false`.
- `ToggleHabit`: launch `setHabitCompletion(event.habitId, state.dateString, event.completed)`. Catch `IllegalArgumentException` and set `errorMessage = e.message` (for example, the habit was deleted). Do not gate on `isSaving`, because each habit-day is its own row.
- `UpdateMood`: launch `setMood(state.dateString, event.mood)`. Catch `IllegalArgumentException` and set `errorMessage`. Do not check the 1..5 range here; the repository is the single validator.
- `UpdateExpenseAmountDraft` and `UpdateExpenseNoteDraft` use `copy` on their draft. The amount draft also clears `expenseAmountError`.
- `SaveExpense`:
  - If `state.isSaving`, return.
  - Parse with `val amount = state.expenseAmountDraft.trim().replace(',', '.').toDoubleOrNull()`. Accepting the comma lets users with a comma decimal keyboard enter amounts.
  - If `amount == null`, set `expenseAmountError = "Enter an amount, e.g. 12.50"` and return.
  - Otherwise set `isSaving = true` synchronously, then launch `addExpense(date, amount, note)` using the captured date and note.
  - On success, set `expenseAmountDraft = ""`, `expenseNoteDraft = ""`, and `expenseAmountError = null`.
  - Catch `IllegalArgumentException` and set `expenseAmountError = e.message`. This covers 0, negative values, and NaN.
  - In `finally`, set `isSaving = false`.
- `DeleteExpense`: launch `deleteExpense(event.expenseId)`. A `false` result (already deleted) is ignored.
- `ScreenResumed`:
  - `val today = DateStringUtils.format(LocalDate.now())`. If `today == state.dateString`, return. This is always the case on first composition.
  - Otherwise set `state = state.copy(dateString = today, habits = emptyList(), mood = null, expenses = emptyList(), isLoading = true, habitNameError = null, expenseAmountError = null, errorMessage = null)`, then call `observe(today)`.
  - Drafts are kept. Clearing the content stops yesterday's rows from appearing under the new date.
- `DismissError` sets `errorMessage = null`.

Shared rules for all handlers:
- Each write reads `state.dateString` at the moment the event arrives.
- Never add or remove items in `habits` or `expenses` from a handler; the next Room emission does that.
- Catch only `IllegalArgumentException`.

## 3. `TodayScreen.kt`
- Keep the signature `fun TodayScreen(modifier: Modifier = Modifier, viewModel: TodayViewModel = viewModel(factory = TodayViewModel.Factory))`.
- Add at the top of the body:
```kotlin
LifecycleResumeEffect(Unit) {
    viewModel.onEvent(TodayEvent.ScreenResumed)
    onPauseOrDispose { }
}
```
- Keep the loading spinner and error text with Dismiss as they are.
- Layout: `Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp))`. Scroll position is UI-only state, so `remember` is fine.
  1. `Text(state.dateString, headlineSmall)`.
  2. `SectionCard("Habits")`:
     - If `state.habits.isEmpty()`, show `EmptyState("No habits yet", "Add a habit to start tracking.")`.
     - Otherwise, show `state.habits.forEach { HabitRow(it.name, it.completed, onCompletedChange = { c -> viewModel.onEvent(TodayEvent.ToggleHabit(it.habitId, c)) }) }`.
     - Then an `OutlinedTextField` with `value = state.habitNameDraft`, label "New habit", `singleLine`, `isError = state.habitNameError != null`, and `supportingText` showing the error.
     - Then `Button("Add", enabled = !state.isSaving) { onEvent(AddHabit) }`.
  3. `SectionCard("Mood")`: `MoodPicker(selectedMood = state.mood, onMoodSelected = { viewModel.onEvent(TodayEvent.UpdateMood(it)) })`.
  4. `SectionCard("Expenses")`:
     - If `state.expenses.isEmpty()`, show `EmptyState("No expenses today", "Add what you spent today.")`.
     - Otherwise, show one `ExpenseRow` per item.
     - Then the amount `OutlinedTextField` with `keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)`, `singleLine`, and error/supportingText from `expenseAmountError`.
     - Then the note `OutlinedTextField` labeled "Note (optional)", `singleLine`.
     - Then `Button("Save expense", enabled = !state.isSaving) { onEvent(SaveExpense) }`.
- Add `@Composable private fun ExpenseRow(item: TodayExpenseItem, onDelete: () -> Unit)` in the same file: a `Row` with the amount `String.format(Locale.getDefault(), "%.2f", item.amount)`, the note (weight 1f, ellipsis, hidden if null), and an `IconButton` showing `Icons.Default.Delete` with `contentDescription = "Delete expense"`.
  - It stays private because only Today uses it. Move it to `ui/common` when Domains needs it.
- Text fields take their value only from `state`. The screen keeps no local copy of drafts and collects no Flows.
- Do not use `HabitDao`, any entity class, or `LocalDate` in the screen.

## 4. Docs ([docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md), ViewModels section)
- Replace `combine(...) { ... }.collect { state = it }` with an explanation of the actual pattern: `combine(...)` maps to content, then `.collect { state = state.copy(<content fields>, isLoading = false) }`. Content fields are replaced on each emission and drafts and field errors are kept, so typing isn't erased when Room emits.
- Add a short "Today tab" paragraph covering:
  - It observes the four repository Flows for `(today, today)`.
  - It shows only habits with `createdAtDateString <= today`; a habit with no log shows as unchecked (missed).
  - Writes go through the validated repository functions, and an `IllegalArgumentException` becomes a field error (`habitNameError`, `expenseAmountError`) or `errorMessage`.
  - The amount draft accepts `,` or `.` as the decimal separator.
  - On `ScreenResumed`, if `DateStringUtils.format(LocalDate.now())` changed, the ViewModel switches to the new day and restarts collection. Drafts are kept, so a log after midnight is not written to yesterday.

## 5. Verification
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app:installDebug
```
Manual checks on device. Note these write real rows into the on-device `habitsense.db`.
1. Adding a blank habit name shows a field error, and no row appears.
2. Add "Read": it appears unchecked. Tapping the row toggles it, and the state survives a tab switch and coming back.
3. Choose mood 2, then 4: only 4 is selected.
4. Amount "abc" shows the parse error. "0" shows the repository error. "12,50" saves 12.50 and clears both fields.
5. Type a draft amount, switch tabs, and come back: the draft is still there. Delete an expense and the row disappears.
6. Quick double tap on Add creates only one habit.
- `git diff --stat` lists only the files in Scope.
