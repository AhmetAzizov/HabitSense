package com.azizov.habitsense.ui.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.ui.common.DayEditor

@Composable
fun TodayScreen(
    modifier: Modifier = Modifier,
    onOpenDebug: (() -> Unit)? = null,
    viewModel: TodayViewModel = viewModel(factory = TodayViewModel.Factory),
) {
    val state = viewModel.state

    LifecycleResumeEffect(Unit) {
        viewModel.onEvent(TodayEvent.ScreenResumed)
        onPauseOrDispose { }
    }

    if (state.isLoading) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (state.errorMessage != null) {
            Text(text = state.errorMessage, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { viewModel.onEvent(TodayEvent.DismissError) }) {
                Text("Dismiss")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = state.dateLabel, style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = state.dateString,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onOpenDebug != null) {
                TextButton(onClick = onOpenDebug) {
                    Text("Debug day")
                }
            }
        }

        DayEditor(
            habits = state.habits,
            mood = state.mood,
            expenses = state.expenses,
            habitNameDraft = state.habitNameDraft,
            habitNameError = state.habitNameError,
            expenseAmountDraft = state.expenseAmountDraft,
            expenseNoteDraft = state.expenseNoteDraft,
            expenseAmountError = state.expenseAmountError,
            isSaving = state.isSaving,
            emptyHabitsTitle = "No habits yet",
            emptyHabitsMessage = "Add a habit to start tracking.",
            onToggleHabit = { id, completed -> viewModel.onEvent(TodayEvent.ToggleHabit(id, completed)) },
            onHabitNameChange = { viewModel.onEvent(TodayEvent.UpdateHabitNameDraft(it)) },
            onAddHabit = { viewModel.onEvent(TodayEvent.AddHabit) },
            onMoodSelected = { viewModel.onEvent(TodayEvent.UpdateMood(it)) },
            onExpenseAmountChange = { viewModel.onEvent(TodayEvent.UpdateExpenseAmountDraft(it)) },
            onExpenseNoteChange = { viewModel.onEvent(TodayEvent.UpdateExpenseNoteDraft(it)) },
            onSaveExpense = { viewModel.onEvent(TodayEvent.SaveExpense) },
            onDeleteExpense = { viewModel.onEvent(TodayEvent.DeleteExpense(it)) },
        )
    }
}
