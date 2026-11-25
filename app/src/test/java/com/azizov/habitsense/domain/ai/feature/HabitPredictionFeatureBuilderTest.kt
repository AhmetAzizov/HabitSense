package com.azizov.habitsense.domain.ai.feature

import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class HabitPredictionFeatureBuilderTest {
    private val builder = HabitPredictionFeatureBuilder()

    private fun day(date: String) = DailyData(
        dateString = date,
        habitCompletionById = mapOf(1L to true),
        activeHabitIds = setOf(1L),
        mood = 3,
        expenseTotal = 10.0,
        expenseCount = 1
    )

    private fun weekdayOneHot(features: FloatArray): FloatArray {
        val start = HabitPredictionFeatureSchema.HISTORY_DIMENSION
        return features.copyOfRange(start, start + HabitPredictionFeatureSchema.TARGET_FEATURE_COUNT)
    }

    @Test
    fun targetWeekday_oneHotWednesday() {
        val history = (1..7).map { day("2026-06-%02d".format(24 + it)) }
        val features = builder.build(history, 1L, "2026-07-01")
        assertArrayEquals(
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f, 0f),
            weekdayOneHot(features),
            0.0001f
        )
    }

    @Test
    fun targetWeekday_oneHotSunday() {
        val history = listOf(
            "2026-06-28", "2026-06-29", "2026-06-30",
            "2026-07-01", "2026-07-02", "2026-07-03", "2026-07-04"
        ).map { day(it) }
        val features = builder.build(history, 1L, "2026-07-05")
        val hot = weekdayOneHot(features)
        assertEquals(0f, hot[0], 0.0001f)
        assertEquals(1f, hot[6], 0.0001f)
        assertEquals(1f, hot.sum(), 0.0001f)
    }

    @Test
    fun historyPrefix_unchangedWhenOnlyTargetWeekdayDiffers() {
        val history = (1..7).map { day("2026-06-%02d".format(24 + it)) }
        val a = builder.build(history, 1L, "2026-07-01")
        val b = builder.build(history, 1L, "2026-07-04")
        val historyDim = HabitPredictionFeatureSchema.HISTORY_DIMENSION
        assertArrayEquals(a.copyOfRange(0, historyDim), b.copyOfRange(0, historyDim), 0.0001f)
    }

    @Test(expected = java.time.format.DateTimeParseException::class)
    fun invalidTargetDate_throws() {
        builder.build(listOf(day("2026-07-01")), 1L, "2026-13-01")
    }
}
