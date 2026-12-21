package com.azizov.habitsense.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azizov.habitsense.ui.theme.HabitSenseTheme

private val MOOD_LABELS = listOf("Awful", "Bad", "Okay", "Good", "Great")
private val MOOD_FACES = listOf("😞", "🙁", "😐", "🙂", "😄")

fun moodLabel(mood: Int): String? = MOOD_LABELS.getOrNull(mood - 1)

@Composable
fun MoodPicker(
    selectedMood: Int?,
    onMoodSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (mood in 1..5) {
                MoodTile(
                    mood = mood,
                    selected = mood == selectedMood,
                    onClick = { onMoodSelected(mood) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Text(
            text = selectedMood?.let { moodLabel(it) } ?: "How was your day?",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

@Composable
private fun MoodTile(
    mood: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
        label = "moodBackground",
    )
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(2.dp, if (selected) colors.primary else Color.Transparent, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = MOOD_FACES[mood - 1], fontSize = 24.sp)
        Text(
            text = mood.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun MoodPickerPreview() {
    HabitSenseTheme {
        MoodPicker(selectedMood = 3, onMoodSelected = {})
    }
}
