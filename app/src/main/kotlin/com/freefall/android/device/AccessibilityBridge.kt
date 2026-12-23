/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

data class AccessibilitySnapshotState(
    val serviceConnected: Boolean = false,
    val activePackage: String = "",
    val activeAppLabel: String = "",
    val table: ElementTable? = null,
    val lastEventElapsedMs: Long = 0L,
    val lastError: String? = null,
)

/**
 * Event-driven bridge between FreefallAccessibilityService and the rest of the single-process app.
 */
class AccessibilityBridge {
    private val _state = MutableStateFlow(AccessibilitySnapshotState())
    val state: StateFlow<AccessibilitySnapshotState> = _state.asStateFlow()

    private val _emergencyStopEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val emergencyStopEvents: SharedFlow<String> = _emergencyStopEvents.asSharedFlow()

    private val _userTakeoverEvents = MutableSharedFlow<Long>(extraBufferCapacity = 4)
    val userTakeoverEvents: SharedFlow<Long> = _userTakeoverEvents.asSharedFlow()

    @Volatile
    private var serviceRef: WeakReference<FreefallAccessibilityService>? = null

    private val lastTrimSeq = AtomicLong(0)

    internal fun attachService(service: FreefallAccessibilityService) {
        serviceRef = WeakReference(service)
        _state.value = _state.value.copy(serviceConnected = true, lastError = null)
    }

    internal fun detachService() {
        serviceRef = null
        _state.value = _state.value.copy(serviceConnected = false)
    }

    fun currentService(): FreefallAccessibilityService? = serviceRef?.get()

    internal fun onAccessibilityActivity(elapsedMs: Long) {
        _state.value = _state.value.copy(lastEventElapsedMs = elapsedMs)
    }

    internal fun updateTable(table: ElementTable) {
        _state.value = _state.value.copy(
            serviceConnected = true,
            activePackage = table.packageName.ifBlank { _state.value.activePackage },
            activeAppLabel = table.appLabel.ifBlank { _state.value.activeAppLabel },
            table = table,
            lastError = null,
        )
    }

    internal fun reportError(message: String) {
        _state.value = _state.value.copy(lastError = message)
    }

    internal fun emitEmergencyStop(reason: String) {
        _emergencyStopEvents.tryEmit(reason)
    }

    internal fun emitUserTakeover() {
        _userTakeoverEvents.tryEmit(SystemClock.elapsedRealtime())
    }

    fun requestRefresh() {
        serviceRef?.get()?.requestTreeExtraction()
    }

    fun onTrimMemory(level: Int) {
        lastTrimSeq.incrementAndGet()
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            serviceRef?.get()?.clearTransientCaches()
        }
    }
}
