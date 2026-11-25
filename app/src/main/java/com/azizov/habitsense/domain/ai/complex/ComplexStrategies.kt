package com.azizov.habitsense.domain.ai.complex

import android.content.Context
import com.azizov.habitsense.domain.ai.CorrelationAnalyzer
import com.azizov.habitsense.domain.ai.DayClusterer
import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.feature.ClusteringFeatureBuilder
import com.azizov.habitsense.domain.ai.feature.HabitPredictionFeatureBuilder
import com.azizov.habitsense.domain.ai.model.AssociationRule
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.DayClusterAssignment
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.ai.model.HabitPrediction
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import kotlin.math.sqrt

class TfliteHabitPredictor(
    context: Context,
    private val modelAssetPath: String = "habit_predictor.tflite",
    private val metadataAssetPath: String = "habit_predictor_metadata.json",
    private val windowDays: Int = HabitPredictionFeatureSchema.WINDOW_DAYS,
    private val featureBuilder: HabitPredictionFeatureBuilder = HabitPredictionFeatureBuilder(windowDays)
) : HabitPredictor, AutoCloseable {
    override val strategyName: String = "TfliteHabitPredictor"
    override val strategyVersion: String = "2.0"

    private data class LoadResult(
        val interpreter: Interpreter?,
        val metadata: HabitPredictorModelMetadata?,
        val failureReason: String?
    )

    init {
        require(windowDays == HabitPredictionFeatureSchema.WINDOW_DAYS) { "windowDays must match the model schema" }
    }

    private val loadResult: LoadResult = load(context)
    private val interpreter: Interpreter? = loadResult.interpreter
    val isModelLoaded: Boolean get() = interpreter != null
    /** Decision threshold from metadata; null when the model is not loaded. */
    val decisionThreshold: Float? = loadResult.metadata?.decisionThreshold?.takeIf { interpreter != null }
    /** Why the model is not used, for diagnostics; null when loaded. */
    val loadFailureReason: String? = loadResult.failureReason

    private fun load(context: Context): LoadResult {
        val metadata = runCatching {
            val jsonText = context.assets.open(metadataAssetPath).bufferedReader().use { it.readText() }
            val json = JSONObject(jsonText)
            HabitPredictorModelMetadata(
                featureSchemaVersion = json.getInt("featureSchemaVersion"),
                featureDimension = json.getInt("featureDimension"),
                minHistoryDays = json.getInt("minHistoryDays"),
                decisionThreshold = json.getDouble("decisionThreshold").toFloat()
            )
        }.getOrElse { error ->
            return LoadResult(null, null, "metadata unreadable: ${error.message}")
        }

        metadata.incompatibilityReason()?.let { reason ->
            return LoadResult(null, metadata, "metadata incompatible: $reason")
        }

        val interpreter = runCatching {
            Interpreter(FileUtil.loadMappedFile(context, modelAssetPath))
        }.getOrElse { error ->
            return LoadResult(null, metadata, "model unreadable: ${error.message}")
        }

        val shape = interpreter.getInputTensor(0).shape()
        val expectedShape = intArrayOf(1, HabitPredictionFeatureSchema.DIMENSION)
        if (!shape.contentEquals(expectedShape)) {
            interpreter.close()
            return LoadResult(
                null,
                metadata,
                "model input shape ${shape.contentToString()} != [1, ${HabitPredictionFeatureSchema.DIMENSION}]"
            )
        }

        return LoadResult(interpreter, metadata, null)
    }

    override fun predict(
        history: List<DailyData>,
        targetDateString: String,
        habitIds: List<Long>
    ): HabitPredictionInsight {
        val trailing = history.takeLast(windowDays)
        val model = interpreter
        if (history.size < HabitPredictionFeatureSchema.MIN_HISTORY_DAYS || model == null) {
            return fallbackMovingAverage(trailing, targetDateString, habitIds)
        }

        val threshold = requireNotNull(decisionThreshold)
        val fallbackHabitIds = mutableListOf<Long>()
        val predictions = habitIds.map { habitId ->
            val probability = runCatching {
                val input = arrayOf(featureBuilder.build(trailing, habitId, targetDateString))
                val output = Array(1) { FloatArray(1) }
                model.run(input, output)
                output[0][0].coerceIn(0f, 1f)
            }.getOrElse {
                fallbackHabitIds += habitId
                fallbackProbability(trailing, habitId)
            }
            HabitPrediction(
                habitId = habitId,
                probabilityComplete = probability,
                predictedComplete = probability >= threshold
            )
        }

        return HabitPredictionInsight(
            targetDateString = targetDateString,
            predictions = predictions,
            strategyName = strategyName,
            strategyVersion = strategyVersion,
            fallbackHabitIds = fallbackHabitIds
        )
    }

    private fun fallbackMovingAverage(
        trailing: List<DailyData>,
        targetDateString: String,
        habitIds: List<Long>
    ): HabitPredictionInsight {
        val predictions = habitIds.map { habitId ->
            val rate = fallbackProbability(trailing, habitId)
            HabitPrediction(
                habitId = habitId,
                probabilityComplete = rate,
                predictedComplete = rate >= 0.5f
            )
        }
        return HabitPredictionInsight(
            targetDateString = targetDateString,
            predictions = predictions,
            strategyName = "$strategyName(Fallback)",
            strategyVersion = strategyVersion,
            fallbackHabitIds = habitIds
        )
    }

    private fun fallbackProbability(trailing: List<DailyData>, habitId: Long): Float {
        val activeHistory = trailing.mapNotNull { it.completionFor(habitId) }
        if (activeHistory.isEmpty()) return 0.5f
        return activeHistory.count { it }.toFloat() / activeHistory.size
    }

    override fun close() {
        interpreter?.close()
    }
}

class KMeansDayClusterer(
    private val k: Int = 4,
    private val maxIterations: Int = 50,
    private val featureBuilder: ClusteringFeatureBuilder = ClusteringFeatureBuilder()
) : DayClusterer {
    override val strategyName: String = "KMeans"
    override val strategyVersion: String = "1.0"

    override fun cluster(
        dailyData: List<DailyData>,
        habitIds: List<Long>
    ): DayClusterInsight {
        if (dailyData.isEmpty()) {
            return DayClusterInsight(
                assignments = emptyList(),
                clusterCount = 0,
                strategyName = strategyName,
                strategyVersion = strategyVersion
            )
        }

        val vectors = dailyData.map { featureBuilder.build(it) }
        val centroids = initializeCentroids(vectors, k.coerceAtMost(vectors.size))
        var assignments = IntArray(vectors.size)

        repeat(maxIterations) {
            var changed = false
            vectors.forEachIndexed { index, vector ->
                val nearest = nearestCentroid(vector, centroids)
                if (assignments[index] != nearest) {
                    assignments[index] = nearest
                    changed = true
                }
            }
            if (!changed) return@repeat
            for (cluster in centroids.indices) {
                val members = vectors.filterIndexed { idx, _ -> assignments[idx] == cluster }
                if (members.isNotEmpty()) {
                    centroids[cluster] = averageVector(members)
                }
            }
        }

        val clusterAssignments = dailyData.mapIndexed { index, day ->
            val vector = vectors[index]
            val clusterId = assignments[index]
            DayClusterAssignment(
                dateString = day.dateString,
                clusterId = clusterId,
                label = "Cluster$clusterId",
                distanceToCentroid = euclideanDistance(vector, centroids[clusterId])
            )
        }

        return DayClusterInsight(
            assignments = clusterAssignments,
            clusterCount = centroids.size,
            strategyName = strategyName,
            strategyVersion = strategyVersion
        )
    }

    private fun initializeCentroids(vectors: List<FloatArray>, k: Int): Array<FloatArray> {
        return Array(k) { index ->
            vectors[index % vectors.size].copyOf()
        }
    }

    private fun nearestCentroid(vector: FloatArray, centroids: Array<FloatArray>): Int {
        var bestIndex = 0
        var bestDistance = Float.MAX_VALUE
        centroids.forEachIndexed { index, centroid ->
            val distance = euclideanDistance(vector, centroid)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = index
            }
        }
        return bestIndex
    }

    private fun averageVector(vectors: List<FloatArray>): FloatArray {
        val dim = vectors.first().size
        val avg = FloatArray(dim)
        vectors.forEach { vector ->
            vector.forEachIndexed { index, value -> avg[index] += value }
        }
        val count = vectors.size.toFloat()
        for (i in avg.indices) avg[i] /= count
        return avg
    }

    private fun euclideanDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val diff = a[i] - b[i]
            sum += diff * diff
        }
        return sqrt(sum)
    }
}

class AprioriCorrelationAnalyzer(
    private val minSupport: Float = 0.15f,
    private val minConfidence: Float = 0.6f
) : CorrelationAnalyzer {
    override val strategyName: String = "AprioriRuleMining"
    override val strategyVersion: String = "1.0"

    override fun analyze(
        dailyData: List<DailyData>,
        habitIds: List<Long>
    ): CorrelationInsight {
        if (dailyData.isEmpty()) {
            return CorrelationInsight(
                pairwiseCorrelations = emptyList(),
                associationRules = emptyList(),
                strategyName = strategyName,
                strategyVersion = strategyVersion
            )
        }

        val transactions = dailyData.map { day -> dayToItems(day, habitIds) }
        val itemCount = transactions.flatten().groupingBy { it }.eachCount()
        val total = transactions.size.toFloat()

        val frequentItems = itemCount.filter { (_, count) -> count / total >= minSupport }.keys
        val rules = mutableListOf<AssociationRule>()

        frequentItems.forEach { antecedent ->
            frequentItems.forEach { consequent ->
                if (antecedent == consequent) return@forEach
                val antecedentCount = transactions.count { antecedent in it }.toFloat()
                if (antecedentCount == 0f) return@forEach
                val bothCount = transactions.count { antecedent in it && consequent in it }.toFloat()
                val support = bothCount / total
                val confidence = bothCount / antecedentCount
                val consequentSupport = itemCount.getValue(consequent) / total
                val lift = if (consequentSupport == 0f) 0f else confidence / consequentSupport

                if (support >= minSupport && confidence >= minConfidence) {
                    rules += AssociationRule(
                        antecedent = listOf(antecedent),
                        consequent = listOf(consequent),
                        support = support,
                        confidence = confidence,
                        lift = lift
                    )
                }
            }
        }

        return CorrelationInsight(
            pairwiseCorrelations = emptyList(),
            associationRules = rules.sortedByDescending { it.lift },
            strategyName = strategyName,
            strategyVersion = strategyVersion
        )
    }

    private fun dayToItems(day: DailyData, habitIds: List<Long>): Set<String> {
        val items = mutableSetOf<String>()
        habitIds.forEach { habitId ->
            when (day.completionFor(habitId)) {
                true -> items += "habit_${habitId}_done"
                false -> items += "habit_${habitId}_miss"
                null -> Unit
            }
        }
        day.mood?.let { mood ->
            items += if (mood >= 4) "mood_high" else if (mood <= 2) "mood_low" else "mood_mid"
        }
        if (day.expenseTotal > 100) items += "spend_high" else items += "spend_low"
        return items
    }
}
