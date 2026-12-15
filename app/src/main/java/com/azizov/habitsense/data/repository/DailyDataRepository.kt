package com.azizov.habitsense.data.repository

import com.azizov.habitsense.data.local.dao.ExpenseLogDao
import com.azizov.habitsense.data.local.dao.HabitDao
import com.azizov.habitsense.data.local.dao.HabitLogDao
import com.azizov.habitsense.data.local.dao.MoodLogDao
import com.azizov.habitsense.data.local.entity.ExpenseLogEntity
import com.azizov.habitsense.data.local.entity.HabitEntity
import com.azizov.habitsense.data.local.entity.HabitLogEntity
import com.azizov.habitsense.data.local.entity.MoodLogEntity
import com.azizov.habitsense.domain.model.DailyData
import com.azizov.habitsense.domain.util.DateStringUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

class DailyDataRepository(
    private val habitDao: HabitDao,
    private val habitLogDao: HabitLogDao,
    private val moodLogDao: MoodLogDao,
    private val expenseLogDao: ExpenseLogDao
) {
    fun observeHabits(): Flow<List<HabitEntity>> = habitDao.observeAll()

    fun observeHabitLogs(startDate: String, endDate: String): Flow<List<HabitLogEntity>> {
        requireValidRange(startDate, endDate)
        return habitLogDao.observeBetweenDates(startDate, endDate)
    }

    fun observeMoodLogs(startDate: String, endDate: String): Flow<List<MoodLogEntity>> {
        requireValidRange(startDate, endDate)
        return moodLogDao.observeBetweenDates(startDate, endDate)
    }

    fun observeExpenses(startDate: String, endDate: String): Flow<List<ExpenseLogEntity>> {
        requireValidRange(startDate, endDate)
        return expenseLogDao.observeBetweenDates(startDate, endDate)
    }

    fun observeDailyDataRange(startDate: String, endDate: String): Flow<List<DailyData>> {
        requireValidRange(startDate, endDate)
        val dates = DateStringUtils.datesBetweenInclusive(startDate, endDate)
        return combine(
            habitDao.observeAll(),
            habitLogDao.observeBetweenDates(startDate, endDate),
            moodLogDao.observeBetweenDates(startDate, endDate),
            expenseLogDao.observeBetweenDates(startDate, endDate),
        ) { habits, habitLogs, moodLogs, expenseLogs ->
            val logsByDate = habitLogs.groupBy { it.dateString }
            val moodByDate = moodLogs.associateBy { it.dateString }
            val expensesByDate = expenseLogs.groupBy { it.dateString }
            dates.map { date ->
                buildDailyDataFromRaw(
                    dateString = date,
                    habits = habits,
                    habitLogsForDay = logsByDate[date].orEmpty(),
                    moodForDay = moodByDate[date]?.mood,
                    expensesForDay = expensesByDate[date].orEmpty().map { it.amount },
                )
            }
        }
    }

    suspend fun addHabit(name: String, createdAtDateString: String): Long {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Habit name must not be blank" }
        requireValidDate(createdAtDateString)
        return habitDao.insert(HabitEntity(name = trimmed, createdAtDateString = createdAtDateString))
    }

    suspend fun setHabitCompletion(habitId: Long, dateString: String, completed: Boolean) {
        requireValidDate(dateString)
        val habit = requireNotNull(habitDao.getById(habitId)) { "Habit $habitId does not exist" }
        require(dateString >= habit.createdAtDateString) {
            "Cannot log habit $habitId before ${habit.createdAtDateString}"
        }
        habitLogDao.insert(
            HabitLogEntity(habitId = habitId, dateString = dateString, completed = completed)
        )
    }

    suspend fun setMood(dateString: String, mood: Int) {
        requireValidDate(dateString)
        require(mood in MOOD_RANGE) { "Mood must be 1..5" }
        moodLogDao.insert(MoodLogEntity(dateString = dateString, mood = mood))
    }

    suspend fun addExpense(dateString: String, amount: Double, note: String?): Long {
        requireValidDate(dateString)
        require(amount.isFinite() && amount > 0.0) { "Expense amount must be > 0" }
        val normalizedNote = note?.trim()?.takeIf { it.isNotEmpty() }
        return expenseLogDao.insert(
            ExpenseLogEntity(dateString = dateString, amount = amount, note = normalizedNote)
        )
    }

    suspend fun deleteExpense(expenseId: Long): Boolean = expenseLogDao.deleteById(expenseId) > 0

    suspend fun getHabitIds(): List<Long> = habitDao.getAll().map { it.id }

    suspend fun getHabits(): List<HabitEntity> = habitDao.getAll()

    suspend fun getEarliestDateString(): String? = listOfNotNull(
        habitDao.getAll().minOfOrNull { it.createdAtDateString },
        moodLogDao.getEarliestDate(),
        expenseLogDao.getEarliestDate()
    ).minOrNull()

    /** Each day's expense amounts in insertion (id) order; for the debug device-data export. */
    suspend fun getExpenseAmountsByDate(startDate: String, endDate: String): Map<String, List<Double>> {
        requireValidRange(startDate, endDate)
        return expenseLogDao.getBetweenDates(startDate, endDate)
            .sortedBy { it.id }
            .groupBy({ it.dateString }, { it.amount })
    }

    /** Dates with at least one habit_logs row (done or not); for the debug device-data export. */
    suspend fun getHabitLogDates(startDate: String, endDate: String): Set<String> {
        requireValidRange(startDate, endDate)
        return habitLogDao.getBetweenDates(startDate, endDate).mapTo(mutableSetOf()) { it.dateString }
    }

    suspend fun buildDailyData(dateString: String): DailyData {
        val habits = habitDao.getAll()
        return buildDailyDataForDate(dateString, habits)
    }

    suspend fun buildDailyDataRange(startDate: String, endDate: String): List<DailyData> {
        val habits = habitDao.getAll()
        val dates = DateStringUtils.datesBetweenInclusive(startDate, endDate)

        val habitLogs = habitLogDao.getBetweenDates(startDate, endDate)
            .groupBy { it.dateString }
        val moodLogs = moodLogDao.getBetweenDates(startDate, endDate)
            .associateBy { it.dateString }
        val expenseLogs = expenseLogDao.getBetweenDates(startDate, endDate)
            .groupBy { it.dateString }

        return dates.map { date ->
            buildDailyDataFromRaw(
                dateString = date,
                habits = habits,
                habitLogsForDay = habitLogs[date].orEmpty(),
                moodForDay = moodLogs[date]?.mood,
                expensesForDay = expenseLogs[date].orEmpty().map { it.amount }
            )
        }
    }

    suspend fun buildTrailingWindow(endDate: String, windowDays: Int): List<DailyData> {
        val startDate = DateStringUtils.minusDays(endDate, windowDays.toLong() - 1)
        return buildDailyDataRange(startDate, endDate)
    }

    private suspend fun buildDailyDataForDate(dateString: String, habits: List<HabitEntity>): DailyData {
        val habitLogs = habitLogDao.getByDate(dateString)
        val mood = moodLogDao.getByDate(dateString)?.mood
        val expenses = expenseLogDao.getByDate(dateString).map { it.amount }

        return buildDailyDataFromRaw(
            dateString = dateString,
            habits = habits,
            habitLogsForDay = habitLogs,
            moodForDay = mood,
            expensesForDay = expenses
        )
    }

    private fun buildDailyDataFromRaw(
        dateString: String,
        habits: List<HabitEntity>,
        habitLogsForDay: List<HabitLogEntity>,
        moodForDay: Int?,
        expensesForDay: List<Double>
    ): DailyData {
        val activeHabitIds = habits
            .filter { habit -> habit.createdAtDateString <= dateString }
            .map { habit -> habit.id }
            .toSet()
        val completionMap = activeHabitIds.associateWith { habitId ->
            habitLogsForDay.firstOrNull { it.habitId == habitId }?.completed ?: false
        }

        return DailyData(
            dateString = dateString,
            habitCompletionById = completionMap,
            activeHabitIds = activeHabitIds,
            mood = moodForDay,
            expenseTotal = expensesForDay.sum(),
            expenseCount = expensesForDay.size
        )
    }

    private fun requireValidDate(dateString: String) =
        require(DateStringUtils.isValid(dateString)) { "Invalid dateString: $dateString" }

    private fun requireValidRange(startDate: String, endDate: String) {
        requireValidDate(startDate)
        requireValidDate(endDate)
        require(startDate <= endDate) { "startDate must be <= endDate" }
    }

    companion object {
        val MOOD_RANGE = 1..5
    }
}
