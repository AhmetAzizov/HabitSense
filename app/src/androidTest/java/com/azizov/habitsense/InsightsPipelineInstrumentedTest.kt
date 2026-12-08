package com.azizov.habitsense

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.InsightsInput
import com.azizov.habitsense.domain.ai.InsightsPipeline
import com.azizov.habitsense.domain.ai.StrategyFactory
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import com.azizov.habitsense.domain.util.DateStringUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InsightsPipelineInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var strategyFactory: StrategyFactory
    private lateinit var strategyExecutor: StrategyExecutor
    private lateinit var pipeline: InsightsPipeline

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, HabitSenseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dailyDataRepository = DailyDataRepository(
            habitDao = database.habitDao(),
            habitLogDao = database.habitLogDao(),
            moodLogDao = database.moodLogDao(),
            expenseLogDao = database.expenseLogDao()
        )
        strategyFactory = StrategyFactory(context)
        strategyExecutor = StrategyExecutor(database.experimentRunDao())
        pipeline = InsightsPipeline(strategyFactory, strategyExecutor)
    }

    @After
    fun tearDown() {
        strategyFactory.close()
        database.close()
    }

    @Test
    fun run_baseline_returnsAllThreeAndWritesNothing() = runBlocking {
        seedThirtyDays()
        val habitIds = dailyDataRepository.getHabitIds()
        val days = dailyDataRepository.buildDailyDataRange("2026-01-01", "2026-01-30")
        val target = "2026-01-31"
        val input = InsightsInput(StrategyMode.BASELINE, days, habitIds, target)

        val result = pipeline.run(input)

        assertEquals(target, result.prediction.targetDateString)
        assertEquals(2, result.prediction.predictions.size)
        assertEquals(30, result.clusters.assignments.size)
        assertEquals("MovingAverage", result.prediction.strategyName)
        assertEquals("HeuristicRules", result.clusters.strategyName)
        assertEquals("SpearmanRank", result.correlations.strategyName)
        assertEquals(30, result.dayTypes.sumOf { it.dayCount })
        assertEquals(
            result.dayTypes.sortedByDescending { it.dayCount }.map { it.dayCount },
            result.dayTypes.map { it.dayCount }
        )
        assertTrue(database.experimentRunDao().getAll().isEmpty())
    }

    @Test
    fun runAndLog_complex_logsThreeRowsWithSchemaVersions() = runBlocking {
        seedThirtyDays()
        val habitIds = dailyDataRepository.getHabitIds()
        val days = dailyDataRepository.buildDailyDataRange("2026-01-01", "2026-01-30")
        val input = InsightsInput(StrategyMode.COMPLEX, days, habitIds, "2026-01-31")

        val logged = pipeline.runAndLog(input, "insights-manual")

        assertEquals(3, logged.runIds.size)
        val rows = database.experimentRunDao().getAll()
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.runLabel == "insights-manual" })
        assertTrue(rows.all { it.strategyMode == StrategyMode.COMPLEX.name })

        val byTask = rows.associateBy { it.taskType }
        assertEquals(
            HabitPredictionFeatureSchema.VERSION,
            byTask.getValue(StrategyTask.HABIT_PREDICTION.name).featureSchemaVersion
        )
        assertEquals(
            ClusteringFeatureSchema.VERSION,
            byTask.getValue(StrategyTask.DAY_CLUSTERING.name).featureSchemaVersion
        )
        assertEquals(0, byTask.getValue(StrategyTask.CORRELATION.name).featureSchemaVersion)
    }

    @Test
    fun runAndLog_baseline_logsSchemaZero() = runBlocking {
        seedThirtyDays()
        val habitIds = dailyDataRepository.getHabitIds()
        val days = dailyDataRepository.buildDailyDataRange("2026-01-01", "2026-01-30")
        val input = InsightsInput(StrategyMode.BASELINE, days, habitIds, "2026-01-31")

        pipeline.runAndLog(input, "insights-manual")

        val rows = database.experimentRunDao().getAll()
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.featureSchemaVersion == 0 })
    }

    @Test
    fun input_targetNotAfterHistory_throws() {
        val habitIds = listOf(1L, 2L)
        val days = runBlocking {
            seedThirtyDays()
            dailyDataRepository.buildDailyDataRange("2026-01-01", "2026-01-30")
        }
        try {
            InsightsInput(StrategyMode.BASELINE, days, habitIds, "2026-01-30")
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
    }

    private suspend fun seedThirtyDays() {
        val habitA = dailyDataRepository.addHabit("Habit A", "2026-01-01")
        val habitB = dailyDataRepository.addHabit("Habit B", "2026-01-01")
        DateStringUtils.datesBetweenInclusive("2026-01-01", "2026-01-30").forEachIndexed { index, date ->
            dailyDataRepository.setHabitCompletion(habitA, date, completed = index % 2 == 0)
            dailyDataRepository.setHabitCompletion(habitB, date, completed = index % 2 != 0)
            dailyDataRepository.setMood(date, (index % 5) + 1)
            if (index % 2 == 0) {
                dailyDataRepository.addExpense(date, 10.0, note = null)
            }
        }
    }
}
