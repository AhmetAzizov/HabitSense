package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.domain.ai.StrategyMode
import org.junit.Assert.assertNotNull
import org.junit.Test

class ExperimentContextTest {
    private fun valid() = ExperimentContext(
        task = StrategyTask.HABIT_PREDICTION,
        strategyName = "Test",
        strategyVersion = "1.0",
        mode = StrategyMode.BASELINE,
        featureSchemaVersion = 0,
        inputStartDate = "2026-01-01",
        inputEndDate = "2026-01-31",
        inputDayCount = 31,
        habitCount = 3,
        runLabel = "latency-seed-101"
    )

    @Test
    fun validContext_builds() {
        assertNotNull(valid())
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankStrategyName_throws() {
        valid().copy(strategyName = "  ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankStrategyVersion_throws() {
        valid().copy(strategyVersion = "")
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidStartDate_throws() {
        valid().copy(inputStartDate = "not-a-date")
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidEndDate_throws() {
        valid().copy(inputEndDate = "2026-13-01")
    }

    @Test(expected = IllegalArgumentException::class)
    fun startAfterEnd_throws() {
        valid().copy(inputStartDate = "2026-02-01", inputEndDate = "2026-01-01")
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeDayCount_throws() {
        valid().copy(inputDayCount = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeHabitCount_throws() {
        valid().copy(habitCount = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeFeatureSchemaVersion_throws() {
        valid().copy(featureSchemaVersion = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankRunLabel_throws() {
        valid().copy(runLabel = " ")
    }
}
