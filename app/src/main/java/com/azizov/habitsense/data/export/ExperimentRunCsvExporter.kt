package com.azizov.habitsense.data.export

import com.azizov.habitsense.data.local.entity.ExperimentRunEntity
import java.io.File

class ExperimentRunCsvExporter {
    fun buildCsv(runs: List<ExperimentRunEntity>): String {
        val header = COLUMN_NAMES.joinToString(",")
        val rows = runs.map { run -> fieldValues(run).joinToString(",") { formatField(it) } }
        return (listOf(header) + rows).joinToString("\n")
    }

    fun export(
        runs: List<ExperimentRunEntity>,
        outputDirectory: File,
        fileBaseName: String = "experiment_runs"
    ): File {
        require(fileBaseName.isNotBlank()) { "fileBaseName must not be blank" }
        if (!outputDirectory.exists()) {
            outputDirectory.mkdirs()
        }
        require(outputDirectory.isDirectory) { "outputDirectory must be a directory" }
        val file = File(outputDirectory, "$fileBaseName.csv")
        file.writeText(buildCsv(runs))
        return file
    }

    private fun fieldValues(run: ExperimentRunEntity): List<Any?> = listOf(
        run.id,
        run.taskType,
        run.strategyName,
        run.strategyVersion,
        run.strategyMode,
        run.resolvedStrategyName,
        run.fallbackUsed,
        run.featureSchemaVersion,
        run.inputStartDate,
        run.inputEndDate,
        run.inputDayCount,
        run.habitCount,
        run.runLabel,
        run.parametersJson,
        run.outputSummaryJson,
        run.qualityMetricsJson,
        run.executionTimeNs,
        run.usedHeapDeltaKb,
        run.nativeHeapDeltaKb,
        run.timestamp
    )

    private fun formatField(value: Any?): String {
        val raw = value?.toString().orEmpty()
        return if (needsQuoting(raw)) {
            "\"${raw.replace("\"", "\"\"")}\""
        } else {
            raw
        }
    }

    private fun needsQuoting(value: String): Boolean =
        value.contains(',') ||
            value.contains('"') ||
            value.contains('\r') ||
            value.contains('\n')

    companion object {
        val COLUMN_NAMES: List<String> = listOf(
            "id",
            "taskType",
            "strategyName",
            "strategyVersion",
            "strategyMode",
            "resolvedStrategyName",
            "fallbackUsed",
            "featureSchemaVersion",
            "inputStartDate",
            "inputEndDate",
            "inputDayCount",
            "habitCount",
            "runLabel",
            "parametersJson",
            "outputSummaryJson",
            "qualityMetricsJson",
            "executionTimeNs",
            "usedHeapDeltaKb",
            "nativeHeapDeltaKb",
            "timestamp"
        )
    }
}
