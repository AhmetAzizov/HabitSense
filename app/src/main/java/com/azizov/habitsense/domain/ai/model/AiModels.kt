package com.azizov.habitsense.domain.ai.model

data class HabitPrediction(
    val habitId: Long,
    val probabilityComplete: Float,
    val predictedComplete: Boolean
)

data class HabitPredictionInsight(
    val targetDateString: String,
    val predictions: List<HabitPrediction>,
    val strategyName: String,
    val strategyVersion: String,
    val fallbackHabitIds: List<Long> = emptyList()
)

data class DayClusterAssignment(
    val dateString: String,
    val clusterId: Int,
    val label: String,
    val distanceToCentroid: Float
)

data class DayClusterInsight(
    val assignments: List<DayClusterAssignment>,
    val clusterCount: Int,
    val strategyName: String,
    val strategyVersion: String,
    /** Centroids in standardized feature space (ClusteringFeatureSchema order); empty for rule-based clusterers. */
    val centroids: List<List<Float>> = emptyList(),
    val inertia: Double? = null,
    val iterations: Int? = null,
    val converged: Boolean? = null
)

data class CorrelationPair(
    val variableA: String,
    val variableB: String,
    val coefficient: Float,
    val strengthLabel: String,
    val sampleSize: Int = 0,
    val pValue: Double? = null
)

data class AssociationRule(
    val antecedent: List<String>,
    val consequent: List<String>,
    val support: Float,
    val confidence: Float,
    val lift: Float,
    val sampleSize: Int = 0
)

data class CorrelationInsight(
    val pairwiseCorrelations: List<CorrelationPair>,
    val associationRules: List<AssociationRule> = emptyList(),
    val strategyName: String,
    val strategyVersion: String
)

data class PerformanceMetrics(
    val executionTimeNs: Long,
    val usedHeapDeltaKb: Long,
    val nativeHeapDeltaKb: Long?
)

data class StrategyExecutionResult<T>(
    val result: T,
    val metrics: PerformanceMetrics,
    val runId: Long
)
