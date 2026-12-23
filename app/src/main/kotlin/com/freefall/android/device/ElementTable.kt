/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import kotlin.math.abs
import kotlin.math.roundToInt

const val MAX_ELEMENTS = 120
const val MAX_VALUE_CHARS = 60

enum class ElementLayer(val promptTag: String, val priority: Int) {
    MENU("in open menu", 0),
    DIALOG("in open dialog", 1),
    SHEET("in open sheet", 2),
    POPOVER("in open popover", 3),
    NONE("", 4),
}

data class Bounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val area: Long get() = width.toLong() * height.toLong()

    fun isCenterWithin(screenWidth: Int, screenHeight: Int): Boolean {
        if (width <= 0 || height <= 0 || screenWidth <= 0 || screenHeight <= 0) return false
        return centerX in 0 until screenWidth && centerY in 0 until screenHeight
    }

    fun contains(x: Int, y: Int): Boolean =
        x in left until right && y in top until bottom

    fun matchesApproximately(other: Bounds, tolerancePx: Int = 24): Boolean =
        abs(left - other.left) <= tolerancePx &&
            abs(top - other.top) <= tolerancePx &&
            abs(right - other.right) <= tolerancePx &&
            abs(bottom - other.bottom) <= tolerancePx

    fun formatCompact(): String = "[$left,$top,$right,$bottom]"
}

data class ElementNode(
    val id: Int,
    val role: String,
    val label: String,
    val value: String,
    val state: String,
    val bounds: Bounds,
    val resourceId: String = "",
    val enabled: Boolean = true,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val focusable: Boolean = false,
    val focused: Boolean = false,
    val isPassword: Boolean = false,
    val layer: ElementLayer = ElementLayer.NONE,
    val dialogTitle: String = "",
    val packageName: String = "",
) {
    val isActionable: Boolean
        get() = clickable || longClickable || editable || scrollable

    fun displayNames(): List<String> {
        if (isPassword) return emptyList()
        return buildList {
            if (label.isNotBlank()) add(label)
            if (resourceId.isNotBlank()) add(resourceId)
        }
    }

    fun describeForSafety(): String {
        if (isPassword) return "password field"
        val primary = label.ifBlank { resourceId }
        return if (primary.isNotBlank()) {
            "$role ${quoteCommandString(primary.take(MAX_VALUE_CHARS))}"
        } else {
            role
        }
    }

    fun toPromptLine(screenWidth: Int, screenHeight: Int, norm1000: Boolean = false): String {
        val cx = if (norm1000) ((bounds.centerX * 1000.0) / screenWidth.coerceAtLeast(1)).roundToInt().coerceIn(0, 1000) else bounds.centerX
        val cy = if (norm1000) ((bounds.centerY * 1000.0) / screenHeight.coerceAtLeast(1)).roundToInt().coerceIn(0, 1000) else bounds.centerY
        val sb = StringBuilder()
        sb.append('#').append(id).append(' ').append(role)
        if (!isPassword && label.isNotBlank()) {
            sb.append(' ').append(quoteCommandString(label))
        }
        if (!isPassword && value.isNotBlank() && value != label) {
            sb.append(" = ").append(quoteCommandString(value))
        }
        if (state.isNotBlank()) {
            sb.append(" [").append(state).append(']')
        }
        if (layer != ElementLayer.NONE) {
            sb.append(" (").append(layer.promptTag).append(')')
        }
        sb.append(" @").append(cx).append(',').append(cy)
        return sb.toString()
    }
}

data class ElementTable(
    val tableId: String,
    val seq: Long,
    val timestampMs: Long,
    val packageName: String,
    val appLabel: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val elements: List<ElementNode>,
    val truncated: Boolean = false,
    val extractionMs: Long = 0L,
) {
    private val byId: Map<Int, ElementNode> = elements.associateBy { it.id }

    fun get(id: Int): ElementNode? = byId[id]

    fun isEmptyOrPoor(): Boolean {
        if (elements.isEmpty()) return true
        val meaningful = elements.count { it.isActionable || it.label.isNotBlank() || it.value.isNotBlank() }
        return meaningful < 2
    }

    fun toPromptLines(norm1000: Boolean = false, limit: Int = MAX_ELEMENTS): List<String> =
        elements.take(limit).map { it.toPromptLine(screenWidth, screenHeight, norm1000) }

    fun findAtPoint(x: Int, y: Int): ElementNode? =
        elements
            .filter { it.bounds.contains(x, y) }
            .minWithOrNull(compareBy<ElementNode> { it.layer.priority }.thenBy { it.bounds.area }.thenBy { it.id })

    fun findByVisibleLabel(query: String): ElementNode? {
        val needle = ElementText.clean(query).lowercase()
        if (needle.isBlank()) return null
        val candidates = elements.filter { !it.isPassword && it.enabled && (it.clickable || it.editable || it.focusable) }
        return candidates.firstOrNull { it.label.lowercase() == needle }
            ?: candidates.firstOrNull { it.label.lowercase().startsWith(needle) }
            ?: candidates.firstOrNull { it.label.lowercase().contains(needle) }
            ?: elements.firstOrNull { !it.isPassword && it.enabled && it.label.lowercase() == needle }
            ?: elements.firstOrNull { !it.isPassword && it.enabled && it.label.lowercase().contains(needle) }
    }

    fun stateSignature(): String =
        buildString {
            append(packageName).append('|').append(elements.size)
            elements.take(40).forEach { el ->
                append('|').append(el.role).append(':').append(el.label).append(':').append(el.value).append(':').append(el.state)
            }
        }
}

object ElementText {
    fun clean(raw: CharSequence?, maxLen: Int = MAX_VALUE_CHARS): String {
        if (raw.isNullOrEmpty()) return ""
        val sb = StringBuilder(raw.length.coerceAtMost(maxLen * 2))
        var pendingSpace = false
        for (i in 0 until raw.length) {
            val ch = raw[i]
            val type = Character.getType(ch)
            // Drop invisible format chars (zero-width spaces, soft hyphens, bidi marks)
            // so "Se\u200Bnd" becomes "Send" for safety checks rather than "Se nd".
            if (type == Character.FORMAT.toInt()) continue
            if (ch.isWhitespace() || Character.isISOControl(ch)) {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(ch)
                if (sb.length >= maxLen) break
            }
        }
        return sb.toString().trim().take(maxLen)
    }

    fun cleanResourceId(rawId: String?): String {
        if (rawId.isNullOrBlank()) return ""
        val afterSlash = rawId.substringAfterLast('/')
        return clean(afterSlash, MAX_VALUE_CHARS)
    }
}

fun quoteCommandString(text: String): String {
    val escaped = text
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\t", "\\t")
    return "\"$escaped\""
}

data class RawCandidateNode(
    val role: String,
    val label: String,
    val value: String,
    val state: String,
    val bounds: Bounds,
    val resourceId: String,
    val enabled: Boolean,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val focusable: Boolean,
    val focused: Boolean,
    val isPassword: Boolean,
    val layer: ElementLayer,
    val dialogTitle: String,
    val packageName: String,
) {
    val isActionable: Boolean
        get() = clickable || longClickable || editable || scrollable
}

object ElementTableBuilder {
    fun build(
        tableId: String,
        seq: Long,
        timestampMs: Long,
        packageName: String,
        appLabel: String,
        screenWidth: Int,
        screenHeight: Int,
        candidates: List<RawCandidateNode>,
        extractionMs: Long = 0L,
    ): ElementTable {
        val visible = candidates.filter { candidate ->
            candidate.bounds.isCenterWithin(screenWidth, screenHeight) &&
                (candidate.isActionable || candidate.isPassword || candidate.label.isNotBlank() || candidate.value.isNotBlank())
        }

        val sorted = visible.sortedWith(
            compareBy<RawCandidateNode>(
                { it.layer.priority },
                { if (it.isActionable && it.enabled) 0 else if (it.isActionable) 1 else 2 },
                { it.bounds.top / 24 },
                { it.bounds.left },
                { it.bounds.area },
            ),
        )

        val capped = sorted.take(MAX_ELEMENTS)
        val numbered = capped.mapIndexed { idx, raw ->
            val cleanRole = ElementText.clean(raw.role, MAX_VALUE_CHARS).ifBlank { "element" }
            val safeLabel = if (raw.isPassword) "" else ElementText.clean(raw.label, MAX_VALUE_CHARS)
            val safeValue = if (raw.isPassword) "" else ElementText.clean(raw.value, MAX_VALUE_CHARS)
            val safeResId = if (raw.isPassword) "" else ElementText.clean(raw.resourceId, MAX_VALUE_CHARS)
            val safeState = ElementText.clean(raw.state, MAX_VALUE_CHARS)
            val safeDialog = ElementText.clean(raw.dialogTitle, MAX_VALUE_CHARS)
            ElementNode(
                id = idx + 1,
                role = if (raw.isPassword) "password" else cleanRole,
                label = safeLabel,
                value = safeValue,
                state = safeState,
                bounds = raw.bounds,
                resourceId = safeResId,
                enabled = raw.enabled,
                clickable = raw.clickable,
                longClickable = raw.longClickable,
                editable = raw.editable,
                scrollable = raw.scrollable,
                focusable = raw.focusable,
                focused = raw.focused,
                isPassword = raw.isPassword,
                layer = raw.layer,
                dialogTitle = safeDialog,
                packageName = ElementText.clean(raw.packageName, MAX_VALUE_CHARS),
            )
        }

        return ElementTable(
            tableId = tableId,
            seq = seq,
            timestampMs = timestampMs,
            packageName = ElementText.clean(packageName, MAX_VALUE_CHARS),
            appLabel = ElementText.clean(appLabel, MAX_VALUE_CHARS),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            elements = numbered,
            truncated = sorted.size > MAX_ELEMENTS,
            extractionMs = extractionMs,
        )
    }

    fun staleReason(expected: ElementNode, current: ElementNode?): String? {
        if (current == null) return "target #${expected.id} is no longer on screen"
        if (expected.role != current.role) {
            return "target #${expected.id} role changed from ${expected.role} to ${current.role}"
        }
        if (!expected.isPassword && expected.label != current.label) {
            return "target #${expected.id} label changed"
        }
        if (!expected.bounds.matchesApproximately(current.bounds)) {
            return "target #${expected.id} moved on screen"
        }
        return null
    }
}
