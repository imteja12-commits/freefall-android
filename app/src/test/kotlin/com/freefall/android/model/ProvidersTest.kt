/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProvidersTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        HttpClientFactory.updateAllowedInsecureHosts(setOf("${server.hostName}:${server.port}"))
    }

    @After
    fun tearDown() {
        HttpClientFactory.updateAllowedInsecureHosts(emptySet())
        server.shutdown()
    }

    @Test
    fun openAiStreamsDeltasIncrementally() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"press #1\\n\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"done \\\"ok\\\"\\n\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )

        val provider = OpenAiCompatibleProvider(
            ProviderConfig(
                kind = ProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-test-secret-1234567890",
                model = "gpt-4o-mini",
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        val chunks = provider.stream(listOf(ChatMessage("user", "hi")), imageJpeg = byteArrayOf(1, 2, 3)).toList()
        assertEquals("press #1\ndone \"ok\"\n", chunks.joinToString("") { it.text })
    }

    @Test
    fun anthropicStreamsTextDeltasAndRequiresMessageStop() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":10}}}\n\n" +
                        "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"back\\n\"}}\n\n" +
                        "data: {\"type\":\"message_stop\"}\n\n",
                ),
        )

        val provider = AnthropicProvider(
            ProviderConfig(
                kind = ProviderKind.ANTHROPIC,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-ant-secret-123456",
                model = "claude-sonnet-4-5",
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        val chunks = provider.stream(listOf(ChatMessage("user", "go back"))).toList()
        assertEquals("back\n", chunks.joinToString("") { it.text })
    }

    @Test
    fun geminiStreamsCandidatesAndSkipsThoughts() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"thinking\",\"thought\":true},{\"text\":\"home\\n\"}]}}]}\n\n",
                ),
        )

        val provider = GeminiProvider(
            ProviderConfig(
                kind = ProviderKind.GEMINI,
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "AIzaTestKey1234567890abcdef",
                model = "gemini-2.5-flash",
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        val chunks = provider.stream(listOf(ChatMessage("user", "home"))).toList()
        assertEquals("home\n", chunks.joinToString("") { it.text })
        assertEquals(CoordinateSpace.NORM_1000, provider.coordinateSpace)
    }

    @Test
    fun enforcesHttpsPolicyAndRedactsSecretsInErrors() = runTest {
        val blocked = HttpsPolicy.validateUrl("http://api.openai.com/v1", emptySet())
        assertTrue(blocked.isFailure)

        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("Invalid key sk-very-secret-key-999999"),
        )
        val provider = OpenAiCompatibleProvider(
            ProviderConfig(
                kind = ProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-very-secret-key-999999",
                model = "gpt-4o-mini",
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        var thrown: ProviderException? = null
        try {
            provider.stream(listOf(ChatMessage("user", "hi"))).toList()
        } catch (e: ProviderException) {
            thrown = e
        }
        assertEquals(401, thrown?.statusCode)
        assertFalse((thrown?.message ?: "").contains("sk-very-secret-key-999999"))
    }

    @Test
    fun detectsHalfStreamDisconnect() = runTest {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST),
        )
        val provider = OpenAiCompatibleProvider(
            ProviderConfig(
                kind = ProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-test",
                model = "gpt-4o-mini",
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        var caught: ProviderException? = null
        try {
            provider.stream(listOf(ChatMessage("user", "hi"))).toList()
        } catch (e: ProviderException) {
            caught = e
        }
        assertTrue(caught != null)
    }

    @Test
    fun groqUsesOpenAiCompatibleEndpointRedactsGskAndRetriesWithoutImage() = runTest {
        // First response rejects image_url with HTTP 400; retry succeeds with text-only payload
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("{\"error\":{\"message\":\"Model does not support image content for gsk_secret_token_987654321\"}}"),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"done \\\"groq ok\\\"\\n\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
        )

        val provider = ProviderFactory.create(
            ProviderConfig(
                kind = ProviderKind.GROQ,
                baseUrl = server.url("/openai/v1").toString(),
                apiKey = "gsk_secret_token_987654321",
                model = "qwen/qwen3.8-27b",
                visionEnabled = true,
                allowedInsecureHosts = setOf("${server.hostName}:${server.port}"),
            ),
        )
        assertTrue(provider.name.startsWith("groq:"))
        val chunks = provider.stream(listOf(ChatMessage("user", "hi")), imageJpeg = byteArrayOf(1, 2, 3)).toList()
        assertEquals("done \"groq ok\"\n", chunks.joinToString("") { it.text })
        assertEquals(2, server.requestCount)
        assertFalse(SecretRedactor.redact("Failed with gsk_secret_token_987654321").contains("gsk_"))
    }

    @Test
    fun parsesGroqGeminiAndAnthropicModelLists() {
        val groqRaw = """
            {"data":[
              {"id":"openai/gpt-oss-120b","owned_by":"OpenAI"},
              {"id":"qwen/qwen3.8-27b","owned_by":"Alibaba Cloud"},
              {"id":"whisper-large-v3-turbo","owned_by":"OpenAI"}
            ]}
        """.trimIndent()
        val groqModels = ModelDiscoveryClient.parseModelsJson(ProviderKind.GROQ, groqRaw)
        assertEquals(listOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b"), groqModels.map { it.id })
        assertFalse(groqModels.first { it.id == "openai/gpt-oss-120b" }.supportsVision)
        assertTrue(groqModels.first { it.id == "qwen/qwen3.8-27b" }.supportsVision)

        val geminiRaw = """
            {"models":[
              {"name":"models/gemini-3.8-flash","displayName":"Gemini 3.8 Flash","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-embedding-001","displayName":"Embedding","supportedGenerationMethods":["embedContent"]}
            ]}
        """.trimIndent()
        val geminiModels = ModelDiscoveryClient.parseModelsJson(ProviderKind.GEMINI, geminiRaw)
        assertEquals(listOf("gemini-3.8-flash"), geminiModels.map { it.id })

        val anthropicRaw = """
            {"data":[{"id":"claude-sonnet-5-6","display_name":"Claude Sonnet 5.6"}]}
        """.trimIndent()
        val anthropicModels = ModelDiscoveryClient.parseModelsJson(ProviderKind.ANTHROPIC, anthropicRaw)
        assertEquals(listOf("claude-sonnet-5-6"), anthropicModels.map { it.id })
    }
}
