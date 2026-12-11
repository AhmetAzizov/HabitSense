package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.baseline.MovingAverageHabitPredictor
import com.azizov.habitsense.domain.ai.model.HabitPrediction
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import com.azizov.habitsense.domain.model.DailyData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitPredictionEvaluatorTest {
    private val habitIds = listOf(1L, 2L)

    private fun day(
        date: String,
        completed: Map<Long, Boolean>,
        activeHabitIds: Set<Long> = completed.keys
    ) = DailyData(
        dateString = date,
        habitCompletionById = completed,
        activeHabitIds = activeHabitIds,
        mood = 3,
        expenseTotal = 10.0,
        expenseCount = 1
    )

    @Test
    fun walkForward_skipsHabitBeforeItExisted_andUsesStrictHistory() {
        val timeline = listOf(
            day("2026-07-01", mapOf(1L to true), activeHabitIds = setOf(1L)),
            day("2026-07-02", mapOf(1L to false, 2L to true), activeHabitIds = setOf(1L, 2L)),
            day("2026-07-03", mapOf(1L to true, 2L to false), activeHabitIds = setOf(1L, 2L))
        )

        val recording = RecordingPredictor()
        val evaluator = HabitPredictionEvaluator()
        val results = evaluator.evaluate(
            predictors = listOf(recording),
            dailyDataAscending = timeline,
            habitIds = habitIds,
            evaluationStartDate = "2026-07-02"
        )

        assertEquals(1, results.size)
        assertEquals(4, results.single().metrics.sampleCount)
        assertEquals(listOf("2026-07-02", "2026-07-03"), recording.targetDates)
        assertEquals(listOf(1, 2), recording.historySizes)
        recording.targetDates.zip(recording.historyDates).forEach { (target, histories) ->
            histories.forEach { historyDates ->
                assertTrue(historyDates.all { it < target })
            }
        }

        // From day 1, habit 2 does not exist yet on 07-01, so that day adds one sample, not two.
        val fromFirstDay = evaluator.evaluate(
            predictors = listOf(RecordingPredictor()),
            dailyDataAscending = timeline,
            habitIds = habitIds,
            evaluationStartDate = "2026-07-01"
        )
        assertEquals(5, fromFirstDay.single().metrics.sampleCount)
    }

    @Test(expected = IllegalArgumentException::class)
    fun predictorThatOmitsAnActiveHabit_failsInsteadOfDroppingTheSample() {
        val silent = object : HabitPredictor {
            override val strategyName: String = "Silent"
            override val strategyVersion: String = "1.0"
            override fun predict(
                history: List<DailyData>,
                targetDateString: String,
                habitIds: List<Long>
            ) = HabitPredictionInsight(
                targetDateString = targetDateString,
                predictions = emptyList(),
                strategyName = strategyName,
                strategyVersion = strategyVersion
            )
        }

        HabitPredictionEvaluator().evaluate(
            predictors = listOf(silent),
            dailyDataAscending = listOf(day("2026-07-01", mapOf(1L to true))),
            habitIds = listOf(1L),
            evaluationStartDate = "2026-07-01"
        )
    }

    @Test
    fun allPredictors_shareIdenticalSampleCounts() {
        val timeline = (1..5).map { index ->
            day(
                date = "2026-07-0$index",
                completed = mapOf(1L to (index % 2 == 0), 2L to (index % 3 != 0))
            )
        }
        val evaluator = HabitPredictionEvaluator()
        val results = evaluator.evaluate(
            predictors = listOf(
                MovingAverageHabitPredictor(windowDays = 3),
                HistoricalRateHabitPredictor()
            ),
            dailyDataAscending = timeline,
            habitIds = habitIds,
            evaluationStartDate = "2026-07-03"
        )

        val counts = results.map { it.metrics.sampleCount }.distinct()
        assertEquals(1, counts.size)
        assertEquals(6, counts.single())
    }

    @Test
    fun collectSamples_matchesEvaluate_andCarriesDateAndHabit() {
        // Habit 2 is created on 07-04: no sample for it before that date.
        val timeline = (1..8).map { index ->
            val date = "2026-07-0$index"
            if (index < 4) {
                day(date, mapOf(1L to (index % 2 == 0)), activeHabitIds = setOf(1L))
            } else {
                day(date, mapOf(1L to (index % 3 != 0), 2L to (index % 2 == 1)))
            }
        }
        val predictors = listOf(MovingAverageHabitPredictor(windowDays = 3), HistoricalRateHabitPredictor())
        val evaluator = HabitPredictionEvaluator()

        val evaluated = evaluator.evaluate(predictors, timeline, habitIds, "2026-07-02")
        val collected = evaluator.collectSamples(predictors, timeline, habitIds, "2026-07-02")

        assertEquals(evaluated.size, collected.size)
        evaluated.zip(collected).forEach { (evaluation, samples) ->
            assertEquals(evaluation.strategyName, samples.strategyName)
            assertEquals(evaluation.strategyVersion, samples.strategyVersion)
            assertEquals(evaluation.fallbackDays, samples.fallbackDays)
            assertEquals(evaluation.metrics, PredictionMetrics.compute(samples.samples))

            // 2 days with only habit 1 (07-02, 07-03), then 5 days with both habits.
            assertEquals(12, samples.samples.size)
            assertTrue(samples.samples.none { it.habitId == 2L && it.targetDate < "2026-07-04" })
            samples.samples.forEach { dated ->
                val targetDay = timeline.single { it.dateString == dated.targetDate }
                assertEquals(targetDay.completionFor(dated.habitId), dated.label)
            }
            // Order: target date ascending, then habitIds order.
            assertEquals(
                samples.samples.sortedWith(compareBy({ it.targetDate }, { habitIds.indexOf(it.habitId) })),
                samples.samples
            )
        }
    }

    @Test
    fun fallbackDays_countWhenFallbackHabitIdsNonEmpty_butNameUnchanged() {
        val timeline = listOf(
            day("2026-07-01", mapOf(1L to true)),
            day("2026-07-02", mapOf(1L to false))
        )
        var callIndex = 0
        val partialFallback = object : HabitPredictor {
            override val strategyName: String = "Primary"
            override val strategyVersion: String = "1.0"
            override fun predict(
                history: List<DailyData>,
                targetDateString: String,
                habitIds: List<Long>
            ): HabitPredictionInsight {
                val withFallback = callIndex == 1
                callIndex++
                return HabitPredictionInsight(
                    targetDateString = targetDateString,
                    predictions = habitIds.map { HabitPrediction(it, 0.5f, false) },
                    strategyName = strategyName,
                    strategyVersion = strategyVersion,
                    fallbackHabitIds = if (withFallback) listOf(1L) else emptyList()
                )
            }
        }

        val result = HabitPredictionEvaluator().evaluate(
            predictors = listOf(partialFallback),
            dailyDataAscending = timeline,
            habitIds = listOf(1L),
            evaluationStartDate = "2026-07-01"
        ).single()

        assertEquals(1, result.fallbackDays)
    }

    @Test
    fun fallbackDays_countWhenInsightStrategyNameDiffers() {
        val timeline = listOf(
            day("2026-07-01", mapOf(1L to true)),
            day("2026-07-02", mapOf(1L to false))
        )
        val fallback = object : HabitPredictor {
            override val strategyName: String = "Primary"
            override val strategyVersion: String = "1.0"
            override fun predict(
                history: List<DailyData>,
                targetDateString: String,
                habitIds: List<Long>
            ) = HabitPredictionInsight(
                targetDateString = targetDateString,
                predictions = habitIds.map {
                    HabitPrediction(it, 0.5f, false)
                },
                strategyName = "Primary(Fallback)",
                strategyVersion = strategyVersion
            )
        }

        val result = HabitPredictionEvaluator().evaluate(
            predictors = listOf(fallback),
            dailyDataAscending = timeline,
            habitIds = listOf(1L),
            evaluationStartDate = "2026-07-01"
        ).single()

        assertEquals(2, result.fallbackDays)
    }

    @Test
    fun thresholdMetrics_usePredictedComplete_fromPredictor() {
        val timeline = listOf(
            day("2026-07-01", mapOf(1L to true)),
            day("2026-07-02", mapOf(1L to true))
        )
        val lowThreshold = object : HabitPredictor {
            override val strategyName: String = "LowThreshold"
            override val strategyVersion: String = "1.0"
            override fun predict(
                history: List<DailyData>,
                targetDateString: String,
                habitIds: List<Long>
            ) = HabitPredictionInsight(
                targetDateString = targetDateString,
                predictions = habitIds.map { HabitPrediction(it, 0.3f, true) },
                strategyName = strategyName,
                strategyVersion = strategyVersion
            )
        }

        val metrics = HabitPredictionEvaluator().evaluate(
            predictors = listOf(lowThreshold),
            dailyDataAscending = timeline,
            habitIds = listOf(1L),
            evaluationStartDate = "2026-07-01"
        ).single().metrics

        assertEquals(1f, metrics.predictedCompleteShare, 0.0001f)
        assertEquals(1f, metrics.accuracy, 0.0001f)
    }

    @Test
    fun historicalRate_ignoresDaysBeforeHabitExisted() {
        val predictor = HistoricalRateHabitPredictor()
        val history = listOf(
            day("2026-07-01", mapOf(1L to true), activeHabitIds = setOf(1L)),
            day("2026-07-02", mapOf(1L to false, 2L to true), activeHabitIds = setOf(1L, 2L))
        )

        assertEquals(0.5f, predictor.historicalRate(history, 1L), 0.0001f)
        assertEquals(1f, predictor.historicalRate(history, 2L), 0.0001f)
    }

    private class RecordingPredictor : HabitPredictor {
        override val strategyName: String = "Recorder"
        override val strategyVersion: String = "1.0"

        val targetDates = mutableListOf<String>()
        val historySizes = mutableListOf<Int>()
        val historyDates = mutableListOf<List<List<String>>>()

        override fun predict(
            history: List<DailyData>,
            targetDateString: String,
            habitIds: List<Long>
        ): HabitPredictionInsight {
            targetDates += targetDateString
            historySizes += history.size
            historyDates += listOf(history.map { it.dateString })
            val predictions = habitIds.map { habitId ->
                HabitPrediction(habitId, 0.5f, true)
            }
            return HabitPredictionInsight(
                targetDateString = targetDateString,
                predictions = predictions,
                strategyName = strategyName,
                strategyVersion = strategyVersion
            )
        }
    }
}
