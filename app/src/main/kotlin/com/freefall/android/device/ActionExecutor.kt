/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.freefall.android.agent.AgentCommand
import com.freefall.android.agent.ScrollDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

sealed interface ActionResult {
    data class Success(val summary: String) : ActionResult
    data class StaleTarget(val reason: String) : ActionResult
    data class Failed(val reason: String) : ActionResult
}

interface ActionExecutor {
    suspend fun execute(command: AgentCommand, table: ElementTable?): ActionResult
}

class AndroidActionExecutor(
    private val bridge: AccessibilityBridge,
    private val intentLauncher: IntentLauncher,
    private val deviceController: DeviceController,
    private val bgContext: CoroutineContext,
) : ActionExecutor {

    override suspend fun execute(command: AgentCommand, table: ElementTable?): ActionResult {
        val service = bridge.currentService()
        if (service == null && command.requiresAccessibilityService()) {
            return ActionResult.Failed("Accessibility service is not connected.")
        }

        return try {
            service?.setAgentActing(true)
            when (command) {
                is AgentCommand.PressElement -> performOnElement(service!!, table, command.id) { node, expected ->
                    val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    if (clicked) {
                        ActionResult.Success("Pressed #${expected.id}")
                    } else {
                        dispatchTap(service, expected.bounds.centerX, expected.bounds.centerY)
                    }
                }
                is AgentCommand.LongPressElement -> performOnElement(service!!, table, command.id) { node, expected ->
                    val ok = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    if (ok) {
                        ActionResult.Success("Long-pressed #${expected.id}")
                    } else {
                        dispatchLongPress(service, expected.bounds.centerX, expected.bounds.centerY)
                    }
                }
                is AgentCommand.TypeElement -> performOnElement(service!!, table, command.id) { node, expected ->
                    if (!node.isEditable) {
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, command.text)
                    }
                    val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    if (ok) {
                        ActionResult.Success("Typed into #${expected.id}")
                    } else {
                        ActionResult.Failed("Target #${expected.id} did not accept typed text.")
                    }
                }
                is AgentCommand.TypeFocused -> typeIntoFocused(service!!, command.text)
                is AgentCommand.TapPoint -> dispatchTap(service!!, command.x, command.y)
                is AgentCommand.SwipePoints -> dispatchSwipe(service!!, command.x1, command.y1, command.x2, command.y2, 280L)
                is AgentCommand.Scroll -> performScroll(service!!, table, command)
                is AgentCommand.Back -> globalAction(service!!, AccessibilityService.GLOBAL_ACTION_BACK, "Pressed Back")
                is AgentCommand.Home -> globalAction(service!!, AccessibilityService.GLOBAL_ACTION_HOME, "Went Home")
                is AgentCommand.Recents -> globalAction(service!!, AccessibilityService.GLOBAL_ACTION_RECENTS, "Opened Recents")
                is AgentCommand.Notifications -> globalAction(service!!, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened Notifications")
                is AgentCommand.Open -> intentLauncher.open(command.target).fold(
                    onSuccess = { ActionResult.Success(it) },
                    onFailure = { ActionResult.Failed(it.message ?: "Failed to open ${command.target}") },
                )
                is AgentCommand.Torch -> deviceController.setTorch(command.enabled).fold(
                    onSuccess = { ActionResult.Success(it) },
                    onFailure = { ActionResult.Failed(it.message ?: "Torch failed") },
                )
                is AgentCommand.Volume -> deviceController.adjustVolume(command.action).fold(
                    onSuccess = { ActionResult.Success(it) },
                    onFailure = { ActionResult.Failed(it.message ?: "Volume failed") },
                )
                is AgentCommand.WaitMs -> {
                    delay(command.ms.coerceIn(0L, 10_000L))
                    ActionResult.Success("Waited ${command.ms} ms")
                }
                is AgentCommand.Look -> ActionResult.Success("Look requested")
                is AgentCommand.Say -> ActionResult.Success(command.text)
                is AgentCommand.Done -> ActionResult.Success(command.summary)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ActionResult.Failed(t.message ?: "Action execution error")
        } finally {
            service?.setAgentActing(false)
        }
    }

    private fun AgentCommand.requiresAccessibilityService(): Boolean = when (this) {
        is AgentCommand.Open,
        is AgentCommand.Torch,
        is AgentCommand.Volume,
        is AgentCommand.WaitMs,
        is AgentCommand.Say,
        is AgentCommand.Done,
        -> false
        else -> true
    }

    private suspend fun performOnElement(
        service: FreefallAccessibilityService,
        table: ElementTable?,
        elementId: Int,
        block: suspend (AccessibilityNodeInfo, ElementNode) -> ActionResult,
    ): ActionResult {
        val expected = table?.get(elementId)
            ?: return ActionResult.StaleTarget("No element #$elementId in current table.")
        return withContext(bgContext) {
            val matched = findVerifiedLiveNode(service, expected)
                ?: return@withContext ActionResult.StaleTarget("Element #$elementId (${expected.describeForSafety()}) changed or disappeared.")
            try {
                block(matched, expected)
            } finally {
                safeRecycle(matched)
            }
        }
    }

    private suspend fun typeIntoFocused(service: FreefallAccessibilityService, text: String): ActionResult =
        withContext(bgContext) {
            val focused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return@withContext ActionResult.Failed("No text field is currently focused.")
            try {
                if (focused.isPassword) {
                    return@withContext ActionResult.Failed("Focused field is a password field; confirmation required.")
                }
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (ok) ActionResult.Success("Typed text into focused field")
                else ActionResult.Failed("Focused field rejected text input.")
            } finally {
                safeRecycle(focused)
            }
        }

    private suspend fun performScroll(
        service: FreefallAccessibilityService,
        table: ElementTable?,
        command: AgentCommand.Scroll,
    ): ActionResult {
        val targetId = command.targetId
        if (targetId != null) {
            return performOnElement(service, table, targetId) { node, expected ->
                val axAction = if (command.direction == ScrollDirection.DOWN) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                } else {
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
                if (node.performAction(axAction)) {
                    ActionResult.Success("Scrolled ${command.direction.name.lowercase()} #$targetId")
                } else {
                    swipeScroll(service, expected.bounds, command.direction, command.pages)
                }
            }
        }
        val (w, h) = service.screenDimensions()
        val scrollable = table?.elements?.firstOrNull { it.scrollable && it.enabled }
        val area = scrollable?.bounds ?: Bounds(0, 0, w, h)
        return swipeScroll(service, area, command.direction, command.pages)
    }

    private suspend fun swipeScroll(
        service: FreefallAccessibilityService,
        area: Bounds,
        direction: ScrollDirection,
        pages: Float,
    ): ActionResult {
        val cx = area.centerX
        val span = (area.height * 0.55f * pages.coerceIn(0.25f, 1.2f)).toInt().coerceAtLeast(160)
        val half = span / 2
        val topY = (area.centerY - half).coerceIn((area.top + 24).coerceAtLeast(24), (area.bottom - 24).coerceAtLeast(48))
        val bottomY = (area.centerY + half).coerceIn((area.top + 48).coerceAtLeast(48), (area.bottom - 24).coerceAtLeast(49))
        return if (direction == ScrollDirection.DOWN) {
            // Finger drags up to scroll content down
            dispatchSwipe(service, cx, bottomY, cx, topY, 260L)
        } else {
            dispatchSwipe(service, cx, topY, cx, bottomY, 260L)
        }
    }

    private fun globalAction(service: FreefallAccessibilityService, action: Int, label: String): ActionResult {
        return if (service.performGlobalAction(action)) {
            ActionResult.Success(label)
        } else {
            ActionResult.Failed("System action failed: $label")
        }
    }

    private suspend fun dispatchTap(service: FreefallAccessibilityService, x: Int, y: Int): ActionResult {
        val (w, h) = service.screenDimensions()
        val px = x.coerceIn(1, w - 1).toFloat()
        val py = y.coerceIn(1, h - 1).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        return runBoundedGesture(service, stroke, "Tapped $x,$y")
    }

    private suspend fun dispatchLongPress(service: FreefallAccessibilityService, x: Int, y: Int): ActionResult {
        val (w, h) = service.screenDimensions()
        val px = x.coerceIn(1, w - 1).toFloat()
        val py = y.coerceIn(1, h - 1).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        return runBoundedGesture(service, stroke, "Long-pressed $x,$y")
    }

    private suspend fun dispatchSwipe(
        service: FreefallAccessibilityService,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
    ): ActionResult {
        val (w, h) = service.screenDimensions()
        val sx = x1.coerceIn(1, w - 1).toFloat()
        val sy = y1.coerceIn(1, h - 1).toFloat()
        val ex = x2.coerceIn(1, w - 1).toFloat()
        val ey = y2.coerceIn(1, h - 1).toFloat()
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 1000L))
        return runBoundedGesture(service, stroke, "Swiped $x1,$y1 -> $x2,$y2")
    }

    private suspend fun runBoundedGesture(
        service: AccessibilityService,
        stroke: GestureDescription.StrokeDescription,
        successLabel: String,
    ): ActionResult = suspendCancellableCoroutine { cont ->
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(ActionResult.Success(successLabel))
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(ActionResult.Failed("Gesture cancelled before completion."))
                }
            },
            null,
        )
        if (!dispatched && cont.isActive) {
            cont.resume(ActionResult.Failed("System refused gesture dispatch."))
        }
    }

    private fun findVerifiedLiveNode(
        service: AccessibilityService,
        expected: ElementNode,
    ): AccessibilityNodeInfo? {
        val windows = runCatching { service.windows }.getOrDefault(emptyList())
        val roots = if (windows.isNotEmpty()) {
            windows.filter {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM
            }.sortedByDescending { it.layer }.mapNotNull { it.root }
        } else {
            listOfNotNull(service.rootInActiveWindow)
        }

        for (root in roots) {
            try {
                val match = searchSubtree(root, expected, depth = 0)
                if (match != null) return match
            } finally {
                safeRecycle(root)
            }
        }
        return null
    }

    private fun searchSubtree(
        node: AccessibilityNodeInfo,
        expected: ElementNode,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (depth > 26 || !node.isVisibleToUser) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val liveBounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)
        if (expected.bounds.matchesApproximately(liveBounds, tolerancePx = 28) && matchesExpectedIdentity(node, expected)) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AccessibilityNodeInfo(node)
            } else {
                @Suppress("DEPRECATION")
                AccessibilityNodeInfo.obtain(node)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                val found = searchSubtree(child, expected, depth + 1)
                if (found != null) return found
            } finally {
                safeRecycle(child)
            }
        }
        return null
    }

    private fun matchesExpectedIdentity(node: AccessibilityNodeInfo, expected: ElementNode): Boolean {
        if (expected.isPassword) {
            return node.isPassword
        }
        val liveLabel = ElementText.clean(node.contentDescription ?: node.text ?: node.hintText, MAX_VALUE_CHARS)
        val liveRes = ElementText.cleanResourceId(node.viewIdResourceName)
        if (expected.label.isNotBlank()) {
            if (liveLabel == expected.label) return true
            if (expected.clickable && node.isClickable && node.childCount > 0) {
                // Clickable containers often pull their label from descendants
                return true
            }
            return false
        }
        return liveRes == expected.resourceId
    }

    private fun safeRecycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            try {
                node.recycle()
            } catch (_: Throwable) {
            }
        }
    }
}
