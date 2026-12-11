package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.util.DateStringUtils

data class PredictorEvaluation(
    val strategyName: String,
    val strategyVersion: String,
    val metrics: PredictionMetricsResult,
    val fallbackDays: Int
)

/** Every sample one predictor produced in a walk-forward run, in target-date then habitIds order. */
data class PredictorSamples(
    val strategyName: String,
    val strategyVersion: String,
    val samples: List<PredictionSample>,
    val fallbackDays: Int
)

class HabitPredictionEvaluator {
    fun evaluate(
        predictors: List<HabitPredictor>,
        dailyDataAscending: List<DailyData>,
        habitIds: List<Long>,
        evaluationStartDate: String
    ): List<PredictorEvaluation> =
        collectSamples(predictors, dailyDataAscending, habitIds, evaluationStartDate).map { collected ->
            PredictorEvaluation(
                strategyName = collected.strategyName,
                strategyVersion = collected.strategyVersion,
                metrics = PredictionMetrics.compute(collected.samples),
                fallbackDays = collected.fallbackDays
            )
        }

    fun collectSamples(
        predictors: List<HabitPredictor>,
        dailyDataAscending: List<DailyData>,
        habitIds: List<Long>,
        evaluationStartDate: String
    ): List<PredictorSamples> {
        requireDailyDataSorted(dailyDataAscending)
        require(predictors.isNotEmpty()) { "predictors must not be empty" }

        val samplesByPredictor = predictors.associateWith { mutableListOf<PredictionSample>() }
        val fallbackDays = predictors.associateWith { 0 }.toMutableMap()

        dailyDataAscending
            .filter { it.dateString >= evaluationStartDate }
            .forEach { targetDay ->
                val history = dailyDataAscending.filter { it.dateString < targetDay.dateString }
                predictors.forEach { predictor ->
                    val insight = predictor.predict(history, targetDay.dateString, habitIds)
                    if (insight.strategyName != predictor.strategyName || insight.fallbackHabitIds.isNotEmpty()) {
                        fallbackDays[predictor] = fallbackDays.getValue(predictor) + 1
                    }
                    val predictionByHabit = insight.predictions.associateBy { it.habitId }
                    habitIds.forEach { habitId ->
                        val actual = targetDay.completionFor(habitId) ?: return@forEach
                        val prediction = requireNotNull(predictionByHabit[habitId]) {
                            "${predictor.strategyName} returned no prediction for habit $habitId on ${targetDay.dateString}"
                        }
                        samplesByPredictor.getValue(predictor) += PredictionSample(
                            label = actual,
                            probability = prediction.probabilityComplete,
                            predicted = prediction.predictedComplete,
                            targetDate = targetDay.dateString,
                            habitId = habitId
                        )
                    }
                }
            }

        return predictors.map { predictor ->
            PredictorSamples(
                strategyName = predictor.strategyName,
                strategyVersion = predictor.strategyVersion,
                samples = samplesByPredictor.getValue(predictor),
                fallbackDays = fallbackDays.getValue(predictor)
            )
        }
    }

    private fun requireDailyDataSorted(dailyDataAscending: List<DailyData>) {
        dailyDataAscending.zipWithNext().forEach { (left, right) ->
            require(!DateStringUtils.parse(left.dateString).isAfter(DateStringUtils.parse(right.dateString))) {
                "dailyDataAscending must be sorted by dateString ascending"
            }
        }
    }
}
