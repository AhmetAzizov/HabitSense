package com.azizov.habitsense.support

import android.content.Context
import android.util.Log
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
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import com.azizov.habitsense.domain.util.DateStringUtils
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Evaluation steps shared by the real-data tests (Daylio, on-device export): walk-forward prediction,
 * clustering quality, and correlation on full / half1 / half2 windows. No quality gates (no ground truth),
 * structure checks only.
 *
 * Rows get `runLabel = <labelPrefix>-eval | -cluster | -corr-<window>` and `parameters.dataset = datasetName`.
 * Exports `<filePrefix>_prediction_samples` (local-only, never committed) and `<filePrefix>_links`.
 */
class RealDataEvaluation(
    private val context: Context,
    private val strategyExecutor: StrategyExecutor,
    private val datasetName: String,
    private val labelPrefix: String,
    private val filePrefix: String,
    private val tag: String
) {
    private data class PredictorSpec(
        val predictor: HabitPredictor,
        val mode: StrategyMode?,
        val featureSchemaVersion: Int
    )

    // ---------- prediction ----------

    suspend fun runPrediction(
        daily: List<DailyData>,
        habitIds: List<Long>,
        nameById: Map<Long, String>
    ): List<PredictorEvaluation> {
        val start = daily.first().dateString
        val end = daily.last().dateString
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
                            "dataset" to datasetName,
                            "habits" to habitsParameter,
                            "evaluationStartDate" to evaluationStart
                        ),
                        runLabel = "$labelPrefix-eval"
                    ),
                    qualityOf = { _: PredictorEvaluation ->
                        predictionQuality(requireNotNull(samples), nameById)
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

        ExperimentRunExport.exportCsvText(context, samplesCsv(collected, nameById), "${filePrefix}_prediction_samples", tag)
        return evaluations
    }

    private fun predictionQuality(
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

    suspend fun runClustering(daily: List<DailyData>, habitIds: List<Long>): Map<String, Double> {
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
                    inputStartDate = daily.first().dateString,
                    inputEndDate = daily.last().dateString,
                    inputDayCount = daily.size,
                    habitCount = habitIds.size,
                    parameters = mapOf("dataset" to datasetName),
                    runLabel = "$labelPrefix-cluster"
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
                tag,
                "cluster ${clusterer.strategyName} silhouette=${format(silhouette)} " +
                    "largestShare=${format(quality.largestLabelShare)} shares=[$shares]" +
                    (exec.result.iterations?.let { " iterations=$it converged=${exec.result.converged}" } ?: "")
            )
        }
        return silhouettes
    }

    // ---------- correlation ----------

    /**
     * Exported Spearman pairs: mood ~ habit and habit ~ habit always; pairs with `expense_total` /
     * `expense_count` only when the data has expenses (otherwise they are constant, ρ = 0).
     * `habit_completion_rate` is never exported.
     */
    suspend fun runCorrelation(
        daily: List<DailyData>,
        habitIds: List<Long>,
        nameById: Map<Long, String>
    ): List<List<String>> {
        val hasExpenses = daily.any { it.expenseCount > 0 }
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
                        parameters = mapOf("dataset" to datasetName, "window" to window),
                        runLabel = "$labelPrefix-corr-$window"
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
                if (!hasExpenses) {
                    insight.pairwiseCorrelations
                        .filter { it.variableA.startsWith("expense_") || it.variableB.startsWith("expense_") }
                        .forEach { pair -> assertEquals("constant expense series must give rho 0", 0f, pair.coefficient) }
                    insight.associationRules.forEach { rule ->
                        assertTrue(
                            "no expenses, so no spend rule: $rule",
                            (rule.antecedent + rule.consequent).none { it.startsWith("spend_") }
                        )
                    }
                }

                insight.pairwiseCorrelations
                    .filter { isExportedVariable(it.variableA, hasExpenses) && isExportedVariable(it.variableB, hasExpenses) }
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
        ExperimentRunExport.exportCsvText(context, csv, "${filePrefix}_links", tag)
        return links
    }

    private fun isExportedVariable(variable: String, hasExpenses: Boolean) =
        variable == "mood" || HABIT_VARIABLE.matches(variable) || (hasExpenses && variable in EXPENSE_VARIABLES)

    /** habit_3 -> meditation, habit_3_done -> meditation_done; other names unchanged. */
    private fun displayName(variable: String, nameById: Map<Long, String>): String {
        val match = HABIT_ITEM.matchEntire(variable) ?: return variable
        val name = nameById.getValue(match.groupValues[1].toLong())
        return name + match.groupValues[2]
    }

    // ---------- summary ----------

    fun logSummary(
        title: String,
        predictions: List<PredictorEvaluation>,
        silhouettes: Map<String, Double>,
        links: List<List<String>>
    ) {
        Log.i(tag, "=== $title summary ===")
        predictions.forEach { evaluation ->
            val m = evaluation.metrics
            Log.i(
                tag,
                "${evaluation.strategyName} n=${m.sampleCount} base=${format(m.baseRate.toDouble())} " +
                    "auc=${m.auc?.let { format(it.toDouble()) } ?: "n/a"} brier=${format(m.brier.toDouble())} " +
                    "balAcc=${format(m.balancedAccuracy.toDouble())} pComplete=${format(m.predictedCompleteShare.toDouble())}"
            )
        }
        silhouettes.forEach { (name, sil) -> Log.i(tag, "$name silhouette=${format(sil)}") }
        links.groupBy { it[0] to it[1] }.forEach { (key, rows) ->
            val significant = rows.count { row ->
                val p = row[5].toDoubleOrNull()
                if (p != null) p < 0.05 else row[9].isNotEmpty()
            }
            Log.i(tag, "links window=${key.first} method=${key.second} total=${rows.size} significantOrRule=$significant (unadjusted)")
        }
    }

    private fun format(value: Double): String = String.format(Locale.US, "%.4f", value)

    private companion object {
        private val HABIT_VARIABLE = Regex("habit_\\d+")
        private val HABIT_ITEM = Regex("habit_(\\d+)(.*)")
        private val EXPENSE_VARIABLES = setOf("expense_total", "expense_count")
    }
}
