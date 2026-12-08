package com.azizov.habitsense.ui.insights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    showLogRun: Boolean = false,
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
                SectionCard(title = "Today's predictions") {
                    if (state.predictionStrategy.isNotEmpty()) {
                        Text(
                            text = state.predictionStrategy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.predictionUsedFallback) {
                        Text(
                            text = "Moving-average fallback: fewer than 7 history days or model unavailable",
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

                SectionCard(title = "Day types") {
                    if (state.clusterStrategy.isNotEmpty()) {
                        Text(
                            text = state.clusterStrategy,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.clusterDetail?.let { detail ->
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        state.dayTypes.forEach { dayType ->
                            Text(
                                text = "${dayType.label}: ${dayType.dayCount} days (${dayType.sharePercent}%)",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }

                SectionCard(title = "Relationships") {
                    if (state.correlationStrategy.isNotEmpty()) {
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
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            state.relationships.forEach { relationship ->
                                Text(
                                    text = relationship.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(vertical = 2.dp),
                                )
                                Text(
                                    text = relationship.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                        }
                    }
                }

                if (showLogRun) {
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
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = item.habitName, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "${item.probabilityPercent}%",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = if (item.predictedComplete) "Likely" else "Unlikely",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
