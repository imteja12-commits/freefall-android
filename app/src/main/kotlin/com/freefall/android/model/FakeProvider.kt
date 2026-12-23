/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic offline provider for unit tests and the Setup Preview run without an API key.
 */
class FakeProvider(
    private val scriptedTurns: List<List<StreamChunk>> = defaultDemoTurns(),
    private val delayPerChunkMs: Long = 0L,
    private val throwOnTurn: Map<Int, Throwable> = emptyMap(),
) : ModelProvider {

    override val name: String = "fake:demo"
    override val supportsVision: Boolean = true
    override val coordinateSpace: CoordinateSpace = CoordinateSpace.PIXELS

    private val callCount = AtomicInteger(0)
    val recordedRequests = mutableListOf<RecordedRequest>()

    data class RecordedRequest(
        val turnIndex: Int,
        val messages: List<ChatMessage>,
        val hasImage: Boolean,
        val maxTokens: Int,
    )

    override fun stream(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): Flow<StreamChunk> = flow {
        val idx = callCount.getAndIncrement()
        recordedRequests += RecordedRequest(idx, messages, imageJpeg != null, maxTokens)
        throwOnTurn[idx]?.let { throw it }
        val chunks = scriptedTurns.getOrElse(idx) {
            listOf(StreamChunk("done \"Completed offline preview.\"\n"))
        }
        for (chunk in chunks) {
            if (delayPerChunkMs > 0) delay(delayPerChunkMs)
            emit(chunk)
        }
    }

    override suspend fun testConnection(): Result<Long> = Result.success(1L)

    companion object {
        fun fromReplies(vararg replies: String, delayPerChunkMs: Long = 0L): FakeProvider {
            val turns = replies.map { reply ->
                reply.chunked(12).mapIndexed { idx, piece ->
                    StreamChunk(text = piece, offset = idx * 12, attempt = 0)
                }
            }
            return FakeProvider(scriptedTurns = turns, delayPerChunkMs = delayPerChunkMs)
        }

        private fun defaultDemoTurns(): List<List<StreamChunk>> = listOf(
            listOf(
                StreamChunk("say \"Previewing step 1 on the current screen\"\n", offset = 0, attempt = 0),
                StreamChunk("press #1\n", offset = 49, attempt = 0),
                StreamChunk("done \"Offline preview completed\"\n", offset = 58, attempt = 0),
            ),
        )
    }
}

object ProviderFactory {
    fun create(config: ProviderConfig): ModelProvider = when (config.kind) {
        ProviderKind.OPENAI_COMPATIBLE, ProviderKind.GROQ -> OpenAiCompatibleProvider(config)
        ProviderKind.ANTHROPIC -> AnthropicProvider(config)
        ProviderKind.GEMINI -> GeminiProvider(config)
        ProviderKind.FAKE_DEMO -> FakeProvider()
    }
}
