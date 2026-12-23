/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.flow.Flow
import java.net.URI

enum class ProviderKind(val displayName: String, val defaultBaseUrl: String, val defaultModel: String) {
    OPENAI_COMPATIBLE("OpenAI-compatible", "https://api.openai.com/v1", "gpt-5.4-mini"),
    GROQ("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-5-6"),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.8-flash"),
    FAKE_DEMO("Offline Demo", "https://demo.local", "fake:demo"),
}

enum class CoordinateSpace { PIXELS, NORM_1000 }

data class ProviderConfig(
    val kind: ProviderKind,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val visionEnabled: Boolean = true,
    val allowedInsecureHosts: Set<String> = emptySet(),
) {
    fun effectiveBaseUrl(): String =
        baseUrl.trim().ifBlank { kind.defaultBaseUrl }.trimEnd('/')

    fun effectiveModel(): String =
        model.trim().ifBlank { kind.defaultModel }

    fun targetHost(): String {
        val url = effectiveBaseUrl()
        return runCatching {
            val uri = URI(url)
            val host = uri.host ?: return@runCatching url
            if (uri.port > 0) "$host:${uri.port}" else host
        }.getOrDefault(url)
    }
}

data class ChatMessage(
    val role: String, // "system" | "user" | "assistant"
    val content: String,
)

data class StreamChunk(
    val text: String,
    val offset: Int? = null,
    val attempt: Int = 0,
)

class ProviderException(
    val statusCode: Int? = null,
    val retryAfterSeconds: Long? = null,
    val isNetworkError: Boolean = false,
    val isHalfStream: Boolean = false,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(SecretRedactor.redact(message), cause) {

    fun plainUserGuidance(): String = when {
        statusCode == 401 || statusCode == 403 ->
            "API key rejected (HTTP $statusCode). Check your key in Settings > Model."
        statusCode == 429 ->
            "Rate limit reached (429). Wait a moment or pick another model."
        statusCode != null && statusCode >= 500 ->
            "Model server error (HTTP $statusCode). Try again shortly."
        isHalfStream ->
            "Connection dropped mid-reply. Re-checking the screen."
        isNetworkError ->
            message ?: "Network error. Check your connection and base URL."
        else ->
            message ?: "Model request failed."
    }
}

object SecretRedactor {
    private val registeredSecrets = java.util.Collections.synchronizedSet(HashSet<String>())
    private val TOKEN_PATTERNS = listOf(
        Regex("sk-ant-[A-Za-z0-9_-]{12,}"),
        Regex("sk-[A-Za-z0-9_-]{12,}"),
        Regex("gsk_[A-Za-z0-9_-]{12,}"),
        Regex("AIza[0-9A-Za-z_-]{16,}"),
        Regex("Bearer\\s+[A-Za-z0-9._-]{10,}", RegexOption.IGNORE_CASE),
    )

    fun registerKnownSecret(secret: String) {
        if (secret.length >= 6) {
            registeredSecrets.add(secret)
        }
    }

    fun redact(text: String, knownSecrets: Collection<String> = emptyList()): String {
        var out = text
        val combined = synchronized(registeredSecrets) { registeredSecrets.toList() } + knownSecrets
        for (secret in combined) {
            if (secret.length >= 6) {
                out = out.replace(secret, "[REDACTED]")
            }
        }
        for (rx in TOKEN_PATTERNS) {
            out = rx.replace(out, "[REDACTED]")
        }
        return out
    }
}

object HttpsPolicy {
    fun validateUrl(rawUrl: String, allowedInsecureHosts: Set<String>): Result<URI> {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) {
            return Result.failure(ProviderException(message = "Base URL cannot be empty."))
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return Result.failure(ProviderException(message = "Invalid URL format."))
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) {
            return Result.failure(ProviderException(message = "URL must include a host name."))
        }
        if (scheme == "https") return Result.success(uri)
        if (scheme != "http") {
            return Result.failure(ProviderException(message = "Only HTTPS URLs are allowed."))
        }
        val hostPort = if (uri.port > 0) "$host:${uri.port}" else host
        val normalizedAllowlist = allowedInsecureHosts.map { it.trim().lowercase() }.toSet()
        if (host in normalizedAllowlist || hostPort in normalizedAllowlist) {
            return Result.success(uri)
        }
        return Result.failure(
            ProviderException(
                message = "Plain HTTP to $hostPort is blocked. Use HTTPS or explicitly allow this host in Settings > Privacy.",
            ),
        )
    }
}

interface ModelProvider {
    val name: String
    val supportsVision: Boolean
    val coordinateSpace: CoordinateSpace

    fun stream(
        messages: List<ChatMessage>,
        imageJpeg: ByteArray? = null,
        maxTokens: Int = 600,
    ): Flow<StreamChunk>

    suspend fun testConnection(): Result<Long>
}

fun coordinateSpaceForModel(model: String, kind: ProviderKind): CoordinateSpace {
    if (kind == ProviderKind.GEMINI) return CoordinateSpace.NORM_1000
    val lower = model.lowercase().substringAfterLast('/')
    if (lower.startsWith("gemini") || lower.startsWith("qwen3-vl") || lower.startsWith("qwen3.5") || lower.startsWith("holo")) {
        return CoordinateSpace.NORM_1000
    }
    return CoordinateSpace.PIXELS
}

data class ModelOption(
    val id: String,
    val label: String,
    val note: String,
    val supportsVision: Boolean = true,
)

object ModelCatalog {
    fun presetsFor(kind: ProviderKind): List<ModelOption> = when (kind) {
        ProviderKind.GEMINI -> listOf(
            ModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", "Recommended · Fast multimodal & UI agent", supportsVision = true),
            ModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "Lowest latency & lightweight", supportsVision = true),
            ModelOption("gemini-4-neon", "Gemini 4 Neon", "Fast frontier multimodal", supportsVision = true),
            ModelOption("gemini-4-carbon", "Gemini 4 Carbon", "Deep reasoning frontier", supportsVision = true),
            ModelOption("gemini-3.6-flash", "Gemini 3.6 Flash", "Balanced speed & accuracy", supportsVision = true),
            ModelOption("gemini-2.5-flash", "Gemini 2.5 Flash", "Legacy compatibility alias", supportsVision = true),
        )
        ProviderKind.GROQ -> listOf(
            ModelOption("openai/gpt-oss-120b", "GPT-OSS 120B", "Recommended · 500 tok/s UI-tree reasoning", supportsVision = false),
            ModelOption("openai/gpt-oss-20b", "GPT-OSS 20B", "Ultra-fast 1000 tok/s UI-tree agent", supportsVision = false),
            ModelOption("qwen/qwen3.8-27b", "Qwen 3.8 27B (Vision)", "Multimodal screenshots + UI tree", supportsVision = true),
            ModelOption("meta-models/muse-spark-open", "Muse Spark Open", "Fast open-weights model", supportsVision = false),
            ModelOption("minimaxai/minimax-m2.7", "MiniMax M2.7", "Long-context open model", supportsVision = false),
            ModelOption("llama-3.3-70b-versatile", "Llama 3.3 70B", "Enterprise tier model", supportsVision = false),
            ModelOption("llama-3.1-8b-instant", "Llama 3.1 8B Instant", "Enterprise tier instant model", supportsVision = false),
        )
        ProviderKind.OPENAI_COMPATIBLE -> listOf(
            ModelOption("gpt-5.4-mini", "GPT-5.4 Mini", "Recommended · Fast multimodal", supportsVision = true),
            ModelOption("gpt-5.4-nano", "GPT-5.4 Nano", "Ultra-low latency multimodal", supportsVision = true),
            ModelOption("gpt-6-luna", "GPT-6 Luna", "Fast everyday frontier", supportsVision = true),
            ModelOption("gpt-6-astra", "GPT-6 Astra", "Flagship reasoning", supportsVision = true),
            ModelOption("gpt-4o-mini", "GPT-4o Mini", "Compact multimodal", supportsVision = true),
            ModelOption("gpt-4o", "GPT-4o", "Classic multimodal", supportsVision = true),
        )
        ProviderKind.ANTHROPIC -> listOf(
            ModelOption("claude-sonnet-5-6", "Claude Sonnet 5.6", "Recommended · Fast & accurate", supportsVision = true),
            ModelOption("claude-haiku-5-5", "Claude Haiku 5.5", "Fast lightweight Claude", supportsVision = true),
            ModelOption("claude-sonnet-5-5", "Claude Sonnet 5.5", "High-res vision & agentic", supportsVision = true),
            ModelOption("claude-sonnet-4-6", "Claude Sonnet 4.6", "Previous generation Sonnet", supportsVision = true),
            ModelOption("claude-opus-5-6", "Claude Opus 5.6", "Flagship deep reasoning", supportsVision = true),
            ModelOption("claude-haiku-4-5", "Claude Haiku 4.5", "Legacy lightweight model", supportsVision = true),
        )
        ProviderKind.FAKE_DEMO -> listOf(
            ModelOption("fake:demo", "Offline Preview Demo", "Deterministic local test model", supportsVision = true),
        )
    }

    fun isLikelyVisionCapable(kind: ProviderKind, modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        return when (kind) {
            ProviderKind.GEMINI, ProviderKind.ANTHROPIC, ProviderKind.FAKE_DEMO -> true
            ProviderKind.GROQ -> listOf("qwen3.8", "qwen3.6", "llama-4", "llava", "vision", "-vl").any { it in lower }
            ProviderKind.OPENAI_COMPATIBLE -> {
                val textOnly = listOf("gpt-oss", "llama-3", "deepseek-r1", "o1-mini")
                !textOnly.any { it in lower } || listOf("-vl", "vision", "scout", "maverick").any { it in lower }
            }
        }
    }
}

