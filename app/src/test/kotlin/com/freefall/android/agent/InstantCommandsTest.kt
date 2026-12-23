/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementLayer
import com.freefall.android.device.ElementNode
import com.freefall.android.device.ElementTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantCommandsTest {

    private fun sampleTable(): ElementTable = ElementTable(
        tableId = "t1",
        seq = 1L,
        timestampMs = 1000L,
        packageName = "com.example.mail",
        appLabel = "Mail",
        screenWidth = 1080,
        screenHeight = 2400,
        elements = listOf(
            ElementNode(
                id = 1,
                role = "button",
                label = "Compose",
                value = "",
                state = "",
                bounds = Bounds(800, 2000, 1020, 2150),
                clickable = true,
                layer = ElementLayer.NONE,
            ),
            ElementNode(
                id = 2,
                role = "button",
                label = "Settings",
                value = "",
                state = "",
                bounds = Bounds(50, 100, 200, 200),
                clickable = true,
                layer = ElementLayer.NONE,
            ),
        ),
    )

    @Test
    fun matchesNavigationAndDeviceControls() {
        assertEquals(AgentCommand.Back(), (InstantCommands.match("back") as InstantMatchResult.Matched).command)
        assertEquals(AgentCommand.Home(), (InstantCommands.match("go home") as InstantMatchResult.Matched).command)
        assertEquals(AgentCommand.Recents(), (InstantCommands.match("recents") as InstantMatchResult.Matched).command)
        assertEquals(AgentCommand.Notifications(), (InstantCommands.match("notifications") as InstantMatchResult.Matched).command)

        val torchOn = (InstantCommands.match("please torch on") as InstantMatchResult.Matched).command as AgentCommand.Torch
        assertEquals(true, torchOn.enabled)

        val volDown = (InstantCommands.match("volume down") as InstantMatchResult.Matched).command as AgentCommand.Volume
        assertEquals(VolumeAction.DOWN, volDown.action)
    }

    @Test
    fun matchesOpenAndRejectsMultiStepTasks() {
        val openCmd = (InstantCommands.match("open Settings") as InstantMatchResult.Matched).command as AgentCommand.Open
        assertEquals("Settings", openCmd.target)

        val urlCmd = (InstantCommands.match("open wikipedia.org") as InstantMatchResult.Matched).command as AgentCommand.Open
        assertEquals("wikipedia.org", urlCmd.target)

        val multi = InstantCommands.match("open settings and turn on dark mode")
        assertTrue(multi is InstantMatchResult.NotInstant)
    }

    @Test
    fun matchesTapVisibleLabelAgainstElementTable() {
        val res = InstantCommands.match("tap Compose", table = sampleTable())
        assertTrue(res is InstantMatchResult.Matched)
        val cmd = (res as InstantMatchResult.Matched).command as AgentCommand.PressElement
        assertEquals(1, cmd.id)
    }

    @Test
    fun matchesTypeLiteralOnlyWhenNotTasky() {
        val plain = InstantCommands.match("type hello world") as InstantMatchResult.Matched
        assertEquals("hello world", (plain.command as AgentCommand.TypeFocused).text)

        val quoted = InstantCommands.match("type \"hello and goodbye\"") as InstantMatchResult.Matched
        assertEquals("hello and goodbye", (quoted.command as AgentCommand.TypeFocused).text)

        val tasky = InstantCommands.match("type a reply to Anna")
        assertTrue(tasky is InstantMatchResult.NotInstant)
    }

    @Test
    fun matchesScrollAndRepeatWithin15Seconds() {
        val scroll = (InstantCommands.match("scroll down") as InstantMatchResult.Matched).command as AgentCommand.Scroll
        assertEquals(ScrollDirection.DOWN, scroll.direction)

        val last = LastScrollState(timestampMs = 10_000L, direction = ScrollDirection.DOWN, pages = 1.0f)
        val again = (InstantCommands.match("again", lastScroll = last, nowMs = 18_000L) as InstantMatchResult.Matched).command as AgentCommand.Scroll
        assertEquals(ScrollDirection.DOWN, again.direction)
        assertEquals(1.0f, again.pages, 0.01f)

        val half = (InstantCommands.match("a little more", lastScroll = last, nowMs = 18_000L) as InstantMatchResult.Matched).command as AgentCommand.Scroll
        assertEquals(0.5f, half.pages, 0.01f)

        val expired = InstantCommands.match("again", lastScroll = last, nowMs = 30_000L)
        assertTrue(expired is InstantMatchResult.NotInstant)
    }
}
