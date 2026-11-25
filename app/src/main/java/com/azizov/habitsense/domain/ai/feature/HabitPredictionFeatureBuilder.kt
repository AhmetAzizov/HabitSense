package com.azizov.habitsense.domain.ai.feature

import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import com.azizov.habitsense.domain.util.DateStringUtils

class HabitPredictionFeatureBuilder(
    private val windowDays: Int = HabitPredictionFeatureSchema.WINDOW_DAYS
) {
    /**
     * [history] must be contiguous calendar days ending the day before [targetDateString]
     * (as produced by DailyDataRepository.buildDailyDataRange). Only the last [windowDays] are used.
     */
    fun build(
        history: List<DailyData>,
        targetHabitId: Long,
        targetDateString: String
    ): FloatArray {
        val paddedWindow = padHistory(history.takeLast(windowDays))
        val totalDim = windowDays * HabitPredictionFeatureSchema.FEATURES_PER_DAY +
            HabitPredictionFeatureSchema.TARGET_FEATURE_COUNT
        val features = FloatArray(totalDim)
        var index = 0

        paddedWindow.forEach { day ->
            val completion = day?.completionFor(targetHabitId)
            features[index++] = if (completion == true) 1f else 0f
            features[index++] = if (completion == null) 1f else 0f
            features[index++] = (day?.mood ?: 0).toFloat() / HabitPredictionFeatureSchema.MOOD_MAX
            features[index++] = if (day?.mood == null) 1f else 0f
            features[index++] = ((day?.expenseTotal ?: 0.0) / HabitPredictionFeatureSchema.EXPENSE_TOTAL_NORMALIZER)
                .toFloat()
                .coerceAtMost(1f)
            features[index++] = day?.activeHabitCompletionRate() ?: 0f
        }

        val weekdayIndex = DateStringUtils.parse(targetDateString).dayOfWeek.value - 1
        features[index + weekdayIndex] = 1f

        return features
    }

    private fun padHistory(history: List<DailyData>): List<DailyData?> {
        val missingCount = (windowDays - history.size).coerceAtLeast(0)
        return List(missingCount) { null } + history
    }
}
