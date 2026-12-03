package com.azizov.habitsense.ui.insights

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.ui.common.ChoiceChipRow
import com.azizov.habitsense.ui.common.EmptyState

@Composable
fun InsightsScreen(
    modifier: Modifier = Modifier,
    viewModel: InsightsViewModel = viewModel(factory = InsightsViewModel.Factory),
) {
    val state = viewModel.state

    if (state.isLoading) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    Column(modifier = modifier.fillMaxSize().padding(16.dp)) {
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

        if (state.isEmpty) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    title = "Not enough data",
                    message = "Insights use days up to yesterday.",
                )
            }
        }
    }
}
