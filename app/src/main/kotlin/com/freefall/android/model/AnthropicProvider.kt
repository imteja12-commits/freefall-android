/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import android.os.SystemClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

private const val ANTHROPIC_VERSION = "2023-06-01"

class AnthropicProvider(
    private val config: ProviderConfig,
) : ModelProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val modelId = config.effectiveModel()
    private val baseUrl = config.effectiveBaseUrl()

    override val name: String = "anthropic:$modelId"
    override val supportsVision: Boolean = config.visionEnabled
    override val coordinateSpace: CoordinateSpace = CoordinateSpace.PIXELS

    override fun stream(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): Flow<StreamChunk> = flow {
        if (config.apiKey.isBlank()) {
            throw ProviderException(statusCode = 401, message = "Missing Anthropic API key.")
        }
        val body = buildPayloadJson(messages, imageJpeg, maxTokens)
        val headers = mapOf(
            "x-api-key" to config.apiKey,
            "anthropic-version" to ANTHROPIC_VERSION,
            "content-type" to "application/json",
        )
        var offset = 0
        var sawStop = false
        HttpClientFactory.streamSseJson(
            url = "$baseUrl/messages",
            headers = headers,
            jsonBody = body,
            allowedInsecureHosts = config.allowedInsecureHosts,
            secretForRedaction = config.apiKey,
        ).collect { rawEvent ->
            val obj = runCatching { json.parseToJsonElement(rawEvent).jsonObject }.getOrNull() ?: return@collect
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "content_block_delta" -> {
                    val delta = obj["delta"] as? JsonObject ?: return@collect
                    if (delta["type"]?.jsonPrimitive?.contentOrNull == "text_delta") {
                        val text = delta["text"]?.jsonPrimitive?.contentOrNull
                        if (!text.isNullOrEmpty()) {
                            emit(StreamChunk(text = text, offset = offset, attempt = 0))
                            offset += text.length
                        }
                    }
                }
                "error" -> {
                    val err = obj["error"] as? JsonObject
                    val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: err?.get("type")?.jsonPrimitive?.contentOrNull
                        ?: "Anthropic stream error"
                    throw ProviderException(message = msg)
                }
                "message_stop" -> {
                    sawStop = true
                }
            }
        }
        if (!sawStop && offset == 0) {
            throw ProviderException(isHalfStream = true, message = "Anthropic stream ended before message_stop.")
        }
    }

    override suspend fun testConnection(): Result<Long> = runCatching {
        val t0 = SystemClock.elapsedRealtime()
        val reply = StringBuilder()
        stream(
            messages = listOf(ChatMessage("user", "Reply with only OK.")),
            imageJpeg = null,
            maxTokens = 16,
        ).collect { chunk ->
            reply.append(chunk.text)
        }
        if (reply.isBlank()) throw ProviderException(message = "Anthropic returned an empty reply.")
        (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
    }

    internal fun buildPayloadJson(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): String {
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != "system" }
        val lastUserIdx = nonSystem.indexOfLast { it.role == "user" }
        val convo = buildJsonArray {
            nonSystem.forEachIndexed { idx, msg ->
                val attachImage = imageJpeg != null && supportsVision && idx == lastUserIdx
                add(
                    buildJsonObject {
                        put("role", if (msg.role == "assistant") "assistant" else "user")
                        put(
                            "content",
                            buildJsonArray {
                                if (attachImage) {
                                    val b64 = Base64.getEncoder().encodeToString(imageJpeg)
                                    add(
                                        buildJsonObject {
                                            put("type", "image")
                                            put(
                                                "source",
                                                buildJsonObject {
                                                    put("type", "base64")
                                                    put("media_type", "image/jpeg")
                                                    put("data", b64)
                                                },
                                            )
                                        },
                                    )
                                }
                                if (msg.content.isNotBlank()) {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", msg.content)
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }
        return buildJsonObject {
            put("model", modelId)
            put("max_tokens", maxTokens)
            put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            put("messages", convo)
        }.toString()
    }
}
