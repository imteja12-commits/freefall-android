/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

enum class AppScreen {
    HOME,
    SETTINGS,
    SETUP,
}

enum class HomeTab(val label: String) {
    LIVE("Live"),
    ROUTINES("Routines"),
    TREE("Screen"),
}

@Immutable
data class PermissionSnapshot(
    val accessibilityEnabled: Boolean = false,
    val overlayEnabled: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val microphoneEnabled: Boolean = false,
    val exactAlarmsAllowed: Boolean = true,
    val ignoringBatteryOptimizations: Boolean = false,
    val onDeviceSpeechAvailable: Boolean = false,
)

@Composable
fun rememberMotionDurationMs(normalMs: Int = 200): Int {
    val context = LocalContext.current
    return remember(context, normalMs) {
        readMotionDurationMs(context, normalMs)
    }
}

fun readMotionDurationMs(context: Context, normalMs: Int = 200): Int {
    val scale = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }.getOrDefault(1f)
    return if (scale <= 0f) 0 else (normalMs * scale).toInt().coerceIn(0, 250)
}
