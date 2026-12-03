---
name: "Debug day screen"
overview: "Add a debuggable-only screen that reuses Today’s repository writes and shared rows, with day arrows and a habit creation-date field. An instrumented Compose test drives that screen against an in-memory database. Today, the bottom bar, and the synthetic generator stay unchanged."
todos:
  - id: "expense-row"
    content: "Move ExpenseRow to ui/common and point TodayScreen at it"
    status: pending
  - id: "debug-vm"
    content: "Add DebugDayViewModel with day arrows, creation-date add, and Today write behavior"
    status: pending
  - id: "debug-ui-nav"
    content: "Add DebugDayScreen, debuggable Today entry, and debug_day route outside the bottom bar"
    status: pending
  - id: "instrumented-test"
    content: "Add DebugDayScreenInstrumentedTest against in-memory Room, covering every debug-day behavior"
    status: pending
  - id: "docs"
    content: "Document the debug day screen and its instrumented test in PIPELINE_OVERVIEW.md"
    status: pending
isProject: false
---

# Debug day screen

A debug-only screen for writing ordinary Room rows on any calendar day. It is not a fourth tab and it does not seed synthetic data.

## Files

- Create [app/src/main/java/com/azizov/habitsense/ui/debug/DebugDayViewModel.kt](app/src/main/java/com/azizov/habitsense/ui/debug/DebugDayViewModel.kt)
- Create [app/src/main/java/com/azizov/habitsense/ui/debug/DebugDayScreen.kt](app/src/main/java/com/azizov/habitsense/ui/debug/DebugDayScreen.kt)
- Create [app/src/main/java/com/azizov/habitsense/ui/common/ExpenseRow.kt](app/src/main/java/com/azizov/habitsense/ui/common/ExpenseRow.kt) by moving the private `ExpenseRow` out of [TodayScreen.kt](app/src/main/java/com/azizov/habitsense/ui/today/TodayScreen.kt)
- Edit [app/src/main/java/com/azizov/habitsense/ui/navigation/HabitSenseApp.kt](app/src/main/java/com/azizov/habitsense/ui/navigation/HabitSenseApp.kt)
- Edit [app/src/main/java/com/azizov/habitsense/ui/today/TodayScreen.kt](app/src/main/java/com/azizov/habitsense/ui/today/TodayScreen.kt) only to add the entry button and call the shared `ExpenseRow`
- Edit [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md) with one short paragraph and one androidTest table row
- Create [app/src/androidTest/java/com/azizov/habitsense/DebugDayScreenInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/DebugDayScreenInstrumentedTest.kt)
- Do not edit `TodayViewModel`, `DailyDataRepository`, DAOs, entities, `SyntheticDataGenerator`, strategies, or `app/build.gradle.kts`

## Shared expense row

Replace Today’s private `ExpenseRow` with:

```kotlin
@Composable
fun ExpenseRow(
    amount: Double,
    note: String?,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
)
```

Keep the current layout: `%.2f` with `Locale.getDefault()`, optional note with ellipsis, delete icon content description `"Delete expense"`. `TodayScreen` calls `ExpenseRow(item.amount, item.note) { ... }`.

## Navigation

In `HabitSenseApp.kt`, add `private const val DEBUG_DAY_ROUTE = "debug_day"`. Do not add it to `TopLevelDestination`. The bottom bar stays Today, Domains, Insights.

`buildFeatures` does not enable `BuildConfig`. Gate the entry with `LocalContext.current.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE`. Pass this into Today:

```kotlin
fun TodayScreen(
    modifier: Modifier = Modifier,
    onOpenDebug: (() -> Unit)? = null,
    viewModel: TodayViewModel = viewModel(factory = TodayViewModel.Factory),
)
```

When `onOpenDebug != null`, show a `TextButton` labeled `Debug day` directly under the date text. `HabitSenseApp` passes `{ navController.navigate(DEBUG_DAY_ROUTE) }` only when the flag is set, otherwise `null`. Release builds are not debuggable, so the button is absent there.

```kotlin
composable(DEBUG_DAY_ROUTE) {
    DebugDayScreen(onBack = { navController.popBackStack() })
}
```

Existing bottom-bar `navigate` already uses `popUpTo(startDestination)` plus `saveState` / `restoreState`. That pops `debug_day`. Do not save or restore the debug back stack entry.

## ViewModel

```kotlin
data class DebugHabitItem(val habitId: Long, val name: String, val completed: Boolean)
data class DebugExpenseItem(val id: Long, val amount: Double, val note: String?)

data class DebugDayState(
    val dateString: String = "",
    val habits: List<DebugHabitItem> = emptyList(),
    val mood: Int? = null,
    val expenses: List<DebugExpenseItem> = emptyList(),
    val habitNameDraft: String = "",
    val habitNameError: String? = null,
    val habitCreatedAtDraft: String = "",
    val habitCreatedAtError: String? = null,
    val expenseAmountDraft: String = "",
    val expenseNoteDraft: String = "",
    val expenseAmountError: String? = null,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

sealed class DebugDayEvent {
    data object PreviousDay : DebugDayEvent()
    data object NextDay : DebugDayEvent()
    data class UpdateHabitNameDraft(val name: String) : DebugDayEvent()
    data class UpdateHabitCreatedAtDraft(val createdAt: String) : DebugDayEvent()
    data object AddHabit : DebugDayEvent()
    data class ToggleHabit(val habitId: Long, val completed: Boolean) : DebugDayEvent()
    data class UpdateMood(val mood: Int) : DebugDayEvent()
    data class UpdateExpenseAmountDraft(val amount: String) : DebugDayEvent()
    data class UpdateExpenseNoteDraft(val note: String) : DebugDayEvent()
    data object SaveExpense : DebugDayEvent()
    data class DeleteExpense(val expenseId: Long) : DebugDayEvent()
    data object DismissError : DebugDayEvent()
}

class DebugDayViewModel(private val dailyDataRepository: DailyDataRepository) : ViewModel() {
    var state by mutableStateOf(DebugDayState())
        private set
    fun onEvent(event: DebugDayEvent)
}
```

`Factory` matches `TodayViewModel.Factory`: read `HabitSenseApplication` from `APPLICATION_KEY` and pass `app.dailyDataRepository`.

`init` sets `dateString` and `habitCreatedAtDraft` to `DateStringUtils.format(LocalDate.now())`, then calls `observe` for that date. There is no `ScreenResumed` event and no `LifecycleResumeEffect`. Leaving the screen and opening it again starts at today because the back stack entry is not restored.

`observe(dateString)` is the Today collector, with debug types and the catch message `"Could not load day"`:

- `observeHabits()`, `observeHabitLogs(date, date)`, `observeMoodLogs(date, date)`, `observeExpenses(date, date)`
- habits: `createdAtDateString <= dateString`, mapped to `DebugHabitItem(id, name, completedById[id] ?: false)`
- mood: `moods.firstOrNull()?.mood`
- expenses: `sortedBy { it.id }` to `DebugExpenseItem`
- `collect` replaces `habits`, `mood`, `expenses` and sets `isLoading = false`. It does not touch drafts.

```kotlin
private fun showDay(dateString: String) {
    state = state.copy(
        dateString = dateString,
        habits = emptyList(),
        mood = null,
        expenses = emptyList(),
        habitNameDraft = "",
        habitNameError = null,
        habitCreatedAtDraft = dateString,
        habitCreatedAtError = null,
        expenseAmountDraft = "",
        expenseNoteDraft = "",
        expenseAmountError = null,
        isLoading = true,
        errorMessage = null,
    )
    observe(dateString)
}
```

`PreviousDay` calls `showDay(DateStringUtils.plusDays(state.dateString, -1))`. `NextDay` calls `showDay(DateStringUtils.plusDays(state.dateString, 1))`. `plusDays` already accepts a negative count. No min or max date.

`showDay` does not change `isSaving` and does not cancel an in-flight write. Toggle, mood, add, and expense handlers copy `val date = state.dateString` (or the creation-date draft) before `launch`, same as Today.

`AddHabit`: if `isSaving`, return. Trim `habitCreatedAtDraft`. If `!DateStringUtils.isValid(createdAt)`, set `habitCreatedAtError = "Use YYYY-MM-DD"` and return without calling the repository. Otherwise set `isSaving = true` and call `dailyDataRepository.addHabit(name, createdAt)`. Success clears the name, both habit errors, and sets `habitCreatedAtDraft = state.dateString`. `IllegalArgumentException` (including `"Habit name must not be blank"`) goes to `habitNameError`. `finally` sets `isSaving = false`. A creation date after the selected day is valid: the insert succeeds and the habit stays off this day’s list until the selected day is on or after that date.

`UpdateHabitNameDraft` clears `habitNameError`. `UpdateHabitCreatedAtDraft` stores the raw text and clears `habitCreatedAtError`.

`ToggleHabit`, `UpdateMood`, `SaveExpense`, and `DeleteExpense` match Today: capture the selected `dateString` for the first three; amount parsing is `trim().replace(',', '.').toDoubleOrNull()` with error `"Enter an amount, e.g. 12.50"`; blank note is stored by the repository as null; `isSaving` guards only `AddHabit` and `SaveExpense`. Mood, toggle, and delete are not gated. Only `IllegalArgumentException` is caught. Unchecking calls `setHabitCompletion(..., completed = false)`; it does not delete the log. There is no mood-clear or habit-delete action.

## Screen

```kotlin
@Composable
fun DebugDayScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DebugDayViewModel = viewModel(factory = DebugDayViewModel.Factory),
)
```

The date row stays on screen while `isLoading` is true. Do not copy Today’s early `return` that hides the whole column.

Top to bottom: `TextButton` `Back` calling `onBack`; error text plus `Dismiss` when `errorMessage != null`; a `Row` with `IconButton` `Icons.AutoMirrored.Filled.ArrowBack` (`"Previous day"`), `Text(state.dateString, headlineSmall)`, and `IconButton` `Icons.AutoMirrored.Filled.ArrowForward` (`"Next day"`). Those icons are in the Material core set already pulled in by Material3. If a symbol fails to resolve, use `Icons.Filled.ArrowBack` and `Icons.Filled.ArrowForward`.

Put `Modifier.testTag` on the debug screen only:

- Back button `debug_back`
- previous arrow `debug_previous_day`
- next arrow `debug_next_day`
- date text `debug_date`
- habit name field `debug_habit_name`
- creation-date field `debug_created_on`
- Add button `debug_add_habit`
- each `HabitRow` `debug_habit_${habit.habitId}` via its existing `modifier` parameter
- amount field `debug_expense_amount`
- note field `debug_expense_note`
- Save expense button `debug_save_expense`

Mood chips stay plain text `"1"` through `"5"`. Delete keeps content description `"Delete expense"`.

While loading, show `CircularProgressIndicator` under the date row and omit the three cards. Otherwise reuse `SectionCard`, `HabitRow`, `MoodPicker`, `EmptyState`, and `ExpenseRow`.

Habits card: empty title `"No habits this day"`, message `"Habits created after this date stay hidden. Add one with a creation date on or before this day."` Then the same name field and `Add` button as Today, plus:

```kotlin
OutlinedTextField(
    value = state.habitCreatedAtDraft,
    onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateHabitCreatedAtDraft(it)) },
    label = { Text("Created on") },
    singleLine = true,
    isError = state.habitCreatedAtError != null,
    supportingText = state.habitCreatedAtError?.let { { Text(it) } },
)
```

Mood card is `MoodPicker` as on Today. Expenses card uses empty title `"No expenses this day"` and message `"Add what you spent on this day."`, then the same amount, note, and `Save expense` controls. Amount keyboard is `KeyboardType.Decimal`. `Add` and `Save expense` are disabled while `isSaving`.

## Docs

After the Today tab paragraph in [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md), add that `debug_day` exists only in debuggable builds, is not a `TopLevelDestination`, and that `DebugDayViewModel` observes one selected day. Arrows use `DateStringUtils.plusDays` with no clamp. `addHabit` receives `habitCreatedAtDraft`. Changing day clears drafts and restarts collection. Resume does not snap the debug date to today. Writes go through `DailyDataRepository`. `SyntheticDataGenerator` stays test-only.

In the "What androidTest proves today" table, add one row: `DebugDayScreenInstrumentedTest` drives the debug screen against an in-memory database and covers day arrows, creation date, per-day completion, mood, expense entry and delete, rejected input, draft clearing, and the Today entry button. It does not open `DatabaseProvider` or launch `MainActivity`.

## Edge cases the implementation must keep

- A habit created today is absent from an earlier debug day. Logging it there never happens because it is not in the list, and `setHabitCompletion` would reject it anyway.
- A habit whose creation date is yesterday or earlier appears on Today and on every debug day on or after that date. A missing log renders unchecked and means missed.
- A future selected day, or a future creation date, is allowed. Today’s filter `createdAtDateString <= today` hides a future habit until that date.
- Arrow during a half-typed expense or habit name discards those drafts. The in-flight save, if any, still writes the date captured when the event started.
- Arrow resets `Created on` to the newly selected day. Set the creation date and press Add before moving if the new habit must start on another day. The second habit does not remember the previous creation date.
- Invalid `Created on` does not insert. Blank name with a valid date surfaces the repository message on the name field.
- Today’s date, midnight `ScreenResumed` behavior, and three-tab back stacks stay as they are.
- No `StrategyExecutor`, no DAO call from a composable, no schema change.

## Instrumented test

Create `DebugDayScreenInstrumentedTest` in `app/src/androidTest/java/com/azizov/habitsense/`. `@RunWith(AndroidJUnit4::class)`. One `@get:Rule val compose = createComposeRule()` from `androidx.compose.ui.test.junit4`. Do not use `createAndroidComposeRule`, do not launch `MainActivity`, and do not construct `DebugDayViewModel.Factory` or `TodayViewModel.Factory`. The app process still runs `HabitSenseApplication.onCreate`; the test must not read or write `dailyDataRepository` from that application.

`@Before` copies the in-memory setup from `DailyDataRepositoryWriteInstrumentedTest`: `ApplicationProvider.getApplicationContext()`, `Room.inMemoryDatabaseBuilder(..., HabitSenseDatabase::class.java).allowMainThreadQueries().build()`, then `DailyDataRepository` with the four DAOs. `@After` calls `database.close()`. No `SyntheticDataGenerator`.

Each test builds `DebugDayViewModel(repository)` itself and calls `compose.setContent { HabitSenseTheme { DebugDayScreen(onBack = ..., viewModel = viewModel) } }`. The date row is visible during load; fields are not. Before typing or asserting a card, `compose.waitUntil(5_000)` until `onAllNodesWithTag("debug_created_on")` is non-empty. Use `performTextReplacement` on tagged fields so the prefilled creation date is replaced. After every click or save, `compose.waitForIdle()`, then assert both the node and Room through `runBlocking { flow.first() }`.

`today` means `DateStringUtils.format(LocalDate.now())`. `yesterday` is `DateStringUtils.plusDays(today, -1)`. `tomorrow` is `DateStringUtils.plusDays(today, 1)`.

Tests, one `@Test` each:

1. `opensOnTodayAndBackNotifies` — `debug_date` text is `today`. Click `debug_back`. The `onBack` lambda ran once. Habits, mood logs, and expenses are empty.
2. `arrowsMoveTheSelectedDay` — previous shows `yesterday`, next returns to `today`. Room stays empty.
3. `habitCreatedTodayIsHiddenYesterday` — leave `debug_created_on` as `today`, set `debug_habit_name` to `Read`, click `debug_add_habit`. Wait until tag `debug_habit_$id` exists and `assertIsOff`. Click previous. Wait until text `No habits this day` exists and `Read` does not. Room has one habit, name `Read`, `createdAtDateString == today`, and no habit log.
4. `earlierCreationDateIsVisibleOnThatDayAndOnToday` — go to `yesterday`, add `Walk` with the reset creation draft. `debug_habit_$id` is shown. Go to `today`. The same tag is shown and `assertIsOff`. Room `createdAtDateString == yesterday`.
5. `toggleWritesOnlyTheSelectedDay` — from test 4’s setup, on `yesterday` click the habit tag. `assertIsOn`. The only log is `yesterday` with `completed == true`. On `today` the tag `assertIsOff`. Click it: `today` log is `true` and `yesterday` stays `true`. Click it again: `assertIsOff`, `today` log is `false`, and that day still has one row.
6. `moodStaysOnItsDay` — click text `4`, then `onNodeWithText("4").assertIsSelected()`. Room mood for `today` is 4. On `yesterday`, `4` is not selected. Click `2`. Room yesterday is 2 and today is still 4. Back on `today`, `4` is selected.
7. `commaExpenseSavesOnTheSelectedDayAndDeleteRemovesIt` — on `yesterday`, replace amount with `12,50` and note with `coffee`, click `debug_save_expense`. Visible amount is `String.format(Locale.getDefault(), "%.2f", 12.5)` and text `coffee` exists. Room has one expense on `yesterday`, amount `12.5`, note `coffee`, and none on `today`. Click content description `Delete expense`. The amount text is gone and both days have no expenses.
8. `invalidCreationDateInsertsNothing` — replace `debug_created_on` with `2026-13-40`, name `Read`, click Add. Text `Use YYYY-MM-DD` is shown. Habits are empty.
9. `blankNameShowsRepositoryError` — leave creation date valid, replace the name with `   `, click Add. Text `Habit name must not be blank` is shown. Habits are empty.
10. `arrowDropsUnsavedDrafts` — type name `Read`, amount `8`, note `x`, then click next. `debug_date` is `tomorrow`. Name, amount, and note fields are empty. `debug_created_on` equals `tomorrow`. Room has no habits and no expenses.
11. `futureCreationDateHidesHabitUntilThatDay` — creation date `tomorrow`, name `Later`, Add. Text `No habits this day` is shown and Room has the habit. Next day shows tag `debug_habit_$id`.
12. `entryButtonFollowsTheCallback` — do not show `DebugDayScreen`. `setContent` `TodayScreen(onOpenDebug = null, viewModel = TodayViewModel(repository))` and assert text `Debug day` does not exist. Replace content with `onOpenDebug = { opened = true }` and the same in-memory `TodayViewModel`. Click `Debug day`. `opened` is true. This does not navigate and does not read the on-device repository.

Do not add a test that delays the DAO to prove the `isSaving` double-tap guard.

## Check

A device or emulator must be connected. From the repo root:

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DebugDayScreenInstrumentedTest
```