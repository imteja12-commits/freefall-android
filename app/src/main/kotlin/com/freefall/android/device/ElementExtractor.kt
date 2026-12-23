/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicLong

private const val MAX_TREE_DEPTH = 24
private const val MAX_VISITED_NODES = 800
private const val MAX_DESCENDANT_LABEL_DEPTH = 3

/**
 * Traverses the active Android Accessibility windows on a dedicated background thread
 * with strict depth/node caps and immediate node cleanup.
 */
class ElementExtractor {
    private val seqGen = AtomicLong(0)

    fun extract(
        service: AccessibilityService,
        screenWidth: Int,
        screenHeight: Int,
        selfPackageName: String,
    ): ElementTable {
        val t0 = SystemClock.elapsedRealtime()
        val seq = seqGen.incrementAndGet()
        val candidates = ArrayList<RawCandidateNode>(96)
        var activePackage = ""
        var activeAppLabel = ""

        val windows = runCatching { service.windows }.getOrDefault(emptyList())
        val appWindows = windows
            .filter { win ->
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                    win.type == AccessibilityWindowInfo.TYPE_SYSTEM
            }
            .sortedByDescending { it.layer }

        val visitedCount = intArrayOf(0)

        if (appWindows.isNotEmpty()) {
            for (window in appWindows) {
                if (visitedCount[0] >= MAX_VISITED_NODES) break
                val root = window.root ?: continue
                try {
                    val pkg = root.packageName?.toString().orEmpty()
                    if (pkg == selfPackageName && window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                        continue
                    }
                    if (activePackage.isBlank() && window.type == AccessibilityWindowInfo.TYPE_APPLICATION && pkg.isNotBlank()) {
                        activePackage = pkg
                    }
                    val windowLayer = detectWindowLayer(window, root)
                    val dialogTitle = if (windowLayer != ElementLayer.NONE) {
                        extractWindowTitle(window, root)
                    } else {
                        ""
                    }
                    traverseNode(
                        node = root,
                        depth = 0,
                        visitedCount = visitedCount,
                        windowLayer = windowLayer,
                        dialogTitle = dialogTitle,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        out = candidates,
                    )
                } finally {
                    safeRecycle(root)
                }
            }
        } else {
            val root = service.rootInActiveWindow
            if (root != null) {
                try {
                    activePackage = root.packageName?.toString().orEmpty()
                    traverseNode(
                        node = root,
                        depth = 0,
                        visitedCount = visitedCount,
                        windowLayer = ElementLayer.NONE,
                        dialogTitle = "",
                        screenWidth = screenWidth,
                        screenHeight = screenHeight,
                        out = candidates,
                    )
                } finally {
                    safeRecycle(root)
                }
            }
        }

        if (activePackage.isNotBlank()) {
            activeAppLabel = resolveAppLabel(service.packageManager, activePackage)
        }

        val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
        return ElementTableBuilder.build(
            tableId = "t$seq",
            seq = seq,
            timestampMs = System.currentTimeMillis(),
            packageName = activePackage,
            appLabel = activeAppLabel,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            candidates = candidates,
            extractionMs = elapsed,
        )
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        visitedCount: IntArray,
        windowLayer: ElementLayer,
        dialogTitle: String,
        screenWidth: Int,
        screenHeight: Int,
        out: MutableList<RawCandidateNode>,
    ) {
        if (depth > MAX_TREE_DEPTH || visitedCount[0] >= MAX_VISITED_NODES) return
        visitedCount[0]++

        if (!node.isVisibleToUser) return

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom)

        val password = isPasswordNode(node)
        val paneTitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ElementText.clean(node.paneTitle, MAX_VALUE_CHARS)
        } else {
            ""
        }
        val effectiveLayer = when {
            windowLayer != ElementLayer.NONE -> windowLayer
            paneTitle.isNotBlank() -> ElementLayer.DIALOG
            else -> ElementLayer.NONE
        }
        val effectiveDialog = dialogTitle.ifBlank { paneTitle }

        if (bounds.isCenterWithin(screenWidth, screenHeight)) {
            val candidate = toCandidate(node, password, bounds, effectiveLayer, effectiveDialog)
            if (candidate != null) {
                out.add(candidate)
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (visitedCount[0] >= MAX_VISITED_NODES) break
            val child = node.getChild(i) ?: continue
            try {
                traverseNode(
                    node = child,
                    depth = depth + 1,
                    visitedCount = visitedCount,
                    windowLayer = effectiveLayer,
                    dialogTitle = effectiveDialog,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    out = out,
                )
            } finally {
                safeRecycle(child)
            }
        }
    }

    private fun toCandidate(
        node: AccessibilityNodeInfo,
        isPassword: Boolean,
        bounds: Bounds,
        layer: ElementLayer,
        dialogTitle: String,
    ): RawCandidateNode? {
        val actionable = node.isClickable || node.isLongClickable || node.isEditable ||
            node.isCheckable || node.isScrollable

        val rawText = if (isPassword) "" else ElementText.clean(node.text, MAX_VALUE_CHARS)
        val rawDesc = if (isPassword) "" else ElementText.clean(node.contentDescription, MAX_VALUE_CHARS)
        val rawHint = if (isPassword) "" else ElementText.clean(node.hintText, MAX_VALUE_CHARS)
        val resId = if (isPassword) "" else ElementText.cleanResourceId(node.viewIdResourceName)
        val role = inferRole(node, isPassword)

        if (isPassword) {
            return RawCandidateNode(
                role = "password",
                label = "",
                value = "",
                state = buildState(node, isPassword = true),
                bounds = bounds,
                resourceId = "",
                enabled = node.isEnabled,
                clickable = node.isClickable,
                longClickable = node.isLongClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                focusable = node.isFocusable,
                focused = node.isFocused,
                isPassword = true,
                layer = layer,
                dialogTitle = dialogTitle,
                packageName = node.packageName?.toString().orEmpty(),
            )
        }

        val label = when {
            node.isEditable -> rawDesc.ifBlank { rawHint }
            else -> rawDesc.ifBlank { rawText }.ifBlank { rawHint }
        }.ifBlank {
            if (actionable && node.childCount > 0) collectDescendantLabel(node, 0) else ""
        }

        val value = when {
            node.isEditable -> rawText
            rawDesc.isNotBlank() && rawText.isNotBlank() && rawDesc != rawText -> rawText
            else -> ""
        }

        if (!actionable && label.isBlank() && value.isBlank()) {
            return null
        }

        // Skip generic non-actionable layout containers that accidentally carry nothing useful
        if (!actionable && role == "container" && label.isBlank() && value.isBlank()) {
            return null
        }

        return RawCandidateNode(
            role = role,
            label = label,
            value = value,
            state = buildState(node, isPassword = false),
            bounds = bounds,
            resourceId = resId,
            enabled = node.isEnabled,
            clickable = node.isClickable,
            longClickable = node.isLongClickable,
            editable = node.isEditable,
            scrollable = node.isScrollable,
            focusable = node.isFocusable,
            focused = node.isFocused,
            isPassword = false,
            layer = layer,
            dialogTitle = dialogTitle,
            packageName = node.packageName?.toString().orEmpty(),
        )
    }

    private fun collectDescendantLabel(node: AccessibilityNodeInfo, depth: Int): String {
        if (depth >= MAX_DESCENDANT_LABEL_DEPTH) return ""
        val parts = ArrayList<String>(4)
        val count = node.childCount.coerceAtMost(8)
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            try {
                if (!child.isVisibleToUser || isPasswordNode(child)) continue
                val piece = ElementText.clean(child.contentDescription ?: child.text, MAX_VALUE_CHARS)
                if (piece.isNotBlank()) {
                    parts.add(piece)
                } else if (child.childCount > 0) {
                    val nested = collectDescendantLabel(child, depth + 1)
                    if (nested.isNotBlank()) parts.add(nested)
                }
                if (parts.sumOf { it.length } >= MAX_VALUE_CHARS) break
            } finally {
                safeRecycle(child)
            }
        }
        return ElementText.clean(parts.joinToString(" "), MAX_VALUE_CHARS)
    }

    private fun inferRole(node: AccessibilityNodeInfo, isPassword: Boolean): String {
        if (isPassword) return "password"
        val cls = node.className?.toString().orEmpty().lowercase()
        return when {
            node.isEditable || cls.contains("edittext") || cls.contains("autocomplete") -> "textfield"
            cls.contains("switch") -> "switch"
            cls.contains("checkbox") -> "checkbox"
            cls.contains("radiobutton") -> "radio"
            cls.contains("seekbar") || cls.contains("slider") -> "slider"
            cls.contains("tab") -> "tab"
            cls.contains("menuitem") -> "menuitem"
            cls.contains("button") || cls.contains("floatingactionbutton") -> "button"
            cls.contains("imageview") -> "image"
            cls.contains("textview") -> if (node.isClickable) "button" else "text"
            cls.contains("recyclerview") || cls.contains("listview") || cls.contains("scrollview") -> "scrollview"
            node.isClickable -> "button"
            node.isScrollable -> "scrollview"
            else -> "text"
        }
    }

    @Suppress("DEPRECATION")
    private fun isNodeChecked(node: AccessibilityNodeInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 36) node.checked == android.view.accessibility.AccessibilityNodeInfo.CHECKED_STATE_TRUE else node.isChecked

    private fun buildState(node: AccessibilityNodeInfo, isPassword: Boolean): String {
        val flags = ArrayList<String>(4)
        if (!node.isEnabled) flags.add("disabled")
        if (node.isCheckable) flags.add(if (isNodeChecked(node)) "checked" else "unchecked")
        if (node.isSelected) flags.add("selected")
        if (node.isFocused) flags.add("focused")
        if (isPassword) {
            flags.add("password")
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val stateDesc = ElementText.clean(node.stateDescription, 30)
            if (stateDesc.isNotBlank()) flags.add(stateDesc)
        }
        return ElementText.clean(flags.joinToString(", "), MAX_VALUE_CHARS)
    }

    private fun detectWindowLayer(window: AccessibilityWindowInfo, root: AccessibilityNodeInfo): ElementLayer {
        val title = ElementText.clean(window.title, 40).lowercase()
        val cls = root.className?.toString().orEmpty().lowercase()
        val winRect = Rect()
        window.getBoundsInScreen(winRect)
        return when {
            cls.contains("popup") || title.contains("menu") -> ElementLayer.MENU
            title.contains("sheet") -> ElementLayer.SHEET
            window.isActive && (cls.contains("dialog") || (winRect.height() < 1600 && title.isNotBlank())) -> ElementLayer.DIALOG
            else -> ElementLayer.NONE
        }
    }

    private fun extractWindowTitle(window: AccessibilityWindowInfo, root: AccessibilityNodeInfo): String {
        val winTitle = ElementText.clean(window.title, MAX_VALUE_CHARS)
        if (winTitle.isNotBlank()) return winTitle
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val pane = ElementText.clean(root.paneTitle, MAX_VALUE_CHARS)
            if (pane.isNotBlank()) return pane
        }
        return ""
    }

    private fun isPasswordNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val inputType = node.inputType
        if (inputType == 0) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    private fun resolveAppLabel(pm: PackageManager, packageName: String): String =
        runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault("")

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
