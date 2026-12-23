/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.os.SystemClock
import com.freefall.android.agent.SETTLE_CAP_MS
import com.freefall.android.agent.SETTLE_QUIET_MS
import com.freefall.android.agent.ScreenObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

class AndroidScreenObserver(
    private val bridge: AccessibilityBridge,
    private val screenshotHelper: ScreenshotHelper,
    private val bgContext: CoroutineContext,
    private val blockedPackagesProvider: () -> Set<String> = { emptySet() },
    private val beforeScreenshot: (suspend () -> Unit)? = null,
    private val afterScreenshot: (() -> Unit)? = null,
) : ScreenObserver {

    override suspend fun currentTable(): ElementTable? = bridge.state.value.table

    override suspend fun refreshTable(): ElementTable? {
        val service = bridge.currentService() ?: return bridge.state.value.table
        return withContext(bgContext) {
            service.extractNowOnBackground()
        }
    }

    override suspend fun waitForSettle(quietMs: Long, capMs: Long) {
        val quiet = quietMs.coerceAtLeast(50L)
        val cap = capMs.coerceAtLeast(quiet)
        val start = SystemClock.elapsedRealtime()
        withTimeoutOrNull(cap) {
            bridge.state.collectLatest { snap ->
                val elapsedSinceEvent = (SystemClock.elapsedRealtime() - snap.lastEventElapsedMs).coerceAtLeast(0L)
                val remainingQuiet = (quiet - elapsedSinceEvent).coerceAtLeast(0L)
                if (remainingQuiet > 0L) {
                    delay(remainingQuiet)
                }
                val totalElapsed = SystemClock.elapsedRealtime() - start
                if (totalElapsed >= 0L) {
                    // Events stayed quiet for quietMs; exit waitForSettle
                    throw SettleCompleteSignal()
                }
            }
        }
    }

    override suspend fun captureScreenshot(zoom: Boolean): ByteArray? {
        val service = bridge.currentService() ?: return null
        return when (
            val outcome = screenshotHelper.capture(
                service = service,
                zoom = zoom,
                beforeCapture = beforeScreenshot,
                afterCapture = afterScreenshot,
            )
        ) {
            is ScreenshotOutcome.Success -> outcome.frame.jpegBytes
            is ScreenshotOutcome.Failure -> {
                bridge.reportError(outcome.message)
                null
            }
        }
    }

    override fun isAppBlocked(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return packageName.lowercase() in blockedPackagesProvider()
    }

    private class SettleCompleteSignal : Throwable(null, null, false, false)
}
