/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.overlay

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.freefall.android.FreefallApplication
import com.freefall.android.MainActivity

const val ACTION_STOP_AGENT = "com.freefall.android.ACTION_STOP_AGENT"
private const val CHANNEL_ID = "freefall_agent_status"
private const val ROUTINE_CHANNEL_ID = "freefall_routine_alerts"
private const val NOTIFICATION_ID = 4101
private const val ROUTINE_NOTIFICATION_ID = 4102

class AgentNotificationHelper(private val context: Context) {

    fun ensureChannel() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Freefall Active Agent",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows when Freefall is running and provides a quick Stop action."
            }
            nm.createNotificationChannel(channel)
        }
        if (nm.getNotificationChannel(ROUTINE_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                ROUTINE_CHANNEL_ID,
                "Scheduled Routines",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Alerts when an alarm-scheduled Freefall routine triggers."
            }
            nm.createNotificationChannel(channel)
        }
    }

    fun showActive(taskSummary: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel()

        val stopIntent = Intent(context, AgentStopReceiver::class.java).setAction(ACTION_STOP_AGENT)
        val stopPending = PendingIntent.getBroadcast(
            context,
            100,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(com.freefall.android.R.drawable.ic_qs_freefall)
            .setContentTitle("Freefall is active")
            .setContentText(taskSummary.ifBlank { "Operating screen…" })
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(com.freefall.android.R.drawable.ic_stop, "STOP", stopPending)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    fun showRoutineAlert(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel()
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPending = PendingIntent.getActivity(
            context,
            102,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, ROUTINE_CHANNEL_ID)
            .setSmallIcon(com.freefall.android.R.drawable.ic_qs_freefall)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openPending)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(ROUTINE_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    fun dismiss() {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        } catch (_: Throwable) {
        }
    }
}

class AgentStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_STOP_AGENT) {
            val app = context.applicationContext as? FreefallApplication ?: return
            app.container.requestEmergencyStop("Stopped from notification")
        }
    }
}
