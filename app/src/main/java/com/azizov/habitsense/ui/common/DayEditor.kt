package com.azizov.habitsense.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.azizov.habitsense.domain.util.DateStringUtils
import java.time.format.DateTimeFormatter
import java.util.Locale

data class DayHabitItem(val habitId: Long, val name: String, val completed: Boolean)

data class DayExpenseItem(val id: Long, val amount: Double, val note: String?)

/** Display label such as "Friday, 11 December" for a `YYYY-MM-DD` key. */
fun dayLabel(dateString: String): String =
    DateStringUtils.parse(dateString)
        .format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()))

/**
 * Habits, mood and expenses for one day. Shared by Today and Debug day; each screen keeps its own
 * header and ViewModel. [habitFormExtra] is drawn above the new-habit row (Debug day's creation date).
 */
@Composable
fun DayEditor(
    habits: List<DayHabitItem>,
    mood: Int?,
    expenses: List<DayExpenseItem>,
    habitNameDraft: String,
    habitNameError: String?,
    expenseAmountDraft: String,
    expenseNoteDraft: String,
    expenseAmountError: String?,
    isSaving: Boolean,
    emptyHabitsTitle: String,
    emptyHabitsMessage: String,
    onToggleHabit: (habitId: Long, completed: Boolean) -> Unit,
    onHabitNameChange: (String) -> Unit,
    onAddHabit: () -> Unit,
    onMoodSelected: (Int) -> Unit,
    onExpenseAmountChange: (String) -> Unit,
    onExpenseNoteChange: (String) -> Unit,
    onSaveExpense: () -> Unit,
    onDeleteExpense: (Long) -> Unit,
    modifier: Modifier = Modifier,
    habitFormExtra: @Composable () -> Unit = {},
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val done = habits.count { it.completed }
        SectionCard(
            title = "Habits",
            modifier = Modifier.fillMaxWidth(),
            trailing = if (habits.isEmpty()) null else {
                { CountLabel("$done/${habits.size}") }
            },
        ) {
            Column(
                modifier = Modifier.padding(top = CARD_GAP),
                verticalArrangement = Arrangement.spacedBy(CARD_GAP),
            ) {
                if (habits.isEmpty()) {
                    EmptyState(
                        title = emptyHabitsTitle,
                        message = emptyHabitsMessage,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { done.toFloat() / habits.size },
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeCap = StrokeCap.Round,
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(ITEM_GAP)) {
                        habits.forEach { habit ->
                            HabitRow(
                                name = habit.name,
                                completed = habit.completed,
                                onCompletedChange = { onToggleHabit(habit.habitId, it) },
                                modifier = Modifier.testTag("habit_${habit.habitId}"),
                            )
                        }
                    }
                }
                habitFormExtra()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ITEM_GAP),
                ) {
                    OutlinedTextField(
                        value = habitNameDraft,
                        onValueChange = onHabitNameChange,
                        placeholder = { Text("New habit") },
                        singleLine = true,
                        isError = habitNameError != null,
                        supportingText = habitNameError?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (!isSaving) onAddHabit() }),
                        shape = FIELD_SHAPE,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("habit_name"),
                    )
                    FilledIconButton(
                        onClick = onAddHabit,
                        enabled = !isSaving,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("add_habit"),
                    ) {
                        Icon(imageVector = Icons.Default.Add, contentDescription = "Add habit")
                    }
                }
            }
        }

        SectionCard(title = "Mood", modifier = Modifier.fillMaxWidth()) {
            MoodPicker(
                selectedMood = mood,
                onMoodSelected = onMoodSelected,
                modifier = Modifier.padding(top = CARD_GAP),
            )
        }

        SectionCard(
            title = "Expenses",
            modifier = Modifier.fillMaxWidth(),
            trailing = if (expenses.isEmpty()) null else {
                { CountLabel("Total " + formatAmount(expenses.sumOf { it.amount })) }
            },
        ) {
            Column(
                modifier = Modifier.padding(top = CARD_GAP),
                verticalArrangement = Arrangement.spacedBy(CARD_GAP),
            ) {
                if (expenses.isEmpty()) {
                    Text(
                        text = "Nothing spent yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column {
                        expenses.forEachIndexed { index, expense ->
                            if (index > 0) HorizontalDivider()
                            ExpenseRow(
                                amount = expense.amount,
                                note = expense.note,
                                onDelete = { onDeleteExpense(expense.id) },
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(ITEM_GAP)) {
                    OutlinedTextField(
                        value = expenseAmountDraft,
                        onValueChange = onExpenseAmountChange,
                        placeholder = { Text("Amount") },
                        singleLine = true,
                        isError = expenseAmountError != null,
                        supportingText = expenseAmountError?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = ImeAction.Next,
                        ),
                        shape = FIELD_SHAPE,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("expense_amount"),
                    )
                    OutlinedTextField(
                        value = expenseNoteDraft,
                        onValueChange = onExpenseNoteChange,
                        placeholder = { Text("Note") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (!isSaving) onSaveExpense() }),
                        shape = FIELD_SHAPE,
                        modifier = Modifier
                            .weight(1.5f)
                            .testTag("expense_note"),
                    )
                }
                Button(
                    onClick = onSaveExpense,
                    enabled = !isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_expense"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Add expense", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun CountLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** Space between blocks inside a card (title to content, list to form). */
private val CARD_GAP = 12.dp

/** Space between items in one list or row. */
private val ITEM_GAP = 8.dp

private val FIELD_SHAPE = RoundedCornerShape(12.dp)
