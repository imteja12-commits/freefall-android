/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.freefall.android.agent.AgentStatus
import com.freefall.android.agent.AgentUiState
import com.freefall.android.agent.OverlayHighlighter
import com.freefall.android.device.AccessibilityBridge
import com.freefall.android.device.Bounds
import com.freefall.android.safety.ConfirmationPrompter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

private const val CONFIRM_TIMEOUT_MS = 60_000L

/**
 * Manages the plain-View floating bubble, quick type/live command bar, step card,
 * confirmation card, and Preview/Guide target highlights over external apps.
 */
class OverlayManager(
    private val context: Context,
    private val bridge: AccessibilityBridge,
    private val onHoldTalkStart: () -> Unit,
    private val onHoldTalkEnd: () -> Unit,
    private val onStopRequested: () -> Unit,
    private val onSubmitText: (String) -> Unit = {},
    private val onToggleLive: () -> Unit = {},
    private val onOpenApp: () -> Unit = {},
) : OverlayHighlighter, ConfirmationPrompter {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(WindowManager::class.java)

    private var bubbleView: FloatingBubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var quickCommandView: QuickCommandOverlayView? = null
    private var stepCardView: StepCardView? = null
    private var stepCardParams: WindowManager.LayoutParams? = null
    private var confirmCardView: ConfirmCardView? = null
    private var highlightView: TargetHighlightOverlayView? = null

    private val pendingConfirm = AtomicReference<CompletableDeferred<Boolean>?>(null)

    @Volatile
    private var hiddenForScreenshot = false

    @Volatile
    private var liveVoiceActive = false

    fun hasOverlayAccess(): Boolean =
        bridge.currentService() != null || Settings.canDrawOverlays(context)

    fun setLiveMode(active: Boolean) {
        liveVoiceActive = active
        mainHandler.post {
            bubbleView?.applyStatus(lastAgentStatus, isLive = active)
            quickCommandView?.updateLiveState(active)
        }
    }

    private var lastAgentStatus: AgentStatus = AgentStatus.IDLE

    fun showBubble() {
        mainHandler.post {
            if (!hasOverlayAccess()) return@post
            ensureBubbleAttached()
            bubbleView?.visibility = if (hiddenForScreenshot) View.INVISIBLE else View.VISIBLE
            bubbleView?.applyStatus(lastAgentStatus, isLive = liveVoiceActive)
        }
    }

    fun hideAll() {
        mainHandler.post {
            pendingConfirm.getAndSet(null)?.complete(false)
            detachView(quickCommandView)
            quickCommandView = null
            detachView(confirmCardView)
            confirmCardView = null
            detachView(stepCardView)
            stepCardView = null
            detachView(highlightView)
            highlightView = null
            detachView(bubbleView)
            bubbleView = null
        }
    }

    fun toggleQuickCommandBar() {
        mainHandler.post {
            if (!hasOverlayAccess()) return@post
            if (quickCommandView != null) {
                detachView(quickCommandView)
                quickCommandView = null
                return@post
            }
            val bar = QuickCommandOverlayView(
                context = overlayContext(),
                onSubmitText = { text ->
                    detachView(quickCommandView)
                    quickCommandView = null
                    onSubmitText(text)
                },
                onToggleLive = onToggleLive,
                onOpenApp = {
                    detachView(quickCommandView)
                    quickCommandView = null
                    onOpenApp()
                },
                onClose = {
                    detachView(quickCommandView)
                    quickCommandView = null
                },
            )
            bar.updateLiveState(liveVoiceActive)
            val lp = WindowManager.LayoutParams(
                screenWidthPx() - OverlayPalette.dp(context, 32),
                WindowManager.LayoutParams.WRAP_CONTENT,
                resolveOverlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = OverlayPalette.dp(context, 64)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            }
            val added = try { windowManager?.addView(bar, lp); windowManager != null } catch (_: Throwable) { false }
            if (added) {
                quickCommandView = bar
            }
        }
    }

    fun updateState(ui: AgentUiState) {
        lastAgentStatus = ui.status
        mainHandler.post {
            if (!hasOverlayAccess()) return@post
            val active = ui.status != AgentStatus.IDLE || ui.spokenOrStatusMessage.isNotBlank() || liveVoiceActive
            if (bubbleView != null || active) {
                ensureBubbleAttached()
                bubbleView?.applyStatus(ui.status, isLive = liveVoiceActive)
            }

            if (ui.status == AgentStatus.IDLE && ui.errorMessage == null && ui.spokenOrStatusMessage.isBlank() && !liveVoiceActive) {
                detachView(stepCardView)
                stepCardView = null
            } else {
                val label = when {
                    ui.status == AgentStatus.LISTENING -> if (liveVoiceActive) "Freefall Live · Listening" else "Listening"
                    ui.status == AgentStatus.THINKING -> "Thinking (turn ${ui.turn}/${ui.maxTurns})"
                    ui.status == AgentStatus.ACTING -> "Acting (turn ${ui.turn}/${ui.maxTurns})"
                    ui.status == AgentStatus.WAITING_CONFIRMATION -> "Waiting for approval"
                    ui.status == AgentStatus.PAUSED -> "Paused"
                    ui.status == AgentStatus.ERROR -> "Attention"
                    liveVoiceActive -> "Freefall Live · Ready"
                    else -> "Freefall"
                }
                val detail = ui.errorMessage
                    ?: ui.steps.lastOrNull()?.text
                    ?: ui.spokenOrStatusMessage.ifBlank { ui.currentTask.ifBlank { if (liveVoiceActive) "Speak your next request…" else "" } }
                val showStop = liveVoiceActive ||
                    ui.status == AgentStatus.THINKING ||
                    ui.status == AgentStatus.ACTING ||
                    ui.status == AgentStatus.WAITING_CONFIRMATION
                if (detail.isNotBlank() || showStop) {
                    showOrUpdateStepCard(label, detail, showStop, avoidBounds = ui.highlightedBounds)
                }
            }
        }
    }

    override fun showPreviewTarget(bounds: Bounds?, label: String, isGuide: Boolean) {
        mainHandler.post {
            if (!hasOverlayAccess()) return@post
            if (bounds == null) {
                detachView(highlightView)
                highlightView = null
                return@post
            }
            val overlay = highlightView ?: TargetHighlightOverlayView(overlayContext()).also { view ->
                highlightView = view
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    resolveOverlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                )
                try { windowManager?.addView(view, lp) } catch (_: Throwable) {}
            }
            overlay.visibility = if (hiddenForScreenshot) View.INVISIBLE else View.VISIBLE
            overlay.showTarget(bounds, label, isGuide)
            repositionCardsAwayFrom(bounds)
        }
    }

    override fun clearHighlight() {
        mainHandler.post {
            detachView(highlightView)
            highlightView = null
        }
    }

    override suspend fun confirm(actionDescription: String, reason: String): Boolean {
        if (!hasOverlayAccess()) return false
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirm.getAndSet(deferred)?.complete(false)

        mainHandler.post {
            val view = ConfirmCardView(overlayContext()) { approved ->
                pendingConfirm.getAndSet(null)?.complete(approved)
                detachView(confirmCardView)
                confirmCardView = null
            }
            view.bind(actionDescription, reason)
            detachView(confirmCardView)
            confirmCardView = view
            val lp = WindowManager.LayoutParams(
                screenWidthPx() - OverlayPalette.dp(context, 32),
                WindowManager.LayoutParams.WRAP_CONTENT,
                resolveOverlayType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = OverlayPalette.dp(context, 28)
            }
            val added = try { windowManager?.addView(view, lp); windowManager != null } catch (_: Throwable) { false }
            if (!added) {
                pendingConfirm.getAndSet(null)?.complete(false)
                confirmCardView = null
            }
        }

        val answer = withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
            deferred.await()
        } ?: false

        mainHandler.post {
            detachView(confirmCardView)
            confirmCardView = null
        }
        return answer
    }

    fun hideForScreenshot() {
        hiddenForScreenshot = true
        mainHandler.post {
            bubbleView?.visibility = View.INVISIBLE
            quickCommandView?.visibility = View.INVISIBLE
            stepCardView?.visibility = View.INVISIBLE
            confirmCardView?.visibility = View.INVISIBLE
            highlightView?.visibility = View.INVISIBLE
        }
    }

    fun restoreAfterScreenshot() {
        hiddenForScreenshot = false
        mainHandler.post {
            bubbleView?.visibility = View.VISIBLE
            quickCommandView?.visibility = View.VISIBLE
            stepCardView?.visibility = View.VISIBLE
            confirmCardView?.visibility = View.VISIBLE
            highlightView?.visibility = View.VISIBLE
        }
    }

    private fun overlayContext(): Context = bridge.currentService() ?: context

    private fun resolveOverlayType(): Int =
        if (bridge.currentService() != null) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

    private fun ensureBubbleAttached() {
        if (bubbleView != null) return
        val view = FloatingBubbleView(
            context = overlayContext(),
            onHoldTalkStart = onHoldTalkStart,
            onHoldTalkEnd = onHoldTalkEnd,
            onTapIdle = { toggleQuickCommandBar() },
            onTapWhileActive = onStopRequested,
            onDragDelta = { dx, dy ->
                val lp = bubbleParams ?: return@FloatingBubbleView
                lp.x += dx
                lp.y += dy
                try { windowManager?.updateViewLayout(bubbleView, lp) } catch (_: Throwable) {}
            },
            onDragEnd = {
                val lp = bubbleParams ?: return@FloatingBubbleView
                val maxW = screenWidthPx()
                val size = OverlayPalette.dp(context, 56)
                lp.x = if (lp.x + size / 2 < maxW / 2) OverlayPalette.dp(context, 12) else (maxW - size - OverlayPalette.dp(context, 12))
                try { windowManager?.updateViewLayout(bubbleView, lp) } catch (_: Throwable) {}
            },
        )
        val lp = WindowManager.LayoutParams(
            OverlayPalette.dp(context, 56),
            OverlayPalette.dp(context, 56),
            resolveOverlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidthPx() - OverlayPalette.dp(context, 68)
            y = screenHeightPx() / 2
        }
        val added = try { windowManager?.addView(view, lp); windowManager != null } catch (_: Throwable) { false }
        if (added) {
            bubbleView = view
            bubbleParams = lp
        }
    }

    private fun showOrUpdateStepCard(
        title: String,
        detail: String,
        showStop: Boolean,
        avoidBounds: Bounds?,
    ) {
        val view = stepCardView ?: StepCardView(overlayContext(), onStopRequested).also { card ->
            stepCardView = card
            val lp = WindowManager.LayoutParams(
                screenWidthPx() - OverlayPalette.dp(context, 32),
                WindowManager.LayoutParams.WRAP_CONTENT,
                resolveOverlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = chooseVerticalGravity(avoidBounds) or Gravity.CENTER_HORIZONTAL
                y = OverlayPalette.dp(context, 24)
            }
            stepCardParams = lp
            try {
                windowManager?.addView(card, lp)
            } catch (_: Throwable) {
                stepCardView = null
                stepCardParams = null
                return
            }
        }
        view.visibility = if (hiddenForScreenshot) View.INVISIBLE else View.VISIBLE
        view.update(title, detail, showStop)
        repositionCardsAwayFrom(avoidBounds)
    }

    private fun repositionCardsAwayFrom(target: Bounds?) {
        val card = stepCardView ?: return
        val lp = stepCardParams ?: return
        val desiredGravity = chooseVerticalGravity(target) or Gravity.CENTER_HORIZONTAL
        if (lp.gravity != desiredGravity) {
            lp.gravity = desiredGravity
            try { windowManager?.updateViewLayout(card, lp) } catch (_: Throwable) {}
        }
    }

    private fun chooseVerticalGravity(target: Bounds?): Int {
        if (target == null) return Gravity.BOTTOM
        val h = screenHeightPx()
        return if (target.centerY > h / 2) Gravity.TOP else Gravity.BOTTOM
    }

    private fun detachView(view: View?) {
        if (view != null) {
            try { windowManager?.removeViewImmediate(view) } catch (_: Throwable) {}
        }
    }

    private fun screenWidthPx(): Int {
        val service: AccessibilityService? = bridge.currentService()
        if (service is com.freefall.android.device.FreefallAccessibilityService) {
            return service.screenDimensions().first
        }
        return context.resources.displayMetrics.widthPixels.coerceAtLeast(360)
    }

    private fun screenHeightPx(): Int {
        val service: AccessibilityService? = bridge.currentService()
        if (service is com.freefall.android.device.FreefallAccessibilityService) {
            return service.screenDimensions().second
        }
        return context.resources.displayMetrics.heightPixels.coerceAtLeast(640)
    }
}
