package com.azizov.habitsense.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.azizov.habitsense.ui.theme.HabitSenseTheme

@Composable
fun MoodPicker(
    selectedMood: Int?,
    onMoodSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mood in 1..5) {
            FilterChip(
                selected = mood == selectedMood,
                onClick = { onMoodSelected(mood) },
                label = { Text(mood.toString()) },
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MoodPickerPreview() {
    HabitSenseTheme {
        MoodPicker(selectedMood = 3, onMoodSelected = {})
    }
}