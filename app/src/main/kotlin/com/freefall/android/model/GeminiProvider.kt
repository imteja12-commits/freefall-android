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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

class GeminiProvider(
    private val config: ProviderConfig,
) : ModelProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val modelId = config.effectiveModel().removePrefix("models/")
    private val baseUrl = config.effectiveBaseUrl()

    override val name: String = "gemini:$modelId"
    override val supportsVision: Boolean = config.visionEnabled
    override val coordinateSpace: CoordinateSpace = CoordinateSpace.NORM_1000

    override fun stream(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): Flow<StreamChunk> = flow {
        if (config.apiKey.isBlank()) {
            throw ProviderException(statusCode = 401, message = "Missing Gemini API key.")
        }
        val endpoint = "$baseUrl/models/$modelId:streamGenerateContent?alt=sse"
        val headers = mapOf(
            "x-goog-api-key" to config.apiKey,
            "content-type" to "application/json",
        )
        var includeThinking = true
        var retriedWithoutThinking = false
        while (true) {
            var yieldedAny = false
            var offset = 0
            try {
                val payload = buildPayloadJson(messages, imageJpeg, maxTokens, includeThinking)
                HttpClientFactory.streamSseJson(
                    url = endpoint,
                    headers = headers,
                    jsonBody = payload,
                    allowedInsecureHosts = config.allowedInsecureHosts,
                    secretForRedaction = config.apiKey,
                ).collect { rawEvent ->
                    val obj = runCatching { json.parseToJsonElement(rawEvent).jsonObject }.getOrNull() ?: return@collect
                    obj["error"]?.let { errEl ->
                        val errObj = errEl as? JsonObject
                        val status = errObj?.get("status")?.jsonPrimitive?.contentOrNull ?: "error"
                        val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: ""
                        throw ProviderException(message = "Gemini $status: $msg".trim())
                    }
                    val candidates = obj["candidates"] as? JsonArray ?: return@collect
                    for (candEl in candidates) {
                        val candObj = candEl as? JsonObject ?: continue
                        val content = candObj["content"] as? JsonObject ?: continue
                        val parts = content["parts"] as? JsonArray ?: continue
                        for (partEl in parts) {
                            val part = partEl as? JsonObject ?: continue
                            val isThought = part["thought"]?.jsonPrimitive?.booleanOrNull == true
                            val text = part["text"]?.jsonPrimitive?.contentOrNull
                            if (!isThought && !text.isNullOrEmpty()) {
                                yieldedAny = true
                                emit(StreamChunk(text = text, offset = offset, attempt = 0))
                                offset += text.length
                            }
                        }
                    }
                }
                return@flow
            } catch (pe: ProviderException) {
                if (!yieldedAny && !retriedWithoutThinking && pe.statusCode == 400 && includeThinking) {
                    includeThinking = false
                    retriedWithoutThinking = true
                    continue
                }
                throw pe
            }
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
        if (reply.isBlank()) throw ProviderException(message = "Gemini returned an empty reply.")
        (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
    }

    internal fun buildPayloadJson(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
        includeThinking: Boolean,
    ): String {
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != "system" }
        val lastUserIdx = nonSystem.indexOfLast { it.role == "user" }
        val contents = buildJsonArray {
            nonSystem.forEachIndexed { idx, msg ->
                val attachImage = imageJpeg != null && supportsVision && idx == lastUserIdx
                add(
                    buildJsonObject {
                        put("role", if (msg.role == "assistant") "model" else "user")
                        put(
                            "parts",
                            buildJsonArray {
                                if (attachImage) {
                                    val b64 = Base64.getEncoder().encodeToString(imageJpeg)
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inlineData",
                                                buildJsonObject {
                                                    put("mimeType", "image/jpeg")
                                                    put("data", b64)
                                                },
                                            )
                                        },
                                    )
                                }
                                if (msg.content.isNotBlank()) {
                                    add(buildJsonObject { put("text", msg.content) })
                                }
                            },
                        )
                    },
                )
            }
        }

        val thinkingConfig = if (includeThinking) defaultThinkingConfig(modelId) else null
        val outputBudget = if (thinkingConfig != null) maxOf(maxTokens, maxTokens + 1024) else maxTokens

        return buildJsonObject {
            if (systemText.isNotBlank()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", systemText) }) })
                    },
                )
            }
            put("contents", contents)
            put(
                "generationConfig",
                buildJsonObject {
                    put("maxOutputTokens", outputBudget)
                    put("temperature", 0.2)
                    thinkingConfig?.let { put("thinkingConfig", it) }
                },
            )
        }.toString()
    }

    private fun defaultThinkingConfig(model: String): JsonObject? {
        val m = Regex("gemini-(\\d+)(?:\\.(\\d+))?").find(model.lowercase())
        val major = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2
        val minor = m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        if (major >= 4) {
            if (listOf("live", "image", "tts", "embedding", "decision").any { it in model.lowercase() }) return null
            return buildJsonObject { put("thinkingLevel", "low") }
        }
        if ("flash" !in model.lowercase()) return null
        if (major < 3) return buildJsonObject { put("thinkingBudget", 0) }
        if (major == 3 && minor >= 8) return buildJsonObject { put("thinkingLevel", "low") }
        return buildJsonObject { put("thinkingLevel", "minimal") }
    }
}
