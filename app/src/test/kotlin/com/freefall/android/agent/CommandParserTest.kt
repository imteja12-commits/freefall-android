/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementNode
import com.freefall.android.device.ElementTable
import com.freefall.android.model.CoordinateSpace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {

    private fun testTable(): ElementTable = ElementTable(
        tableId = "t1",
        seq = 1L,
        timestampMs = 1000L,
        packageName = "com.example.app",
        appLabel = "Example",
        screenWidth = 1080,
        screenHeight = 2400,
        elements = listOf(
            ElementNode(1, "button", "Search", "", "", Bounds(100, 100, 300, 200), enabled = true, clickable = true),
            ElementNode(2, "textfield", "Query", "", "", Bounds(100, 300, 900, 420), enabled = true, editable = true),
            ElementNode(3, "button", "Locked", "", "disabled", Bounds(100, 500, 300, 600), enabled = false, clickable = true),
            ElementNode(4, "scrollview", "Feed", "", "", Bounds(0, 650, 1080, 2200), enabled = true, scrollable = true),
        ),
    )

    @Test
    fun parsesAllSupportedCommandsIncrementally() {
        val reply = """
            ```text
            1. press #1
            - long #2
            * type #2 "hello \"world\"\nnext"
            tap(540, 1200)
            swipe 500 1800 500 600
            scroll down #4
            back
            home
            recents
            open "https://example.com"
            look
            wait 250
            say "Working on it"
            done "Finished"
            ```
        """.trimIndent()

        val parsed = LineParser.parseAll(reply, 1080, 2400, CoordinateSpace.PIXELS, testTable())
        val commands = parsed.filterIsInstance<ParsedLine.Command>().map { it.command }
        assertEquals(14, commands.size)
        assertEquals(AgentCommand.PressElement(1, "press #1"), commands[0])
        assertEquals(AgentCommand.LongPressElement(2, "long #2"), commands[1])
        val typeCmd = commands[2] as AgentCommand.TypeElement
        assertEquals(2, typeCmd.id)
        assertEquals("hello \"world\"\nnext", typeCmd.text)
        assertEquals(AgentCommand.TapPoint(540, 1200, "tap 540 1200"), commands[3])
        assertEquals(AgentCommand.SwipePoints(500, 1800, 500, 600, "swipe 500 1800 500 600"), commands[4])
        assertEquals(ScrollDirection.DOWN, (commands[5] as AgentCommand.Scroll).direction)
        assertEquals(4, (commands[5] as AgentCommand.Scroll).targetId)
        assertTrue(commands[6] is AgentCommand.Back)
        assertTrue(commands[7] is AgentCommand.Home)
        assertTrue(commands[8] is AgentCommand.Recents)
        assertEquals("https://example.com", (commands[9] as AgentCommand.Open).target)
        assertTrue(commands[10] is AgentCommand.Look)
        assertEquals(250L, (commands[11] as AgentCommand.WaitMs).ms)
        assertEquals("Working on it", (commands[12] as AgentCommand.Say).text)
        assertEquals("Finished", (commands[13] as AgentCommand.Done).summary)
    }

    @Test
    fun convertsNorm1000GridToScreenPixels() {
        val parsed = LineParser.parseAll("tap 500 250\nswipe 500 800 500 200\n", 1080, 2400, CoordinateSpace.NORM_1000, testTable())
        assertEquals(2, parsed.size)
        val tap = (parsed[0] as ParsedLine.Command).command as AgentCommand.TapPoint
        assertEquals(540, tap.x)
        assertEquals(600, tap.y)
        val swipe = (parsed[1] as ParsedLine.Command).command as AgentCommand.SwipePoints
        assertEquals(1920, swipe.y1)
        assertEquals(480, swipe.y2)
    }

    @Test
    fun rejectsMissingDisabledOrUnsafeCommands() {
        val table = testTable()
        val missing = LineParser.parseAll("press #99", 1080, 2400, table = table).single()
        assertTrue(missing is ParsedLine.Rejected)

        val disabled = LineParser.parseAll("press #3", 1080, 2400, table = table).single()
        assertTrue(disabled is ParsedLine.Rejected)

        val outOfBounds = LineParser.parseAll("tap 1500 200", 1080, 2400, table = table).single()
        assertTrue(outOfBounds is ParsedLine.Rejected)

        val badScheme = LineParser.parseAll("open \"file:///etc/passwd\"", 1080, 2400, table = table).single()
        assertTrue(badScheme is ParsedLine.Rejected)
    }
}
