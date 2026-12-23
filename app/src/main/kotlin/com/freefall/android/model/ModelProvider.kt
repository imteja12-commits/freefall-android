/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.flow.Flow
import java.net.URI

enum class ProviderKind(val displayName: String, val defaultBaseUrl: String, val defaultModel: String) {
    OPENAI_COMPATIBLE("OpenAI-compatible", "https://api.openai.com/v1", "gpt-4o-mini"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com/v1", "claude-sonnet-4-5"),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash"),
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
        Regex("sk-[A-Za-z0-9_-]{12,}"),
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
