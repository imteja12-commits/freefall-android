/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.overlay

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.provider.Settings

internal object OverlayPalette {
    const val ACCENT = 0xFFFF6233.toInt()
    const val ACCENT_SOFT = 0x33FF6233
    const val ERROR_RED = 0xFFD93025.toInt()
    const val PAUSED_AMBER = 0xFFE37400.toInt()

    fun isDark(context: Context): Boolean {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    fun cardBackground(context: Context): Int =
        if (isDark(context)) 0xF01C1C20.toInt() else 0xF5FFFFFF.toInt()

    fun cardStroke(context: Context): Int =
        if (isDark(context)) 0xFF3F3F46.toInt() else 0xFFD4D4D8.toInt()

    fun textPrimary(context: Context): Int =
        if (isDark(context)) 0xFFF4F4F5.toInt() else 0xFF111113.toInt()

    fun textSecondary(context: Context): Int =
        if (isDark(context)) 0xFFA1A1AA.toInt() else 0xFF52525B.toInt()

    fun bubbleIdleFill(context: Context): Int =
        if (isDark(context)) 0xF027272A.toInt() else 0xF5FFFFFF.toInt()

    fun cancelButtonBg(context: Context): Int =
        if (isDark(context)) 0xFF2E2E34.toInt() else 0xFFE4E4E7.toInt()

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    fun dpF(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun animDurationMs(context: Context, normalMs: Long = 180L): Long {
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return if (scale <= 0f) 0L else (normalMs * scale).toLong().coerceIn(0L, 250L)
    }
}
