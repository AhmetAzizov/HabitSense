package com.azizov.habitsense.domain.ai.evaluation

import com.azizov.habitsense.domain.ai.feature.ClusteringFeatureBuilder
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.model.DailyData
import kotlin.math.sqrt

data class ClusteringQualityResult(
    val dayCount: Int,
    /** Distinct cluster ids actually used by the assignments. */
    val clusterCount: Int,
    /** Mean silhouette in standardized ClusteringFeatureSchema space; null when fewer than 2 or as many clusters as days. */
    val silhouette: Double?,
    /** label -> share of days, sums to 1. */
    val labelShares: Map<String, Double>,
    val largestLabelShare: Double
)

object ClusteringQuality {
    fun evaluate(
        insight: DayClusterInsight,
        dailyData: List<DailyData>,
        featureBuilder: ClusteringFeatureBuilder = ClusteringFeatureBuilder()
    ): ClusteringQualityResult {
        val assignmentDates = insight.assignments.map { it.dateString }
        val dataDates = dailyData.map { it.dateString }
        require(assignmentDates == dataDates) {
            "assignment dates must match dailyData order and size"
        }

        if (dailyData.isEmpty()) {
            return ClusteringQualityResult(
                dayCount = 0,
                clusterCount = 0,
                silhouette = null,
                labelShares = emptyMap(),
                largestLabelShare = 0.0
            )
        }

        val vectors = featureBuilder.buildStandardized(dailyData)
        val clusterIds = insight.assignments.map { it.clusterId }.toIntArray()
        val distinctClusters = clusterIds.distinct().size

        val labelCounts = insight.assignments.groupingBy { it.label }.eachCount()
        val dayCount = dailyData.size
        val labelShares = labelCounts.mapValues { (_, count) -> count.toDouble() / dayCount }
        val largestLabelShare = labelShares.values.maxOrNull() ?: 0.0

        return ClusteringQualityResult(
            dayCount = dayCount,
            clusterCount = distinctClusters,
            silhouette = silhouette(vectors, clusterIds),
            labelShares = labelShares,
            largestLabelShare = largestLabelShare
        )
    }

    internal fun silhouette(vectors: List<FloatArray>, clusterIds: IntArray): Double? {
        val n = vectors.size
        if (n < 2) return null
        val distinctCount = clusterIds.distinct().size
        if (distinctCount < 2 || distinctCount == n) return null

        val points = vectors.map { v -> v.map { it.toDouble() }.toDoubleArray() }

        fun euclidean(a: DoubleArray, b: DoubleArray): Double {
            var sum = 0.0
            for (i in a.indices) {
                val d = a[i] - b[i]
                sum += d * d
            }
            return sqrt(sum)
        }

        val scores = DoubleArray(n)
        for (i in 0 until n) {
            val ownCluster = clusterIds[i]
            val sameCluster = (0 until n).filter { j -> j != i && clusterIds[j] == ownCluster }
            if (sameCluster.isEmpty()) {
                scores[i] = 0.0
                continue
            }
            val a = sameCluster.map { j -> euclidean(points[i], points[j]) }.average()

            val otherClusters = clusterIds.indices
                .filter { j -> j != i && clusterIds[j] != ownCluster }
                .groupBy { clusterIds[it] }
                .map { (_, members) ->
                    members.map { j -> euclidean(points[i], points[j]) }.average()
                }

            val b = otherClusters.minOrNull() ?: 0.0
            val denom = maxOf(a, b)
            scores[i] = if (denom == 0.0) 0.0 else (b - a) / denom
        }
        return scores.average()
    }
}

fun ClusteringQualityResult.toQualityMetrics(): Map<String, Double> = buildMap {
    put("dayCount", dayCount.toDouble())
    put("clusterCount", clusterCount.toDouble())
    put("largestLabelShare", largestLabelShare)
    silhouette?.let { put("silhouette", it) }
}
