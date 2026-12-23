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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

class OpenAiCompatibleProvider(
    private val config: ProviderConfig,
) : ModelProvider {

    private val json = Json { ignoreUnknownKeys = true }
    private val modelId = config.effectiveModel()
    private val baseUrl = config.effectiveBaseUrl()

    override val name: String = if (config.kind == ProviderKind.GROQ) "groq:$modelId" else "openai-compatible:$modelId"
    override val supportsVision: Boolean = config.visionEnabled && ModelCatalog.isLikelyVisionCapable(config.kind, modelId)
    override val coordinateSpace: CoordinateSpace = coordinateSpaceForModel(modelId, config.kind)

    override fun stream(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): Flow<StreamChunk> = flow {
        val headers = buildMap {
            put("Content-Type", "application/json")
            if (config.apiKey.isNotBlank()) {
                put("Authorization", "Bearer ${config.apiKey}")
            }
        }
        val endpoint = "$baseUrl/chat/completions"
        var allowImageThisTry = imageJpeg != null && supportsVision
        var retriedWithoutImage = false
        while (true) {
            var offset = 0
            val body = buildPayloadJson(messages, if (allowImageThisTry) imageJpeg else null, maxTokens)
            try {
                HttpClientFactory.streamSseJson(
                    url = endpoint,
                    headers = headers,
                    jsonBody = body,
                    allowedInsecureHosts = config.allowedInsecureHosts,
                    secretForRedaction = config.apiKey,
                ).collect { rawEvent ->
                    val obj = runCatching { json.parseToJsonElement(rawEvent).jsonObject }.getOrNull() ?: return@collect
                    obj["error"]?.let { errEl ->
                        val msg = (errEl as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: errEl.toString()
                        throw ProviderException(message = "Provider error: $msg")
                    }
                    val choices = (obj["choices"] as? JsonArray) ?: return@collect
                    for (choiceEl in choices) {
                        val choiceObj = choiceEl as? JsonObject ?: continue
                        val deltaObj = choiceObj["delta"] as? JsonObject ?: continue
                        val text = deltaObj["content"]?.jsonPrimitive?.contentOrNull
                        if (!text.isNullOrEmpty()) {
                            emit(StreamChunk(text = text, offset = offset, attempt = 0))
                            offset += text.length
                        }
                    }
                }
                return@flow
            } catch (pe: ProviderException) {
                val msgLower = pe.message.orEmpty().lowercase()
                val looksLikeUnsupportedImage = allowImageThisTry && !retriedWithoutImage && pe.statusCode == 400 &&
                    (listOf("image", "vision", "multimodal", "content").any { it in msgLower })
                if (looksLikeUnsupportedImage) {
                    allowImageThisTry = false
                    retriedWithoutImage = true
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
        if (reply.isBlank()) {
            throw ProviderException(message = "Model returned an empty response.")
        }
        (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
    }

    internal fun buildPayloadJson(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray?,
        maxTokens: Int,
    ): String {
        val lastUserIdx = messages.indexOfLast { it.role == "user" }
        val jsonMessages = buildJsonArray {
            messages.forEachIndexed { index, msg ->
                val attachImage = imageJpeg != null && supportsVision && index == lastUserIdx
                if (!attachImage) {
                    add(
                        buildJsonObject {
                            put("role", msg.role)
                            put("content", msg.content)
                        },
                    )
                } else {
                    val b64 = Base64.getEncoder().encodeToString(imageJpeg)
                    add(
                        buildJsonObject {
                            put("role", msg.role)
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject {
                                                    put("url", "data:image/jpeg;base64,$b64")
                                                },
                                            )
                                        },
                                    )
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
        }
        return buildJsonObject {
            put("model", JsonPrimitive(modelId))
            put("messages", jsonMessages)
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", 0.2)
        }.toString()
    }
}
