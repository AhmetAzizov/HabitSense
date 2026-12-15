package com.azizov.habitsense.ui.insights

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.ui.common.ChoiceChipRow
import com.azizov.habitsense.ui.common.EmptyState
import com.azizov.habitsense.ui.common.SectionCard

@Composable
fun InsightsScreen(
    modifier: Modifier = Modifier,
    showDebugDetails: Boolean = false,
    viewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.Factory),
) {
    val state = viewModel.state

    LifecycleResumeEffect(Unit) {
        viewModel.onEvent(InsightsEvent.ScreenResumed)
        onPauseOrDispose { }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (state.errorMessage != null) {
            Text(text = state.errorMessage, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { viewModel.onEvent(InsightsEvent.DismissError) }) {
                Text("Dismiss")
            }
        }

        ChoiceChipRow(
            options = StrategyMode.entries,
            selected = state.strategyMode,
            label = { if (it == StrategyMode.BASELINE) "Baseline" else "Complex" },
            onSelect = { viewModel.onEvent(InsightsEvent.SelectStrategyMode(it)) },
        )
        Text(
            text = if (state.strategyMode == StrategyMode.BASELINE) {
                "Simple averages and rules."
            } else {
                "Machine learning: neural network, clustering and pattern mining."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ChoiceChipRow(
            options = InsightsRange.entries,
            selected = state.range,
            label = { it.label },
            onSelect = { viewModel.onEvent(InsightsEvent.SelectRange(it)) },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${state.startDate} – ${state.endDate}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { viewModel.onEvent(InsightsEvent.Refresh) }) {
                Text("Refresh")
            }
        }

        when {
            state.isLoading -> {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            !state.hasData -> {
                EmptyState(
                    title = "Not enough data",
                    message = "Insights use days up to yesterday. Log a few days first.",
                )
            }
            else -> {
                SectionCard(title = "Today's outlook") {
                    if (showDebugDetails && state.predictionStrategy.isNotEmpty()) {
                        Text(
                            text = state.predictionStrategy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "Which habits are on track today, based on your recent history. Least likely first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.predictionUsedFallback) {
                        Text(
                            text = "Some habits use your recent average until there are 7 days of history.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (state.predictions.isEmpty()) {
                        EmptyState(
                            title = "No habits",
                            message = "Add a habit on Today.",
                        )
                    } else {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            state.predictions.forEach { item ->
                                PredictionRow(item = item)
                            }
                        }
                    }
                }

                SectionCard(title = "Your day types") {
                    if (showDebugDetails && state.clusterStrategy.isNotEmpty()) {
                        Text(
                            text = state.clusterStrategy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showDebugDetails) {
                        state.clusterDetail?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    Text(
                        text = "How your days group together in this range.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.dayTypes.isEmpty()) {
                        EmptyState(
                            title = "No day types yet",
                            message = "Log a few more days.",
                        )
                    } else {
                        DayTypeShareBar(
                            items = state.dayTypes,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            state.dayTypes.forEachIndexed { index, dayType ->
                                DayTypeRow(
                                    item = dayType,
                                    color = dayTypeColor(index),
                                    showDebugDetails = showDebugDetails,
                                )
                            }
                        }
                        Text(
                            text = "Calendar",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
                        )
                        DayTypeCalendar(
                            weeks = state.calendarWeeks,
                            selectedDate = state.selectedDate,
                            onDayClick = { viewModel.onEvent(InsightsEvent.SelectCalendarDay(it)) },
                        )
                        state.selectedDayText?.let { text ->
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

                SectionCard(title = "Patterns") {
                    if (showDebugDetails && state.correlationStrategy.isNotEmpty()) {
                        Text(
                            text = state.correlationStrategy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.relationships.isEmpty()) {
                        EmptyState(
                            title = "No relationships found",
                            message = "Try a longer range.",
                        )
                    } else {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            state.relationships.forEach { relationship ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = relationship.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = relationship.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (showDebugDetails) {
                                        Text(
                                            text = relationship.debugDetail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    StrengthBar(
                                        strength = relationship.strength,
                                        isNegative = relationship.isNegative,
                                    )
                                }
                            }
                        }
                    }
                }

                if (showDebugDetails) {
                    OutlinedButton(
                        onClick = { viewModel.onEvent(InsightsEvent.LogThesisRun) },
                        enabled = state.hasData && !state.isLoading && !state.isLogging,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Log thesis run")
                    }
                    state.logMessage?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.onEvent(InsightsEvent.ExportDeviceData) },
                        enabled = !state.isExporting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (state.isExporting) "Exporting…" else "Export device data")
                    }
                    state.exportMessage?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PredictionRow(item: PredictionItem) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = item.habitName,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        // The verdict is the strategy's own predictedComplete; never re-thresholded here.
        val colors = MaterialTheme.colorScheme
        Surface(
            shape = RoundedCornerShape(50),
            color = if (item.predictedComplete) colors.primaryContainer else colors.tertiaryContainer,
            contentColor = if (item.predictedComplete) colors.onPrimaryContainer else colors.onTertiaryContainer,
        ) {
            Text(
                text = if (item.predictedComplete) "Likely" else "Unlikely",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun DayTypeRow(item: DayTypeItem, color: Color, showDebugDetails: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = if (showDebugDetails) "${item.name} (${item.rawLabel})" else item.name,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .weight(1f),
            )
            Text(
                text = "${item.dayCount} days · ${item.sharePercent}%",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(text = item.description, style = MaterialTheme.typography.bodySmall)
        Text(
            text = item.statsLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
