package com.azizov.habitsense

import android.content.Context
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azizov.habitsense.data.local.HabitSenseDatabase
import com.azizov.habitsense.data.repository.DailyDataRepository
import com.azizov.habitsense.domain.util.DateStringUtils
import com.azizov.habitsense.ui.debug.DebugDayScreen
import com.azizov.habitsense.ui.debug.DebugDayViewModel
import com.azizov.habitsense.ui.theme.HabitSenseTheme
import com.azizov.habitsense.ui.today.TodayScreen
import com.azizov.habitsense.ui.today.TodayViewModel
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugDayScreenInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var database: HabitSenseDatabase
    private lateinit var repository: DailyDataRepository

    private val today: String
        get() = DateStringUtils.format(LocalDate.now())

    private val yesterday: String
        get() = DateStringUtils.plusDays(today, -1)

    private val tomorrow: String
        get() = DateStringUtils.plusDays(today, 1)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, HabitSenseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = DailyDataRepository(
            habitDao = database.habitDao(),
            habitLogDao = database.habitLogDao(),
            moodLogDao = database.moodLogDao(),
            expenseLogDao = database.expenseLogDao(),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun setDebugContent(
        onBack: () -> Unit = {},
        viewModel: DebugDayViewModel? = null,
    ): DebugDayViewModel {
        val vm = viewModel ?: DebugDayViewModel(repository)
        compose.setContent {
            HabitSenseTheme {
                DebugDayScreen(onBack = onBack, viewModel = vm)
            }
        }
        return vm
    }

    private fun emptyEditableText(): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))

    private fun waitForDebugForm() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("debug_created_on").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    @Test
    fun opensOnTodayAndBackNotifies() {
        val backCount = AtomicInteger(0)
        setDebugContent(onBack = { backCount.incrementAndGet() })

        compose.onNodeWithTag("debug_date").assertTextEquals(today)
        compose.onNodeWithTag("debug_back").performClick()
        compose.waitForIdle()

        assertEquals(1, backCount.get())
        runBlocking {
            assertTrue(repository.observeHabits().first().isEmpty())
            assertTrue(repository.observeMoodLogs(yesterday, tomorrow).first().isEmpty())
            assertTrue(repository.observeExpenses(yesterday, tomorrow).first().isEmpty())
        }
    }

    @Test
    fun arrowsMoveTheSelectedDay() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("debug_date").assertTextEquals(yesterday)

        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("debug_date").assertTextEquals(today)

        runBlocking {
            assertTrue(repository.observeHabits().first().isEmpty())
        }
    }

    @Test
    fun todayButtonReturnsToToday() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_jump_today").assertDoesNotExist()
        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("debug_date").assertTextEquals(DateStringUtils.plusDays(today, -2))

        compose.onNodeWithTag("debug_jump_today").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("debug_date").assertTextEquals(today)
        compose.onNodeWithTag("debug_jump_today").assertDoesNotExist()
    }

    @Test
    fun habitCreatedTodayIsHiddenYesterday() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("habit_name").performTextReplacement("Read")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        val habitId = runBlocking {
            repository.observeHabits().first().single { it.name == "Read" }.id
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("habit_$habitId").assertIsOff()

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No habits this day").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Read").assertDoesNotExist()

        runBlocking {
            val habits = repository.observeHabits().first()
            assertEquals(1, habits.size)
            assertEquals("Read", habits[0].name)
            assertEquals(today, habits[0].createdAtDateString)
            assertTrue(repository.observeHabitLogs(yesterday, today).first().isEmpty())
        }
    }

    @Test
    fun earlierCreationDateIsVisibleOnThatDayAndOnToday() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithTag("habit_name").performTextReplacement("Walk")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        val habitId = runBlocking {
            repository.observeHabits().first().single { it.name == "Walk" }.id
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("habit_$habitId").assertIsOff()

        runBlocking {
            assertEquals(yesterday, repository.observeHabits().first().single().createdAtDateString)
        }
    }

    @Test
    fun toggleWritesOnlyTheSelectedDay() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithTag("habit_name").performTextReplacement("Walk")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        val habitId = runBlocking {
            repository.observeHabits().first().single { it.name == "Walk" }.id
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("habit_$habitId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("habit_$habitId").assertIsOn()

        runBlocking {
            val yesterdayLogs = repository.observeHabitLogs(yesterday, yesterday).first()
            assertEquals(1, yesterdayLogs.size)
            assertTrue(yesterdayLogs[0].completed)
            assertTrue(repository.observeHabitLogs(today, today).first().isEmpty())
        }

        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("habit_$habitId").assertIsOff()

        compose.onNodeWithTag("habit_$habitId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("habit_$habitId").assertIsOn()

        runBlocking {
            val todayLogs = repository.observeHabitLogs(today, today).first()
            assertEquals(1, todayLogs.size)
            assertTrue(todayLogs[0].completed)
            val yesterdayLogs = repository.observeHabitLogs(yesterday, yesterday).first()
            assertTrue(yesterdayLogs[0].completed)
        }

        compose.onNodeWithTag("habit_$habitId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("habit_$habitId").assertIsOff()

        runBlocking {
            val todayLogs = repository.observeHabitLogs(today, today).first()
            assertEquals(1, todayLogs.size)
            assertFalse(todayLogs[0].completed)
        }
    }

    @Test
    fun moodStaysOnItsDay() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithText("4").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("4").assertIsSelected()

        runBlocking {
            assertEquals(4, repository.observeMoodLogs(today, today).first().single().mood)
        }

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithText("4").assertIsNotSelected()

        compose.onNodeWithText("2").performClick()
        compose.waitForIdle()

        runBlocking {
            assertEquals(2, repository.observeMoodLogs(yesterday, yesterday).first().single().mood)
            assertEquals(4, repository.observeMoodLogs(today, today).first().single().mood)
        }

        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithText("4").assertIsSelected()
    }

    @Test
    fun commaExpenseSavesOnTheSelectedDayAndDeleteRemovesIt() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_previous_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithTag("expense_amount").performScrollTo()
        compose.onNodeWithTag("expense_amount").performTextReplacement("12,50")
        compose.onNodeWithTag("expense_note").performScrollTo()
        compose.onNodeWithTag("expense_note").performTextReplacement("coffee")
        compose.onNodeWithTag("save_expense").performScrollTo()
        compose.onNodeWithTag("save_expense").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Delete expense").fetchSemanticsNodes().isNotEmpty()
        }

        val formatted = runBlocking {
            val amount = repository.observeExpenses(yesterday, yesterday).first().single().amount
            String.format(Locale.getDefault(), "%.2f", amount)
        }
        compose.onNodeWithText(formatted).assertExists()
        compose.onNodeWithText("coffee").assertExists()

        runBlocking {
            val yesterdayExpenses = repository.observeExpenses(yesterday, yesterday).first()
            assertEquals(1, yesterdayExpenses.size)
            assertEquals(12.5, yesterdayExpenses[0].amount, 0.001)
            assertEquals("coffee", yesterdayExpenses[0].note)
            assertTrue(repository.observeExpenses(today, today).first().isEmpty())
        }

        compose.onNodeWithContentDescription("Delete expense").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(formatted).assertDoesNotExist()

        runBlocking {
            assertTrue(repository.observeExpenses(yesterday, tomorrow).first().isEmpty())
        }
    }

    @Test
    fun invalidCreationDateInsertsNothing() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_created_on").performTextReplacement("2026-13-40")
        compose.onNodeWithTag("habit_name").performTextReplacement("Read")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Use YYYY-MM-DD").assertExists()

        runBlocking {
            assertTrue(repository.observeHabits().first().isEmpty())
        }
    }

    @Test
    fun blankNameShowsRepositoryError() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("habit_name").performTextReplacement("   ")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Habit name must not be blank").assertExists()

        runBlocking {
            assertTrue(repository.observeHabits().first().isEmpty())
        }
    }

    @Test
    fun arrowDropsUnsavedDrafts() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("habit_name").performTextReplacement("Read")
        compose.onNodeWithTag("expense_amount").performTextReplacement("8")
        compose.onNodeWithTag("expense_note").performTextReplacement("x")
        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        compose.onNodeWithTag("debug_date").assertTextEquals(tomorrow)
        compose.onNodeWithTag("debug_created_on").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(tomorrow)),
        )
        compose.onNodeWithTag("habit_name").assert(emptyEditableText())
        compose.onNodeWithTag("expense_amount").assert(emptyEditableText())
        compose.onNodeWithTag("expense_note").assert(emptyEditableText())

        runBlocking {
            assertTrue(repository.observeHabits().first().isEmpty())
            assertTrue(repository.observeExpenses(yesterday, tomorrow).first().isEmpty())
        }
    }

    @Test
    fun futureCreationDateHidesHabitUntilThatDay() {
        setDebugContent()
        waitForDebugForm()

        compose.onNodeWithTag("debug_created_on").performTextReplacement(tomorrow)
        compose.onNodeWithTag("habit_name").performTextReplacement("Later")
        compose.onNodeWithTag("add_habit").performClick()
        compose.waitForIdle()

        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No habits this day").fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            assertEquals(1, repository.observeHabits().first().size)
        }

        compose.onNodeWithTag("debug_next_day").performClick()
        compose.waitForIdle()
        waitForDebugForm()

        val habitId = runBlocking {
            repository.observeHabits().first().single { it.name == "Later" }.id
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("habit_$habitId").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun entryButtonHiddenWhenCallbackNull() {
        val todayVm = TodayViewModel(repository)
        compose.setContent {
            HabitSenseTheme {
                TodayScreen(onOpenDebug = null, viewModel = todayVm)
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Habits").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Debug day").assertDoesNotExist()
    }

    @Test
    fun entryButtonInvokesCallback() {
        val opened = AtomicBoolean(false)
        val todayVm = TodayViewModel(repository)
        compose.setContent {
            HabitSenseTheme {
                TodayScreen(onOpenDebug = { opened.set(true) }, viewModel = todayVm)
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Debug day").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Debug day").performClick()
        compose.waitForIdle()
        assertTrue(opened.get())
    }
}