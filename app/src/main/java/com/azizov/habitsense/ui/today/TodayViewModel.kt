package com.azizov.habitsense.ui.today

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azizov.habitsense.HabitSenseApplication
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.util.DateStringUtils
import java.time.LocalDate

data class TodayState(
    val dateString: String = "",
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true,
)

sealed class TodayEvent {
    data object DismissError : TodayEvent()
}

class TodayViewModel(
    @Suppress("unused") private val dailyDataRepository: DailyDataRepository,
) : ViewModel() {

    var state by mutableStateOf(TodayState())
        private set

    init {
        state = state.copy(dateString = DateStringUtils.format(LocalDate.now()))
    }

    fun onEvent(event: TodayEvent) {
        when (event) {
            TodayEvent.DismissError -> state = state.copy(errorMessage = null)
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app =
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication
                TodayViewModel(app.dailyDataRepository)
            }
        }
    }
}