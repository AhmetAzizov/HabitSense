package com.azizov.habitsense.ui.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.ui.common.EmptyState
import com.azizov.habitsense.ui.common.ExpenseRow
import com.azizov.habitsense.ui.common.HabitRow
import com.azizov.habitsense.ui.common.MoodPicker
import com.azizov.habitsense.ui.common.SectionCard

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

        Text(text = state.dateString, style = MaterialTheme.typography.headlineSmall)

        if (onOpenDebug != null) {
            TextButton(onClick = onOpenDebug) {
                Text("Debug day")
            }
        }

        SectionCard(title = "Habits") {
            if (state.habits.isEmpty()) {
                EmptyState(
                    title = "No habits yet",
                    message = "Add a habit to start tracking.",
                )
            } else {
                state.habits.forEach { habit ->
                    HabitRow(
                        name = habit.name,
                        completed = habit.completed,
                        onCompletedChange = { completed ->
                            viewModel.onEvent(TodayEvent.ToggleHabit(habit.habitId, completed))
                        },
                    )
                }
            }
            OutlinedTextField(
                value = state.habitNameDraft,
                onValueChange = { viewModel.onEvent(TodayEvent.UpdateHabitNameDraft(it)) },
                label = { Text("New habit") },
                singleLine = true,
                isError = state.habitNameError != null,
                supportingText = state.habitNameError?.let { { Text(it) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            Button(
                onClick = { viewModel.onEvent(TodayEvent.AddHabit) },
                enabled = !state.isSaving,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text("Add")
            }
        }

        SectionCard(title = "Mood") {
            MoodPicker(
                selectedMood = state.mood,
                onMoodSelected = { viewModel.onEvent(TodayEvent.UpdateMood(it)) },
            )
        }

        SectionCard(title = "Expenses") {
            if (state.expenses.isEmpty()) {
                EmptyState(
                    title = "No expenses today",
                    message = "Add what you spent today.",
                )
            } else {
                state.expenses.forEach { expense ->
                    ExpenseRow(
                        amount = expense.amount,
                        note = expense.note,
                        onDelete = { viewModel.onEvent(TodayEvent.DeleteExpense(expense.id)) },
                    )
                }
            }
            OutlinedTextField(
                value = state.expenseAmountDraft,
                onValueChange = { viewModel.onEvent(TodayEvent.UpdateExpenseAmountDraft(it)) },
                label = { Text("Amount") },
                singleLine = true,
                isError = state.expenseAmountError != null,
                supportingText = state.expenseAmountError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            OutlinedTextField(
                value = state.expenseNoteDraft,
                onValueChange = { viewModel.onEvent(TodayEvent.UpdateExpenseNoteDraft(it)) },
                label = { Text("Note (optional)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
            Button(
                onClick = { viewModel.onEvent(TodayEvent.SaveExpense) },
                enabled = !state.isSaving,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Text("Save expense")
            }
        }
    }
}
