package com.azizov.habitsense

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.export.HabitPredictionDatasetFileExporter
import com.azizov.habitsense.data.export.HabitPredictionDatasetFormat
import com.azizov.habitsense.data.export.DatasetTimeline
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.data.repository.HabitPredictionDatasetRepository
import com.azizov.habitsense.data.synthetic.SyntheticDataConfig
import com.azizov.habitsense.data.synthetic.SyntheticDataGenerator
import com.azizov.habitsense.data.synthetic.SyntheticDataProfile
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HabitPredictionTrainingExportInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var syntheticDataGenerator: SyntheticDataGenerator
    private lateinit var datasetRepository: HabitPredictionDatasetRepository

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
        syntheticDataGenerator = SyntheticDataGenerator(
            habitDao = database.habitDao(),
            habitLogDao = database.habitLogDao(),
            moodLogDao = database.moodLogDao(),
            expenseLogDao = database.expenseLogDao()
        )
        datasetRepository = HabitPredictionDatasetRepository(dailyDataRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun exportTrainingTimelines_seeds1to20() = runBlocking<Unit> {
        val seeds = 1L..20L
        val startDate = "2026-01-01"
        val endDate = "2026-12-31"
        val evaluationSeeds = 101L..110L
        assertTrue(seeds.none { it in evaluationSeeds })

        val timelines = mutableListOf<DatasetTimeline>()
        seeds.forEach { seed ->
            syntheticDataGenerator.generate(
                SyntheticDataConfig(
                    seed = seed,
                    startDate = startDate,
                    endDate = endDate,
                    profile = SyntheticDataProfile.ENRICHED,
                    clearExistingData = true
                )
            )
            val examples = datasetRepository.buildExamples(startDate, endDate)
            assertTrue(examples.isNotEmpty())
            assertTrue(examples.all { it.targetDateString >= "2026-01-08" })
            assertTrue(examples.all { it.features.size == HabitPredictionFeatureSchema.DIMENSION })
            timelines += DatasetTimeline("seed-$seed", examples)
        }

        val dir = requireNotNull(context.getExternalFilesDir("ml_exports"))
        val result = HabitPredictionDatasetFileExporter().exportTimelines(
            timelines = timelines,
            outputDirectory = dir,
            fileBaseName = "habit_prediction_train",
            format = HabitPredictionDatasetFormat.CSV
        )
        Log.i(
            TAG,
            "training CSV=${result.csvPath} metadata=${result.metadataPath} rowCount=${result.rowCount}"
        )
    }

    private companion object {
        private const val TAG = "HabitSenseTrain"
    }
}
