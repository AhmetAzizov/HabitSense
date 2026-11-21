package com.azizov.habitsense.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "experiment_runs")
data class ExperimentRunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskType: String,
    val strategyName: String,
    val strategyVersion: String,
    val strategyMode: String?,
    val resolvedStrategyName: String,
    val fallbackUsed: Boolean,
    val featureSchemaVersion: Int,
    val inputStartDate: String,
    val inputEndDate: String,
    val inputDayCount: Int,
    val habitCount: Int,
    val runLabel: String?,
    val parametersJson: String,
    val outputSummaryJson: String,
    val qualityMetricsJson: String?,
    val executionTimeNs: Long,
    val usedHeapDeltaKb: Long,
    val nativeHeapDeltaKb: Long?,
    val timestamp: Long = System.currentTimeMillis()
)
