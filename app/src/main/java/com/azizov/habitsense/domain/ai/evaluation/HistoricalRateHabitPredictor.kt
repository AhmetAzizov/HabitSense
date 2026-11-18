package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.model.HabitPrediction
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import com.azizov.habitsense.domain.model.DailyData

/**
 * Reference predictor: each habit's completion rate over all prior history (active days only).
 * Not registered in [com.azizov.habitsense.domain.ai.StrategyFactory].
 */
class HistoricalRateHabitPredictor : HabitPredictor {
    override val strategyName: String = "HistoricalRate"
    override val strategyVersion: String = "1.0"

    override fun predict(
        history: List<DailyData>,
        targetDateString: String,
        habitIds: List<Long>
    ): HabitPredictionInsight {
        val predictions = habitIds.map { habitId ->
            val rate = historicalRate(history, habitId)
            HabitPrediction(
                habitId = habitId,
                probabilityComplete = rate,
                predictedComplete = rate >= 0.5f
            )
        }
        return HabitPredictionInsight(
            targetDateString = targetDateString,
            predictions = predictions,
            strategyName = strategyName,
            strategyVersion = strategyVersion
        )
    }

    internal fun historicalRate(history: List<DailyData>, habitId: Long): Float {
        val activeCompletions = history.mapNotNull { day -> day.completionFor(habitId) }
        if (activeCompletions.isEmpty()) return 0.5f
        return activeCompletions.count { it }.toFloat() / activeCompletions.size
    }
}
