package com.azizov.habitsense.data.export

import com.azizov.habitsense.data.local.entity.ExperimentRunEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExperimentRunCsvExporterTest {
    private val exporter = ExperimentRunCsvExporter()

    @Test
    fun header_matchesEntityColumnOrder() {
        val csv = exporter.buildCsv(emptyList())
        val header = csv.lineSequence().first()
        assertEquals(ExperimentRunCsvExporter.COLUMN_NAMES.joinToString(","), header)
    }

    @Test
    fun jsonFieldQuotedForCommasAndQuotes() {
        val run = sampleRun(parametersJson = """{"k":"v","q":"ab"}""")
        val csv = exporter.buildCsv(listOf(run))
        assertTrue(csv.contains("HABIT_PREDICTION"))
        assertTrue(csv.contains("""{""k"":""v"",""q"":""ab""}"""))
    }

    @Test
    fun nullFieldsRenderEmpty() {
        val run = sampleRun(strategyMode = null, runLabel = null, qualityMetricsJson = null, nativeHeapDeltaKb = null)
        val dataLine = exporter.buildCsv(listOf(run)).lineSequence().elementAt(1)
        assertEquals(
            "1,HABIT_PREDICTION,TfliteHabitPredictor,1.0,,TfliteHabitPredictor,false,1," +
                "2026-01-01,2026-12-31,365,5,,{},\"{\"\"resultType\"\":\"\"HabitPredictionInsight\"\"}\",,1000,2,,1",
            dataLine
        )
    }

    @Test
    fun emptyList_headerOnly() {
        val lines = exporter.buildCsv(emptyList()).lineSequence().toList()
        assertEquals(1, lines.size)
    }

    @Test
    fun export_writesFileToDirectory() {
        val dir = File.createTempFile("exp-csv", "").apply {
            delete()
            mkdirs()
        }
        try {
            val file = exporter.export(listOf(sampleRun()), dir)
            assertTrue(file.exists())
            assertEquals("experiment_runs.csv", file.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun sampleRun(
        parametersJson: String = "{}",
        strategyMode: String? = "COMPLEX",
        runLabel: String? = "latency",
        qualityMetricsJson: String? = null,
        nativeHeapDeltaKb: Long? = 0L
    ) = ExperimentRunEntity(
        id = 1,
        taskType = "HABIT_PREDICTION",
        strategyName = "TfliteHabitPredictor",
        strategyVersion = "1.0",
        strategyMode = strategyMode,
        resolvedStrategyName = "TfliteHabitPredictor",
        fallbackUsed = false,
        featureSchemaVersion = 1,
        inputStartDate = "2026-01-01",
        inputEndDate = "2026-12-31",
        inputDayCount = 365,
        habitCount = 5,
        runLabel = runLabel,
        parametersJson = parametersJson,
        outputSummaryJson = """{"resultType":"HabitPredictionInsight"}""",
        qualityMetricsJson = qualityMetricsJson,
        executionTimeNs = 1000,
        usedHeapDeltaKb = 2,
        nativeHeapDeltaKb = nativeHeapDeltaKb,
        timestamp = 1L
    )
}
