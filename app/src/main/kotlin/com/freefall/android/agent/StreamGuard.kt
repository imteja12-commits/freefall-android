/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.model.StreamChunk
import java.util.TreeMap

/**
 * Ensures each streamed command line runs at most once even across duplicate chunks,
 * out-of-order deliveries, or retried stream attempts.
 * Ported from Freefall's brain/stream_guard.py.
 */
class StreamGuard {
    companion object {
        const val MAX_PENDING = 256
    }

    var text: String = ""
        private set

    var attempt: Int = 0
        private set

    private var got: String = ""
    private val pending = TreeMap<Int, String>()

    var repeats: Int = 0
        private set

    var reordered: Int = 0
        private set

    var restarts: Int = 0
        private set

    var diverged: String? = null
        private set

    val missing: Int
        get() = pending.size

    fun feed(chunk: StreamChunk): String {
        if (diverged != null) return ""

        val offset = chunk.offset
        if (offset == null) {
            got += chunk.text
            return emit()
        }

        if (chunk.attempt < attempt) {
            repeats++
            return ""
        }
        if (chunk.attempt > attempt) {
            attempt = chunk.attempt
            restarts++
            got = ""
            pending.clear()
        }

        val s = chunk.text
        if (offset < 0) {
            return stop("a chunk arrived with a negative offset")
        }
        val end = offset + s.length
        val have = got.length

        if (end <= have) {
            if (got.substring(offset, end) != s) {
                return stop("the same part of the reply arrived with different text")
            }
            repeats++
            return ""
        }

        if (offset > have) {
            val existing = pending[offset]
            if (existing != null) {
                if (existing != s) {
                    return stop("the same part of the reply arrived with different text")
                }
                repeats++
                return ""
            }
            if (pending.size >= MAX_PENDING) {
                return stop("too many chunks arrived out of order")
            }
            pending[offset] = s
            reordered++
            return ""
        }

        val overlap = have - offset
        if (got.substring(offset) != s.substring(0, overlap)) {
            return stop("the same part of the reply arrived with different text")
        }
        got += s.substring(overlap)
        drain()
        return emit()
    }

    private fun drain() {
        while (pending.isNotEmpty() && diverged == null) {
            val firstOffset = pending.firstKey()
            val have = got.length
            if (firstOffset > have) return
            val s = pending.remove(firstOffset) ?: continue
            val end = firstOffset + s.length
            if (end <= have) {
                if (got.substring(firstOffset, end) != s) {
                    stop("the same part of the reply arrived with different text")
                    return
                }
                continue
            }
            val overlap = have - firstOffset
            if (got.substring(firstOffset) != s.substring(0, overlap)) {
                stop("the same part of the reply arrived with different text")
                return
            }
            got += s.substring(overlap)
        }
    }

    private fun emit(): String {
        if (diverged != null) return ""
        val emittedLen = text.length
        if (got.length <= emittedLen) {
            if (text.substring(0, got.length) != got) {
                return stop("the model restarted its reply with different lines")
            }
            return ""
        }
        if (got.substring(0, emittedLen) != text) {
            return stop("the model restarted its reply with different lines")
        }
        val delta = got.substring(emittedLen)
        text = got
        return delta
    }

    private fun stop(reason: String): String {
        diverged = reason
        pending.clear()
        return ""
    }
}
