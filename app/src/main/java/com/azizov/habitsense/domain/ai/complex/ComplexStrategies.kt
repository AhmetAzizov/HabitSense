package com.azizov.habitsense.domain.ai.complex

import android.content.Context
import com.azizov.habitsense.domain.ai.CorrelationAnalyzer
import com.azizov.habitsense.domain.ai.DayClusterer
import com.azizov.habitsense.domain.ai.HabitPredictor
import com.azizov.habitsense.domain.ai.SpendThreshold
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
import kotlin.random.Random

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

    @Volatile private var closed = false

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

    /** Synchronized because the TFLite Interpreter is not thread-safe and is shared via StrategyFactory. */
    @Synchronized
    override fun predict(
        history: List<DailyData>,
        targetDateString: String,
        habitIds: List<Long>
    ): HabitPredictionInsight {
        check(!closed) { "TfliteHabitPredictor is closed" }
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

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        interpreter?.close()
    }
}

class KMeansDayClusterer(
    private val k: Int = 4,
    private val maxIterations: Int = 50,
    private val seed: Long = 42L,
    private val featureBuilder: ClusteringFeatureBuilder = ClusteringFeatureBuilder()
) : DayClusterer {
    init {
        require(k >= 1) { "k must be >= 1" }
        require(maxIterations >= 1) { "maxIterations must be >= 1" }
    }

    override val strategyName: String = "KMeans"
    override val strategyVersion: String = "2.0"

    override fun cluster(
        dailyData: List<DailyData>,
        habitIds: List<Long>
    ): DayClusterInsight {
        if (dailyData.isEmpty()) {
            return DayClusterInsight(
                assignments = emptyList(),
                clusterCount = 0,
                strategyName = strategyName,
                strategyVersion = strategyVersion,
                inertia = 0.0,
                iterations = 0,
                converged = true
            )
        }

        val vectors = featureBuilder.buildStandardized(dailyData)
        val random = Random(seed)
        val centroids = initializeCentroids(vectors, k, random)
        val assignments = IntArray(vectors.size) { -1 }
        var iterations = 0
        var converged = false

        for (iteration in 1..maxIterations) {
            iterations = iteration
            var changed = false
            vectors.forEachIndexed { index, vector ->
                val nearest = nearestCentroid(vector, centroids)
                if (assignments[index] != nearest) {
                    assignments[index] = nearest
                    changed = true
                }
            }
            if (!changed) {
                converged = true
                break
            }
            for (cluster in centroids.indices) {
                val members = vectors.filterIndexed { idx, _ -> assignments[idx] == cluster }
                if (members.isNotEmpty()) {
                    centroids[cluster] = averageVector(members)
                }
            }
        }

        val inertia = vectors.indices.sumOf { index ->
            val dist = euclideanDistance(vectors[index], centroids[assignments[index]]).toDouble()
            dist * dist
        }

        val clusterAssignments = dailyData.mapIndexed { index, day ->
            val clusterId = assignments[index]
            DayClusterAssignment(
                dateString = day.dateString,
                clusterId = clusterId,
                label = "Cluster$clusterId",
                distanceToCentroid = euclideanDistance(vectors[index], centroids[clusterId])
            )
        }

        return DayClusterInsight(
            assignments = clusterAssignments,
            clusterCount = centroids.size,
            strategyName = strategyName,
            strategyVersion = strategyVersion,
            centroids = centroids.map { it.toList() },
            inertia = inertia,
            iterations = iterations,
            converged = converged
        )
    }

    private fun initializeCentroids(
        vectors: List<FloatArray>,
        k: Int,
        random: Random
    ): MutableList<FloatArray> {
        if (vectors.isEmpty()) return mutableListOf()
        val chosen = mutableListOf<FloatArray>()
        chosen += vectors[random.nextInt(vectors.size)].copyOf()
        while (chosen.size < k) {
            val distances = vectors.map { vector ->
                val nearest = chosen.minOf { centroid -> squaredDistance(vector, centroid) }
                nearest
            }
            val total = distances.sum()
            if (total == 0f) break
            var pick = random.nextFloat() * total
            // Points at distance 0 already coincide with a centroid and must never be picked again.
            var selectedIndex = distances.indexOfLast { it > 0f }
            for (i in distances.indices) {
                if (distances[i] == 0f) continue
                pick -= distances[i]
                if (pick <= 0f) {
                    selectedIndex = i
                    break
                }
            }
            chosen += vectors[selectedIndex].copyOf()
        }
        return chosen
    }

    private fun nearestCentroid(vector: FloatArray, centroids: List<FloatArray>): Int {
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

    private fun squaredDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val diff = a[i] - b[i]
            sum += diff * diff
        }
        return sum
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

    private fun euclideanDistance(a: FloatArray, b: FloatArray): Float = sqrt(squaredDistance(a, b))
}

/**
 * Mines 1-to-1 association rules. Support, confidence and lift use only days where both rule variables were observed.
 */
class AprioriCorrelationAnalyzer(
    private val minSupport: Float = 0.15f,
    private val minConfidence: Float = 0.6f,
    private val minLift: Float = 1.1f
) : CorrelationAnalyzer {
    override val strategyName: String = "AprioriRuleMining"
    override val strategyVersion: String = "2.0"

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

        val spendThreshold = SpendThreshold.highSpendThreshold(dailyData)
        val transactions = dailyData.map { day ->
            dayToItems(day, habitIds, spendThreshold) to observedVariables(day, habitIds)
        }

        val frequentItems = mutableSetOf<String>()
        val itemsByVariable = transactions
            .flatMap { (items, _) -> items.map { it to variableOf(it) } }
            .groupBy({ it.first }, { it.second })

        itemsByVariable.keys.forEach { item ->
            val variable = variableOf(item)
            val observedDays = transactions.count { (_, observed) -> variable in observed }
            if (observedDays == 0) return@forEach
            val containing = transactions.count { (items, _) -> item in items }
            if (containing.toFloat() / observedDays >= minSupport) {
                frequentItems += item
            }
        }

        val rules = mutableListOf<AssociationRule>()
        frequentItems.forEach { antecedent ->
            frequentItems.forEach { consequent ->
                if (antecedent == consequent) return@forEach
                if (variableOf(antecedent) == variableOf(consequent)) return@forEach

                val varA = variableOf(antecedent)
                val varB = variableOf(consequent)
                val base = transactions.filter { (_, observed) -> varA in observed && varB in observed }
                val n = base.size
                if (n == 0) return@forEach

                val a = base.count { (items, _) -> antecedent in items }
                val c = base.count { (items, _) -> consequent in items }
                val ac = base.count { (items, _) -> antecedent in items && consequent in items }
                if (a == 0 || c == 0) return@forEach

                val support = ac.toFloat() / n
                val confidence = ac.toFloat() / a
                val lift = confidence / (c.toFloat() / n)

                if (support >= minSupport && confidence >= minConfidence && lift >= minLift) {
                    rules += AssociationRule(
                        antecedent = listOf(antecedent),
                        consequent = listOf(consequent),
                        support = support,
                        confidence = confidence,
                        lift = lift,
                        sampleSize = n
                    )
                }
            }
        }

        val sorted = rules.sortedWith(
            compareByDescending<AssociationRule> { it.lift }
                .thenBy { it.antecedent.first() }
                .thenBy { it.consequent.first() }
        )

        return CorrelationInsight(
            pairwiseCorrelations = emptyList(),
            associationRules = sorted,
            strategyName = strategyName,
            strategyVersion = strategyVersion
        )
    }

    private fun observedVariables(day: DailyData, habitIds: List<Long>): Set<String> {
        val variables = mutableSetOf("spend")
        habitIds.forEach { habitId ->
            if (day.completionFor(habitId) != null) {
                variables += "habit_$habitId"
            }
        }
        if (day.mood != null) variables += "mood"
        return variables
    }

    private fun dayToItems(day: DailyData, habitIds: List<Long>, spendThreshold: Double): Set<String> {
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
        if (SpendThreshold.isHighSpend(day, spendThreshold)) {
            items += "spend_high"
        } else {
            items += "spend_low"
        }
        return items
    }

    private fun variableOf(item: String): String = when {
        item.startsWith("habit_") && (item.endsWith("_done") || item.endsWith("_miss")) -> {
            item.removeSuffix("_done").removeSuffix("_miss")
        }
        item.startsWith("mood_") -> "mood"
        item.startsWith("spend_") -> "spend"
        else -> item
    }
}
