/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import com.freefall.android.FreefallApplication
import com.freefall.android.data.SavedRoutine
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

const val ACTION_RUN_SCHEDULED_ROUTINE = "com.freefall.android.ACTION_RUN_SCHEDULED_ROUTINE"
const val EXTRA_ROUTINE_ID = "extra_routine_id"

object RoutineTimeCalculator {

    fun computeNextTriggerMillis(
        hour: Int,
        minute: Int,
        daysOfWeek: Set<Int>,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val base = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (daysOfWeek.isEmpty()) {
            if (base.timeInMillis <= nowMillis + 1_000L) {
                base.add(Calendar.DAY_OF_YEAR, 1)
            }
            return base.timeInMillis
        }

        val validDays = daysOfWeek.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }.toSet()
        if (validDays.isEmpty()) {
            if (base.timeInMillis <= nowMillis + 1_000L) {
                base.add(Calendar.DAY_OF_YEAR, 1)
            }
            return base.timeInMillis
        }

        for (offsetDays in 0..7) {
            val candidate = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offsetDays)
            }
            val dow = candidate.get(Calendar.DAY_OF_WEEK)
            if (dow in validDays && candidate.timeInMillis > nowMillis + 1_000L) {
                return candidate.timeInMillis
            }
        }
        return base.apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    }

    fun formatTime12Hour(hour: Int, minute: Int): String {
        val amPm = if (hour < 12) "AM" else "PM"
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        return String.format(Locale.US, "%d:%02d %s", h12, minute, amPm)
    }

    fun formatDaysSummary(daysOfWeek: Set<Int>): String {
        if (daysOfWeek.isEmpty()) return "Once"
        val allDays = setOf(
            Calendar.SUNDAY,
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
            Calendar.SATURDAY,
        )
        if (daysOfWeek.containsAll(allDays)) return "Every day"
        val weekdays = setOf(
            Calendar.MONDAY,
            Calendar.TUESDAY,
            Calendar.WEDNESDAY,
            Calendar.THURSDAY,
            Calendar.FRIDAY,
        )
        if (daysOfWeek == weekdays) return "Weekdays"
        val weekend = setOf(Calendar.SATURDAY, Calendar.SUNDAY)
        if (daysOfWeek == weekend) return "Weekends"

        val ordered = listOf(
            Calendar.MONDAY to "Mon",
            Calendar.TUESDAY to "Tue",
            Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu",
            Calendar.FRIDAY to "Fri",
            Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun",
        )
        return ordered.filter { it.first in daysOfWeek }.joinToString(", ") { it.second }
    }

    fun formatScheduleSummary(routine: SavedRoutine): String {
        val h = routine.hour ?: return "Quick shortcut (manual)"
        val m = routine.minute ?: 0
        val time = formatTime12Hour(h, m)
        val days = formatDaysSummary(routine.daysOfWeek)
        return if (routine.enabled) "$time · $days" else "$time · $days (Off)"
    }
}

class RoutineAlarmScheduler(private val context: Context) {

    private val alarmManager = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExactAlarms(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return alarmManager?.canScheduleExactAlarms() == true
    }

    fun scheduleRoutine(routine: SavedRoutine): Long? {
        cancelRoutine(routine.id)
        val hour = routine.hour ?: return null
        val minute = routine.minute ?: return null
        if (!routine.enabled) return null

        val am = alarmManager ?: return null
        val triggerAtMillis = RoutineTimeCalculator.computeNextTriggerMillis(
            hour = hour,
            minute = minute,
            daysOfWeek = routine.daysOfWeek,
            nowMillis = System.currentTimeMillis(),
        )
        val pending = pendingIntentFor(routine.id, PendingIntent.FLAG_UPDATE_CURRENT)

        try {
            if (canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
        }
        return triggerAtMillis
    }

    fun cancelRoutine(routineId: String) {
        val existing = PendingIntent.getBroadcast(
            context,
            requestCodeFor(routineId),
            Intent(context, RoutineAlarmReceiver::class.java)
                .setAction(ACTION_RUN_SCHEDULED_ROUTINE)
                .putExtra(EXTRA_ROUTINE_ID, routineId),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        alarmManager?.cancel(existing)
        existing.cancel()
    }

    fun rescheduleAll(routines: List<SavedRoutine>) {
        routines.forEach { routine ->
            if (routine.enabled && routine.hour != null && routine.minute != null) {
                scheduleRoutine(routine)
            } else {
                cancelRoutine(routine.id)
            }
        }
    }

    private fun pendingIntentFor(routineId: String, flags: Int): PendingIntent {
        val intent = Intent(context, RoutineAlarmReceiver::class.java)
            .setAction(ACTION_RUN_SCHEDULED_ROUTINE)
            .putExtra(EXTRA_ROUTINE_ID, routineId)
        return PendingIntent.getBroadcast(
            context,
            requestCodeFor(routineId),
            intent,
            flags or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun requestCodeFor(routineId: String): Int =
        (routineId.hashCode() and 0x7FFFFFFF).coerceAtLeast(1000)
}

class RoutineAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as? FreefallApplication ?: return
        val container = app.container
        val action = intent?.action ?: return

        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) {
            container.routineAlarmScheduler.rescheduleAll(container.historyStore.snapshot.value.routines)
            return
        }

        if (action != ACTION_RUN_SCHEDULED_ROUTINE) return
        val routineId = intent.getStringExtra(EXTRA_ROUTINE_ID) ?: return
        val pendingResult = goAsync()

        val pm = context.getSystemService(PowerManager::class.java)
        val wakeLock = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "freefall:routine")?.apply {
                acquire(20_000L)
            }
        }.getOrNull()

        container.appScope.launch {
            try {
                val routine = container.historyStore.snapshot.value.routines.firstOrNull { it.id == routineId }
                if (routine == null || !routine.enabled) return@launch

                // Immediately re-schedule next occurrence for repeating routines or disable one-shot routines
                if (routine.daysOfWeek.isEmpty()) {
                    container.historyStore.markRoutineExecuted(routineId, "triggered", disableAfterOneShot = true)
                    container.routineAlarmScheduler.cancelRoutine(routineId)
                } else {
                    container.routineAlarmScheduler.scheduleRoutine(routine)
                }

                if (container.isScreenLocked()) {
                    container.historyStore.markRoutineExecuted(routineId, "locked", disableAfterOneShot = false)
                    container.notificationHelper.showRoutineAlert(
                        title = "Scheduled: ${routine.title}",
                        body = "Unlock phone to run: ${routine.commandText}",
                    )
                    return@launch
                }

                container.notificationHelper.showRoutineAlert(
                    title = "Running routine: ${routine.title}",
                    body = routine.commandText,
                )
                container.submitTask(routine.commandText) { summary ->
                    container.appScope.launch {
                        container.historyStore.markRoutineExecuted(
                            id = routineId,
                            status = summary.status,
                            disableAfterOneShot = false,
                        )
                    }
                }
            } finally {
                try {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                } catch (_: Throwable) {
                }
                pendingResult.finish()
            }
        }
    }
}
