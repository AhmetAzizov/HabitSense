package com.azizov.habitsense.data.export

import android.content.Context
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.util.DateStringUtils
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DeviceDataExportResult(
    val startDate: String,
    val endDate: String,
    val dayCount: Int,
    val habitCount: Int,
    val fingerprint: String,
    /** App-private copy; `adb pull` it into the gitignored androidTest/assets/device/ for the evaluation test. */
    val privatePath: String,
    /** Timestamped copies in Downloads/HabitSense, for archiving. */
    val downloadsLabels: List<String>
)

/**
 * Debug-only export of the on-device database (earliest data day..yesterday) for offline evaluation.
 * Writes [CSV_FILE] and [SUMMARY_FILE] to the app's external files dir ([EXPORT_DIR]), overwriting the
 * previous export, plus timestamped copies in Downloads/HabitSense. Runs no analytics.
 */
class DeviceDataExporter(
    private val context: Context,
    private val repository: DailyDataRepository
) {
    /** Throws [IllegalStateException] when there is no data up to yesterday. Call off the main thread. */
    suspend fun export(todayDateString: String): DeviceDataExportResult {
        val end = DateStringUtils.minusDays(todayDateString, 1)
        val start = repository.getEarliestDateString()?.takeIf { it <= end }
            ?: throw IllegalStateException("No data before today to export")

        val habits = repository.getHabits()
        val days = repository.buildDailyDataRange(start, end)
        val snapshot = DeviceDataCsv.snapshotOf(
            habits = habits,
            days = days,
            expenseAmountsByDate = repository.getExpenseAmountsByDate(start, end),
            habitLogDates = repository.getHabitLogDates(start, end)
        )
        val exportedIds = habits.filter { it.createdAtDateString <= end }.map { it.id }
        val fingerprint = DeviceDataCsv.fingerprint(days, exportedIds)
        val now = Date()
        val csv = DeviceDataCsv.build(snapshot)
        val summary = DeviceDataCsv.summaryJson(
            snapshot,
            fingerprint,
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(now)
        )

        val dir = context.getExternalFilesDir(EXPORT_DIR) ?: error("External files dir unavailable")
        dir.mkdirs()
        val csvFile = File(dir, CSV_FILE).apply { writeText(csv) }
        File(dir, SUMMARY_FILE).writeText(summary)

        // A reinstalled app cannot replace a Downloads file it created before, so each export gets a unique name.
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        val downloads = DownloadsDatasetExporter(context)
        val labels = listOf(
            "device_data_$stamp.csv" to csv,
            "device_data_summary_$stamp.json" to summary
        ).map { (name, body) ->
            val temp = File(dir, name).apply { writeText(body) }
            try {
                downloads.copyToDownloads(temp).locationLabel
            } finally {
                temp.delete()
            }
        }

        return DeviceDataExportResult(
            startDate = start,
            endDate = end,
            dayCount = days.size,
            habitCount = snapshot.habits.size,
            fingerprint = fingerprint,
            privatePath = csvFile.absolutePath,
            downloadsLabels = labels
        )
    }

    companion object {
        const val EXPORT_DIR = "device_exports"
        const val CSV_FILE = "device_data.csv"
        const val SUMMARY_FILE = "device_data_summary.json"
    }
}
