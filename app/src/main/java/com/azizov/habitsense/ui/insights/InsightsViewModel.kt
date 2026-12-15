package com.azizov.habitsense.ui.insights

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azizov.habitsense.HabitSenseApplication
import com.azizov.habitsense.data.export.DeviceDataExporter
import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.InsightsInput
import com.azizov.habitsense.domain.ai.InsightsPipeline
import com.azizov.habitsense.domain.ai.DayTypeProfile
import com.azizov.habitsense.domain.ai.InsightsResult
import com.azizov.habitsense.domain.ai.StrategyFactory
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.CorrelationPair
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import com.azizov.habitsense.domain.util.DateStringUtils
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class InsightsRange(val days: Int?, val label: String) {
    DAYS_30(30, "30 days"),
    DAYS_90(90, "90 days"),
    DAYS_180(180, "180 days"),
    ALL(null, "All"),
}

data class PredictionItem(
    val habitName: String,
    val predictedComplete: Boolean,
)

data class DayTypeItem(
    val name: String,
    /** Debug only. */
    val rawLabel: String,
    val dayCount: Int,
    val sharePercent: Int,
    val description: String,
    val statsLine: String,
)

data class RelationshipItem(
    val title: String,
    val detail: String,
    val strength: Float,
    val isNegative: Boolean,
    /** Debug only. */
    val debugDetail: String,
)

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
    val calendarWeeks: List<List<CalendarCell?>> = emptyList(),
    val selectedDate: String? = null,
    val selectedDayText: String? = null,
    val correlationStrategy: String = "",
    val relationships: List<RelationshipItem> = emptyList(),
    val isLoading: Boolean = true,
    val isLogging: Boolean = false,
    val logMessage: String? = null,
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val errorMessage: String? = null,
)

sealed class InsightsEvent {
    data class SelectStrategyMode(val mode: StrategyMode) : InsightsEvent()
    data class SelectRange(val range: InsightsRange) : InsightsEvent()
    data class SelectCalendarDay(val dateString: String) : InsightsEvent()
    data object Refresh : InsightsEvent()
    data object ScreenResumed : InsightsEvent()
    data object LogThesisRun : InsightsEvent()
    data object ExportDeviceData : InsightsEvent()
    data object DismissError : InsightsEvent()
}

class InsightsViewModel(
    private val dailyDataRepository: DailyDataRepository,
    strategyFactory: StrategyFactory,
    strategyExecutor: StrategyExecutor,
    private val deviceDataExporter: DeviceDataExporter,
) : ViewModel() {

    private val pipeline = InsightsPipeline(strategyFactory, strategyExecutor)

    var state by mutableStateOf(InsightsState())
        private set

    private var loadJob: Job? = null
    private var lastInput: InsightsInput? = null

    init {
        load()
    }

    fun onEvent(event: InsightsEvent) {
        when (event) {
            is InsightsEvent.SelectStrategyMode -> {
                if (event.mode == state.strategyMode) return
                state = state.copy(strategyMode = event.mode)
                load()
            }
            is InsightsEvent.SelectRange -> {
                if (event.range == state.range) return
                state = state.copy(range = event.range)
                load()
            }
            is InsightsEvent.SelectCalendarDay -> selectCalendarDay(event.dateString)
            InsightsEvent.Refresh -> load()
            InsightsEvent.ScreenResumed -> {
                val yesterday =
                    DateStringUtils.minusDays(DateStringUtils.format(LocalDate.now()), 1)
                if (yesterday != state.endDate) {
                    load()
                }
            }
            InsightsEvent.LogThesisRun -> logThesisRun()
            InsightsEvent.ExportDeviceData -> exportDeviceData()
            InsightsEvent.DismissError -> state = state.copy(errorMessage = null)
        }
    }

    private fun load() {
        val today = DateStringUtils.format(LocalDate.now())
        val end = DateStringUtils.minusDays(today, 1)
        val mode = state.strategyMode
        val range = state.range

        state = state.copy(
            isLoading = true,
            selectedDate = null,
            selectedDayText = null,
            endDate = end,
            targetDate = today,
            logMessage = null,
            errorMessage = null,
        )
        loadJob?.cancel()

        loadJob = viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.Default) {
                    val habits = dailyDataRepository.getHabits()
                    val start = resolveStartDate(end, range)
                    if (start == null) {
                        LoadOutcome.NoData(start = null)
                    } else {
                        val days = dailyDataRepository.buildDailyDataRange(start, end)
                        val hasAnyActivity = days.any { day ->
                            day.activeHabitIds.isNotEmpty() ||
                                day.mood != null ||
                                day.expenseCount > 0
                        }
                        if (!hasAnyActivity) {
                            LoadOutcome.NoData(start)
                        } else {
                            val input = InsightsInput(mode, days, habits.map { it.id }, today)
                            val result = pipeline.run(input)
                            LoadOutcome.Success(input, habits, result)
                        }
                    }
                }
                when (outcome) {
                    is LoadOutcome.NoData -> clearResults(startDate = outcome.start ?: end)
                    is LoadOutcome.Success -> {
                        lastInput = outcome.input
                        val habitNames = outcome.habits.associate { it.id to it.name }
                        val dayTypeItems = mapDayTypes(outcome.result.dayTypes)
                        val indexByCluster = outcome.result.dayTypes
                            .mapIndexed { index, profile -> profile.clusterId to index }
                            .toMap()
                        val typeIndexByDate = outcome.result.clusters.assignments
                            .mapNotNull { a -> indexByCluster[a.clusterId]?.let { a.dateString to it } }
                            .toMap()
                        val habitCreatedAt =
                            outcome.habits.associate { it.id to it.createdAtDateString }
                        state = state.copy(
                            isLoading = false,
                            hasData = true,
                            startDate = outcome.input.startDate,
                            predictions = mapPredictions(
                                outcome.result.prediction,
                                today,
                                habitNames,
                                habitCreatedAt,
                            ),
                            predictionStrategy = strategyCaption(outcome.result.prediction),
                            predictionUsedFallback =
                                outcome.result.prediction.fallbackHabitIds.isNotEmpty(),
                            dayTypes = dayTypeItems,
                            calendarWeeks = calendarWeeks(
                                outcome.input.dailyData.map { it.dateString },
                                typeIndexByDate,
                            ),
                            clusterStrategy = strategyCaption(outcome.result.clusters),
                            clusterDetail = clusterDetailLine(outcome.result.clusters),
                            relationships = mapRelationships(
                                outcome.result.correlations,
                                habitNames,
                            ),
                            correlationStrategy = strategyCaption(outcome.result.correlations),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearResults(startDate = state.startDate)
                state = state.copy(errorMessage = e.message ?: "Could not run insights")
            }
        }
    }

    private fun clearResults(startDate: String) {
        lastInput = null
        state = state.copy(
            isLoading = false,
            hasData = false,
            startDate = startDate,
            predictions = emptyList(),
            dayTypes = emptyList(),
            calendarWeeks = emptyList(),
            selectedDate = null,
            selectedDayText = null,
            relationships = emptyList(),
            predictionStrategy = "",
            predictionUsedFallback = false,
            clusterStrategy = "",
            clusterDetail = null,
            correlationStrategy = "",
        )
    }

    private fun selectCalendarDay(dateString: String) {
        if (state.selectedDate == dateString) {
            state = state.copy(selectedDate = null, selectedDayText = null)
            return
        }
        val cell = state.calendarWeeks.asSequence().flatten().firstOrNull { it?.dateString == dateString }
            ?: return
        val typeName = cell.typeIndex?.let { state.dayTypes.getOrNull(it)?.name } ?: "No type"
        val weekday = DateStringUtils.parse(dateString).dayOfWeek
            .getDisplayName(TextStyle.SHORT, Locale.getDefault())
        state = state.copy(
            selectedDate = dateString,
            selectedDayText = "$weekday, $dateString · $typeName",
        )
    }

    private fun logThesisRun() {
        if (state.isLogging || state.isLoading) return
        val input = lastInput ?: return

        state = state.copy(isLogging = true, logMessage = null)
        viewModelScope.launch {
            try {
                val runIds = withContext(Dispatchers.Default) {
                    pipeline.runAndLog(input, RUN_LABEL).runIds
                }
                state = state.copy(
                    logMessage = "Logged ${runIds.size} runs: ${runIds.joinToString()}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(errorMessage = e.message ?: "Could not log thesis run")
            } finally {
                state = state.copy(isLogging = false)
            }
        }
    }

    /** Debug: writes the whole database (earliest day..yesterday) as CSV; independent of the selected range. */
    private fun exportDeviceData() {
        if (state.isExporting) return
        val today = DateStringUtils.format(LocalDate.now())

        state = state.copy(isExporting = true, exportMessage = null)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { deviceDataExporter.export(today) }
                state = state.copy(
                    exportMessage = "Exported ${result.dayCount} days, ${result.habitCount} habits " +
                        "(${result.startDate}..${result.endDate}) to ${result.privatePath} and " +
                        result.downloadsLabels.joinToString(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(errorMessage = e.message ?: "Could not export device data")
            } finally {
                state = state.copy(isExporting = false)
            }
        }
    }

    private suspend fun resolveStartDate(end: String, range: InsightsRange): String? {
        val days = range.days
        return if (days == null) {
            dailyDataRepository.getEarliestDateString()?.takeIf { it <= end }
        } else {
            DateStringUtils.minusDays(end, days - 1L)
        }
    }

    private fun mapPredictions(
        insight: HabitPredictionInsight,
        today: String,
        habitNames: Map<Long, String>,
        habitCreatedAt: Map<Long, String>,
    ): List<PredictionItem> {
        return insight.predictions
            .filter { prediction ->
                habitCreatedAt[prediction.habitId]?.let { it <= today } == true
            }
            // Least likely first; only the strategy's own verdict is shown.
            .sortedBy { it.probabilityComplete }
            .map { prediction ->
                PredictionItem(
                    habitName = habitNames[prediction.habitId] ?: "Habit #${prediction.habitId}",
                    predictedComplete = prediction.predictedComplete,
                )
            }
    }

    /** Profiles arrive sorted largest first; names come from their traits. */
    private fun mapDayTypes(profiles: List<DayTypeProfile>): List<DayTypeItem> {
        val total = profiles.sumOf { it.dayCount }
        if (total == 0) return emptyList()
        return profiles.zip(dayTypeNames(profiles)).map { (profile, name) ->
            DayTypeItem(
                name = name,
                rawLabel = profile.label,
                dayCount = profile.dayCount,
                sharePercent = (profile.dayCount * 100f / total).roundToInt(),
                description = dayTypeDescription(profile.traits),
                statsLine = "Mood ${profile.averageMood?.let { "%.1f".format(it) } ?: "–"}" +
                    " · Habits ${profile.averageCompletion?.let { "${(it * 100f).roundToInt()}%" } ?: "–"}" +
                    " · Spend ${"%.2f".format(profile.averageSpend)}/day",
            )
        }
    }

    private fun mapRelationships(
        insight: CorrelationInsight,
        habitNames: Map<Long, String>,
    ): List<RelationshipItem> {
        return if (insight.associationRules.isNotEmpty()) {
            insight.associationRules.take(5).map { rule ->
                val ifText = rule.antecedent.joinToString(" and ") { itemLabel(it, habitNames) }
                val thenText = rule.consequent.joinToString(" and ") { itemLabel(it, habitNames) }
                val confidence = (rule.confidence * 100f).roundToInt()
                RelationshipItem(
                    title = "$ifText → $thenText",
                    detail = "Happened on $confidence% of those days, " +
                        "%.1f× more often than usual.".format(rule.lift),
                    strength = rule.confidence.coerceIn(0f, 1f),
                    isNegative = false,
                    debugDetail = "support %.2f, confidence %.2f, lift %.2f, n=%d".format(
                        rule.support, rule.confidence, rule.lift, rule.sampleSize,
                    ),
                )
            }
        } else {
            insight.pairwiseCorrelations
                .sortedByDescending { abs(it.coefficient) }
                .take(5)
                .map { pair ->
                    val a = variableLabel(pair.variableA, habitNames)
                    val b = variableLabel(pair.variableB, habitNames)
                    RelationshipItem(
                        title = "$a & $b",
                        detail = correlationSentence(pair),
                        strength = abs(pair.coefficient).coerceIn(0f, 1f),
                        isNegative = pair.coefficient < 0,
                        debugDetail = "ρ=%.2f, p=%s, n=%d".format(
                            pair.coefficient,
                            pair.pValue?.let { "%.3f".format(it) } ?: "–",
                            pair.sampleSize,
                        ),
                    )
                }
        }
    }

    private fun correlationSentence(pair: CorrelationPair): String {
        if (pair.strengthLabel == "Negligible") return "No clear link between these."
        val direction = if (pair.coefficient > 0) {
            "They tend to rise and fall together."
        } else {
            "When one goes up, the other tends to go down."
        }
        val reliability = if ((pair.pValue ?: 1.0) >= 0.05) " It may be chance." else ""
        return "${pair.strengthLabel} link. $direction$reliability"
    }

    private fun strategyCaption(insight: HabitPredictionInsight): String =
        "${insight.strategyName} ${insight.strategyVersion}"

    private fun strategyCaption(insight: DayClusterInsight): String =
        "${insight.strategyName} ${insight.strategyVersion}"

    private fun strategyCaption(insight: CorrelationInsight): String =
        "${insight.strategyName} ${insight.strategyVersion}"

    private fun clusterDetailLine(insight: DayClusterInsight): String? {
        val iterations = insight.iterations ?: return null
        val converged = insight.converged ?: return null
        return "k = ${insight.clusterCount}, iterations = $iterations, converged = $converged"
    }

    private sealed class LoadOutcome {
        data class NoData(val start: String?) : LoadOutcome()
        data class Success(
            val input: InsightsInput,
            val habits: List<HabitEntity>,
            val result: InsightsResult,
        ) : LoadOutcome()
    }

    companion object {
        private const val RUN_LABEL = "insights-manual"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app =
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication
                InsightsViewModel(
                    app.dailyDataRepository,
                    app.strategyFactory,
                    app.strategyExecutor,
                    DeviceDataExporter(app, app.dailyDataRepository),
                )
            }
        }
    }
}
