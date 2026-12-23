/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Optional TextToSpeech speaker initialized lazily when spoken replies or Live Mode are used.
 */
class VoiceReplySpeaker(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbacks = ConcurrentHashMap<String, () -> Unit>()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        val utteranceId = "sf_${UUID.randomUUID()}"
        if (onDone != null) {
            callbacks[utteranceId] = onDone
        }
        val instance = tts
        if (instance == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    val engine = tts
                    engine?.language = Locale.getDefault()
                    engine?.setOnUtteranceProgressListener(progressListener)
                    val res = engine?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                    if (res != TextToSpeech.SUCCESS) {
                        callbacks.remove(utteranceId)?.let { cb -> mainHandler.post { cb() } }
                    }
                } else {
                    callbacks.remove(utteranceId)?.let { cb -> mainHandler.post { cb() } }
                }
            }
        } else if (ready) {
            instance.setOnUtteranceProgressListener(progressListener)
            val res = instance.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (res != TextToSpeech.SUCCESS) {
                callbacks.remove(utteranceId)?.let { cb -> mainHandler.post { cb() } }
            }
        } else {
            callbacks.remove(utteranceId)?.let { cb -> mainHandler.post { cb() } }
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            val cb = utteranceId?.let { callbacks.remove(it) } ?: return
            mainHandler.post { cb() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            val cb = utteranceId?.let { callbacks.remove(it) } ?: return
            mainHandler.post { cb() }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            val cb = utteranceId?.let { callbacks.remove(it) } ?: return
            mainHandler.post { cb() }
        }
    }

    fun stop() {
        callbacks.clear()
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    fun shutdown() {
        ready = false
        callbacks.clear()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
    }
}
