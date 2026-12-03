---
name: "Step 3: Domains tab charts"
overview: "Domains shows three charts (habit completion, mood, daily spend) for the last 7, 30, or 90 days ending yesterday, chosen with chips. Data comes from one new repository Flow that reuses the existing DailyData builder, so active-habit rules are not reimplemented. Charts use Vico 1.16.0 through one shared TrendChart composable. No Room schema, strategy, or feature changes."
todos:
  - id: "deps"
    content: "Add Vico 1.16.0 compose and compose-m3 to libs.versions.toml and app/build.gradle.kts"
    status: pending
  - id: "repo"
    content: "Add DailyDataRepository.observeDailyDataRange reusing buildDailyDataFromRaw, plus one instrumented test case"
    status: pending
  - id: "common"
    content: "Create ui/common/TrendChart.kt and ui/common/ChoiceChipRow.kt; switch Insights mode chips to ChoiceChipRow"
    status: pending
  - id: "vm"
    content: "Rewrite DomainsViewModel: DomainsRange, DomainsState, SelectRange/ScreenResumed/DismissError, observe(range, endDate)"
    status: pending
  - id: "screen"
    content: "Rewrite DomainsScreen: LifecycleResumeEffect, range chips, date caption, three SectionCards with TrendChart or EmptyState"
    status: pending
  - id: "docs"
    content: "Update PIPELINE_OVERVIEW.md: repository Flow list, Domains tab paragraph, chart library, androidTest row"
    status: pending
  - id: "verify"
    content: "Build, lint, run DailyDataRepositoryWriteInstrumentedTest, manual checks with the debug day screen, scoped diff"
    status: pending
isProject: false
---

# Step 3: Domains tab charts (7 / 30 / 90 days)

## Scope
- Files that change:
  - [gradle/libs.versions.toml](gradle/libs.versions.toml), [app/build.gradle.kts](app/build.gradle.kts)
  - [app/src/main/java/com/azizov/habitsense/data/repository/DailyDataRepository.kt](app/src/main/java/com/azizov/habitsense/data/repository/DailyDataRepository.kt): one new function
  - [app/src/androidTest/java/com/azizov/habitsense/DailyDataRepositoryWriteInstrumentedTest.kt](app/src/androidTest/java/com/azizov/habitsense/DailyDataRepositoryWriteInstrumentedTest.kt): one new test
  - New `app/src/main/java/com/azizov/habitsense/ui/common/TrendChart.kt` and `ui/common/ChoiceChipRow.kt`
  - [ui/domains/DomainsViewModel.kt](app/src/main/java/com/azizov/habitsense/ui/domains/DomainsViewModel.kt), [ui/domains/DomainsScreen.kt](app/src/main/java/com/azizov/habitsense/ui/domains/DomainsScreen.kt)
  - [ui/insights/InsightsScreen.kt](app/src/main/java/com/azizov/habitsense/ui/insights/InsightsScreen.kt): swap the two mode `FilterChip`s for `ChoiceChipRow`, no behavior change
  - [docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md)
- Must stay untouched: entities, DAOs, `HabitSenseDatabase` (version 2), `domain/` (including `DailyData`), `HabitSenseApplication.kt`, `ui/navigation/`, `ui/today/`, `ui/debug/`, `InsightsViewModel.kt`, other tests, `.cursor/rules/`.
- No strategies, no `StrategyExecutor`, no `Dispatchers.Default`.

```mermaid
flowchart LR
    Room[(Room)] -->|"4 DAO observe flows"| Repo["DailyDataRepository.observeDailyDataRange"]
    Repo -->|"List of DailyData, one per day"| VM[DomainsViewModel]
    VM -->|"ChartPoint lists + labels"| Screen[DomainsScreen]
    Screen --> Chart["ui/common TrendChart (Vico)"]
```

## 1. Dependencies
- `[versions]`: `vico = "1.16.0"`.
- `[libraries]`:
  - `vico-compose = { group = "com.patrykandpatrick.vico", name = "compose", version.ref = "vico" }`
  - `vico-compose-m3 = { group = "com.patrykandpatrick.vico", name = "compose-m3", version.ref = "vico" }`
- `app/build.gradle.kts`: `implementation(libs.vico.compose)` and `implementation(libs.vico.compose.m3)` after `navigation.compose`.
- Do not use Vico 2.x or 3.x (3.x is Compose Multiplatform and needs Kotlin 2.4 / Compose 1.12). Do not change `composeBom` or Kotlin. Vico 1.16 imports Compose BOM 2024.11.00, so Gradle resolves Compose 1.7.x patch versions slightly higher; that is expected.

## 2. Repository: one Flow of `DailyData`
In `DailyDataRepository.kt`, add next to the other `observe*` functions (new import `kotlinx.coroutines.flow.combine`):
```kotlin
fun observeDailyDataRange(startDate: String, endDate: String): Flow<List<DailyData>> {
    requireValidRange(startDate, endDate)
    val dates = DateStringUtils.datesBetweenInclusive(startDate, endDate)
    return combine(
        habitDao.observeAll(),
        habitLogDao.observeBetweenDates(startDate, endDate),
        moodLogDao.observeBetweenDates(startDate, endDate),
        expenseLogDao.observeBetweenDates(startDate, endDate)
    ) { habits, habitLogs, moodLogs, expenseLogs ->
        val logsByDate = habitLogs.groupBy { it.dateString }
        val moodByDate = moodLogs.associateBy { it.dateString }
        val expensesByDate = expenseLogs.groupBy { it.dateString }
        dates.map { date ->
            buildDailyDataFromRaw(
                dateString = date,
                habits = habits,
                habitLogsForDay = logsByDate[date].orEmpty(),
                moodForDay = moodByDate[date]?.mood,
                expensesForDay = expensesByDate[date].orEmpty().map { it.amount }
            )
        }
    }
}
```
- It must call the existing private `buildDailyDataFromRaw`, so each day has the same `activeHabitIds` and no-log-means-missed semantics as `buildDailyDataRange`. Do not copy that logic into the ViewModel.
- One entry per calendar day, empty days included. Invalid range throws `IllegalArgumentException` before collection, like the other `observe*` functions.

## 3. Shared composables (`ui/common/`)

### `TrendChart.kt`
```kotlin
data class ChartPoint(val x: Int, val y: Float)

enum class TrendChartType { LINE, COLUMN }

@Composable
fun TrendChart(
    points: List<ChartPoint>,
    xLabels: List<String>,
    labelSpacing: Int,
    type: TrendChartType,
    modifier: Modifier = Modifier,
    minY: Float? = null,
    maxY: Float? = null
)
```
Body (Vico 1.16 legacy API, all verified against the v1.16.0 source):
- `val model = remember(points) { entryModelOf(points.map { entryOf(it.x, it.y) }) }` (`com.patrykandpatrick.vico.core.entry.entryModelOf`, `entryOf`).
- `val overrider = remember(xLabels.size, minY, maxY) { AxisValuesOverrider.fixed(minX = 0f, maxX = (xLabels.size - 1).coerceAtLeast(0).toFloat(), minY = minY, maxY = maxY) }` (`com.patrykandpatrick.vico.core.chart.values.AxisValuesOverrider`). Fixing x to the full window keeps days without data as visible gaps at the right positions.
- `val chart = when (type) { TrendChartType.LINE -> lineChart(axisValuesOverrider = overrider); TrendChartType.COLUMN -> columnChart(axisValuesOverrider = overrider) }`.
- `val bottomFormatter = remember(xLabels) { AxisValueFormatter<AxisPosition.Horizontal.Bottom> { value, _ -> xLabels.getOrNull(value.roundToInt()) ?: "" } }`.
- `val itemPlacer = remember(labelSpacing) { AxisItemPlacer.Horizontal.default(spacing = labelSpacing) }`.
- Render:
```kotlin
ProvideChartStyle(m3ChartStyle()) {
    Chart(
        chart = chart,
        model = model,
        modifier = modifier,
        startAxis = rememberStartAxis(),
        bottomAxis = rememberBottomAxis(valueFormatter = bottomFormatter, itemPlacer = itemPlacer),
        chartScrollSpec = rememberChartScrollSpec(isScrollEnabled = false),
        isZoomEnabled = false,
        getXStep = { 1f }
    )
}
```
- `getXStep = { 1f }` is required: without it Vico uses the GCD of x gaps, so sparse mood points (for example x = 0 and 4) would misplace labels.
- Scrolling and zoom are off, so a 90-day window scales to the card width.
- Precondition: callers pass a non-empty `points`; the caller shows `EmptyState` otherwise. Every `x` must be in `0 until xLabels.size`.
- Add one `@Preview` in `HabitSenseTheme` with 7 sample points and labels, like the other `ui/common` files.

### `ChoiceChipRow.kt`
```kotlin
@Composable
fun <T> ChoiceChipRow(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
)
```
- A `Row(horizontalArrangement = Arrangement.spacedBy(8.dp))` with one `FilterChip(selected = it == selected, onClick = { onSelect(it) }, label = { Text(label(it)) })` per option. Add a `@Preview`.
- In `InsightsScreen.kt`, replace the two hand-written mode chips with `ChoiceChipRow(options = StrategyMode.entries, selected = state.strategyMode, label = { if (it == StrategyMode.BASELINE) "Baseline" else "Complex" }, onSelect = { viewModel.onEvent(InsightsEvent.SelectStrategyMode(it)) })`. Same events, same labels.

## 4. `DomainsViewModel.kt`
```kotlin
enum class DomainsRange(val days: Int, val label: String, val labelSpacing: Int) {
    WEEK(7, "7 days", 1),
    MONTH(30, "30 days", 7),
    QUARTER(90, "90 days", 15)
}

data class DomainsState(
    val range: DomainsRange = DomainsRange.MONTH,
    val startDate: String = "",
    val endDate: String = "",
    val xLabels: List<String> = emptyList(),
    val completionPoints: List<ChartPoint> = emptyList(),
    val moodPoints: List<ChartPoint> = emptyList(),
    val spendPoints: List<ChartPoint> = emptyList(),
    val isLoading: Boolean = true,
    val errorMessage: String? = null
) {
    val hasData: Boolean
        get() = completionPoints.isNotEmpty() || moodPoints.isNotEmpty() || spendPoints.isNotEmpty()
}

sealed class DomainsEvent {
    data class SelectRange(val range: DomainsRange) : DomainsEvent()
    data object ScreenResumed : DomainsEvent()
    data object DismissError : DomainsEvent()
}
```
- Remove the old `isEmpty` field and the `@Suppress("unused")`. Keep the constructor and `Factory`.
- `private var observeJob: Job? = null`.
- `private fun yesterday(): String = DateStringUtils.minusDays(DateStringUtils.format(LocalDate.now()), 1)`. The window ends yesterday so a partially logged today does not drag the completion line down, and future rows written from the debug day screen are excluded.
- `init { observe(state.range, yesterday()) }`.

`private fun observe(range: DomainsRange, endDate: String)`:
- `val startDate = DateStringUtils.minusDays(endDate, range.days - 1L)`.
- `state = state.copy(range = range, startDate = startDate, endDate = endDate, isLoading = true)`.
- `observeJob?.cancel()`, then `observeJob = viewModelScope.launch { dailyDataRepository.observeDailyDataRange(startDate, endDate).catch { e -> state = state.copy(isLoading = false, errorMessage = e.message ?: "Could not load history") }.collect { days -> state = state.copy(<mapped fields>, isLoading = false) } }`.
- Mapping (a private function in the same file, `days` is index-aligned with x):
  - `xLabels = days.map { DateStringUtils.parse(it.dateString).format(LABEL_FORMATTER) }` with `private val LABEL_FORMATTER = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())`.
  - `completionPoints`: for each index where `day.activeHabitIds.isNotEmpty()`, `ChartPoint(index, day.activeHabitCompletionRate() * 100f)`. Days with no active habit are omitted, not plotted as 0 (`activeHabitCompletionRate()` returns 0 for them).
  - `moodPoints`: for each index where `day.mood != null`, `ChartPoint(index, day.mood.toFloat())`.
  - `spendPoints`: if `days.none { it.expenseCount > 0 }`, `emptyList()`; otherwise every index `ChartPoint(index, day.expenseTotal.toFloat())`. A day without expenses is 0, the same convention `DailyData` and the high-spend threshold use.
- Use `copy` on these fields only; never replace `state` wholesale.

`onEvent`:
- `SelectRange`: if `event.range == state.range`, return; else `observe(event.range, state.endDate)`.
- `ScreenResumed`: `val end = yesterday()`; if `end == state.endDate`, return; else `observe(state.range, end)`. Same midnight handling as Today.
- `DismissError`: `state.copy(errorMessage = null)`.

## 5. `DomainsScreen.kt`
- Keep the signature. At the top: `LifecycleResumeEffect(Unit) { viewModel.onEvent(DomainsEvent.ScreenResumed); onPauseOrDispose { } }`.
- Keep the loading spinner and the error text with Dismiss.
- Layout: `Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp))`:
  1. `ChoiceChipRow(options = DomainsRange.entries, selected = state.range, label = { it.label }, onSelect = { viewModel.onEvent(DomainsEvent.SelectRange(it)) })`.
  2. `Text("${state.startDate} – ${state.endDate}", style = bodySmall, color = onSurfaceVariant)`.
  3. If `!state.hasData`: `EmptyState("No history yet", "Log a few days on Today to see trends.")` and nothing else.
  4. Otherwise three `SectionCard`s, each showing `TrendChart` when its points are non-empty, else a small `EmptyState`:
     - "Habit completion (%)": `TrendChart(state.completionPoints, state.xLabels, state.range.labelSpacing, TrendChartType.LINE, minY = 0f, maxY = 100f)`; empty text "No active habits in this range".
     - "Mood (1–5)": `TrendChart(state.moodPoints, ..., TrendChartType.LINE, minY = 1f, maxY = 5f)`; empty text "No mood logged in this range".
     - "Daily spend": `TrendChart(state.spendPoints, ..., TrendChartType.COLUMN, minY = 0f)`; empty text "No expenses in this range".
- The screen does not import Vico, `DailyData`, `LocalDate`, or any DAO; it only passes state into `TrendChart`.

## 6. Test
Add one `@Test` to `DailyDataRepositoryWriteInstrumentedTest`:
- `observeDailyDataRange_matchesBuildDailyDataRange()`:
  - Habit A created `2026-01-01`, habit B created `2026-01-03`.
  - Log A done on `01-01`, A missed on `01-02`, B done on `01-03`; mood 4 on `01-02`; expense 10.0 on `01-03`.
  - Assert `observeDailyDataRange("2026-01-01", "2026-01-04").first() == buildDailyDataRange("2026-01-01", "2026-01-04")`.
  - Assert 4 entries, B not in `activeHabitIds` on `01-01`/`01-02`, and `01-04` has mood `null`, `expenseCount` 0, and both habits active and missed.

## 7. Docs ([docs/PIPELINE_OVERVIEW.md](docs/PIPELINE_OVERVIEW.md))
- In the `DailyDataRepository exposes` list (ViewModels section), add `observeDailyDataRange(startDate, endDate)`: one `DailyData` per day built by the same code as `buildDailyDataRange`, re-emitted when any of the four tables changes.
- Replace "Today and Domains collect with `combine(...)`" so it says Today combines the four `observe*` Flows in the ViewModel, while Domains collects `observeDailyDataRange`, which does the `combine` inside the repository so active-habit logic stays in one place.
- Add a **Domains tab** paragraph:
  - 7 / 30 / 90-day chips (default 30), window ends yesterday; `ScreenResumed` moves the window after midnight.
  - Habit completion = `activeHabitCompletionRate() * 100` on days with at least one active habit; days with none are gaps.
  - Mood is plotted only on logged days; spend is the daily total, 0 on days without expenses, and the spend chart is hidden when the window has no expenses.
  - Charts use Vico 1.16.0 through `ui/common/TrendChart` (fixed x range, step 1, no scroll/zoom).
  - Past data for testing is entered on the debug day screen.
- In "What androidTest proves today", extend the **Repository writes** row: `observeDailyDataRange` equals `buildDailyDataRange` for the same range.

## 8. Verification
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app:lintDebug
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.azizov.habitsense.DailyDataRepositoryWriteInstrumentedTest
./gradlew :app:installDebug
```
Manual checks (write real rows into the on-device `habitsense.db` via the debug day screen):
1. Empty database: Domains shows "No history yet"; the chips still switch.
2. Add a habit created 10 days ago, log a few days; the completion line starts at the creation date, with no points before it.
3. Log mood on some days only; mood points appear only on those days, y axis fixed 1..5.
4. Add expenses on some days; the column chart shows them, other days at 0.
5. Write a row for tomorrow on the debug screen; it does not appear on Domains.
6. 7 → 30 → 90: the date caption changes, labels do not overlap, the chart fits the card width without scrolling.
7. Switch to Today, log something for yesterday via the debug screen, come back: Domains updates without reopening.
- `git diff --stat` lists only the files in Scope.
