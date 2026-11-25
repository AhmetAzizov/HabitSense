package com.azizov.habitsense.data.export

import com.azizov.habitsense.domain.ai.dataset.HabitPredictionTrainingExample
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import java.io.File
import java.util.Locale

enum class HabitPredictionDatasetFormat {
    CSV,
    JSONL,
    CSV_AND_JSONL
}

data class HabitPredictionDatasetExportResult(
    val rowCount: Int,
    val csvPath: String? = null,
    val jsonlPath: String? = null,
    val metadataPath: String
)

data class DatasetTimeline(
    val timelineId: String,
    val examples: List<HabitPredictionTrainingExample>
) {
    init {
        require(timelineId.isNotBlank()) { "timelineId must not be blank" }
        require(timelineId.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "timelineId must not contain comma, quote or newline"
        }
    }
}

class HabitPredictionDatasetFileExporter {
    fun export(
        examples: List<HabitPredictionTrainingExample>,
        outputDirectory: File,
        fileBaseName: String = "habit_prediction_dataset",
        format: HabitPredictionDatasetFormat = HabitPredictionDatasetFormat.CSV_AND_JSONL
    ): HabitPredictionDatasetExportResult {
        return exportTimelines(
            timelines = listOf(DatasetTimeline("default", examples)),
            outputDirectory = outputDirectory,
            fileBaseName = fileBaseName,
            format = format
        )
    }

    fun exportTimelines(
        timelines: List<DatasetTimeline>,
        outputDirectory: File,
        fileBaseName: String = "habit_prediction_dataset",
        format: HabitPredictionDatasetFormat = HabitPredictionDatasetFormat.CSV_AND_JSONL
    ): HabitPredictionDatasetExportResult {
        require(fileBaseName.isNotBlank()) { "fileBaseName must not be blank" }
        require(timelines.isNotEmpty()) { "timelines must not be empty" }
        val timelineIds = timelines.map { it.timelineId }
        require(timelineIds.size == timelineIds.distinct().size) {
            "timeline IDs must be unique"
        }
        if (!outputDirectory.exists()) {
            outputDirectory.mkdirs()
        }
        require(outputDirectory.isDirectory) { "outputDirectory must be a directory" }

        val rowCount = timelines.sumOf { it.examples.size }
        val allExamples = timelines.flatMap { timeline ->
            timeline.examples.map { example -> timeline.timelineId to example }
        }

        val metadataFile = File(outputDirectory, "${fileBaseName}_metadata.json")
        metadataFile.writeText(buildMetadataJson(timelineIds))

        var csvPath: String? = null
        var jsonlPath: String? = null

        if (format == HabitPredictionDatasetFormat.CSV || format == HabitPredictionDatasetFormat.CSV_AND_JSONL) {
            val csvFile = File(outputDirectory, "$fileBaseName.csv")
            csvFile.writeText(buildCsv(allExamples))
            csvPath = csvFile.absolutePath
        }
        if (format == HabitPredictionDatasetFormat.JSONL || format == HabitPredictionDatasetFormat.CSV_AND_JSONL) {
            val jsonlFile = File(outputDirectory, "$fileBaseName.jsonl")
            jsonlFile.writeText(buildJsonl(allExamples))
            jsonlPath = jsonlFile.absolutePath
        }

        return HabitPredictionDatasetExportResult(
            rowCount = rowCount,
            csvPath = csvPath,
            jsonlPath = jsonlPath,
            metadataPath = metadataFile.absolutePath
        )
    }

    private fun buildMetadataJson(timelineIds: List<String>): String {
        val featureNames = HabitPredictionFeatureSchema.featureNames()
            .joinToString(",\n    ") { name -> jsonString(name) }
        val targetFeatureNames = HabitPredictionFeatureSchema.TARGET_FEATURE_NAMES
            .joinToString(",\n    ") { name -> jsonString(name) }
        val timelineIdsJson = timelineIds.joinToString(",\n    ") { id -> jsonString(id) }
        return """
            {
              "featureSchemaVersion": ${HabitPredictionFeatureSchema.VERSION},
              "featureDimension": ${HabitPredictionFeatureSchema.DIMENSION},
              "windowDays": ${HabitPredictionFeatureSchema.WINDOW_DAYS},
              "featuresPerDay": ${HabitPredictionFeatureSchema.FEATURES_PER_DAY},
              "minHistoryDays": ${HabitPredictionFeatureSchema.MIN_HISTORY_DAYS},
              "featureNames": [
                $featureNames
              ],
              "targetFeatureNames": [
                $targetFeatureNames
              ],
              "timelineColumn": "timeline_id",
              "timelineIds": [
                $timelineIdsJson
              ],
              "labelField": "label",
              "labelSemantics": "1 = habit completed on targetDateString, 0 = not completed (habit active that day)",
              "historySemantics": "Features use the 7 calendar days strictly before targetDateString plus a one-hot of the target weekday; target days with fewer than 7 earlier days in the exported range are not exported"
            }
            """.trimIndent()
    }

    private fun buildCsv(examples: List<Pair<String, HabitPredictionTrainingExample>>): String {
        val featureHeaders = HabitPredictionFeatureSchema.featureNames()
        val header = buildList {
            add("target_date")
            add("timeline_id")
            add("habit_id")
            add("label")
            addAll(featureHeaders)
        }.joinToString(",")

        val rows = examples.map { (timelineId, example) ->
            val featureValues = example.features.joinToString(",") { value ->
                String.format(Locale.US, "%.6f", value)
            }
            listOf(
                example.targetDateString,
                timelineId,
                example.habitId.toString(),
                if (example.label) "1" else "0",
                featureValues
            ).joinToString(",")
        }
        return (listOf(header) + rows).joinToString("\n")
    }

    private fun buildJsonl(examples: List<Pair<String, HabitPredictionTrainingExample>>): String {
        return examples.joinToString("\n") { (timelineId, example) ->
            val features = example.features.joinToString(", ") { value ->
                String.format(Locale.US, "%.6f", value)
            }
            """
                {
                  "targetDateString": ${jsonString(example.targetDateString)},
                  "timelineId": ${jsonString(timelineId)},
                  "habitId": ${example.habitId},
                  "label": ${if (example.label) 1 else 0},
                  "featureSchemaVersion": ${example.featureSchemaVersion},
                  "features": [$features]
                }
                """.trimIndent().replace("\n", "")
        }
    }

    private fun jsonString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
