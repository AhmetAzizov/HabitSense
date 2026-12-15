package com.azizov.habitsense

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azizov.habitsense.data.export.DeviceDataCsv
import com.azizov.habitsense.data.export.DeviceDataExporter
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.platform.AndroidMemorySampler
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.experiment.PerformanceProbe
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.util.DateStringUtils
import com.azizov.habitsense.support.ExperimentRunExport
import com.azizov.habitsense.support.RealDataEvaluation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-world evaluation on this phone's own data (evaluation only, no quality gates).
 *
 * Reads the export written by the debug **Export device data** button (Insights tab), copied into the gitignored
 * asset folder `app/src/androidTest/assets/device/` (`device_data.csv` + `device_data_summary.json`, or exactly
 * one timestamped pair `device_data_<stamp>.csv` + `device_data_summary_<stamp>.json` from Downloads), as the
 * Daylio test reads its asset; skipped when it is missing. It never opens `habitsense.db`: the CSV is loaded
 * through the repository into an in-memory database, and the reloaded `DailyData` must match the export's
 * fingerprint before anything is evaluated.
 *
 * Writes `device-*` rows and exports device_runs, device_prediction_samples and device_links. All three hold
 * personal data: the per-sample CSV stays in the gitignored docs/results/local/; runs, links and the summary JSON
 * are aggregates that may be committed to docs/results/.
 */
@RunWith(AndroidJUnit4::class)
class DeviceDataEvaluationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var evaluation: RealDataEvaluation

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
            datasetName = "device",
            labelPrefix = "device",
            filePrefix = "device",
            tag = TAG
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun deviceDataEvaluation_logsPredictionClusteringAndCorrelation() = runBlocking {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val present = assets.list(ASSET_DIR).orEmpty().toSet()
        val pair = exportPair(present)
        assumeTrue(
            "$ASSET_DIR/ export missing: tap Insights > Export device data, then adb pull device_exports " +
                "into app/src/androidTest/assets/$ASSET_DIR/ (local-only data)",
            pair != null
        )
        val (csvName, summaryName) = requireNotNull(pair)
        fun readAsset(name: String) = assets.open("$ASSET_DIR/$name").bufferedReader().use { it.readText() }
        val snapshot = DeviceDataCsv.parse(readAsset(csvName))
        val summary = JSONObject(readAsset(summaryName))
        Log.i(TAG, "reading $ASSET_DIR/$csvName and $ASSET_DIR/$summaryName")
        assertEquals(DeviceDataCsv.FORMAT_VERSION, summary.getInt("formatVersion"))

        val start = snapshot.days.first().dateString
        val end = snapshot.days.last().dateString
        assertEquals(summary.getString("startDate"), start)
        assertEquals(summary.getString("endDate"), end)
        assertEquals(summary.getInt("dayCount"), snapshot.days.size)
        assertEquals(summary.getInt("habitCount"), snapshot.habits.size)
        assertEquals(DateStringUtils.datesBetweenInclusive(start, end), snapshot.days.map { it.dateString })
        assertTrue("no habits in the export", snapshot.habits.isNotEmpty())
        assertTrue(
            "need more than ${MIN_DAYS} days for walk-forward prediction and split halves",
            snapshot.days.size > MIN_DAYS
        )

        // Load through the repository so every row is re-validated.
        val habitIds = snapshot.habits.map { dailyDataRepository.addHabit(it.name, it.createdAtDateString) }
        snapshot.days.forEach { day ->
            day.mood?.let { dailyDataRepository.setMood(day.dateString, it) }
            day.expenseAmounts.forEach { dailyDataRepository.addExpense(day.dateString, it, null) }
            day.habitCells.forEachIndexed { index, cell ->
                if (cell != null) dailyDataRepository.setHabitCompletion(habitIds[index], day.dateString, cell)
            }
        }
        val nameById = habitIds.zip(snapshot.habits.map { it.name }).toMap()
        assertEquals(habitIds.toSet(), dailyDataRepository.getHabitIds().toSet())
        assertEquals(start, dailyDataRepository.getEarliestDateString())

        val daily = dailyDataRepository.buildDailyDataRange(start, end)
        val fingerprint = DeviceDataCsv.fingerprint(daily, habitIds)
        assertEquals("reloaded data differs from the export", summary.getString("fingerprint"), fingerprint)
        Log.i(
            TAG,
            "device export exportedAt=${summary.getString("exportedAt")} $start..$end days=${daily.size} " +
                "habits=${habitIds.size} loggedDays=${snapshot.days.count { it.hasLog }} " +
                "moodDays=${snapshot.days.count { it.mood != null }} " +
                "expenses=${snapshot.days.sumOf { it.expenseAmounts.size }} fingerprint=$fingerprint"
        )

        val predictionResults = evaluation.runPrediction(daily, habitIds, nameById)
        val silhouettes = evaluation.runClustering(daily, habitIds)
        val links = evaluation.runCorrelation(daily, habitIds, nameById)

        val rows = database.experimentRunDao().getAllChronological()
        assertEquals(11, rows.size)
        rows.forEach { row ->
            assertFalse("${row.strategyName} ${row.runLabel} used a fallback", row.fallbackUsed)
            assertTrue(row.runLabel?.startsWith("device-") == true)
        }
        ExperimentRunExport.export(context, rows, "device_runs", TAG)

        evaluation.logSummary("Device", predictionResults, silhouettes, links)
    }

    /**
     * The fixed-name pair if present, else the single timestamped pair; null when there is none.
     * Several timestamped exports, or a CSV without its summary, fail instead of picking one silently.
     */
    private fun exportPair(files: Set<String>): Pair<String, String>? {
        if (DeviceDataExporter.CSV_FILE in files || DeviceDataExporter.SUMMARY_FILE in files) {
            assertTrue(
                "need both ${DeviceDataExporter.CSV_FILE} and ${DeviceDataExporter.SUMMARY_FILE}",
                DeviceDataExporter.CSV_FILE in files && DeviceDataExporter.SUMMARY_FILE in files
            )
            return DeviceDataExporter.CSV_FILE to DeviceDataExporter.SUMMARY_FILE
        }
        val stamps = files.mapNotNull { STAMPED_CSV.matchEntire(it)?.groupValues?.get(1) }
        if (stamps.isEmpty()) return null
        assertEquals("keep exactly one timestamped export in $ASSET_DIR/, found $stamps", 1, stamps.size)
        val stamp = stamps.single()
        val summaryName = "device_data_summary_$stamp.json"
        assertTrue("missing $summaryName next to device_data_$stamp.csv", summaryName in files)
        return "device_data_$stamp.csv" to summaryName
    }

    private companion object {
        private val STAMPED_CSV = Regex("device_data_(\\d{8}_\\d{6})\\.csv")
        private const val TAG = "HabitSenseDevice"
        private const val ASSET_DIR = "device"
        /** 7 history days for the first prediction, and halves of at least a week. */
        private const val MIN_DAYS = 14
    }
}
