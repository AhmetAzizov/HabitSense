package com.azizov.habitsense

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.support.ExperimentRunExport
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.platform.AndroidMemorySampler
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.data.synthetic.SyntheticDataConfig
import com.azizov.habitsense.data.synthetic.SyntheticDataGenerator
import com.azizov.habitsense.data.synthetic.PredictionAblationScenarios
import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.experiment.ExperimentContext
import com.azizov.habitsense.domain.ai.experiment.PerformanceProbe
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.ai.baseline.MovingAverageHabitPredictor
import com.azizov.habitsense.domain.ai.complex.TfliteHabitPredictor
import com.azizov.habitsense.domain.ai.evaluation.HabitPredictionEvaluator
import com.azizov.habitsense.domain.ai.evaluation.HistoricalRateHabitPredictor
import com.azizov.habitsense.domain.ai.evaluation.MetricSummaries
import com.azizov.habitsense.domain.ai.evaluation.PredictorEvaluation
import com.azizov.habitsense.domain.ai.evaluation.toQualityMetrics
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PredictionEvaluationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var syntheticDataGenerator: SyntheticDataGenerator
    private lateinit var strategyExecutor: StrategyExecutor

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
    fun multiSeedPredictionTable_logsReferenceAndGatesTflite() = runBlocking {
        val seeds = 101L..110L
        val evaluationStart = "2026-01-08"
        val startDate = "2026-01-01"
        val endDate = "2026-12-31"

        val historicalPredictor = HistoricalRateHabitPredictor()
        val movingAverage = MovingAverageHabitPredictor()
        val tflite = TfliteHabitPredictor(context)
        assertTrue("TFLite model should load: ${tflite.loadFailureReason}", tflite.isModelLoaded)
        Log.i(
            TAG,
            "tflite strategyVersion=${tflite.strategyVersion} threshold=${tflite.decisionThreshold}"
        )

        val evaluator = HabitPredictionEvaluator()
        // scenario name -> seed -> results, in PredictionAblationScenarios.all order
        val resultsByScenario = linkedMapOf<String, Map<Long, List<PredictorEvaluation>>>()

        try {
            PredictionAblationScenarios.all.forEach { scenario ->
                val perSeedResults = linkedMapOf<Long, List<PredictorEvaluation>>()
                seeds.forEach { seed ->
                    val config = scenario.configure(
                        SyntheticDataConfig(
                            seed = seed,
                            startDate = startDate,
                            endDate = endDate,
                            clearExistingData = true
                        )
                    )
                    syntheticDataGenerator.generate(config)
                    val habitIds = dailyDataRepository.getHabitIds()
                    val dailyRange = dailyDataRepository.buildDailyDataRange(startDate, endDate)
                    val results = evaluator.evaluate(
                        predictors = listOf(historicalPredictor, movingAverage, tflite),
                        dailyDataAscending = dailyRange,
                        habitIds = habitIds,
                        evaluationStartDate = evaluationStart
                    )
                    perSeedResults[seed] = results
                    logPerSeedRow(scenario.name, seed, results)
                    assertStructural(results)

                    val history = dailyRange.dropLast(1)
                    val targetDate = dailyRange.last().dateString
                    predictorSpecs(
                        historicalPredictor,
                        movingAverage,
                        tflite
                    ).forEach { spec ->
                        // Latency does not depend on the data scenario, so it is measured on `full` only.
                        if (scenario == PredictionAblationScenarios.FULL) {
                            repeat(5) {
                                spec.predictor.predict(history, targetDate, habitIds)
                            }
                            repeat(20) {
                                strategyExecutor.executeAndLog(
                                    ExperimentContext(
                                        task = StrategyTask.HABIT_PREDICTION,
                                        strategyName = spec.predictor.strategyName,
                                        strategyVersion = spec.predictor.strategyVersion,
                                        mode = spec.mode,
                                        featureSchemaVersion = spec.featureSchemaVersion,
                                        inputStartDate = startDate,
                                        inputEndDate = history.last().dateString,
                                        inputDayCount = history.size,
                                        habitCount = habitIds.size,
                                        runLabel = "latency-seed-$seed"
                                    )
                                ) {
                                    spec.predictor.predict(history, targetDate, habitIds)
                                }
                            }
                        }
                        strategyExecutor.executeAndLog(
                            ExperimentContext(
                                task = StrategyTask.HABIT_PREDICTION,
                                strategyName = spec.predictor.strategyName,
                                strategyVersion = spec.predictor.strategyVersion,
                                mode = spec.mode,
                                featureSchemaVersion = spec.featureSchemaVersion,
                                inputStartDate = startDate,
                                inputEndDate = endDate,
                                inputDayCount = dailyRange.size,
                                habitCount = habitIds.size,
                                parameters = mapOf(
                                    "scenario" to scenario.name,
                                    "profile" to config.profile.name,
                                    "habitCompletionProbability" to config.habitCompletionProbability
                                ),
                                runLabel = "eval-${scenario.name}-seed-$seed"
                            ),
                            qualityOf = { it.metrics.toQualityMetrics() }
                        ) {
                            evaluator.evaluate(
                                predictors = listOf(spec.predictor),
                                dailyDataAscending = dailyRange,
                                habitIds = habitIds,
                                evaluationStartDate = evaluationStart
                            ).single()
                        }
                    }
                }
                resultsByScenario[scenario.name] = perSeedResults
                logSummaryTable(scenario.name, perSeedResults)
            }

            logAblationTable(resultsByScenario)
            assertExperimentRunsLogged()
            ExperimentRunExport.export(
                context,
                database.experimentRunDao().getAllChronological(),
                "experiment_runs_scenarios",
                TAG
            )
            assertBaseRatesMatched(resultsByScenario)
            assertTfliteQualityGates(resultsByScenario.getValue(PredictionAblationScenarios.FULL.name))
        } finally {
            tflite.close()
        }
    }

    /**
     * The constants are calibrated on seeds 1-20; this checks they still hold on the evaluation seeds, so a
     * generator change cannot silently put the ablation table at different base rates. 0.02 allows for the
     * seed-to-seed spread of a 10-seed mean.
     */
    private fun assertBaseRatesMatched(resultsByScenario: Map<String, Map<Long, List<PredictorEvaluation>>>) {
        fun meanBaseRate(perSeedResults: Map<Long, List<PredictorEvaluation>>) =
            perSeedResults.values.map { it.first().metrics.baseRate }.average()
        val target = meanBaseRate(resultsByScenario.getValue(PredictionAblationScenarios.FULL.name))
        resultsByScenario.forEach { (scenario, perSeedResults) ->
            val baseRate = meanBaseRate(perSeedResults)
            assertTrue(
                "scenario $scenario base rate $baseRate is not matched to full ($target); " +
                    "run PredictionBaseRateCalibrationTest",
                kotlin.math.abs(baseRate - target) <= 0.02
            )
        }
    }

    private fun assertTfliteQualityGates(perSeedResults: Map<Long, List<PredictorEvaluation>>) {
        fun metricsOf(name: String) = perSeedResults.values.map { results ->
            results.first { it.strategyName == name }.metrics
        }
        val tfl = metricsOf("TfliteHabitPredictor")
        val ma = metricsOf("MovingAverage")

        val meanBalTfl = tfl.map { it.balancedAccuracy }.average().toFloat()
        val meanBalMa = ma.map { it.balancedAccuracy }.average().toFloat()
        assertTrue(
            "TFLite mean balanced accuracy must exceed 0.5 (got $meanBalTfl)",
            meanBalTfl > 0.5f
        )

        val meanCompleteTfl = tfl.map { it.predictedCompleteShare }.average().toFloat()
        assertTrue(
            "TFLite mean predicted-complete share must be below 1.0 (got $meanCompleteTfl)",
            meanCompleteTfl < 1.0f
        )

        val aucTfl = tfl.mapNotNull { it.auc }
        val aucMa = ma.mapNotNull { it.auc }
        val seedCount = tfl.size
        val aucBetter = aucTfl.size == seedCount && aucMa.size == seedCount &&
            aucTfl.average() > aucMa.average()
        val meanBrierTfl = tfl.map { it.brier }.average()
        val meanBrierMa = ma.map { it.brier }.average()
        val brierBetter = meanBrierTfl < meanBrierMa

        assertTrue(
            "TFLite must beat MovingAverage on mean AUC (tfl=${aucTfl.averageOrNull()} ma=${aucMa.averageOrNull()}) " +
                "or mean Brier (tfl=$meanBrierTfl ma=$meanBrierMa)",
            aucBetter || brierBetter
        )
    }

    private fun List<Float>.averageOrNull(): String =
        if (isEmpty()) "n/a" else String.format(Locale.US, "%.4f", average())

    private data class PredictorSpec(
        val predictor: HabitPredictor,
        val mode: StrategyMode?,
        val featureSchemaVersion: Int
    )

    private fun predictorSpecs(
        historical: HistoricalRateHabitPredictor,
        movingAverage: MovingAverageHabitPredictor,
        tflite: TfliteHabitPredictor
    ) = listOf(
        PredictorSpec(historical, null, 0),
        PredictorSpec(movingAverage, StrategyMode.BASELINE, 0),
        PredictorSpec(tflite, StrategyMode.COMPLEX, HabitPredictionFeatureSchema.VERSION)
    )

    private suspend fun assertExperimentRunsLogged() {
        val rows = database.experimentRunDao().getByTask(StrategyTask.HABIT_PREDICTION.name)
        // full: 10 seeds x 3 predictors x (20 latency + 1 eval); every other scenario: 10 x 3 x 1 eval.
        val scenarioCount = PredictionAblationScenarios.all.size
        assertEquals(630 + (scenarioCount - 1) * 30, rows.size)
        rows.forEach { row ->
            assertFalse(row.fallbackUsed)
            assertTrue(row.executionTimeNs > 0)
        }
        rows.filter { it.runLabel?.startsWith("eval-") == true }.forEach { row ->
            assertNotNull(row.qualityMetricsJson)
        }
        logLatencySummaries(rows)
    }

    private fun logLatencySummaries(rows: List<com.azizov.habitsense.data.local.entity.ExperimentRunEntity>) {
        val latencyRows = rows.filter { it.runLabel?.startsWith("latency-seed-") == true }
        listOf("HistoricalRate", "MovingAverage", "TfliteHabitPredictor").forEach { strategyName ->
            val strategyRows = latencyRows.filter { it.strategyName == strategyName }
            val times = strategyRows.map { it.executionTimeNs }
            val usedHeap = strategyRows.map { it.usedHeapDeltaKb }
            val nativeHeap = strategyRows.mapNotNull { it.nativeHeapDeltaKb }
            Log.i(
                TAG,
                "$strategyName latency | p50Ns=${medianLong(times)} p90Ns=${percentile90Long(times)} | " +
                    "medianUsedHeapKb=${medianLong(usedHeap)} medianNativeHeapKb=${medianLong(nativeHeap)}"
            )
        }
    }

    private fun medianLong(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    private fun percentile90Long(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val index = ((sorted.size - 1) * 0.9).toInt()
        return sorted[index]
    }

    private fun assertStructural(results: List<PredictorEvaluation>) {
        val sampleCounts = results.map { it.metrics.sampleCount }.distinct()
        assertEquals(1, sampleCounts.size)
        assertTrue(sampleCounts.single() >= 100)

        results.forEach { evaluation ->
            val metrics = evaluation.metrics
            assertTrue(metrics.sampleCount > 0)
            assertTrue(metrics.baseRate in 0f..1f)
            assertTrue(metrics.accuracy in 0f..1f)
            assertTrue(metrics.balancedAccuracy in 0f..1f)
            assertTrue(metrics.brier in 0f..1f)
            assertTrue(metrics.predictedCompleteShare in 0f..1f)
            metrics.auc?.let { auc -> assertTrue(auc in 0f..1f) }
            assertEquals(0, evaluation.fallbackDays)
        }
    }

    private fun logPerSeedRow(scenario: String, seed: Long, results: List<PredictorEvaluation>) {
        results.forEach { evaluation ->
            val metrics = evaluation.metrics
            val aucLabel = metrics.auc?.let { format(it) } ?: "n/a"
            Log.i(
                TAG,
                "scenario=$scenario seed=$seed ${evaluation.strategyName} n=${metrics.sampleCount} base=${format(metrics.baseRate)} " +
                    "acc=${format(metrics.accuracy)} balAcc=${format(metrics.balancedAccuracy)} auc=$aucLabel " +
                    "brier=${format(metrics.brier)} pComplete=${format(metrics.predictedCompleteShare)} " +
                    "fallbackDays=${evaluation.fallbackDays}"
            )
        }
    }

    private fun logSummaryTable(scenario: String, perSeedResults: Map<Long, List<PredictorEvaluation>>) {
        Log.i(TAG, "=== summary scenario=$scenario (seeds 101-110, eval from 2026-01-08) ===")
        STRATEGY_ORDER.forEach { strategyName ->
            val evaluations = perSeedResults.values.flatten().filter { it.strategyName == strategyName }
            val baseRates = evaluations.map { it.metrics.baseRate }
            val accuracies = evaluations.map { it.metrics.accuracy }
            val balanced = evaluations.map { it.metrics.balancedAccuracy }
            val aucs = evaluations.mapNotNull { it.metrics.auc }
            val briers = evaluations.map { it.metrics.brier }
            val completeShare = evaluations.map { it.metrics.predictedCompleteShare }

            val baseSummary = MetricSummaries.summarize(baseRates)
            val accSummary = MetricSummaries.summarize(accuracies)
            val balSummary = MetricSummaries.summarize(balanced)
            val brierSummary = MetricSummaries.summarize(briers)
            val completeSummary = MetricSummaries.summarize(completeShare)

            val aucSummary = if (aucs.isNotEmpty()) MetricSummaries.summarize(aucs) else null

            Log.i(
                TAG,
                "$strategyName | acc mean=${format(accSummary.mean)} sd=${format(accSummary.stdDev)} | " +
                    "balAcc mean=${format(balSummary.mean)} sd=${format(balSummary.stdDev)} | " +
                    (aucSummary?.let {
                        "auc mean=${format(it.mean)} sd=${format(it.stdDev)} | "
                    } ?: "") +
                    "brier mean=${format(brierSummary.mean)} sd=${format(brierSummary.stdDev)} | " +
                    "pComplete mean=${format(completeSummary.mean)} | baseRate mean=${format(baseSummary.mean)}"
            )
        }

        logSeedWins(perSeedResults, first = "TfliteHabitPredictor", second = "MovingAverage")
        logSeedWins(perSeedResults, first = "TfliteHabitPredictor", second = "HistoricalRate")
    }

    private fun logSeedWins(
        perSeedResults: Map<Long, List<PredictorEvaluation>>,
        first: String,
        second: String
    ) {
        fun metricsOf(name: String) = perSeedResults.values.map { results ->
            results.first { it.strategyName == name }.metrics
        }
        val a = metricsOf(first)
        val b = metricsOf(second)
        val seedCount = a.size
        val balancedWins = MetricSummaries.seedsWhereFirstBeatsSecond(
            a.map { it.balancedAccuracy },
            b.map { it.balancedAccuracy }
        )
        val aucA = a.mapNotNull { it.auc }
        val aucB = b.mapNotNull { it.auc }
        val aucWins = if (aucA.size == seedCount && aucB.size == seedCount) {
            "${MetricSummaries.seedsWhereFirstBeatsSecond(aucA, aucB)}/$seedCount"
        } else {
            "n/a"
        }
        // Brier is an error, so lower is better.
        val brierWins = MetricSummaries.seedsWhereFirstBeatsSecond(b.map { it.brier }, a.map { it.brier })
        Log.i(
            TAG,
            "$first better than $second in seeds: balAcc=$balancedWins/$seedCount auc=$aucWins " +
                "brier=$brierWins/$seedCount"
        )
    }

    /**
     * One line per scenario and predictor (means over seeds), then TFLite minus MovingAverage per scenario.
     * Ablated scenarios are base-rate matched to `full` (see PredictionAblationScenarios), so
     * threshold metrics stay comparable; AUC and Brier remain the primary metrics.
     */
    private fun logAblationTable(resultsByScenario: Map<String, Map<Long, List<PredictorEvaluation>>>) {
        Log.i(TAG, "=== ablation table (means over seeds 101-110) ===")
        resultsByScenario.forEach { (scenario, perSeedResults) ->
            STRATEGY_ORDER.forEach { strategyName ->
                val metrics = perSeedResults.values.map { results ->
                    results.first { it.strategyName == strategyName }.metrics
                }
                val aucs = metrics.mapNotNull { it.auc }
                Log.i(
                    TAG,
                    "ablation scenario=$scenario $strategyName | " +
                        "baseRate=${format(metrics.map { it.baseRate }.average().toFloat())} " +
                        "auc=${aucs.averageOrNull()} " +
                        "brier=${format(metrics.map { it.brier }.average().toFloat())} " +
                        "balAcc=${format(metrics.map { it.balancedAccuracy }.average().toFloat())} " +
                        "acc=${format(metrics.map { it.accuracy }.average().toFloat())} " +
                        "pComplete=${format(metrics.map { it.predictedCompleteShare }.average().toFloat())}"
                )
            }
            fun metricsOf(name: String) = perSeedResults.values.map { results ->
                results.first { it.strategyName == name }.metrics
            }
            val tfl = metricsOf("TfliteHabitPredictor")
            val ma = metricsOf("MovingAverage")
            val seedCount = tfl.size
            val aucTfl = tfl.mapNotNull { it.auc }
            val aucMa = ma.mapNotNull { it.auc }
            val deltaAuc = if (aucTfl.size == seedCount && aucMa.size == seedCount) {
                format((aucTfl.average() - aucMa.average()).toFloat())
            } else {
                "n/a"
            }
            val deltaBrier = format((tfl.map { it.brier }.average() - ma.map { it.brier }.average()).toFloat())
            val deltaBal = format(
                (tfl.map { it.balancedAccuracy }.average() - ma.map { it.balancedAccuracy }.average()).toFloat()
            )
            Log.i(TAG, "ablation scenario=$scenario TFLite-MovingAverage | dAuc=$deltaAuc dBrier=$deltaBrier dBalAcc=$deltaBal")
            logSeedWins(perSeedResults, first = "TfliteHabitPredictor", second = "MovingAverage")
        }
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.4f", value)

    private companion object {
        private const val TAG = "HabitSenseEval"
        private val STRATEGY_ORDER = listOf("HistoricalRate", "MovingAverage", "TfliteHabitPredictor")
    }
}
