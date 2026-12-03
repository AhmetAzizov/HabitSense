package com.azizov.habitsense.ui.domains

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import com.azizov.habitsense.ui.common.ChoiceChipRow
import com.azizov.habitsense.ui.common.EmptyState
import com.azizov.habitsense.ui.common.SectionCard
import com.azizov.habitsense.ui.common.TrendChart
import com.azizov.habitsense.ui.common.TrendChartType

@Composable
fun DomainsScreen(
    modifier: Modifier = Modifier,
    viewModel: DomainsViewModel = viewModel(factory = DomainsViewModel.Factory),
) {
    val state = viewModel.state

    LifecycleResumeEffect(Unit) {
        viewModel.onEvent(DomainsEvent.ScreenResumed)
        onPauseOrDispose { }
    }

    if (state.isLoading) {
        Column(
            modifier = modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(modifier = Modifier.padding(top = 48.dp))
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        if (state.errorMessage != null) {
            Text(text = state.errorMessage, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { viewModel.onEvent(DomainsEvent.DismissError) }) {
                Text("Dismiss")
            }
        }

        ChoiceChipRow(
            options = DomainsRange.entries,
            selected = state.range,
            label = { it.label },
            onSelect = { viewModel.onEvent(DomainsEvent.SelectRange(it)) },
        )

        Text(
            text = "${state.startDate} – ${state.endDate}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )

        if (!state.hasData) {
            EmptyState(
                title = "No history yet",
                message = "Log a few days on Today to see trends.",
            )
            return@Column
        }

        SectionCard(title = "Habit completion (%)") {
            if (state.completionPoints.isEmpty()) {
                EmptyState(
                    title = "No active habits",
                    message = "No active habits in this range.",
                )
            } else {
                TrendChart(
                    points = state.completionPoints,
                    xLabels = state.xLabels,
                    labelSpacing = state.range.labelSpacing,
                    type = TrendChartType.LINE,
                    minY = 0f,
                    maxY = 100f,
                )
            }
        }

        SectionCard(
            title = "Mood (1–5)",
            modifier = Modifier.padding(top = 16.dp),
        ) {
            if (state.moodPoints.isEmpty()) {
                EmptyState(
                    title = "No mood",
                    message = "No mood logged in this range.",
                )
            } else {
                TrendChart(
                    points = state.moodPoints,
                    xLabels = state.xLabels,
                    labelSpacing = state.range.labelSpacing,
                    type = TrendChartType.LINE,
                    minY = 1f,
                    maxY = 5f,
                )
            }
        }

        SectionCard(
            title = "Daily spend",
            modifier = Modifier.padding(top = 16.dp),
        ) {
            if (state.spendPoints.isEmpty()) {
                EmptyState(
                    title = "No expenses",
                    message = "No expenses in this range.",
                )
            } else {
                TrendChart(
                    points = state.spendPoints,
                    xLabels = state.xLabels,
                    labelSpacing = state.range.labelSpacing,
                    type = TrendChartType.COLUMN,
                    minY = 0f,
                )
            }
        }
    }
}
