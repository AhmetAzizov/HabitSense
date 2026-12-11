package com.azizov.habitsense

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.platform.AndroidMemorySampler
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.baseline.HeuristicDayClusterer
import com.azizov.habitsense.domain.ai.baseline.MovingAverageHabitPredictor
import com.azizov.habitsense.domain.ai.baseline.SpearmanCorrelationAnalyzer
import com.azizov.habitsense.domain.ai.complex.AprioriCorrelationAnalyzer
import com.azizov.habitsense.domain.ai.complex.KMeansDayClusterer
import com.azizov.habitsense.domain.ai.complex.TfliteHabitPredictor
import com.azizov.habitsense.domain.ai.evaluation.ClusteringQuality
import com.azizov.habitsense.domain.ai.evaluation.HabitPredictionEvaluator
import com.azizov.habitsense.domain.ai.evaluation.HistoricalRateHabitPredictor
import com.azizov.habitsense.domain.ai.evaluation.PredictionMetrics
import com.azizov.habitsense.domain.ai.evaluation.PredictorEvaluation
import com.azizov.habitsense.domain.ai.evaluation.PredictorSamples
import com.azizov.habitsense.domain.ai.evaluation.toQualityMetrics
import com.azizov.habitsense.domain.ai.experiment.ExperimentContext
import com.azizov.habitsense.domain.ai.experiment.PerformanceProbe
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import com.azizov.habitsense.domain.util.DateStringUtils
import com.azizov.habitsense.support.ExperimentRunExport
import java.util.Locale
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
 * (local-only, never committed) and daylio_links.
 */
@RunWith(AndroidJUnit4::class)
class DaylioEvaluationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var strategyExecutor: StrategyExecutor

    private data class DaylioDataset(
        val habitNames: List<String>,
        val dates: List<String>,
        val moods: List<Int>,
        /** habit name -> one cell per date: null before creation, else completed. */
        val cells: Map<String, List<Boolean?>>
    )

    private data class PredictorSpec(
        val predictor: HabitPredictor,
        val mode: StrategyMode?,
        val featureSchemaVersion: Int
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
        strategyExecutor = StrategyExecutor(
            database.experimentRunDao(),
            PerformanceProbe(AndroidMemorySampler)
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

        val predictionResults = runPrediction(daily, habitIds, nameById, start, end)
        val silhouettes = runClustering(daily, habitIds, start, end)
        val links = runCorrelation(daily, habitIds, nameById)

        val rows = database.experimentRunDao().getAllChronological()
        assertEquals(11, rows.size)
        rows.forEach { row ->
            assertFalse("${row.strategyName} ${row.runLabel} used a fallback", row.fallbackUsed)
            assertTrue(row.runLabel?.startsWith("daylio-") == true)
        }
        ExperimentRunExport.export(context, rows, "daylio_runs", TAG)

        logSummary(predictionResults, silhouettes, links)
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

    // ---------- prediction ----------

    private suspend fun runPrediction(
        daily: List<DailyData>,
        habitIds: List<Long>,
        nameById: Map<Long, String>,
        start: String,
        end: String
    ): List<PredictorEvaluation> {
        val tflite = TfliteHabitPredictor(context)
        assertTrue("TFLite model should load: ${tflite.loadFailureReason}", tflite.isModelLoaded)
        val specs = listOf(
            PredictorSpec(HistoricalRateHabitPredictor(), null, 0),
            PredictorSpec(MovingAverageHabitPredictor(), StrategyMode.BASELINE, 0),
            PredictorSpec(tflite, StrategyMode.COMPLEX, HabitPredictionFeatureSchema.VERSION)
        )
        val evaluator = HabitPredictionEvaluator()
        val evaluationStart = DateStringUtils.plusDays(start, HabitPredictionFeatureSchema.MIN_HISTORY_DAYS.toLong())
        val habitsParameter = habitIds.joinToString("|") { nameById.getValue(it) }

        val collected = mutableListOf<PredictorSamples>()
        val evaluations = mutableListOf<PredictorEvaluation>()
        try {
            specs.forEach { spec ->
                var samples: PredictorSamples? = null
                val exec = strategyExecutor.executeAndLog(
                    ExperimentContext(
                        task = StrategyTask.HABIT_PREDICTION,
                        strategyName = spec.predictor.strategyName,
                        strategyVersion = spec.predictor.strategyVersion,
                        mode = spec.mode,
                        featureSchemaVersion = spec.featureSchemaVersion,
                        inputStartDate = start,
                        inputEndDate = end,
                        inputDayCount = daily.size,
                        habitCount = habitIds.size,
                        parameters = mapOf(
                            "dataset" to "daylio",
                            "habits" to habitsParameter,
                            "evaluationStartDate" to evaluationStart
                        ),
                        runLabel = "daylio-eval"
                    ),
                    qualityOf = { _: PredictorEvaluation ->
                        daylioPredictionQuality(requireNotNull(samples), nameById)
                    }
                ) {
                    // The block returns a PredictorEvaluation so the run summary records fallbacks as the
                    // synthetic eval rows do; the per-sample list is kept for per-habit metrics and export.
                    val result = evaluator.collectSamples(
                        listOf(spec.predictor),
                        daily,
                        habitIds,
                        evaluationStart
                    ).single()
                    samples = result
                    PredictorEvaluation(
                        strategyName = result.strategyName,
                        strategyVersion = result.strategyVersion,
                        metrics = PredictionMetrics.compute(result.samples),
                        fallbackDays = result.fallbackDays
                    )
                }
                collected += requireNotNull(samples)
                evaluations += exec.result
            }
        } finally {
            tflite.close()
        }

        assertEquals(1, evaluations.map { it.metrics.sampleCount }.distinct().size)
        evaluations.forEach { evaluation ->
            val metrics = evaluation.metrics
            assertTrue(metrics.sampleCount > 0)
            assertEquals("${evaluation.strategyName} fallback days", 0, evaluation.fallbackDays)
            listOf(metrics.baseRate, metrics.accuracy, metrics.balancedAccuracy, metrics.brier, metrics.predictedCompleteShare)
                .forEach { assertTrue(it in 0f..1f) }
            metrics.auc?.let { assertTrue(it in 0f..1f) }
        }

        ExperimentRunExport.exportCsvText(context, samplesCsv(collected, nameById), "daylio_prediction_samples", TAG)
        return evaluations
    }

    private fun daylioPredictionQuality(
        collected: PredictorSamples,
        nameById: Map<Long, String>
    ): Map<String, Double> = buildMap {
        putAll(PredictionMetrics.compute(collected.samples).toQualityMetrics())
        val perHabitAucs = mutableListOf<Double>()
        collected.samples.groupBy { it.habitId }.forEach { (habitId, habitSamples) ->
            val name = nameById.getValue(habitId)
            val metrics = PredictionMetrics.compute(habitSamples)
            metrics.auc?.let {
                put("$name.auc", it.toDouble())
                perHabitAucs += it.toDouble()
            }
            put("$name.brier", metrics.brier.toDouble())
            put("$name.balancedAccuracy", metrics.balancedAccuracy.toDouble())
            put("$name.baseRate", metrics.baseRate.toDouble())
            put("$name.sampleCount", metrics.sampleCount.toDouble())
        }
        if (perHabitAucs.isNotEmpty()) put("macroAuc", perHabitAucs.average())
    }

    private fun samplesCsv(collected: List<PredictorSamples>, nameById: Map<Long, String>): String =
        buildString {
            append("strategyName,targetDate,habitId,habitName,label,probability,predicted\n")
            collected.forEach { predictorSamples ->
                predictorSamples.samples.forEach { dated ->
                    append(predictorSamples.strategyName).append(',')
                    append(dated.targetDate).append(',')
                    append(dated.habitId).append(',')
                    append(nameById.getValue(dated.habitId)).append(',')
                    append(if (dated.label) 1 else 0).append(',')
                    append(dated.probability.toString()).append(',')
                    append(if (dated.predicted) 1 else 0).append('\n')
                }
            }
        }

    // ---------- clustering ----------

    private suspend fun runClustering(
        daily: List<DailyData>,
        habitIds: List<Long>,
        start: String,
        end: String
    ): Map<String, Double> {
        val silhouettes = linkedMapOf<String, Double>()
        listOf(
            Triple(HeuristicDayClusterer(), StrategyMode.BASELINE, 0),
            Triple(KMeansDayClusterer(), StrategyMode.COMPLEX, ClusteringFeatureSchema.VERSION)
        ).forEach { (clusterer, mode, schemaVersion) ->
            val exec = strategyExecutor.executeAndLog(
                ExperimentContext(
                    task = StrategyTask.DAY_CLUSTERING,
                    strategyName = clusterer.strategyName,
                    strategyVersion = clusterer.strategyVersion,
                    mode = mode,
                    featureSchemaVersion = schemaVersion,
                    inputStartDate = start,
                    inputEndDate = end,
                    inputDayCount = daily.size,
                    habitCount = habitIds.size,
                    parameters = mapOf("dataset" to "daylio"),
                    runLabel = "daylio-cluster"
                ),
                qualityOf = { insight: DayClusterInsight ->
                    ClusteringQuality.evaluate(insight, daily).toQualityMetrics()
                }
            ) {
                clusterer.cluster(daily, habitIds)
            }
            val quality = ClusteringQuality.evaluate(exec.result, daily)
            val silhouette = requireNotNull(quality.silhouette) { "${clusterer.strategyName} silhouette is null" }
            assertFalse(silhouette.isNaN())
            assertTrue(silhouette in -1.0..1.0)
            silhouettes[clusterer.strategyName] = silhouette
            val shares = quality.labelShares.entries.joinToString(",") { "${it.key}=${format(it.value)}" }
            Log.i(
                TAG,
                "cluster ${clusterer.strategyName} silhouette=${format(silhouette)} " +
                    "largestShare=${format(quality.largestLabelShare)} shares=[$shares]" +
                    (exec.result.iterations?.let { " iterations=$it converged=${exec.result.converged}" } ?: "")
            )
        }
        return silhouettes
    }

    // ---------- correlation ----------

    private suspend fun runCorrelation(
        daily: List<DailyData>,
        habitIds: List<Long>,
        nameById: Map<Long, String>
    ): List<List<String>> {
        val halfSize = daily.size / 2
        val windows = linkedMapOf(
            "full" to daily,
            "half1" to daily.take(halfSize),
            "half2" to daily.drop(halfSize)
        )
        assertEquals(DateStringUtils.plusDays(daily.first().dateString, (halfSize - 1).toLong()), windows.getValue("half1").last().dateString)

        val spearman = SpearmanCorrelationAnalyzer()
        val apriori = AprioriCorrelationAnalyzer()
        val links = mutableListOf<List<String>>()
        windows.forEach { (window, days) ->
            listOf(spearman to StrategyMode.BASELINE, apriori to StrategyMode.COMPLEX).forEach { (analyzer, mode) ->
                val exec = strategyExecutor.executeAndLog(
                    ExperimentContext(
                        task = StrategyTask.CORRELATION,
                        strategyName = analyzer.strategyName,
                        strategyVersion = analyzer.strategyVersion,
                        mode = mode,
                        featureSchemaVersion = 0,
                        inputStartDate = days.first().dateString,
                        inputEndDate = days.last().dateString,
                        inputDayCount = days.size,
                        habitCount = habitIds.size,
                        parameters = mapOf("dataset" to "daylio", "window" to window),
                        runLabel = "daylio-corr-$window"
                    ),
                    qualityOf = { insight: CorrelationInsight ->
                        mapOf(
                            "pairCount" to insight.pairwiseCorrelations.size.toDouble(),
                            "ruleCount" to insight.associationRules.size.toDouble()
                        )
                    }
                ) {
                    analyzer.analyze(days, habitIds)
                }
                val insight = exec.result
                insight.pairwiseCorrelations
                    .filter { it.variableA.startsWith("expense_") || it.variableB.startsWith("expense_") }
                    .forEach { pair -> assertEquals("constant expense series must give rho 0", 0f, pair.coefficient) }
                insight.associationRules.forEach { rule ->
                    assertTrue(
                        "no expenses, so no spend rule: $rule",
                        (rule.antecedent + rule.consequent).none { it.startsWith("spend_") }
                    )
                }

                insight.pairwiseCorrelations
                    .filter { isMoodOrHabit(it.variableA) && isMoodOrHabit(it.variableB) }
                    .forEach { pair ->
                        links += listOf(
                            window, analyzer.strategyName,
                            displayName(pair.variableA, nameById), displayName(pair.variableB, nameById),
                            pair.coefficient.toString(), pair.pValue?.toString() ?: "", pair.sampleSize.toString(),
                            "", "", ""
                        )
                    }
                insight.associationRules.forEach { rule ->
                    links += listOf(
                        window, analyzer.strategyName,
                        rule.antecedent.joinToString("+") { displayName(it, nameById) },
                        rule.consequent.joinToString("+") { displayName(it, nameById) },
                        "", "", rule.sampleSize.toString(),
                        rule.support.toString(), rule.confidence.toString(), rule.lift.toString()
                    )
                }
            }
        }

        val csv = buildString {
            append("window,method,variableA,variableB,rho,pValue,sampleSize,support,confidence,lift\n")
            links.forEach { append(it.joinToString(",")).append('\n') }
        }
        ExperimentRunExport.exportCsvText(context, csv, "daylio_links", TAG)
        return links
    }

    private fun isMoodOrHabit(variable: String) = variable == "mood" || HABIT_VARIABLE.matches(variable)

    /** habit_3 -> meditation, habit_3_done -> meditation_done; other names unchanged. */
    private fun displayName(variable: String, nameById: Map<Long, String>): String {
        val match = HABIT_ITEM.matchEntire(variable) ?: return variable
        val name = nameById.getValue(match.groupValues[1].toLong())
        return name + match.groupValues[2]
    }

    // ---------- summary ----------

    private fun logSummary(
        predictions: List<PredictorEvaluation>,
        silhouettes: Map<String, Double>,
        links: List<List<String>>
    ) {
        Log.i(TAG, "=== Daylio summary ===")
        predictions.forEach { evaluation ->
            val m = evaluation.metrics
            Log.i(
                TAG,
                "${evaluation.strategyName} n=${m.sampleCount} base=${format(m.baseRate.toDouble())} " +
                    "auc=${m.auc?.let { format(it.toDouble()) } ?: "n/a"} brier=${format(m.brier.toDouble())} " +
                    "balAcc=${format(m.balancedAccuracy.toDouble())} pComplete=${format(m.predictedCompleteShare.toDouble())}"
            )
        }
        silhouettes.forEach { (name, sil) -> Log.i(TAG, "$name silhouette=${format(sil)}") }
        links.groupBy { it[0] to it[1] }.forEach { (key, rows) ->
            val significant = rows.count { row ->
                val p = row[5].toDoubleOrNull()
                if (p != null) p < 0.05 else row[9].isNotEmpty()
            }
            Log.i(TAG, "links window=${key.first} method=${key.second} total=${rows.size} significantOrRule=$significant (unadjusted)")
        }
    }

    private fun format(value: Double): String = String.format(Locale.US, "%.4f", value)

    private companion object {
        private const val TAG = "HabitSenseDaylio"
        private const val ASSET_DIR = "daylio"
        private const val ASSET_FILE = "daylio_clean.csv"
        private const val EXPECTED_DAYS = 537
        private val HABIT_VARIABLE = Regex("habit_\\d+")
        private val HABIT_ITEM = Regex("habit_(\\d+)(.*)")
    }
}
