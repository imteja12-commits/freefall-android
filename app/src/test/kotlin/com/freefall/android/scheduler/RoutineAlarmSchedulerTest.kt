/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.scheduler

import com.freefall.android.data.SavedRoutine
import com.freefall.android.data.TaskHistoryStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Calendar
import java.util.TimeZone

class RoutineAlarmSchedulerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun calculatesExactOneShotAndRepeatingAlarmTimes() {
        val utc = TimeZone.getTimeZone("UTC")
        // Friday 2026-12-25 18:00:00 UTC
        val fridayEvening = Calendar.getInstance(utc).apply {
            set(2026, Calendar.DECEMBER, 25, 18, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Same-day later (20:30) triggers today
        val sameDayTrigger = RoutineTimeCalculator.computeNextTriggerMillis(
            hour = 20,
            minute = 30,
            daysOfWeek = emptySet(),
            nowMillis = fridayEvening,
            timeZone = utc,
        )
        val calSame = Calendar.getInstance(utc).apply { timeInMillis = sameDayTrigger }
        assertEquals(25, calSame.get(Calendar.DAY_OF_MONTH))
        assertEquals(20, calSame.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, calSame.get(Calendar.MINUTE))

        // Past time (08:00) for one-shot rolls to Saturday 26th
        val tomorrowTrigger = RoutineTimeCalculator.computeNextTriggerMillis(
            hour = 8,
            minute = 0,
            daysOfWeek = emptySet(),
            nowMillis = fridayEvening,
            timeZone = utc,
        )
        val calTom = Calendar.getInstance(utc).apply { timeInMillis = tomorrowTrigger }
        assertEquals(26, calTom.get(Calendar.DAY_OF_MONTH))
        assertEquals(8, calTom.get(Calendar.HOUR_OF_DAY))

        // Weekday repeat on Friday evening jumps to Monday 28th
        val weekdays = setOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
        )
        val nextWeekday = RoutineTimeCalculator.computeNextTriggerMillis(
            hour = 9,
            minute = 15,
            daysOfWeek = weekdays,
            nowMillis = fridayEvening,
            timeZone = utc,
        )
        val calMon = Calendar.getInstance(utc).apply { timeInMillis = nextWeekday }
        assertEquals(Calendar.MONDAY, calMon.get(Calendar.DAY_OF_WEEK))
        assertEquals(28, calMon.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, calMon.get(Calendar.HOUR_OF_DAY))
        assertEquals(15, calMon.get(Calendar.MINUTE))
    }

    @Test
    fun formatsAlarmScheduleStringsCleanly() {
        val daily = SavedRoutine(
            id = "r1",
            title = "Morning Brief",
            commandText = "Open Gmail",
            hour = 7,
            minute = 5,
            daysOfWeek = setOf(
                Calendar.SUNDAY,
                Calendar.MONDAY,
                Calendar.TUESDAY,
                Calendar.WEDNESDAY,
                Calendar.THURSDAY,
                Calendar.FRIDAY,
                Calendar.SATURDAY,
            ),
            enabled = true,
        )
        assertEquals("7:05 AM", RoutineTimeCalculator.formatTime12Hour(7, 5))
        assertEquals("Every day", RoutineTimeCalculator.formatDaysSummary(daily.daysOfWeek))
        assertEquals("7:05 AM · Every day", RoutineTimeCalculator.formatScheduleSummary(daily))
    }

    @Test
    fun storesUpsertsTogglesAndMarksRoutines() = runTest {
        val store = TaskHistoryStore(File(tempFolder.root, "routines.json"))
        val oneShot = store.upsertRoutine(
            id = null,
            title = "Check calendar",
            commandText = "open Calendar",
            hour = 19,
            minute = 45,
            daysOfWeek = emptySet(),
            enabled = true,
        )
        assertNotNull(oneShot)
        assertEquals(1, store.snapshot.value.routines.size)
        assertTrue(store.snapshot.value.routines.single().enabled)

        store.markRoutineExecuted(oneShot!!.id, "done", disableAfterOneShot = true)
        assertFalse(store.snapshot.value.routines.single().enabled)
        assertEquals("done", store.snapshot.value.routines.single().lastRunStatus)

        store.setRoutineEnabled(oneShot.id, true)
        assertTrue(store.snapshot.value.routines.single().enabled)

        store.deleteRoutine(oneShot.id)
        assertTrue(store.snapshot.value.routines.isEmpty())
    }
}
