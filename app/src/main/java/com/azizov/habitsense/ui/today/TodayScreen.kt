package com.azizov.habitsense.ui.today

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
import com.azizov.habitsense.ui.common.EmptyState
import com.azizov.habitsense.ui.common.SectionCard

@Composable
fun TodayScreen(
    modifier: Modifier = Modifier,
    viewModel: TodayViewModel = viewModel(factory = TodayViewModel.Factory),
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
            TextButton(onClick = { viewModel.onEvent(TodayEvent.DismissError) }) {
                Text("Dismiss")
            }
        }

        Text(text = state.dateString, style = MaterialTheme.typography.headlineSmall)

        if (state.isEmpty) {
            SectionCard(title = "Habits", modifier = Modifier.padding(top = 16.dp)) {
                EmptyState(
                    title = "No habits yet",
                    message = "Add a habit to start tracking.",
                )
            }
        }
    }
}