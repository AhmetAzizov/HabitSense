package com.azizov.habitsense.ui.debug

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
import com.azizov.habitsense.domain.util.DateStringUtils
import com.azizov.habitsense.ui.common.DayExpenseItem
import com.azizov.habitsense.ui.common.DayHabitItem
import com.azizov.habitsense.ui.common.dayLabel
import java.time.LocalDate
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class DebugDayState(
    val dateString: String = "",
    val dateLabel: String = "",
    val isToday: Boolean = true,
    val habits: List<DayHabitItem> = emptyList(),
    val mood: Int? = null,
    val expenses: List<DayExpenseItem> = emptyList(),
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

    data object JumpToToday : DebugDayEvent()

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

private data class DebugDayContent(
    val habits: List<DayHabitItem>,
    val mood: Int?,
    val expenses: List<DayExpenseItem>,
)

class DebugDayViewModel(
    private val dailyDataRepository: DailyDataRepository,
) : ViewModel() {

    var state by mutableStateOf(DebugDayState())
        private set

    private var observeJob: Job? = null

    init {
        showDay(DateStringUtils.format(LocalDate.now()))
    }

    private fun observe(dateString: String) {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            combine(
                dailyDataRepository.observeHabits(),
                dailyDataRepository.observeHabitLogs(dateString, dateString),
                dailyDataRepository.observeMoodLogs(dateString, dateString),
                dailyDataRepository.observeExpenses(dateString, dateString),
            ) { habits, logs, moods, expenses ->
                val completedById = logs.associate { it.habitId to it.completed }
                DebugDayContent(
                    habits = habits
                        .filter { it.createdAtDateString <= dateString }
                        .map { DayHabitItem(it.id, it.name, completedById[it.id] ?: false) },
                    mood = moods.firstOrNull()?.mood,
                    expenses = expenses.sortedBy { it.id }.map { DayExpenseItem(it.id, it.amount, it.note) },
                )
            }
                .catch { e ->
                    state = state.copy(isLoading = false, errorMessage = e.message ?: "Could not load day")
                }
                .collect { content ->
                    state = state.copy(
                        habits = content.habits,
                        mood = content.mood,
                        expenses = content.expenses,
                        isLoading = false,
                    )
                }
        }
    }

    private fun showDay(dateString: String) {
        state = state.copy(
            dateString = dateString,
            dateLabel = dayLabel(dateString),
            isToday = dateString == DateStringUtils.format(LocalDate.now()),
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

    fun onEvent(event: DebugDayEvent) {
        when (event) {
            DebugDayEvent.PreviousDay ->
                showDay(DateStringUtils.plusDays(state.dateString, -1))

            DebugDayEvent.NextDay ->
                showDay(DateStringUtils.plusDays(state.dateString, 1))

            DebugDayEvent.JumpToToday -> {
                val today = DateStringUtils.format(LocalDate.now())
                if (today != state.dateString) showDay(today)
            }

            is DebugDayEvent.UpdateHabitNameDraft -> {
                state = state.copy(habitNameDraft = event.name, habitNameError = null)
            }

            is DebugDayEvent.UpdateHabitCreatedAtDraft -> {
                state = state.copy(habitCreatedAtDraft = event.createdAt, habitCreatedAtError = null)
            }

            DebugDayEvent.AddHabit -> {
                if (state.isSaving) return
                val name = state.habitNameDraft
                val createdAt = state.habitCreatedAtDraft.trim()
                if (!DateStringUtils.isValid(createdAt)) {
                    state = state.copy(habitCreatedAtError = "Use YYYY-MM-DD")
                    return
                }
                state = state.copy(isSaving = true)
                viewModelScope.launch {
                    try {
                        dailyDataRepository.addHabit(name, createdAt)
                        state = state.copy(
                            habitNameDraft = "",
                            habitNameError = null,
                            habitCreatedAtError = null,
                            habitCreatedAtDraft = state.dateString,
                        )
                    } catch (e: IllegalArgumentException) {
                        state = state.copy(habitNameError = e.message)
                    } finally {
                        state = state.copy(isSaving = false)
                    }
                }
            }

            is DebugDayEvent.ToggleHabit -> {
                val date = state.dateString
                viewModelScope.launch {
                    try {
                        dailyDataRepository.setHabitCompletion(event.habitId, date, event.completed)
                    } catch (e: IllegalArgumentException) {
                        state = state.copy(errorMessage = e.message)
                    }
                }
            }

            is DebugDayEvent.UpdateMood -> {
                val date = state.dateString
                viewModelScope.launch {
                    try {
                        dailyDataRepository.setMood(date, event.mood)
                    } catch (e: IllegalArgumentException) {
                        state = state.copy(errorMessage = e.message)
                    }
                }
            }

            is DebugDayEvent.UpdateExpenseAmountDraft -> {
                state = state.copy(expenseAmountDraft = event.amount, expenseAmountError = null)
            }

            is DebugDayEvent.UpdateExpenseNoteDraft -> {
                state = state.copy(expenseNoteDraft = event.note)
            }

            DebugDayEvent.SaveExpense -> {
                if (state.isSaving) return
                val amount = state.expenseAmountDraft.trim().replace(',', '.').toDoubleOrNull()
                if (amount == null) {
                    state = state.copy(expenseAmountError = "Enter an amount, e.g. 12.50")
                    return
                }
                val date = state.dateString
                val note = state.expenseNoteDraft.takeIf { it.isNotBlank() }
                state = state.copy(isSaving = true)
                viewModelScope.launch {
                    try {
                        dailyDataRepository.addExpense(date, amount, note)
                        state = state.copy(
                            expenseAmountDraft = "",
                            expenseNoteDraft = "",
                            expenseAmountError = null,
                        )
                    } catch (e: IllegalArgumentException) {
                        state = state.copy(expenseAmountError = e.message)
                    } finally {
                        state = state.copy(isSaving = false)
                    }
                }
            }

            is DebugDayEvent.DeleteExpense -> {
                viewModelScope.launch {
                    dailyDataRepository.deleteExpense(event.expenseId)
                }
            }

            DebugDayEvent.DismissError -> {
                state = state.copy(errorMessage = null)
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app =
                    this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as HabitSenseApplication
                DebugDayViewModel(app.dailyDataRepository)
            }
        }
    }
}