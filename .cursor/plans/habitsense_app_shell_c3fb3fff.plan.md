---
name: "HabitSense app shell"
overview: "Add a static three-tab Compose shell with bottom navigation (Today, Domains, Insights). It has one hand-wired ViewModel per tab, built from HabitSenseApplication, and four shared composables in ui/common. No tab loads data yet, so each shows the shared empty state. Room, repositories, strategies, and feature code are not modified."
todos:
  - id: "deps"
    content: "Add lifecycle-viewmodel-compose and navigation-compose (2.8.9) to libs.versions.toml and app/build.gradle.kts"
    status: pending
  - id: "common"
    content: "Create ui/common SectionCard, EmptyState, HabitRow, and MoodPicker, each stateless with a preview"
    status: pending
  - id: "viewmodels"
    content: "Create TodayViewModel, DomainsViewModel, and InsightsViewModel, each with a state data class, a sealed event class, mutableStateOf with private set, onEvent, and a hand-wired Factory"
    status: pending
  - id: "screens"
    content: "Create TodayScreen, DomainsScreen, and InsightsScreen that read viewModel.state only and render the shared EmptyState"
    status: pending
  - id: "nav"
    content: "Create ui/navigation/HabitSenseApp.kt with TopLevelDestination, a NavigationBar using saveState/restoreState, and the NavHost"
    status: pending
  - id: "main"
    content: "Point MainActivity at the new HabitSenseApp and remove the placeholder and its preview"
    status: pending
  - id: "verify"
    content: "Run assembleDebug and lintDebug, do the manual tab state check, and confirm git diff touches only the listed files"
    status: pending
isProject: false
---

# HabitSense app shell (static)

## Scope

- In scope: dependencies, navigation, three ViewModels and screens, four shared composables, and the `MainActivity` entry point.
- Out of scope (must stay untouched): everything under `data/` (Room, DAOs, `DailyDataRepository`), `domain/` (strategies, features, experiment, evaluation), `HabitSenseApplication.kt` (already exposes `dailyDataRepository`, `strategyFactory`, `strategyExecutor`), the `ui/theme/*` files, `AndroidManifest.xml`, `docs/`, `.cursor/rules/`, and every test.
- No data loading in this step. No ViewModel calls a repository function, a strategy, or `StrategyExecutor`.

```mermaid
flowchart TD
    MainActivity --> HabitSenseApp
    HabitSenseApp --> NavHost
    NavHost --> TodayScreen
    NavHost --> DomainsScreen
    NavHost --> InsightsScreen
    TodayScreen --> TodayViewModel
    DomainsScreen --> DomainsViewModel
    InsightsScreen --> InsightsViewModel
    App["HabitSenseApplication (APPLICATION_KEY)"] --> TodayViewModel
    App --> DomainsViewModel
    App --> InsightsViewModel
```

## 1. Dependencies

[gradle/libs.versions.toml](gradle/libs.versions.toml)

- `[versions]`: add `navigationCompose = "2.8.9"`. This is compatible with Kotlin 2.0.21 and Compose BOM 2024.09.00. Do not bump other versions.
- `[libraries]`:
  - `androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycleRuntimeKtx" }`
  - `androidx-navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigationCompose" }`

[app/build.gradle.kts](app/build.gradle.kts), in `dependencies` after `implementation(libs.androidx.activity.compose)`:

```kotlin
implementation(libs.androidx.lifecycle.viewmodel.compose)
implementation(libs.androidx.navigation.compose)
```

- Do not add `material-icons-extended`. Use only icons from `Icons.Default` that material3 already brings in through `material-icons-core`: `Home`, `DateRange`, `Info`.

## 2. Shared composables: `app/src/main/java/com/azizov/habitsense/ui/common/`

Each file is stateless (no `remember` of domain data, no ViewModel, no DAO) and has one `@Preview` wrapped in `HabitSenseTheme`.

- `SectionCard.kt`
  - `@Composable fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit)`
  - A Material3 `Card` holding a `Column(padding 16.dp)`: the title in `MaterialTheme.typography.titleMedium`, then `content()`.
- `EmptyState.kt`
  - `@Composable fun EmptyState(title: String, message: String, modifier: Modifier = Modifier)`
  - A centered `Column`: title in `titleMedium`, message in `bodyMedium` with `onSurfaceVariant` color, `TextAlign.Center`.
- `HabitRow.kt`
  - `@Composable fun HabitRow(name: String, completed: Boolean, onCompletedChange: (Boolean) -> Unit, modifier: Modifier = Modifier)`
  - A `Row` with `Modifier.toggleable(value = completed, role = Role.Checkbox, onValueChange = onCompletedChange)`, holding a `Checkbox(checked = completed, onCheckedChange = null)` and the name `Text` (weight 1f, `maxLines = 1`, ellipsis).
  - Edge case: the whole row toggles, and the checkbox's `onCheckedChange = null` keeps it from firing a second time.
- `MoodPicker.kt`
  - `@Composable fun MoodPicker(selectedMood: Int?, onMoodSelected: (Int) -> Unit, modifier: Modifier = Modifier)`
  - A `Row` of five `FilterChip`s for `1..5`, with `selected = mood == selectedMood`.
  - Edge cases: `selectedMood == null` selects no chip. A value outside 1..5 also selects nothing and must not crash. The picker never emits a value outside 1..5. It does not validate or persist; write-time validation lives in the repository later.

In this step, `HabitRow` and `MoodPicker` are used only in their previews. Today will use them once data arrives. Do not create per-tab copies of any of these four.

## 3. ViewModels (one per tab, same shape)

Rules for all three:

- `var state by mutableStateOf(XState()) private set`
- One `fun onEvent(event: XEvent)` containing a `when (event)` that updates state only with `state = state.copy(...)`.
- No `StateFlow`, no `collect`, no `viewModelScope.launch`, no `Dispatchers` (nothing async yet).
- Hand-wired `companion object { val Factory: ViewModelProvider.Factory = viewModelFactory { initializer { val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication; XViewModel(...) } } }`. No Hilt and no app-wide ViewModel.
- Do not override `onCleared` to close anything. `StrategyFactory` is process-owned and must never be closed by a ViewModel.
- State, event, and ViewModel live in the same file `XViewModel.kt`.

### Today: `ui/today/TodayViewModel.kt`

```kotlin
data class TodayState(
    val dateString: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true
)
sealed class TodayEvent {
    data object DismissError : TodayEvent()
}
class TodayViewModel(private val dailyDataRepository: DailyDataRepository) : ViewModel()
```

- In `init`, do `state = state.copy(dateString = DateStringUtils.format(LocalDate.now()))`. This is the only allowed source of today's date: no manual formatting, no epoch millis.
- `DismissError` maps to `state.copy(errorMessage = null)`.

### Domains: `ui/domains/DomainsViewModel.kt`

```kotlin
data class DomainsState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true
)
sealed class DomainsEvent {
    data object DismissError : DomainsEvent()
}
class DomainsViewModel(private val dailyDataRepository: DailyDataRepository) : ViewModel()
```

### Insights: `ui/insights/InsightsViewModel.kt`

```kotlin
data class InsightsState(
    val strategyMode: StrategyMode = StrategyMode.BASELINE,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true
)
sealed class InsightsEvent {
    data class SelectStrategyMode(val mode: StrategyMode) : InsightsEvent()
    data object DismissError : InsightsEvent()
}
class InsightsViewModel(
    private val dailyDataRepository: DailyDataRepository,
    private val strategyFactory: StrategyFactory,
    private val strategyExecutor: StrategyExecutor
) : ViewModel()
```

- `SelectStrategyMode`: if `event.mode == state.strategyMode`, return (no-op). Otherwise do `state.copy(strategyMode = event.mode)`. It must not run a strategy or call `strategyExecutor`.
- Imports: `com.azizov.habitsense.domain.ai.StrategyMode`, `com.azizov.habitsense.domain.ai.StrategyFactory`, `com.azizov.habitsense.domain.ai.experiment.StrategyExecutor`.

## 4. Screens

Every screen has the same signature shape and reads only `viewModel.state`:

```kotlin
@Composable
fun TodayScreen(modifier: Modifier = Modifier, viewModel: TodayViewModel = viewModel(factory = TodayViewModel.Factory))
```

The same pattern applies to `DomainsScreen` and `InsightsScreen` in `ui/domains/DomainsScreen.kt` and `ui/insights/InsightsScreen.kt`. `TodayScreen` is in `ui/today/TodayScreen.kt`.

Body, in this order:

1. Read `val state = viewModel.state`. No local copy of state and no `collectAsState`.
2. If `state.isLoading`, show a centered `CircularProgressIndicator`.
3. If `state.errorMessage != null`, show the error `Text` plus a `TextButton("Dismiss") { viewModel.onEvent(XEvent.DismissError) }`.
4. If `state.isEmpty`, show `EmptyState(...)`.

Per tab:

- Today: a header `Text(state.dateString)`, then `SectionCard("Habits") { EmptyState("No habits yet", "Add a habit to start tracking.") }`.
- Domains: `EmptyState("No history yet", "Trends appear after you log a few days.")`.
- Insights: a mode selector of two `FilterChip`s (Baseline and Complex) that call `onEvent(InsightsEvent.SelectStrategyMode(mode))`, then `EmptyState("Not enough data", "Insights use days up to yesterday.")`.
- Hardcoded strings are acceptable here; do not add `strings.xml` entries in this step.
- No screen imports anything from `data.local`, a DAO, or `domain.ai` (the exception is Insights, which may import `StrategyMode` for the chips).

## 5. Navigation: `ui/navigation/HabitSenseApp.kt`

```kotlin
enum class TopLevelDestination(val route: String, val label: String, val icon: ImageVector) {
    TODAY("today", "Today", Icons.Default.Home),
    DOMAINS("domains", "Domains", Icons.Default.DateRange),
    INSIGHTS("insights", "Insights", Icons.Default.Info)
}

@Composable
fun HabitSenseApp(modifier: Modifier = Modifier)
```

- `val navController = rememberNavController()`, then `Scaffold(modifier.fillMaxSize(), bottomBar = { NavigationBar { ... } })`.
- Selected item: `currentBackStackEntryAsState().value?.destination?.hierarchy?.any { it.route == dest.route } == true`.
- Click handler, which is required so each tab keeps its ViewModel:

```kotlin
navController.navigate(dest.route) {
    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
```

- `NavHost(navController, startDestination = TopLevelDestination.TODAY.route, modifier = Modifier.padding(innerPadding))` with one `composable(route) { XScreen() }` per tab. `viewModel()` inside `composable {}` scopes each ViewModel to its back stack entry.
- Edge case: tapping the already selected tab must not create a second copy of it (`launchSingleTop`).

## 6. Entry point

[app/src/main/java/com/azizov/habitsense/MainActivity.kt](app/src/main/java/com/azizov/habitsense/MainActivity.kt)

- Keep `enableEdgeToEdge()`. Change `setContent` to `HabitSenseTheme { HabitSenseApp() }`, importing `com.azizov.habitsense.ui.navigation.HabitSenseApp`.
- Delete the private placeholder `HabitSenseApp` and its `HabitSenseAppPreview` along with their now-unused imports. Do not wrap a second `Scaffold` around it; the inner `Scaffold` handles insets.

## 7. Verification

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew :app:assembleDebug :app:lintDebug
```

- Manual check: launch the app and confirm the three tabs each show the empty state. Select Complex on Insights, switch to Today and back, and confirm Complex is still selected (proves `saveState`/`restoreState`).
- `git diff --stat` must list only `libs.versions.toml`, `app/build.gradle.kts`, `MainActivity.kt`, and new files under `ui/common`, `ui/today`, `ui/domains`, `ui/insights`, and `ui/navigation`.
