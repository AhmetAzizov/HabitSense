package com.azizov.habitsense

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.local.entity.ExperimentRunEntity
import com.azizov.habitsense.data.platform.AndroidMemorySampler
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.data.synthetic.SyntheticDataConfig
import com.azizov.habitsense.data.synthetic.SyntheticDataGenerator
import com.azizov.habitsense.data.synthetic.SyntheticDataProfile
import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.ai.baseline.HeuristicDayClusterer
import com.azizov.habitsense.domain.ai.baseline.SpearmanCorrelationAnalyzer
import com.azizov.habitsense.domain.ai.complex.AprioriCorrelationAnalyzer
import com.azizov.habitsense.domain.ai.complex.KMeansDayClusterer
import com.azizov.habitsense.domain.ai.evaluation.ClusteringQuality
import com.azizov.habitsense.domain.ai.evaluation.ClusteringQualityResult
import com.azizov.habitsense.domain.ai.evaluation.EffectDetectionResult
import com.azizov.habitsense.domain.ai.evaluation.MetricSummaries
import com.azizov.habitsense.domain.ai.evaluation.PlantedEffect
import com.azizov.habitsense.domain.ai.evaluation.PlantedEffectEvaluator
import com.azizov.habitsense.domain.ai.evaluation.toQualityMetrics
import com.azizov.habitsense.domain.ai.experiment.ExperimentContext
import com.azizov.habitsense.domain.ai.experiment.PerformanceProbe
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.support.ExperimentRunExport
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClusteringCorrelationEvaluationInstrumentedTest {
    private lateinit var context: Context
    private lateinit var database: HabitSenseDatabase
    private lateinit var dailyDataRepository: DailyDataRepository
    private lateinit var syntheticDataGenerator: SyntheticDataGenerator
    private lateinit var strategyExecutor: StrategyExecutor

    private data class Scenario(
        val name: String,
        val configure: (SyntheticDataConfig) -> SyntheticDataConfig
    )

    private data class CorrAccum(
        val scenario: String,
        val method: String,
        val scores: MutableList<Map<PlantedEffect, EffectDetectionResult>> = mutableListOf()
    )

    private data class ClusterAccum(
        val method: String,
        val qualities: MutableList<ClusteringQualityResult> = mutableListOf(),
        val kMeansMeta: MutableList<Pair<Int?, Boolean?>> = mutableListOf()
    )

    private class LatencySpec(
        val task: StrategyTask,
        val strategyName: String,
        val strategyVersion: String,
        val mode: StrategyMode,
        val featureSchemaVersion: Int,
        val run: () -> Any
    )

    private val scenarios = listOf(
        Scenario("full") { it },
        Scenario("no-mood-completion") { it.copy(moodLinkedCompletionStrength = 0f) },
        Scenario("no-low-mood-spend") { it.copy(expenseLowMoodBoost = 0f) }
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
    fun clusteringAndCorrelationTables_logPlantedEffectRecovery() = runBlocking {
        val seeds = 101L..110L
        val startDate = "2026-01-01"
        val endDate = "2026-12-31"

        val spearman = SpearmanCorrelationAnalyzer()
        val apriori = AprioriCorrelationAnalyzer()
        val heuristic = HeuristicDayClusterer()
        val kMeans = KMeansDayClusterer()

        val corrAccums = mutableListOf<CorrAccum>()
        val clusterAccums = mutableListOf<ClusterAccum>()

        seeds.forEach { seed ->
            scenarios.forEach { scenario ->
                val config = scenario.configure(
                    SyntheticDataConfig(
                        seed = seed,
                        startDate = startDate,
                        endDate = endDate,
                        profile = SyntheticDataProfile.ENRICHED,
                        clearExistingData = true
                    )
                )
                syntheticDataGenerator.generate(config)
                val habitIds = dailyDataRepository.getHabitIds()
                val dailyRange = dailyDataRepository.buildDailyDataRange(startDate, endDate)
                val paramBlock = mapOf(
                    "scenario" to scenario.name,
                    "moodLinkedCompletionStrength" to config.moodLinkedCompletionStrength,
                    "expenseLowMoodBoost" to config.expenseLowMoodBoost
                )

                listOf(
                    Triple(spearman, StrategyMode.BASELINE, PlantedEffectEvaluator::scoreSpearman),
                    Triple(apriori, StrategyMode.COMPLEX, PlantedEffectEvaluator::scoreApriori)
                ).forEach { (analyzer, mode, score) ->
                    val label = analyzer.strategyName
                    val exec = strategyExecutor.executeAndLog(
                        ExperimentContext(
                            task = StrategyTask.CORRELATION,
                            strategyName = analyzer.strategyName,
                            strategyVersion = analyzer.strategyVersion,
                            mode = mode,
                            featureSchemaVersion = 0,
                            inputStartDate = startDate,
                            inputEndDate = dailyRange.last().dateString,
                            inputDayCount = dailyRange.size,
                            habitCount = habitIds.size,
                            parameters = paramBlock,
                            runLabel = "corr-${scenario.name}-seed-$seed"
                        ),
                        qualityOf = { score(it, habitIds).toQualityMetrics() }
                    ) {
                        analyzer.analyze(dailyRange, habitIds)
                    }
                    val qualityScores = score(exec.result, habitIds)

                    var accum = corrAccums.find { it.scenario == scenario.name && it.method == label }
                    if (accum == null) {
                        accum = CorrAccum(scenario.name, label)
                        corrAccums += accum
                    }
                    accum.scores += qualityScores
                    logCorrSeedRow(seed, scenario.name, label, qualityScores)
                }

                if (scenario.name == "full") {
                    listOf(
                        Triple(heuristic, StrategyMode.BASELINE, 0),
                        Triple(kMeans, StrategyMode.COMPLEX, ClusteringFeatureSchema.VERSION)
                    ).forEach { (clusterer, mode, schemaVersion) ->
                        val exec = strategyExecutor.executeAndLog(
                            ExperimentContext(
                                task = StrategyTask.DAY_CLUSTERING,
                                strategyName = clusterer.strategyName,
                                strategyVersion = clusterer.strategyVersion,
                                mode = mode,
                                featureSchemaVersion = schemaVersion,
                                inputStartDate = startDate,
                                inputEndDate = dailyRange.last().dateString,
                                inputDayCount = dailyRange.size,
                                habitCount = habitIds.size,
                                parameters = mapOf("scenario" to scenario.name),
                                runLabel = "cluster-seed-$seed"
                            ),
                            qualityOf = { insight: DayClusterInsight ->
                                ClusteringQuality.evaluate(insight, dailyRange).toQualityMetrics()
                            }
                        ) {
                            clusterer.cluster(dailyRange, habitIds)
                        }
                        val quality = ClusteringQuality.evaluate(exec.result, dailyRange)
                        var accum = clusterAccums.find { it.method == clusterer.strategyName }
                        if (accum == null) {
                            accum = ClusterAccum(clusterer.strategyName)
                            clusterAccums += accum
                        }
                        accum.qualities += quality
                        if (clusterer.strategyName == "KMeans") {
                            accum.kMeansMeta += exec.result.iterations to exec.result.converged
                        }
                        logClusterSeedRow(seed, clusterer.strategyName, quality, exec.result)
                    }

                    // Repeated warm timing, same pattern as PredictionEvaluationInstrumentedTest:
                    // 5 untimed calls, then 20 timed calls per method. Latency does not depend on the scenario.
                    listOf(
                        LatencySpec(StrategyTask.CORRELATION, spearman.strategyName, spearman.strategyVersion, StrategyMode.BASELINE, 0) {
                            spearman.analyze(dailyRange, habitIds)
                        },
                        LatencySpec(StrategyTask.CORRELATION, apriori.strategyName, apriori.strategyVersion, StrategyMode.COMPLEX, 0) {
                            apriori.analyze(dailyRange, habitIds)
                        },
                        LatencySpec(StrategyTask.DAY_CLUSTERING, heuristic.strategyName, heuristic.strategyVersion, StrategyMode.BASELINE, 0) {
                            heuristic.cluster(dailyRange, habitIds)
                        },
                        LatencySpec(
                            StrategyTask.DAY_CLUSTERING,
                            kMeans.strategyName,
                            kMeans.strategyVersion,
                            StrategyMode.COMPLEX,
                            ClusteringFeatureSchema.VERSION
                        ) {
                            kMeans.cluster(dailyRange, habitIds)
                        }
                    ).forEach { spec ->
                        repeat(LATENCY_WARMUP_RUNS) { spec.run() }
                        repeat(LATENCY_TIMED_RUNS) {
                            strategyExecutor.executeAndLog(
                                ExperimentContext(
                                    task = spec.task,
                                    strategyName = spec.strategyName,
                                    strategyVersion = spec.strategyVersion,
                                    mode = spec.mode,
                                    featureSchemaVersion = spec.featureSchemaVersion,
                                    inputStartDate = startDate,
                                    inputEndDate = dailyRange.last().dateString,
                                    inputDayCount = dailyRange.size,
                                    habitCount = habitIds.size,
                                    runLabel = "latency-seed-$seed"
                                )
                            ) {
                                spec.run()
                            }
                        }
                    }
                }
            }
        }

        logCorrelationSummaries(corrAccums)
        logClusteringSummaries(clusterAccums)
        assertStructuralRuns()
        ExperimentRunExport.export(
            context,
            database.experimentRunDao().getAllChronological(),
            "cluster_correlation_runs",
            TAG
        )
    }

    private fun logCorrSeedRow(
        seed: Long,
        scenario: String,
        method: String,
        scores: Map<PlantedEffect, EffectDetectionResult>
    ) {
        val mood = scores.getValue(PlantedEffect.MOOD_COMPLETION)
        val spend = scores.getValue(PlantedEffect.LOW_MOOD_SPEND)
        Log.i(
            TAG,
            "seed=$seed scenario=$scenario method=$method " +
                "MOOD_COMPLETION=${mood.detectedCount}/${mood.plantedCount} " +
                "LOW_MOOD_SPEND=${if (spend.detectedCount > 0) 1 else 0}/1"
        )
    }

    private fun logClusterSeedRow(
        seed: Long,
        method: String,
        quality: ClusteringQualityResult,
        insight: DayClusterInsight
    ) {
        val sil = quality.silhouette?.let { format(it.toFloat()) } ?: "n/a"
        val shares = quality.labelShares.entries.joinToString(",") { "${it.key}=${format(it.value.toFloat())}" }
        val iterations = insight.iterations?.let { " iterations=$it" } ?: ""
        Log.i(
            TAG,
            "seed=$seed method=$method silhouette=$sil largestShare=${format(quality.largestLabelShare.toFloat())} " +
                "shares=[$shares]$iterations"
        )
    }

    private fun logCorrelationSummaries(accums: List<CorrAccum>) {
        Log.i(TAG, "=== correlation summary (seeds 101-110) ===")
        accums.forEach { accum ->
            val moodDetected = accum.scores.sumOf { it.getValue(PlantedEffect.MOOD_COMPLETION).detectedCount }
            val moodPlanted = accum.scores.sumOf { it.getValue(PlantedEffect.MOOD_COMPLETION).plantedCount }
            val spendSeeds = accum.scores.count {
                it.getValue(PlantedEffect.LOW_MOOD_SPEND).detectedCount > 0
            }
            Log.i(
                TAG,
                "${accum.scenario} ${accum.method} | MOOD_COMPLETION=$moodDetected/$moodPlanted " +
                    "LOW_MOOD_SPEND seeds=$spendSeeds/10"
            )
        }
    }

    private fun logClusteringSummaries(accums: List<ClusterAccum>) {
        Log.i(TAG, "=== clustering summary (full scenario, seeds 101-110) ===")
        accums.forEach { accum ->
            val silhouettes = accum.qualities.mapNotNull { it.silhouette?.toFloat() }
            val silSummary = if (silhouettes.isNotEmpty()) MetricSummaries.summarize(silhouettes) else null
            val largestShares = accum.qualities.map { it.largestLabelShare.toFloat() }
            val largestSummary = MetricSummaries.summarize(largestShares)

            val labelMeans = accum.qualities
                .flatMap { it.labelShares.entries }
                .groupBy({ it.key }, { it.value.toFloat() })
                .mapValues { (_, values) -> values.average().toFloat() }
            val labelPart = labelMeans.entries.joinToString(" ") { (k, v) -> "$k mean=${format(v)}" }

            val kMeansPart = if (accum.method == "KMeans") {
                val iterations = accum.kMeansMeta.mapNotNull { it.first?.toFloat() }
                val iterMean = if (iterations.isNotEmpty()) iterations.average() else 0.0
                val convergedCount = accum.kMeansMeta.count { it.second == true }
                " | iterMean=${format(iterMean.toFloat())} converged=$convergedCount/10"
            } else {
                ""
            }

            Log.i(
                TAG,
                "${accum.method} | silhouette mean=${silSummary?.let { format(it.mean) } ?: "n/a"} " +
                    "sd=${silSummary?.let { format(it.stdDev) } ?: "n/a"} | " +
                    "largestShare mean=${format(largestSummary.mean)} | $labelPart$kMeansPart"
            )
        }
    }

    private suspend fun assertStructuralRuns() {
        fun isLatency(row: ExperimentRunEntity) = row.runLabel?.startsWith("latency-") == true
        val allCorrRows = database.experimentRunDao().getByTask(StrategyTask.CORRELATION.name)
        val allClusterRows = database.experimentRunDao().getByTask(StrategyTask.DAY_CLUSTERING.name)
        val corrRows = allCorrRows.filterNot(::isLatency)
        val clusterRows = allClusterRows.filterNot(::isLatency)
        assertEquals(60, corrRows.size)
        assertEquals(20, clusterRows.size)

        // 10 seeds x 2 methods x LATENCY_TIMED_RUNS per task
        val latencyRows = (allCorrRows + allClusterRows).filter(::isLatency)
        assertEquals(2 * 2 * 10 * LATENCY_TIMED_RUNS, latencyRows.size)
        latencyRows.forEach { row ->
            assertFalse(row.fallbackUsed)
            assertTrue(row.executionTimeNs > 0)
        }
        logLatencySummaries(latencyRows)

        (corrRows + clusterRows).forEach { row ->
            assertFalse(row.fallbackUsed)
            assertTrue(row.executionTimeNs > 0)
            assertNotNull(row.qualityMetricsJson)
            val quality = JSONObject(row.qualityMetricsJson!!)
            if (quality.has("silhouette")) {
                val sil = quality.getDouble("silhouette")
                assertTrue(sil in -1.0..1.0)
            }
        }

        clusterRows.filter { it.strategyName == "KMeans" }.forEach { row ->
            val summary = JSONObject(row.outputSummaryJson)
            val details = summary.getJSONObject("details")
            assertTrue(details.getBoolean("converged"))
        }
    }

    private fun logLatencySummaries(rows: List<ExperimentRunEntity>) {
        rows.groupBy { it.strategyName }.forEach { (strategyName, strategyRows) ->
            val times = strategyRows.map { it.executionTimeNs }.sorted()
            val heap = strategyRows.map { it.usedHeapDeltaKb }.sorted()
            Log.i(
                TAG,
                "$strategyName latency | n=${times.size} p50Ns=${times[times.size / 2]} " +
                    "p90Ns=${times[((times.size - 1) * 0.9).toInt()]} medianUsedHeapKb=${heap[heap.size / 2]}"
            )
        }
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.4f", value)

    private companion object {
        private const val TAG = "HabitSenseEval4"
        private const val LATENCY_WARMUP_RUNS = 5
        private const val LATENCY_TIMED_RUNS = 20
    }
}
