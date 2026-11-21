package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.data.local.dao.ExperimentRunDao
import com.azizov.habitsense.data.local.entity.ExperimentRunEntity
import com.azizov.habitsense.domain.ai.model.StrategyExecutionResult
import org.json.JSONObject

class StrategyExecutor(
    private val experimentRunDao: ExperimentRunDao,
    private val performanceProbe: PerformanceProbe = PerformanceProbe()
) {
    suspend fun <T> executeAndLog(
        context: ExperimentContext,
        qualityOf: (T) -> Map<String, Double> = { emptyMap() },
        block: () -> T
    ): StrategyExecutionResult<T> {
        val (result, metrics) = performanceProbe.measure(block)

        val qualityFiltered = qualityOf(result).filter { (_, value) -> value.isFinite() }
        val qualityMetricsJson = if (qualityFiltered.isEmpty()) {
            null
        } else {
            JSONObject(qualityFiltered).toString()
        }

        val outputSummary = ExperimentOutputSummarizer.summarize(context.strategyName, result)

        val parametersJson = JSONObject().apply {
            context.parameters.forEach { (key, value) ->
                val wrapped = when (value) {
                    is String, is Number, is Boolean -> value
                    else -> value.toString()
                }
                put(key, wrapped)
            }
        }.toString()

        val outputSummaryJson = buildOutputSummaryJson(outputSummary)

        val runId = experimentRunDao.insert(
            ExperimentRunEntity(
                taskType = context.task.name,
                strategyName = context.strategyName,
                strategyVersion = context.strategyVersion,
                strategyMode = context.mode?.name,
                resolvedStrategyName = outputSummary.resolvedStrategyName,
                fallbackUsed = outputSummary.fallbackUsed,
                featureSchemaVersion = context.featureSchemaVersion,
                inputStartDate = context.inputStartDate,
                inputEndDate = context.inputEndDate,
                inputDayCount = context.inputDayCount,
                habitCount = context.habitCount,
                runLabel = context.runLabel,
                parametersJson = parametersJson,
                outputSummaryJson = outputSummaryJson,
                qualityMetricsJson = qualityMetricsJson,
                executionTimeNs = metrics.executionTimeNs,
                usedHeapDeltaKb = metrics.usedHeapDeltaKb,
                nativeHeapDeltaKb = metrics.nativeHeapDeltaKb
            )
        )

        return StrategyExecutionResult(
            result = result,
            metrics = metrics,
            runId = runId
        )
    }

    private fun buildOutputSummaryJson(summary: ExperimentOutputSummary): String {
        return JSONObject().apply {
            put("resultType", summary.resultType)
            put("resolvedStrategyName", summary.resolvedStrategyName)
            put("fallbackUsed", summary.fallbackUsed)
            put(
                "details",
                JSONObject().apply {
                    summary.details.forEach { (key, value) ->
                        when (value) {
                            is Map<*, *> -> {
                                @Suppress("UNCHECKED_CAST")
                                val intMap = value as Map<String, Int>
                                put(key, JSONObject(intMap))
                            }

                            is String, is Number, is Boolean -> put(key, value)
                            else -> put(key, value.toString())
                        }
                    }
                }
            )
        }.toString()
    }
}
