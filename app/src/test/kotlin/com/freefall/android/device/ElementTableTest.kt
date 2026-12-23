/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElementTableTest {

    private fun rawNode(
        role: String = "button",
        label: String = "OK",
        value: String = "",
        state: String = "",
        left: Int = 100,
        top: Int = 200,
        right: Int = 300,
        bottom: Int = 280,
        resourceId: String = "",
        enabled: Boolean = true,
        clickable: Boolean = true,
        editable: Boolean = false,
        isPassword: Boolean = false,
        layer: ElementLayer = ElementLayer.NONE,
        dialogTitle: String = "",
    ) = RawCandidateNode(
        role = role,
        label = label,
        value = value,
        state = state,
        bounds = Bounds(left, top, right, bottom),
        resourceId = resourceId,
        enabled = enabled,
        clickable = clickable,
        longClickable = false,
        editable = editable,
        scrollable = false,
        focusable = clickable || editable,
        focused = false,
        isPassword = isPassword,
        layer = layer,
        dialogTitle = dialogTitle,
        packageName = "com.example.app",
    )

    @Test
    fun capsRowsAt120AndValuesAt60Chars() {
        val longText = "A".repeat(95)
        val candidates = (1..160).map { idx ->
            rawNode(
                label = "$longText-$idx",
                value = "V".repeat(80),
                top = idx * 10,
                bottom = idx * 10 + 8,
            )
        }

        val table = ElementTableBuilder.build(
            tableId = "t1",
            seq = 1L,
            timestampMs = 1000L,
            packageName = "com.example.app",
            appLabel = "Example",
            screenWidth = 1080,
            screenHeight = 2400,
            candidates = candidates,
        )

        assertEquals(MAX_ELEMENTS, table.elements.size)
        assertTrue(table.truncated)
        assertEquals(1, table.elements.first().id)
        assertEquals(120, table.elements.last().id)
        assertTrue(table.elements.all { it.label.length <= MAX_VALUE_CHARS })
        assertTrue(table.elements.all { it.value.length <= MAX_VALUE_CHARS })
    }

    @Test
    fun stripsAllTextFromPasswordFields() {
        val candidates = listOf(
            rawNode(
                role = "textfield",
                label = "Secret Password",
                value = "my-super-secret-123",
                resourceId = "password_field",
                editable = true,
                isPassword = true,
            ),
        )

        val table = ElementTableBuilder.build(
            tableId = "t2",
            seq = 2L,
            timestampMs = 2000L,
            packageName = "com.example.auth",
            appLabel = "Auth",
            screenWidth = 1080,
            screenHeight = 2400,
            candidates = candidates,
        )

        assertEquals(1, table.elements.size)
        val node = table.elements.first()
        assertTrue(node.isPassword)
        assertEquals("password", node.role)
        assertEquals("", node.label)
        assertEquals("", node.value)
        assertEquals("", node.resourceId)
        val promptLine = node.toPromptLine(1080, 2400)
        assertFalse(promptLine.contains("my-super-secret-123"))
        assertFalse(promptLine.contains("Secret Password"))
        assertTrue(promptLine.startsWith("#1 password"))
    }

    @Test
    fun dropsOffscreenNodesAndInvisibleFormatChars() {
        val candidates = listOf(
            rawNode(label = "Se\u200Bnd", left = 10, top = 10, right = 110, bottom = 60),
            rawNode(label = "Offscreen", left = -200, top = 10, right = -20, bottom = 60),
            rawNode(label = "ZeroArea", left = 50, top = 50, right = 50, bottom = 90),
        )

        val table = ElementTableBuilder.build(
            tableId = "t3",
            seq = 3L,
            timestampMs = 3000L,
            packageName = "com.example.mail",
            appLabel = "Mail",
            screenWidth = 1080,
            screenHeight = 2400,
            candidates = candidates,
        )

        assertEquals(1, table.elements.size)
        assertEquals("Send", table.elements.first().label)
    }

    @Test
    fun prioritizesOverlayLayersAndConvertsNorm1000() {
        val candidates = listOf(
            rawNode(label = "Background Submit", top = 100, bottom = 200, layer = ElementLayer.NONE),
            rawNode(label = "Confirm Delete", top = 1000, bottom = 1100, layer = ElementLayer.DIALOG, dialogTitle = "Delete item?"),
        )

        val table = ElementTableBuilder.build(
            tableId = "t4",
            seq = 4L,
            timestampMs = 4000L,
            packageName = "com.example.app",
            appLabel = "Example",
            screenWidth = 1000,
            screenHeight = 2000,
            candidates = candidates,
        )

        assertEquals("Confirm Delete", table.elements[0].label)
        assertEquals(ElementLayer.DIALOG, table.elements[0].layer)
        val normLine = table.elements[0].toPromptLine(1000, 2000, norm1000 = true)
        assertTrue(normLine.contains("(in open dialog)"))
        assertTrue(normLine.endsWith("@200,525"))
    }

    @Test
    fun detectsStaleTargetOnRoleLabelOrMoveChange() {
        val orig = ElementNode(
            id = 1,
            role = "button",
            label = "Save",
            value = "",
            state = "",
            bounds = Bounds(100, 100, 300, 180),
        )

        assertNull(ElementTableBuilder.staleReason(orig, orig.copy(bounds = Bounds(105, 104, 305, 184))))
        assertNotNull(ElementTableBuilder.staleReason(orig, null))
        assertNotNull(ElementTableBuilder.staleReason(orig, orig.copy(role = "textfield")))
        assertNotNull(ElementTableBuilder.staleReason(orig, orig.copy(label = "Delete")))
        assertNotNull(ElementTableBuilder.staleReason(orig, orig.copy(bounds = Bounds(100, 500, 300, 580))))
    }
}
