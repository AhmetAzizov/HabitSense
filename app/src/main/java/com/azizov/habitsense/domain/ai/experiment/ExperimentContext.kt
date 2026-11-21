package com.azizov.habitsense.domain.ai.experiment

import com.azizov.habitsense.domain.ai.StrategyMode
import com.azizov.habitsense.domain.util.DateStringUtils

enum class StrategyTask {
    HABIT_PREDICTION,
    DAY_CLUSTERING,
    CORRELATION
}

data class ExperimentContext(
    val task: StrategyTask,
    val strategyName: String,
    val strategyVersion: String,
    /** null for reference predictors outside StrategyFactory, e.g. HistoricalRate. */
    val mode: StrategyMode?,
    /** 0 when the strategy uses no feature builder (moving average, heuristic, Spearman, Apriori, HistoricalRate). */
    val featureSchemaVersion: Int,
    val inputStartDate: String,
    val inputEndDate: String,
    val inputDayCount: Int,
    val habitCount: Int,
    val parameters: Map<String, Any> = emptyMap(),
    /** Free-form grouping key, e.g. "eval-seed-101" or "latency-seed-101". */
    val runLabel: String? = null
) {
    init {
        require(strategyName.isNotBlank()) { "strategyName must not be blank" }
        require(strategyVersion.isNotBlank()) { "strategyVersion must not be blank" }
        require(DateStringUtils.isValid(inputStartDate)) { "inputStartDate is invalid" }
        require(DateStringUtils.isValid(inputEndDate)) { "inputEndDate is invalid" }
        require(inputStartDate <= inputEndDate) { "inputStartDate must not be after inputEndDate" }
        require(inputDayCount >= 0) { "inputDayCount must be >= 0" }
        require(habitCount >= 0) { "habitCount must be >= 0" }
        require(featureSchemaVersion >= 0) { "featureSchemaVersion must be >= 0" }
        runLabel?.let { require(it.isNotBlank()) { "runLabel must not be blank when set" } }
    }
}
