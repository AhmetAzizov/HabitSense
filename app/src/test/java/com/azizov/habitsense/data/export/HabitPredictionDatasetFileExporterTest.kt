package com.azizov.habitsense.data.export

import com.azizov.habitsense.domain.ai.dataset.HabitPredictionTrainingExample
import com.azizov.habitsense.domain.model.HabitPredictionFeatureSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HabitPredictionDatasetFileExporterTest {
    @Test
    fun export_writesCsvJsonlAndMetadata() {
        val features = FloatArray(HabitPredictionFeatureSchema.DIMENSION) { index ->
            if (index == 0) 1f else 0f
        }
        val examples = listOf(
            HabitPredictionTrainingExample(
                targetDateString = "2026-07-02",
                habitId = 1L,
                label = true,
                features = features
            )
        )

        val outputDir = File.createTempFile("habit_export", null).apply {
            delete()
            mkdir()
        }
        val result = HabitPredictionDatasetFileExporter().export(
            examples = examples,
            outputDirectory = outputDir,
            fileBaseName = "test_dataset"
        )

        assertEquals(1, result.rowCount)
        assertTrue(File(result.csvPath!!).exists())
        assertTrue(File(result.jsonlPath!!).exists())
        assertTrue(File(result.metadataPath).exists())
        val csv = File(result.csvPath!!).readText()
        assertTrue(csv.startsWith("target_date,timeline_id,habit_id,label,"))
        assertTrue(csv.contains("2026-07-02,default,1,1,"))
        val headerCols = csv.lines().first().split(",").size
        assertEquals(4 + HabitPredictionFeatureSchema.DIMENSION, headerCols)
    }

    @Test
    fun exportTimelines_twoTimelines_writesTimelineColumnAndMetadata() {
        val features = FloatArray(HabitPredictionFeatureSchema.DIMENSION)
        fun example(date: String) = HabitPredictionTrainingExample(
            targetDateString = date,
            habitId = 1L,
            label = true,
            features = features
        )
        val timelines = listOf(
            DatasetTimeline("seed-1", listOf(example("2026-07-02"))),
            DatasetTimeline("seed-2", listOf(example("2026-07-03"), example("2026-07-04")))
        )
        val outputDir = File.createTempFile("habit_export_tl", null).apply {
            delete()
            mkdir()
        }

        val result = HabitPredictionDatasetFileExporter().exportTimelines(timelines, outputDir, "multi")
        assertEquals(3, result.rowCount)
        val csv = File(result.csvPath!!).readText()
        assertTrue(csv.contains(",seed-1,"))
        assertTrue(csv.contains(",seed-2,"))
        val metadata = File(result.metadataPath).readText()
        assertTrue(metadata.contains("\"minHistoryDays\": 7"))
        assertTrue(metadata.contains("seed-1"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun exportTimelines_rejectsDuplicateIds() {
        val features = FloatArray(HabitPredictionFeatureSchema.DIMENSION)
        val ex = HabitPredictionTrainingExample("2026-07-02", 1L, true, features)
        HabitPredictionDatasetFileExporter().exportTimelines(
            listOf(
                DatasetTimeline("same", listOf(ex)),
                DatasetTimeline("same", listOf(ex))
            ),
            File.createTempFile("habit_dup", null).apply { delete(); mkdir() }
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun exportTimelines_rejectsBlankId() {
        exportTimelinesThrows(DatasetTimeline("", emptyList()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun exportTimelines_rejectsCommaInId() {
        exportTimelinesThrows(DatasetTimeline("bad,id", emptyList()))
    }

    @Test(expected = IllegalArgumentException::class)
    fun exportTimelines_rejectsEmptyList() {
        HabitPredictionDatasetFileExporter().exportTimelines(
            emptyList(),
            File.createTempFile("habit_empty", null).apply { delete(); mkdir() }
        )
    }

    private fun exportTimelinesThrows(timeline: DatasetTimeline) {
        HabitPredictionDatasetFileExporter().exportTimelines(
            listOf(timeline),
            File.createTempFile("habit_bad", null).apply { delete(); mkdir() }
        )
    }
}
