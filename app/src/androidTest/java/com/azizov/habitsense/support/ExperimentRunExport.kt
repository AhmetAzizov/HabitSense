package com.azizov.habitsense.support

import android.content.Context
import android.util.Log
import com.azizov.habitsense.data.export.DownloadsDatasetExporter
import com.azizov.habitsense.data.export.ExperimentRunCsvExporter
import com.azizov.habitsense.data.local.entity.ExperimentRunEntity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExperimentRunExport {
    /**
     * Writes "<baseName>.csv" to experiment_exports and a timestamped copy to the phone's Downloads/HabitSense
     * (that copy survives the uninstall at the end of connectedDebugAndroidTest). Logs both paths under [tag].
     */
    fun export(context: Context, runs: List<ExperimentRunEntity>, baseName: String, tag: String) {
        val outputDir = context.getExternalFilesDir("experiment_exports")
            ?: error("getExternalFilesDir returned null")
        val exporter = ExperimentRunCsvExporter()
        val file = exporter.export(runs, outputDir, baseName)
        val label = baseName.replace('_', ' ')
        Log.i(tag, "$label CSV: ${file.absolutePath}")

        // A reinstalled app cannot replace a Downloads file it created before, so each run gets a unique name.
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val stampedFile = exporter.export(runs, outputDir, "${baseName}_$stamp")
        val copy = DownloadsDatasetExporter(context).copyToDownloads(stampedFile)
        stampedFile.delete()
        Log.i(tag, "$label CSV copied to phone: ${copy.locationLabel}")
    }

    /** Same as [export] for an arbitrary CSV body: "<baseName>.csv" in experiment_exports plus a timestamped Downloads copy. */
    fun exportCsvText(context: Context, csvText: String, baseName: String, tag: String) {
        val outputDir = context.getExternalFilesDir("experiment_exports")
            ?: error("getExternalFilesDir returned null")
        val file = File(outputDir, "$baseName.csv").apply { writeText(csvText) }
        val label = baseName.replace('_', ' ')
        Log.i(tag, "$label CSV: ${file.absolutePath}")

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val stampedFile = File(outputDir, "${baseName}_$stamp.csv").apply { writeText(csvText) }
        val copy = DownloadsDatasetExporter(context).copyToDownloads(stampedFile)
        stampedFile.delete()
        Log.i(tag, "$label CSV copied to phone: ${copy.locationLabel}")
    }
}
