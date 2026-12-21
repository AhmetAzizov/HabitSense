package com.azizov.habitsense.ui.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.azizov.habitsense.ui.theme.HabitSenseTheme
import kotlin.math.roundToInt

internal val DayTypePalette = listOf(
    Color(0xFF4C78A8),
    Color(0xFFF58518),
    Color(0xFF54A24B),
    Color(0xFFB279A2),
)

internal fun dayTypeColor(index: Int): Color = DayTypePalette[index % DayTypePalette.size]

@Composable
fun DayTypeShareBar(items: List<DayTypeItem>, modifier: Modifier = Modifier) {
    if (items.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(16.dp)
            .clip(RoundedCornerShape(8.dp)),
    ) {
        items.forEachIndexed { index, item ->
            Box(
                modifier = Modifier
                    .weight(item.dayCount.toFloat())
                    .fillMaxHeight()
                    .background(dayTypeColor(index)),
            )
        }
    }
}

@Composable
fun DayTypeCalendar(
    weeks: List<List<CalendarCell?>>,
    selectedDate: String?,
    onDayClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(weeks.size) { scroll.scrollTo(scroll.maxValue) }
    val noType = MaterialTheme.colorScheme.surfaceContainerHighest
    val selectedBorder = MaterialTheme.colorScheme.onSurface

    Row(
        modifier = modifier.horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        weeks.forEach { week ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                week.forEach { cell ->
                    if (cell == null) {
                        Box(modifier = Modifier.size(14.dp))
                    } else {
                        val shape = RoundedCornerShape(3.dp)
                        var cellModifier = Modifier
                            .size(14.dp)
                            .clip(shape)
                            .background(cell.typeIndex?.let(::dayTypeColor) ?: noType)
                        if (cell.dateString == selectedDate) {
                            cellModifier = cellModifier.border(1.5.dp, selectedBorder, shape)
                        }
                        Box(modifier = cellModifier.clickable { onDayClick(cell.dateString) })
                    }
                }
            }
        }
    }
}

@Composable
fun StrengthBar(strength: Float, isNegative: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinearProgressIndicator(
            progress = { strength },
            modifier = Modifier
                .weight(1f)
                .height(6.dp),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
            color = if (isNegative) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.primary
            },
        )
        Text(
            text = "${(strength * 100).roundToInt()}%",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun DayTypeChartsPreview() {
    val items = listOf(
        DayTypeItem(
            "Great days", "Cluster0", 12, 40, "Better mood than usual.",
            "Mood 4.2 · Habits 85% · Spend 12.40/day",
        ),
        DayTypeItem(
            "Typical days", "Cluster1", 18, 60, "Close to your average day.",
            "Mood 3.0 · Habits 50% · Spend 8.00/day",
        ),
    )
    val dates = (1..14).map { "2026-11-%02d".format(it) }
    val weeks = calendarWeeks(dates, dates.withIndex().associate { (i, d) -> d to i % 2 })
    HabitSenseTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DayTypeShareBar(items)
            DayTypeCalendar(weeks, "2026-11-05", {})
            StrengthBar(0.6f, isNegative = true)
        }
    }
}
