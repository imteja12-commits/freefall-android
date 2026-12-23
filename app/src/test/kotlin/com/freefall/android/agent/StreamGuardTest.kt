/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.model.StreamChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class StreamGuardTest {

    @Test
    fun dropsDuplicateChunksAndReordersOutOfOrderChunks() {
        val guard = StreamGuard()
        assertEquals("press ", guard.feed(StreamChunk("press ", offset = 0, attempt = 0)))
        // Duplicate chunk dropped
        assertEquals("", guard.feed(StreamChunk("press ", offset = 0, attempt = 0)))
        assertEquals(1, guard.repeats)

        // Out-of-order chunk waits for gap
        assertEquals("", guard.feed(StreamChunk("\ndone \"ok\"\n", offset = 8, attempt = 0)))
        assertEquals(1, guard.reordered)
        assertEquals(1, guard.missing)

        // Gap fills and drains buffered chunk in order
        assertEquals("#1\ndone \"ok\"\n", guard.feed(StreamChunk("#1", offset = 6, attempt = 0)))
        assertEquals(0, guard.missing)
        assertNull(guard.diverged)
    }

    @Test
    fun retryAttemptEmitsOnlySuffixPastAlreadyRanText() {
        val guard = StreamGuard()
        assertEquals("press #1\n", guard.feed(StreamChunk("press #1\n", offset = 0, attempt = 0)))

        // Attempt 1 replays prefix and adds new command
        assertEquals("", guard.feed(StreamChunk("press #1\n", offset = 0, attempt = 1)))
        assertEquals("done \"ok\"\n", guard.feed(StreamChunk("done \"ok\"\n", offset = 9, attempt = 1)))
        assertEquals(1, guard.restarts)
        assertNull(guard.diverged)
        assertEquals("press #1\ndone \"ok\"\n", guard.text)
    }

    @Test
    fun detectsDivergentRetryAndStops() {
        val guard = StreamGuard()
        assertEquals("press #1\n", guard.feed(StreamChunk("press #1\n", offset = 0, attempt = 0)))
        assertEquals("", guard.feed(StreamChunk("press #2\n", offset = 0, attempt = 1)))
        assertNotNull(guard.diverged)
        // Further chunks ignored after divergence
        assertEquals("", guard.feed(StreamChunk("done \"ok\"\n", offset = 9, attempt = 1)))
    }
}
