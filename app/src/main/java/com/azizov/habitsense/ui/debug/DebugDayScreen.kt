package com.azizov.habitsense.ui.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.ui.common.DayEditor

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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("debug_back"),
            ) {
                Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                text = "Debug day",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (!state.isToday) {
                TextButton(
                    onClick = { viewModel.onEvent(DebugDayEvent.JumpToToday) },
                    modifier = Modifier.testTag("debug_jump_today"),
                ) {
                    Text("Today")
                }
            }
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
        ) {
            IconButton(
                onClick = { viewModel.onEvent(DebugDayEvent.PreviousDay) },
                modifier = Modifier.testTag("debug_previous_day"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = "Previous day",
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = state.dateLabel,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = state.dateString,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("debug_date"),
                )
            }
            IconButton(
                onClick = { viewModel.onEvent(DebugDayEvent.NextDay) },
                modifier = Modifier.testTag("debug_next_day"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Next day",
                )
            }
        }

        if (state.isLoading) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
        } else {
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
                emptyHabitsTitle = "No habits this day",
                emptyHabitsMessage = "Habits created after this date stay hidden. Add one with a creation date on or before this day.",
                onToggleHabit = { id, completed -> viewModel.onEvent(DebugDayEvent.ToggleHabit(id, completed)) },
                onHabitNameChange = { viewModel.onEvent(DebugDayEvent.UpdateHabitNameDraft(it)) },
                onAddHabit = { viewModel.onEvent(DebugDayEvent.AddHabit) },
                onMoodSelected = { viewModel.onEvent(DebugDayEvent.UpdateMood(it)) },
                onExpenseAmountChange = { viewModel.onEvent(DebugDayEvent.UpdateExpenseAmountDraft(it)) },
                onExpenseNoteChange = { viewModel.onEvent(DebugDayEvent.UpdateExpenseNoteDraft(it)) },
                onSaveExpense = { viewModel.onEvent(DebugDayEvent.SaveExpense) },
                onDeleteExpense = { viewModel.onEvent(DebugDayEvent.DeleteExpense(it)) },
                habitFormExtra = {
                    OutlinedTextField(
                        value = state.habitCreatedAtDraft,
                        onValueChange = { viewModel.onEvent(DebugDayEvent.UpdateHabitCreatedAtDraft(it)) },
                        label = { Text("New habit created on") },
                        placeholder = { Text("YYYY-MM-DD") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        isError = state.habitCreatedAtError != null,
                        supportingText = state.habitCreatedAtError?.let { { Text(it) } },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("debug_created_on"),
                    )
                },
            )
        }
    }
}
