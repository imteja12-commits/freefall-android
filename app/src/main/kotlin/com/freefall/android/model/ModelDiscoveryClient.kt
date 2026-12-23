/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/**
 * Fetches live model catalogs from the user's configured provider endpoint using the shared
 * OkHttp client, HTTPS policy, and key redaction.
 */
object ModelDiscoveryClient {

    private val json = Json { ignoreUnknownKeys = true }
    private val SKIP_PATTERNS = listOf(
        "whisper",
        "embedding",
        "tts",
        "moderation",
        "dall-e",
        "prompt-guard",
        "orpheus",
        "safeguard",
        "imagen",
        "veo",
        "lyria",
        "aqa",
    )

    suspend fun fetchModels(config: ProviderConfig): Result<List<ModelOption>> = withContext(Dispatchers.IO) {
        if (config.kind == ProviderKind.FAKE_DEMO) {
            return@withContext Result.success(ModelCatalog.presetsFor(ProviderKind.FAKE_DEMO))
        }
        val baseUrl = config.effectiveBaseUrl()
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(
                ProviderException(statusCode = 401, message = "Enter and save an API key first to fetch live models."),
            )
        }
        runCatching {
            HttpClientFactory.registerKnownSecret(config.apiKey)
            SecretRedactor.registerKnownSecret(config.apiKey)
            HttpsPolicy.validateUrl(baseUrl, config.allowedInsecureHosts).exceptionOrNull()?.let { throw it }

            val endpoint = "$baseUrl/models"
            val req = Request.Builder().url(endpoint).get().apply {
                when (config.kind) {
                    ProviderKind.GEMINI -> header("x-goog-api-key", config.apiKey)
                    ProviderKind.ANTHROPIC -> {
                        header("x-api-key", config.apiKey)
                        header("anthropic-version", "2023-06-01")
                    }
                    ProviderKind.GROQ, ProviderKind.OPENAI_COMPATIBLE -> {
                        header("Authorization", "Bearer ${config.apiKey}")
                    }
                    ProviderKind.FAKE_DEMO -> Unit
                }
            }.build()

            HttpClientFactory.client.newCall(req).execute().use { resp ->
                val raw = runCatching { resp.body.string() }.getOrDefault("")
                if (!resp.isSuccessful) {
                    val safe = SecretRedactor.redact(raw.take(220))
                    throw ProviderException(
                        statusCode = resp.code,
                        message = "Model lookup failed (HTTP ${resp.code}): $safe".trim(),
                    )
                }
                parseModelsJson(config.kind, raw)
            }
        }
    }

    internal fun parseModelsJson(kind: ProviderKind, rawJson: String): List<ModelOption> {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val extracted = when (kind) {
            ProviderKind.GEMINI -> {
                val list = root["models"] as? JsonArray ?: JsonArray(emptyList())
                list.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        .orEmpty()
                    if (methods.isNotEmpty() && "generateContent" !in methods) return@mapNotNull null
                    val id = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")?.trim()
                        ?: return@mapNotNull null
                    if (shouldSkipModel(id)) return@mapNotNull null
                    val title = obj["displayName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { id }
                    ModelOption(
                        id = id,
                        label = title,
                        note = "Live Gemini model",
                        supportsVision = true,
                    )
                }
            }
            ProviderKind.ANTHROPIC -> {
                val list = root["data"] as? JsonArray ?: JsonArray(emptyList())
                list.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@mapNotNull null
                    if (shouldSkipModel(id)) return@mapNotNull null
                    val title = obj["display_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { id }
                    ModelOption(
                        id = id,
                        label = title,
                        note = "Live Anthropic model",
                        supportsVision = true,
                    )
                }
            }
            ProviderKind.GROQ, ProviderKind.OPENAI_COMPATIBLE -> {
                val list = root["data"] as? JsonArray ?: JsonArray(emptyList())
                list.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim() ?: return@mapNotNull null
                    if (shouldSkipModel(id)) return@mapNotNull null
                    val owner = obj["owned_by"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val vision = ModelCatalog.isLikelyVisionCapable(kind, id)
                    ModelOption(
                        id = id,
                        label = id,
                        note = buildString {
                            if (owner.isNotBlank()) append(owner).append(" · ")
                            append(if (vision) "Vision + UI tree" else "Text / UI tree")
                        },
                        supportsVision = vision,
                    )
                }
            }
            ProviderKind.FAKE_DEMO -> ModelCatalog.presetsFor(ProviderKind.FAKE_DEMO)
        }
        return extracted.distinctBy { it.id }.sortedBy { it.id.lowercase() }
    }

    private fun shouldSkipModel(id: String): Boolean {
        val lower = id.lowercase()
        return SKIP_PATTERNS.any { it in lower }
    }
}
