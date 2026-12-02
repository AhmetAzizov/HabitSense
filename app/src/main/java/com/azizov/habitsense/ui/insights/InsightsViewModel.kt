package com.azizov.habitsense.ui.insights

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azizov.habitsense.HabitSenseApplication
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.StrategyFactory
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor

data class InsightsState(
    val strategyMode: StrategyMode = StrategyMode.BASELINE,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true,
)

sealed class InsightsEvent {
    data class SelectStrategyMode(val mode: StrategyMode) : InsightsEvent()
    data object DismissError : InsightsEvent()
}

class InsightsViewModel(
    @Suppress("unused") private val dailyDataRepository: DailyDataRepository,
    @Suppress("unused") private val strategyFactory: StrategyFactory,
    @Suppress("unused") private val strategyExecutor: StrategyExecutor,
) : ViewModel() {

    var state by mutableStateOf(InsightsState())
        private set

    fun onEvent(event: InsightsEvent) {
        when (event) {
            is InsightsEvent.SelectStrategyMode -> {
                if (event.mode == state.strategyMode) return
                state = state.copy(strategyMode = event.mode)
            }
            InsightsEvent.DismissError -> state = state.copy(errorMessage = null)
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app =
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication
                InsightsViewModel(
                    app.dailyDataRepository,
                    app.strategyFactory,
                    app.strategyExecutor,
                )
            }
        }
    }
}