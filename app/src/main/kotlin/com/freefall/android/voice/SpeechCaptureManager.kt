/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.freefall.android.data.AppSettings
import com.freefall.android.data.VoiceRecognitionMode
import com.freefall.android.model.HttpClientFactory
import com.freefall.android.model.HttpsPolicy
import com.freefall.android.model.ProviderException
import com.freefall.android.model.SecretRedactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

private const val SAMPLE_RATE_HZ = 16_000
private const val MAX_RECORD_SECONDS = 30
private const val MAX_RECORD_BYTES = SAMPLE_RATE_HZ * 2 * MAX_RECORD_SECONDS

data class SpeechUiState(
    val isListening: Boolean = false,
    val isTranscribing: Boolean = false,
    val partialText: String = "",
    val backendLabel: String = "",
    val error: String? = null,
)

object WavEncoder {
    fun pcm16MonoToWav(pcmBytes: ByteArray, sampleRate: Int = SAMPLE_RATE_HZ): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcmBytes.size
        val totalDataLen = dataSize + 36

        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(totalDataLen)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16) // PCM chunk size
        buffer.putShort(1.toShort()) // PCM format
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        buffer.put(pcmBytes)
        return buffer.array()
    }
}

class TranscriptionClient {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun transcribeWav(
        wavBytes: ByteArray,
        endpointUrl: String,
        model: String,
        apiKey: String,
        allowedInsecureHosts: Set<String>,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            HttpsPolicy.validateUrl(endpointUrl, allowedInsecureHosts).exceptionOrNull()?.let { throw it }
            if (apiKey.isNotBlank()) SecretRedactor.registerKnownSecret(apiKey)

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", model.ifBlank { "whisper-1" })
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    wavBytes.toRequestBody("audio/wav".toMediaType()),
                )
                .build()

            val req = Request.Builder()
                .url(endpointUrl)
                .post(multipart)
                .apply {
                    if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
                }
                .build()

            HttpClientFactory.client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body.string()
                if (!resp.isSuccessful) {
                    throw ProviderException(
                        statusCode = resp.code,
                        message = "Transcription failed (HTTP ${resp.code}): ${SecretRedactor.redact(bodyStr.take(180))}",
                    )
                }
                val parsed = runCatching { json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
                val text = parsed?.get("text")?.jsonPrimitive?.contentOrNull?.trim()
                if (text.isNullOrBlank()) {
                    throw ProviderException(message = "Transcription returned empty text.")
                }
                text
            }
        }
    }
}

/**
 * Push-to-talk speech recognition (never always-on, no wake word, no bundled speech model).
 * Checks API 31+ on-device SpeechRecognizer at runtime, falling back to system SpeechRecognizer
 * or 16 kHz mono AudioRecord uploaded to the user's transcription endpoint.
 */
class SpeechCaptureManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val transcriptionClient: TranscriptionClient = TranscriptionClient(),
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(SpeechUiState())
    val state: StateFlow<SpeechUiState> = _state.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var audioRecordJob: Job? = null
    private var currentPcmBuffer: ByteArrayOutputStream? = null
    private var activeCallback: ((String) -> Unit)? = null
    private var activeErrorCallback: ((Int, String) -> Unit)? = null
    private var activeSettings: AppSettings = AppSettings()
    private var activeSttKey: String = ""

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isOnDeviceAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun isAnySpeechRecognizerAvailable(): Boolean =
        isOnDeviceAvailable() || SpeechRecognizer.isRecognitionAvailable(context)

    fun startPushToTalk(
        settings: AppSettings,
        apiKey: String,
        onPartial: (String) -> Unit = {},
        onError: (Int, String) -> Unit = { _, _ -> },
        onFinal: (String) -> Unit,
    ) {
        if (!hasMicPermission()) {
            val msg = "Microphone permission is required for voice input."
            _state.value = SpeechUiState(error = msg)
            onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, msg)
            return
        }
        stopSilently()
        activeSettings = settings
        activeSttKey = apiKey
        activeCallback = onFinal
        activeErrorCallback = onError

        val useOnDevice = (settings.voiceMode == VoiceRecognitionMode.AUTO || settings.voiceMode == VoiceRecognitionMode.ON_DEVICE_ONLY) &&
            isOnDeviceAvailable()
        val useSystemRecognizer = settings.voiceMode == VoiceRecognitionMode.AUTO &&
            !useOnDevice &&
            SpeechRecognizer.isRecognitionAvailable(context)

        when {
            useOnDevice -> startPlatformRecognizer(onDevice = true, onPartial = onPartial, onError = onError, onFinal = onFinal)
            useSystemRecognizer -> startPlatformRecognizer(onDevice = false, onPartial = onPartial, onError = onError, onFinal = onFinal)
            settings.voiceMode == VoiceRecognitionMode.ON_DEVICE_ONLY -> {
                val msg = "On-device speech recognition is unavailable on this phone. Choose Auto or Transcription endpoint in Settings > Voice."
                _state.value = SpeechUiState(error = msg)
                onError(-1, msg)
            }
            else -> startAudioRecordFallback(onFinal)
        }
    }

    fun finishPushToTalk() {
        mainHandler.post {
            recognizer?.stopListening()
        }
        val recJob = audioRecordJob
        if (recJob != null) {
            recJob.cancel()
        }
    }

    fun cancel() {
        activeErrorCallback = null
        stopSilently()
        _state.value = SpeechUiState()
    }

    private fun stopSilently() {
        mainHandler.post {
            try {
                recognizer?.cancel()
                recognizer?.destroy()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
        audioRecordJob?.cancel()
        audioRecordJob = null
        currentPcmBuffer = null
    }

    private fun startPlatformRecognizer(
        onDevice: Boolean,
        onPartial: (String) -> Unit,
        onError: (Int, String) -> Unit,
        onFinal: (String) -> Unit,
    ) {
        val label = if (onDevice) "On-device SpeechRecognizer" else "System SpeechRecognizer"
        _state.value = SpeechUiState(isListening = true, backendLabel = label)

        mainHandler.post {
            val sr = if (onDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            recognizer = sr
            sr.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() {
                        _state.value = _state.value.copy(isListening = false, isTranscribing = true)
                    }

                    override fun onError(error: Int) {
                        val msg = mapRecognizerError(error)
                        _state.value = SpeechUiState(backendLabel = label, error = msg)
                        cleanupRecognizer()
                        onError(error, msg)
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        _state.value = SpeechUiState(backendLabel = label)
                        cleanupRecognizer()
                        if (text.isNotBlank()) onFinal(text)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotBlank()) {
                            _state.value = _state.value.copy(partialText = partial)
                            onPartial(partial)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                },
            )
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }
            sr.startListening(intent)
        }
    }

    private fun cleanupRecognizer() {
        mainHandler.post {
            try {
                recognizer?.destroy()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudioRecordFallback(onFinal: (String) -> Unit) {
        val label = "16kHz Endpoint STT"
        val endpoint = activeSettings.sttEndpointUrl
        if (HttpsPolicy.validateUrl(endpoint, activeSettings.allowedInsecureHosts).isFailure) {
            _state.value = SpeechUiState(
                backendLabel = label,
                error = "No speech recognizer available and transcription endpoint URL is invalid or non-HTTPS.",
            )
            return
        }

        _state.value = SpeechUiState(isListening = true, backendLabel = label)
        val pcmStream = ByteArrayOutputStream(32 * 1024)
        currentPcmBuffer = pcmStream

        audioRecordJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(SAMPLE_RATE_HZ / 5)

            val recorder = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
            } catch (t: Throwable) {
                _state.value = SpeechUiState(backendLabel = label, error = "Could not open microphone: ${t.message}")
                return@launch
            }

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                _state.value = SpeechUiState(backendLabel = label, error = "Microphone failed to initialize.")
                return@launch
            }

            try {
                recorder.startRecording()
                val buf = ByteArray(minBuf)
                while (isActive && pcmStream.size() < MAX_RECORD_BYTES) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        pcmStream.write(buf, 0, read)
                    }
                }
            } finally {
                try {
                    recorder.stop()
                } catch (_: Throwable) {
                }
                recorder.release()
            }

            val pcmBytes = pcmStream.toByteArray()
            currentPcmBuffer = null
            if (pcmBytes.size < 1600) {
                _state.value = SpeechUiState(backendLabel = label, error = "No speech captured.")
                return@launch
            }

            _state.value = SpeechUiState(isListening = false, isTranscribing = true, backendLabel = label)
            val wav = WavEncoder.pcm16MonoToWav(pcmBytes, SAMPLE_RATE_HZ)
            val res = transcriptionClient.transcribeWav(
                wavBytes = wav,
                endpointUrl = endpoint,
                model = activeSettings.sttModel,
                apiKey = activeSttKey,
                allowedInsecureHosts = activeSettings.allowedInsecureHosts,
            )
            res.fold(
                onSuccess = { text ->
                    _state.value = SpeechUiState(backendLabel = label)
                    withContext(Dispatchers.Main) { onFinal(text) }
                },
                onFailure = { err ->
                    val msg = (err as? ProviderException)?.plainUserGuidance() ?: (err.message ?: "Transcription failed.")
                    _state.value = SpeechUiState(backendLabel = label, error = msg)
                },
            )
        }
    }

    private fun mapRecognizerError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition network error."
        SpeechRecognizer.ERROR_NO_MATCH -> "Did not catch speech. Hold the mic and speak clearly."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy; try again."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
        else -> "Speech recognition error ($code)."
    }
}
