/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.freefall.android.FreefallApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

private const val TREE_DEBOUNCE_MS = 90L
private const val VOLUME_DOUBLE_PRESS_WINDOW_MS = 650L

/**
 * Single-process AccessibilityService: observes filtered UI events, builds numbered element
 * tables on one dedicated background thread, and handles double-volume-down emergency stop.
 */
@OptIn(FlowPreview::class)
class FreefallAccessibilityService : AccessibilityService() {

    private val treeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "freefall-ax-tree").apply { isDaemon = true }
    }
    private val treeDispatcher = treeExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + treeDispatcher)
    private val refreshRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val extractor = ElementExtractor()

    private var collectJob: Job? = null
    private var lastVolumeDownAtMs: Long = 0L

    @Volatile
    private var isAgentActing: Boolean = false

    private val bridge: AccessibilityBridge
        get() = (application as FreefallApplication).container.accessibilityBridge

    override fun onServiceConnected() {
        super.onServiceConnected()
        bridge.attachService(this)
        collectJob?.cancel()
        collectJob = scope.launch {
            refreshRequests
                .debounce(TREE_DEBOUNCE_MS)
                .collect {
                    extractNowInternal()
                }
        }
        requestTreeExtraction()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val now = SystemClock.elapsedRealtime()
        bridge.onAccessibilityActivity(now)

        if (event.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START && !isAgentActing) {
            bridge.emitUserTakeover()
        }

        val eventPkg = event.packageName?.toString().orEmpty()
        if (eventPkg == packageName && event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // Avoid tight feedback loop while our own debug viewer is foregrounded
            return
        }

        refreshRequests.tryEmit(Unit)
    }

    override fun onInterrupt() {
        // Required override; stop any ongoing agent activity cleanly.
        bridge.emitEmergencyStop("Accessibility service interrupted")
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastVolumeDownAtMs in 1..VOLUME_DOUBLE_PRESS_WINDOW_MS) {
                lastVolumeDownAtMs = 0L
                bridge.emitEmergencyStop("Stopped by double Volume Down")
            } else {
                lastVolumeDownAtMs = now
            }
        }
        // Always return false so system volume keys still function normally.
        return false
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        bridge.detachService()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        bridge.detachService()
        collectJob?.cancel()
        scope.cancel()
        treeExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        clearTransientCaches()
    }

    fun setAgentActing(acting: Boolean) {
        isAgentActing = acting
    }

    fun requestTreeExtraction() {
        refreshRequests.tryEmit(Unit)
    }

    fun extractNowOnBackground(): ElementTable {
        return extractNowInternal()
    }

    internal fun clearTransientCaches() {
        (application as? FreefallApplication)?.container?.screenshotHelper?.clearCache()
    }

    private fun extractNowInternal(): ElementTable {
        val (w, h) = screenDimensions()
        val table = runCatching {
            extractor.extract(
                service = this,
                screenWidth = w,
                screenHeight = h,
                selfPackageName = packageName,
            )
        }.getOrElse { err ->
            bridge.reportError(err.message ?: "Failed to read screen elements")
            ElementTable(
                tableId = "err",
                seq = 0L,
                timestampMs = System.currentTimeMillis(),
                packageName = "",
                appLabel = "",
                screenWidth = w,
                screenHeight = h,
                elements = emptyList(),
            )
        }
        bridge.updateTable(table)
        return table
    }

    fun screenDimensions(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm: DisplayMetrics = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }
}
