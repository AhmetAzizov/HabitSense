package com.azizov.habitsense.ui.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.ui.common.EmptyState
import com.azizov.habitsense.ui.common.ExpenseRow
import com.azizov.habitsense.ui.common.HabitRow
import com.azizov.habitsense.ui.common.MoodPicker
import com.azizov.habitsense.ui.common.SectionCard

@Composable
fun DebugDayScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DebugDayViewModel = viewModel(factory = DebugDayViewModel.Factory),
) {
    val state = viewModel.state

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(
            onClick = onBack,
            modifier = Modifier.testTag("debug_back"),
        ) {
            Text("Back")
        }

        if (state.errorMessage != null) {
            Text(text = state.errorMessage, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { viewModel.onEvent(DebugDayEvent.DismissError) }) {
                Text("Dismiss")
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(
                onClick = { viewModel.onEvent(DebugDayEvent.PreviousDay) },
                modifier = Modifier.testTag("debug_previous_day"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Previous day",
                )
            }
            Text(
                text = state.dateString,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("debug_date"),
            )
            IconButton(
                onClick = { viewModel.onEvent(DebugDayEvent.NextDay) },
                modifier = Modifier.testTag("debug_next_day"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "Next day",
                )
            }
        }

        if (state.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
        } else {
            SectionCard(title = "Habits") {
                if (state.habits.isEmpty()) {
                    EmptyState(
                        title = "No habits this day",
                        message = "Habits created after this date stay hidden. Add one with a creation date on or before this day.",
                    )
                } else {
                    state.habits.forEach { habit ->
                        HabitRow(
                            name = habit.name,
                            completed = habit.completed,
                            onCompletedChange = { completed ->
                                viewModel.onEvent(DebugDayEvent.ToggleHabit(habit.habitId, completed))
                            },
                            modifier = Modifier.testTag("debug_habit_${habit.habitId}"),
                        )
                    }
                }
                OutlinedTextField(
                    value = state.habitNameDraft,
                    onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateHabitNameDraft(it)) },
                    label = { Text("New habit") },
                    singleLine = true,
                    isError = state.habitNameError != null,
                    supportingText = state.habitNameError?.let { { Text(it) } },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("debug_habit_name"),
                )
                OutlinedTextField(
                    value = state.habitCreatedAtDraft,
                    onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateHabitCreatedAtDraft(it)) },
                    label = { Text("Created on") },
                    singleLine = true,
                    isError = state.habitCreatedAtError != null,
                    supportingText = state.habitCreatedAtError?.let { { Text(it) } },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("debug_created_on"),
                )
                Button(
                    onClick = { viewModel.onEvent(DebugDayEvent.AddHabit) },
                    enabled = !state.isSaving,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .testTag("debug_add_habit"),
                ) {
                    Text("Add")
                }
            }

            SectionCard(title = "Mood") {
                MoodPicker(
                    selectedMood = state.mood,
                    onMoodSelected = { viewModel.onEvent(DebugDayEvent.UpdateMood(it)) },
                )
            }

            SectionCard(title = "Expenses") {
                if (state.expenses.isEmpty()) {
                    EmptyState(
                        title = "No expenses this day",
                        message = "Add what you spent on this day.",
                    )
                } else {
                    state.expenses.forEach { expense ->
                        ExpenseRow(
                            amount = expense.amount,
                            note = expense.note,
                            onDelete = { viewModel.onEvent(DebugDayEvent.DeleteExpense(expense.id)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = state.expenseAmountDraft,
                    onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateExpenseAmountDraft(it)) },
                    label = { Text("Amount") },
                    singleLine = true,
                    isError = state.expenseAmountError != null,
                    supportingText = state.expenseAmountError?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("debug_expense_amount"),
                )
                OutlinedTextField(
                    value = state.expenseNoteDraft,
                    onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateExpenseNoteDraft(it)) },
                    label = { Text("Note (optional)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("debug_expense_note"),
                )
                Button(
                    onClick = { viewModel.onEvent(DebugDayEvent.SaveExpense) },
                    enabled = !state.isSaving,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .testTag("debug_save_expense"),
                ) {
                    Text("Save expense")
                }
            }
        }
    }
}