/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared OkHttpClient reused across all model and transcription calls, enforcing HTTPS-only
 * policy (including across redirects) and streaming SSE line-by-line.
 */
object HttpClientFactory {
    private val allowedInsecureHostsRef = AtomicReference<Set<String>>(emptySet())
    private val knownKeysRef = AtomicReference<Set<String>>(emptySet())

    fun updateAllowedInsecureHosts(hosts: Set<String>) {
        allowedInsecureHostsRef.set(hosts)
    }

    fun registerKnownSecret(secret: String) {
        if (secret.length >= 6) {
            knownKeysRef.set(knownKeysRef.get() + secret)
        }
    }

    private val httpsInterceptor = Interceptor { chain ->
        val req = chain.request()
        val check = HttpsPolicy.validateUrl(req.url.toString(), allowedInsecureHostsRef.get())
        check.exceptionOrNull()?.let { throw IOException(it.message, it) }
        chain.proceed(req)
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addNetworkInterceptor(httpsInterceptor)
            .build()
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    fun streamSseJson(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        allowedInsecureHosts: Set<String>,
        secretForRedaction: String = "",
    ): Flow<String> = flow {
        if (secretForRedaction.isNotBlank()) registerKnownSecret(secretForRedaction)
        HttpsPolicy.validateUrl(url, allowedInsecureHosts).exceptionOrNull()?.let { throw it }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }

        val call = client.newCall(reqBuilder.build())
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val code = response.code
                    val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                    val bodySnippet = runCatching { response.body.string() }.getOrDefault("").take(240)
                    val safeBody = SecretRedactor.redact(bodySnippet, knownKeysRef.get())
                    val msg = "HTTP $code: $safeBody".trim()
                    throw ProviderException(
                        statusCode = code,
                        retryAfterSeconds = retryAfter,
                        message = msg,
                    )
                }

                val source = response.body.source()
                val eventData = StringBuilder()
                while (currentCoroutineContext().isActive) {
                    val line = try {
                        source.readUtf8Line()
                    } catch (eof: EOFException) {
                        throw ProviderException(
                            isHalfStream = true,
                            message = "Stream ended unexpectedly before completion.",
                            cause = eof,
                        )
                    } catch (io: IOException) {
                        throw mapIoError(io, sawAnyData = eventData.isNotEmpty())
                    }
                    if (line == null) {
                        if (eventData.isNotEmpty()) {
                            val payload = eventData.toString().trim()
                            if (payload.isNotEmpty() && payload != "[DONE]") {
                                emit(payload)
                            }
                        }
                        break
                    }
                    if (line.isEmpty()) {
                        if (eventData.isNotEmpty()) {
                            val payload = eventData.toString().trim()
                            eventData.setLength(0)
                            if (payload == "[DONE]") break
                            if (payload.isNotEmpty()) emit(payload)
                        }
                        continue
                    }
                    if (line.startsWith(":")) continue
                    if (line.startsWith("data:")) {
                        if (eventData.isNotEmpty()) eventData.append('\n')
                        eventData.append(line.removePrefix("data:").trimStart())
                    }
                }
            }
        } catch (pe: ProviderException) {
            throw pe
        } catch (io: IOException) {
            throw mapIoError(io, sawAnyData = false)
        } finally {
            call.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private fun mapIoError(io: IOException, sawAnyData: Boolean): ProviderException {
        val causeChain = generateSequence<Throwable>(io) { it.cause }
        causeChain.filterIsInstance<ProviderException>().firstOrNull()?.let { return it }

        val message = SecretRedactor.redact(io.message.orEmpty(), knownKeysRef.get())
        return when {
            io is UnknownHostException || io is ConnectException -> ProviderException(
                isNetworkError = true,
                message = "No network connection or host unreachable ($message).",
                cause = io,
            )
            io is SocketTimeoutException -> ProviderException(
                isNetworkError = true,
                isHalfStream = sawAnyData,
                message = if (sawAnyData) "Model response timed out mid-stream." else "Request timed out.",
                cause = io,
            )
            else -> ProviderException(
                isNetworkError = true,
                isHalfStream = sawAnyData,
                message = if (sawAnyData) "Stream disconnected before finishing ($message)." else "Network error ($message).",
                cause = io,
            )
        }
    }
}
