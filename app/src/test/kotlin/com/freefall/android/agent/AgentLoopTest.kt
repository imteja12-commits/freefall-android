/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.ActionExecutor
import com.freefall.android.device.ActionResult
import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementNode
import com.freefall.android.device.ElementTable
import com.freefall.android.model.FakeProvider
import com.freefall.android.model.ProviderException
import com.freefall.android.model.StreamChunk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {

    private class FakeObserver(
        private val tables: List<ElementTable>,
        private val blocked: Set<String> = emptySet(),
    ) : ScreenObserver {
        var settleCalls = 0
        var screenshotCalls = 0
        private var index = 0

        fun advanceScreen() {
            if (index + 1 < tables.size) index++
        }

        override suspend fun currentTable(): ElementTable? = tables.getOrNull(index)

        override suspend fun refreshTable(): ElementTable? = tables.getOrNull(index)

        override suspend fun waitForSettle(quietMs: Long, capMs: Long) {
            settleCalls++
            advanceScreen()
        }

        override suspend fun captureScreenshot(zoom: Boolean): ByteArray {
            screenshotCalls++
            return byteArrayOf(1, 2, 3)
        }

        override fun isAppBlocked(packageName: String): Boolean = packageName.lowercase() in blocked
    }

    private class FakeExecutor(
        private val observer: FakeObserver? = null,
        private val failOnCommand: ((AgentCommand) -> ActionResult?)? = null,
    ) : ActionExecutor {
        val executed = mutableListOf<AgentCommand>()

        override suspend fun execute(command: AgentCommand, table: ElementTable?): ActionResult {
            executed += command
            failOnCommand?.invoke(command)?.let { return it }
            observer?.advanceScreen()
            return ActionResult.Success("ok: ${command.raw}")
        }
    }

    private fun richTable(seq: Long, buttonLabel: String = "Next"): ElementTable = ElementTable(
        tableId = "t$seq",
        seq = seq,
        timestampMs = seq * 1000L,
        packageName = "com.example.app",
        appLabel = "Example",
        screenWidth = 1080,
        screenHeight = 2400,
        elements = listOf(
            ElementNode(1, "button", buttonLabel, "", "", Bounds(100, 100, 300, 200), clickable = true),
            ElementNode(2, "textfield", "Search", "", "", Bounds(100, 300, 800, 400), editable = true),
            ElementNode(3, "button", "Cancel", "", "", Bounds(100, 500, 300, 600), clickable = true),
        ),
    )

    @Test
    fun runsStreamingCommandsAndSkipsScreenshotWhenTreeIsRich() = runTest {
        val observer = FakeObserver(listOf(richTable(1, "Next"), richTable(2, "Confirm")))
        val executor = FakeExecutor(observer)
        val provider = FakeProvider.fromReplies("press #1\ndone \"Moved to next step\"\n")
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("complete the onboarding step", provider, visionEnabled = true)
        assertEquals("done", result.status)
        assertEquals(1, executor.executed.size)
        assertEquals(0, observer.screenshotCalls)
    }

    @Test
    fun runsInstantTapLocallyWithoutCallingProvider() = runTest {
        val observer = FakeObserver(listOf(richTable(1, "Next")))
        val executor = FakeExecutor(observer)
        val provider = FakeProvider(throwOnTurn = mapOf(0 to AssertionError("Provider should not be called")))
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("tap next", provider, visionEnabled = true)
        assertEquals("done", result.status)
        assertEquals(1, executor.executed.size)
        assertEquals(AgentCommand.PressElement(1, "press #1"), executor.executed.single())
    }

    @Test
    fun requestsScreenshotWhenTreeEmptyOrModelAsksLook() = runTest {
        val empty = ElementTable("t0", 0L, 0L, "com.game", "Game", 1080, 2400, emptyList())
        val observer = FakeObserver(listOf(empty, richTable(1)))
        val executor = FakeExecutor(observer)
        val provider = FakeProvider.fromReplies("look\n", "done \"Saw screen\"\n")
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("check what is on screen", provider, visionEnabled = true)
        assertEquals("done", result.status)
        assertEquals(2, observer.screenshotCalls)
    }

    @Test
    fun dropsRemainingStreamLinesWhenActionFails() = runTest {
        val observer = FakeObserver(listOf(richTable(1), richTable(2)))
        val executor = FakeExecutor(observer) { cmd ->
            if (cmd is AgentCommand.PressElement) ActionResult.StaleTarget("stale #1") else null
        }
        val provider = FakeProvider(
            scriptedTurns = listOf(
                listOf(
                    StreamChunk("press #1\n", 0, 0),
                    StreamChunk("type #2 \"should not run\"\n", 9, 0),
                    StreamChunk("done \"bad\"\n", 34, 0),
                ),
                listOf(StreamChunk("done \"Recovered on turn 2\"\n", 0, 0)),
            ),
        )
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("submit the search form", provider, visionEnabled = true)
        assertEquals("done", result.status)
        assertEquals(1, executor.executed.size)
        assertFalse(executor.executed.any { it is AgentCommand.TypeElement })
    }

    @Test
    fun stopsAfterRepeatingSameActionThreeTimes() = runTest {
        val t1 = richTable(1)
        val observer = FakeObserver(listOf(t1))
        val executor = FakeExecutor(observer)
        val provider = FakeProvider.fromReplies("press #1\n", "press #1\n", "press #1\n", "press #1\n")
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("keep pressing until it advances", provider, visionEnabled = false)
        assertEquals("stuck", result.status)
        assertEquals(3, executor.executed.size)
    }

    @Test
    fun previewModeHighlightsWithoutExecutingMutatingActions() = runTest {
        val observer = FakeObserver(listOf(richTable(1)))
        val executor = FakeExecutor(observer)
        val highlighted = mutableListOf<String>()
        val loop = AgentLoop(
            observer = observer,
            executor = executor,
            highlighter = object : OverlayHighlighter {
                override fun showPreviewTarget(bounds: Bounds?, label: String, isGuide: Boolean) {
                    highlighted += label
                }

                override fun clearHighlight() = Unit
            },
        )
        loop.setMode(AgentMode.PREVIEW)

        val result = loop.runTask("advance to next page", FakeProvider.fromReplies("press #1\ndone \"ok\"\n"), visionEnabled = false)
        assertEquals("done", result.status)
        assertEquals(0, executor.executed.size)
        assertTrue(highlighted.isNotEmpty())
    }

    @Test
    fun stopsWhenActiveAppIsBlocked() = runTest {
        val observer = FakeObserver(listOf(richTable(1)), blocked = setOf("com.example.app"))
        val executor = FakeExecutor(observer)
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("check my balance", FakeProvider(), visionEnabled = true)
        assertEquals("blocked", result.status)
        assertEquals(0, executor.executed.size)
    }

    @Test
    fun reportsCleanErrorOn401FromProvider() = runTest {
        val observer = FakeObserver(listOf(richTable(1)))
        val executor = FakeExecutor(observer)
        val provider = FakeProvider(
            throwOnTurn = mapOf(0 to ProviderException(statusCode = 401, message = "Unauthorized")),
        )
        val loop = AgentLoop(observer, executor)

        val result = loop.runTask("find unread emails in mail", provider, visionEnabled = false)
        assertEquals("error", result.status)
        assertTrue(result.summary.contains("API key rejected"))
    }
}
