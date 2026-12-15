package com.azizov.habitsense

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.platform.AndroidMemorySampler
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.experiment.PerformanceProbe
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.support.ExperimentRunExport
import com.azizov.habitsense.support.RealDataEvaluation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-world evaluation on one user's Daylio log (evaluation only, no quality gates: there is no ground truth).
 *
 * Reads the gitignored asset made by tools/daylio_preprocess.py; skipped when it is missing.
 * Writes `daylio-*` rows to an in-memory database and exports daylio_runs, daylio_prediction_samples
 * (local-only, never committed) and daylio_links. The evaluation steps live in [RealDataEvaluation].
 */
@RunWith(AndroidJUnit4::class)
class DaylioEvaluationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var evaluation: RealDataEvaluation

    private data class DaylioDataset(
        val habitNames: List<String>,
        val dates: List<String>,
        val moods: List<Int>,
        /** habit name -> one cell per date: null before creation, else completed. */
        val cells: Map<String, List<Boolean?>>
    )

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
        evaluation = RealDataEvaluation(
            context = context,
            strategyExecutor = StrategyExecutor(
                database.experimentRunDao(),
                PerformanceProbe(AndroidMemorySampler)
            ),
            datasetName = "daylio",
            labelPrefix = "daylio",
            filePrefix = "daylio",
            tag = TAG
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun daylioEvaluation_logsPredictionClusteringAndCorrelation() = runBlocking {
        val dataset = loadDatasetOrSkip()
        val start = dataset.dates.first()
        val end = dataset.dates.last()

        val habitIdByName = loadIntoRoom(dataset)
        val habitIds = dailyDataRepository.getHabitIds()
        val nameById = dailyDataRepository.getHabits().associate { it.id to it.name }
        assertEquals(habitIdByName.values.toSet(), habitIds.toSet())
        val daily = dailyDataRepository.buildDailyDataRange(start, end)
        assertEquals(EXPECTED_DAYS, daily.size)
        assertEquals(start, dailyDataRepository.getEarliestDateString())

        val predictionResults = evaluation.runPrediction(daily, habitIds, nameById)
        val silhouettes = evaluation.runClustering(daily, habitIds)
        val links = evaluation.runCorrelation(daily, habitIds, nameById)

        val rows = database.experimentRunDao().getAllChronological()
        assertEquals(11, rows.size)
        rows.forEach { row ->
            assertFalse("${row.strategyName} ${row.runLabel} used a fallback", row.fallbackUsed)
            assertTrue(row.runLabel?.startsWith("daylio-") == true)
        }
        ExperimentRunExport.export(context, rows, "daylio_runs", TAG)

        evaluation.logSummary("Daylio", predictionResults, silhouettes, links)
    }

    // ---------- data ----------

    private fun loadDatasetOrSkip(): DaylioDataset {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val present = assets.list(ASSET_DIR)?.contains(ASSET_FILE) == true
        assumeTrue(
            "$ASSET_DIR/$ASSET_FILE missing: run tools/daylio_preprocess.py first (local-only data)",
            present
        )
        val lines = assets.open("$ASSET_DIR/$ASSET_FILE").bufferedReader().use { it.readLines() }
            .filter { it.isNotBlank() }
        val header = lines.first().split(',')
        assertEquals(listOf("date", "mood"), header.take(2))
        val habitNames = header.drop(2)
        assertTrue(habitNames.isNotEmpty())

        val dates = mutableListOf<String>()
        val moods = mutableListOf<Int>()
        val cells = habitNames.associateWith { mutableListOf<Boolean?>() }
        lines.drop(1).forEach { line ->
            // Kotlin's split keeps trailing empty cells (habits not created yet).
            val parts = line.split(',')
            assertEquals("bad row: $line", header.size, parts.size)
            dates += parts[0]
            moods += parts[1].toInt()
            habitNames.forEachIndexed { index, name ->
                cells.getValue(name) += when (parts[index + 2]) {
                    "" -> null
                    "1" -> true
                    "0" -> false
                    else -> error("bad cell '${parts[index + 2]}' in $line")
                }
            }
        }
        assertEquals(EXPECTED_DAYS, dates.size)
        assertEquals(dates.sorted(), dates)
        cells.forEach { (name, column) ->
            val firstActive = column.indexOfFirst { it != null }
            assertTrue("$name never active", firstActive >= 0)
            assertTrue("$name empty cells must form a prefix", column.drop(firstActive).all { it != null })
        }
        return DaylioDataset(habitNames, dates, moods, cells)
    }

    private suspend fun loadIntoRoom(dataset: DaylioDataset): Map<String, Long> {
        val ids = dataset.habitNames.associateWith { name ->
            val column = dataset.cells.getValue(name)
            val createdAt = dataset.dates[column.indexOfFirst { it != null }]
            dailyDataRepository.addHabit(name, createdAt)
        }
        dataset.dates.forEachIndexed { dayIndex, date ->
            dailyDataRepository.setMood(date, dataset.moods[dayIndex])
            dataset.habitNames.forEach { name ->
                val completed = dataset.cells.getValue(name)[dayIndex] ?: return@forEach
                dailyDataRepository.setHabitCompletion(ids.getValue(name), date, completed)
            }
        }
        return ids
    }

    private companion object {
        private const val TAG = "HabitSenseDaylio"
        private const val ASSET_DIR = "daylio"
        private const val ASSET_FILE = "daylio_clean.csv"
        private const val EXPECTED_DAYS = 537
    }
}
