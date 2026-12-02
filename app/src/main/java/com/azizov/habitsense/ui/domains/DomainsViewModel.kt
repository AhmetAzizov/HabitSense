package com.azizov.habitsense.ui.domains

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.azizov.habitsense.HabitSenseApplication
import com.azizov.habitsense.data.repository.DailyDataRepository

data class DomainsState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isEmpty: Boolean = true,
)

sealed class DomainsEvent {
    data object DismissError : DomainsEvent()
}

class DomainsViewModel(
    @Suppress("unused") private val dailyDataRepository: DailyDataRepository,
) : ViewModel() {

    var state by mutableStateOf(DomainsState())
        private set

    fun onEvent(event: DomainsEvent) {
        when (event) {
            DomainsEvent.DismissError -> state = state.copy(errorMessage = null)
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