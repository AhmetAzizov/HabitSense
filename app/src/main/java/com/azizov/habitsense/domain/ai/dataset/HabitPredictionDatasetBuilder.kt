package com.azizov.habitsense.domain.ai.dataset

import com.azizov.habitsense.domain.ai.feature.HabitPredictionFeatureBuilder
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import com.azizov.habitsense.domain.util.DateStringUtils

/**
 * Builds labeled training rows from ascending [DailyData], matching [HabitPredictor] semantics:
 * history excludes the target day; inactive habits on the target day are skipped.
 * Target days with fewer than [minHistoryDays] earlier days in the input are skipped.
 */
class HabitPredictionDatasetBuilder(
    private val featureBuilder: HabitPredictionFeatureBuilder = HabitPredictionFeatureBuilder(),
    private val minHistoryDays: Int = HabitPredictionFeatureSchema.MIN_HISTORY_DAYS
) {
    init {
        require(minHistoryDays >= 0) { "minHistoryDays must be >= 0" }
    }

    fun build(
        dailyDataAscending: List<DailyData>,
        habitIds: List<Long>
    ): List<HabitPredictionTrainingExample> {
        requireDailyDataSorted(dailyDataAscending)

        val examples = mutableListOf<HabitPredictionTrainingExample>()
        dailyDataAscending.forEachIndexed { targetIndex, targetDay ->
            if (targetIndex < minHistoryDays) return@forEachIndexed
            val history = dailyDataAscending.subList(0, targetIndex)
            habitIds.forEach { habitId ->
                if (!targetDay.isHabitActive(habitId)) return@forEach
                val completed = targetDay.completionFor(habitId) ?: return@forEach
                val features = featureBuilder.build(history, habitId, targetDay.dateString)
                examples += HabitPredictionTrainingExample(
                    targetDateString = targetDay.dateString,
                    habitId = habitId,
                    label = completed,
                    features = features
                )
            }
        }
        return examples
    }

    private fun requireDailyDataSorted(dailyDataAscending: List<DailyData>) {
        dailyDataAscending.zipWithNext().forEach { (left, right) ->
            require(!DateStringUtils.parse(left.dateString).isAfter(DateStringUtils.parse(right.dateString))) {
                "dailyDataAscending must be sorted by dateString ascending"
            }
        }
    }
}
