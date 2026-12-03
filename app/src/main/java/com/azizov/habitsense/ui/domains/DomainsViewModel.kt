package com.azizov.habitsense.ui.domains

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azizov.habitsense.HabitSenseApplication
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.util.DateStringUtils
import com.azizov.habitsense.ui.common.ChartPoint
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

enum class DomainsRange(val days: Int, val label: String, val labelSpacing: Int) {
    WEEK(7, "7 days", 1),
    MONTH(30, "30 days", 7),
    QUARTER(90, "90 days", 15),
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
    val errorMessage: String? = null,
) {
    val hasData: Boolean
        get() = completionPoints.isNotEmpty() || moodPoints.isNotEmpty() || spendPoints.isNotEmpty()
}

sealed class DomainsEvent {
    data class SelectRange(val range: DomainsRange) : DomainsEvent()

    data object ScreenResumed : DomainsEvent()

    data object DismissError : DomainsEvent()
}

private data class DomainsChartContent(
    val xLabels: List<String>,
    val completionPoints: List<ChartPoint>,
    val moodPoints: List<ChartPoint>,
    val spendPoints: List<ChartPoint>,
)

class DomainsViewModel(
    private val dailyDataRepository: DailyDataRepository,
) : ViewModel() {

    var state by mutableStateOf(DomainsState())
        private set

    private var observeJob: Job? = null

    init {
        observe(DomainsRange.MONTH, yesterday())
    }

    private fun yesterday(): String =
        DateStringUtils.minusDays(DateStringUtils.format(LocalDate.now()), 1)

    private fun observe(range: DomainsRange, endDate: String) {
        val startDate = DateStringUtils.minusDays(endDate, range.days - 1L)
        state = state.copy(
            range = range,
            startDate = startDate,
            endDate = endDate,
            isLoading = true,
        )
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            dailyDataRepository.observeDailyDataRange(startDate, endDate)
                .catch { e ->
                    state = state.copy(
                        isLoading = false,
                        errorMessage = e.message ?: "Could not load history",
                    )
                }
                .collect { days ->
                    val content = mapDaysToChartContent(days)
                    state = state.copy(
                        xLabels = content.xLabels,
                        completionPoints = content.completionPoints,
                        moodPoints = content.moodPoints,
                        spendPoints = content.spendPoints,
                        isLoading = false,
                    )
                }
        }
    }

    private fun mapDaysToChartContent(days: List<DailyData>): DomainsChartContent {
        val labelFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        val xLabels = days.map { day ->
            DateStringUtils.parse(day.dateString).format(labelFormatter)
        }
        val completionPoints = days.mapIndexedNotNull { index, day ->
            if (day.activeHabitIds.isEmpty()) {
                null
            } else {
                ChartPoint(index, day.activeHabitCompletionRate() * 100f)
            }
        }
        val moodPoints = days.mapIndexedNotNull { index, day ->
            day.mood?.let { ChartPoint(index, it.toFloat()) }
        }
        val spendPoints = if (days.none { it.expenseCount > 0 }) {
            emptyList()
        } else {
            days.mapIndexed { index, day -> ChartPoint(index, day.expenseTotal.toFloat()) }
        }
        return DomainsChartContent(xLabels, completionPoints, moodPoints, spendPoints)
    }

    fun onEvent(event: DomainsEvent) {
        when (event) {
            is DomainsEvent.SelectRange -> {
                if (event.range == state.range) return
                observe(event.range, state.endDate)
            }

            DomainsEvent.ScreenResumed -> {
                val end = yesterday()
                if (end == state.endDate) return
                observe(state.range, end)
            }

            DomainsEvent.DismissError -> {
                state = state.copy(errorMessage = null)
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app =
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication
                DomainsViewModel(app.dailyDataRepository)
            }
        }
    }
}
