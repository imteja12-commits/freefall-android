/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Optional TextToSpeech speaker (off by default). Initialized lazily only when enabled.
 */
class VoiceReplySpeaker(private val context: Context) {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready: Boolean = false

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val instance = tts
        if (instance == null) {
            tts = TextToSpeech(context.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale.getDefault()
                    tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "ff_say")
                }
            }
        } else if (ready) {
            instance.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "ff_say")
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    fun shutdown() {
        ready = false
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
    }
}
