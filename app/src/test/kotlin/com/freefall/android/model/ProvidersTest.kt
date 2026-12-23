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
}
