package com.azizov.habitsense.domain.ai

import com.azizov.habitsense.domain.ai.experiment.ExperimentContext
import com.azizov.habitsense.domain.ai.experiment.StrategyExecutor
import com.azizov.habitsense.domain.ai.experiment.StrategyTask
import com.azizov.habitsense.domain.ai.model.CorrelationInsight
import com.azizov.habitsense.domain.ai.model.DayClusterInsight
import com.azizov.habitsense.domain.ai.model.HabitPredictionInsight
import com.azizov.habitsense.domain.model.ClusteringFeatureSchema
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema

data class InsightsInput(
    val mode: StrategyMode,
    val dailyData: List<DailyData>,
    val habitIds: List<Long>,
    val targetDateString: String
) {
    init {
        require(dailyData.isNotEmpty()) { "dailyData must not be empty" }
        require(dailyData.last().dateString < targetDateString) {
            "history must end before targetDateString"
        }
    }

    val startDate: String get() = dailyData.first().dateString
    val endDate: String get() = dailyData.last().dateString
}

data class InsightsResult(
    val prediction: HabitPredictionInsight,
    val clusters: DayClusterInsight,
    val correlations: CorrelationInsight,
    val dayTypes: List<DayTypeProfile>
)

data class LoggedInsightsResult(
    val result: InsightsResult,
    val runIds: List<Long>
)

class InsightsPipeline(
    private val strategyFactory: StrategyFactory,
    private val strategyExecutor: StrategyExecutor
) {
    fun run(input: InsightsInput): InsightsResult {
        val prediction = strategyFactory.habitPredictor(input.mode).predict(
            history = input.dailyData,
            targetDateString = input.targetDateString,
            habitIds = input.habitIds
        )
        val clusters = strategyFactory.dayClusterer(input.mode).cluster(
            dailyData = input.dailyData,
            habitIds = input.habitIds
        )
        val correlations = strategyFactory.correlationAnalyzer(input.mode).analyze(
            dailyData = input.dailyData,
            habitIds = input.habitIds
        )
        return InsightsResult(
            prediction,
            clusters,
            correlations,
            DayTypeSummarizer.summarize(clusters, input.dailyData)
        )
    }

    suspend fun runAndLog(input: InsightsInput, runLabel: String): LoggedInsightsResult {
        val predictor = strategyFactory.habitPredictor(input.mode)
        val clusterer = strategyFactory.dayClusterer(input.mode)
        val analyzer = strategyFactory.correlationAnalyzer(input.mode)

        val predictionSchema =
            if (input.mode == StrategyMode.COMPLEX) HabitPredictionFeatureSchema.VERSION else 0
        val clusteringSchema =
            if (input.mode == StrategyMode.COMPLEX) ClusteringFeatureSchema.VERSION else 0

        val predictionExec = strategyExecutor.executeAndLog(
            ExperimentContext(
                task = StrategyTask.HABIT_PREDICTION,
                strategyName = predictor.strategyName,
                strategyVersion = predictor.strategyVersion,
                mode = input.mode,
                featureSchemaVersion = predictionSchema,
                inputStartDate = input.startDate,
                inputEndDate = input.endDate,
                inputDayCount = input.dailyData.size,
                habitCount = input.habitIds.size,
                parameters = mapOf("targetDate" to input.targetDateString),
                runLabel = runLabel
            )
        ) {
            predictor.predict(
                history = input.dailyData,
                targetDateString = input.targetDateString,
                habitIds = input.habitIds
            )
        }

        val clusterExec = strategyExecutor.executeAndLog(
            ExperimentContext(
                task = StrategyTask.DAY_CLUSTERING,
                strategyName = clusterer.strategyName,
                strategyVersion = clusterer.strategyVersion,
                mode = input.mode,
                featureSchemaVersion = clusteringSchema,
                inputStartDate = input.startDate,
                inputEndDate = input.endDate,
                inputDayCount = input.dailyData.size,
                habitCount = input.habitIds.size,
                runLabel = runLabel
            )
        ) {
            clusterer.cluster(dailyData = input.dailyData, habitIds = input.habitIds)
        }

        val correlationExec = strategyExecutor.executeAndLog(
            ExperimentContext(
                task = StrategyTask.CORRELATION,
                strategyName = analyzer.strategyName,
                strategyVersion = analyzer.strategyVersion,
                mode = input.mode,
                featureSchemaVersion = 0,
                inputStartDate = input.startDate,
                inputEndDate = input.endDate,
                inputDayCount = input.dailyData.size,
                habitCount = input.habitIds.size,
                runLabel = runLabel
            )
        ) {
            analyzer.analyze(dailyData = input.dailyData, habitIds = input.habitIds)
        }

        // Descriptive summary: computed outside every measured block.
        val dayTypes = DayTypeSummarizer.summarize(clusterExec.result, input.dailyData)

        return LoggedInsightsResult(
            result = InsightsResult(
                prediction = predictionExec.result,
                clusters = clusterExec.result,
                correlations = correlationExec.result,
                dayTypes = dayTypes
            ),
            runIds = listOf(predictionExec.runId, clusterExec.runId, correlationExec.runId)
        )
    }
}
