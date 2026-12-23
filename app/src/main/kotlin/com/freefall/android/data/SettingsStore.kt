/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.freefall.android.model.ProviderConfig
import com.freefall.android.model.ProviderKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.freefallDataStore: DataStore<Preferences> by preferencesDataStore(name = "freefall_settings")

enum class VoiceRecognitionMode(val label: String) {
    AUTO("Auto (on-device first)"),
    ON_DEVICE_ONLY("On-device only"),
    ENDPOINT("Transcription endpoint"),
}

data class AppSettings(
    val providerKind: ProviderKind = ProviderKind.GEMINI,
    val baseUrl: String = ProviderKind.GEMINI.defaultBaseUrl,
    val model: String = ProviderKind.GEMINI.defaultModel,
    val providerModels: Map<ProviderKind, String> = emptyMap(),
    val providerBaseUrls: Map<ProviderKind, String> = emptyMap(),
    val visionEnabled: Boolean = true,
    val voiceMode: VoiceRecognitionMode = VoiceRecognitionMode.AUTO,
    val sttEndpointUrl: String = "https://api.openai.com/v1/audio/transcriptions",
    val sttModel: String = "whisper-1",
    val ttsRepliesEnabled: Boolean = false,
    val liveAutoSpeak: Boolean = true,
    val customBlockedPackages: Set<String> = emptySet(),
    val customAllowedPackages: Set<String> = emptySet(),
    val consentedHosts: Set<String> = emptySet(),
    val allowedInsecureHosts: Set<String> = emptySet(),
    val accessibilityDisclosureAccepted: Boolean = false,
    val setupCompleted: Boolean = false,
) {
    fun modelFor(kind: ProviderKind): String =
        if (kind == providerKind) model.ifBlank { kind.defaultModel }
        else providerModels[kind]?.takeIf { it.isNotBlank() } ?: kind.defaultModel

    fun baseUrlFor(kind: ProviderKind): String =
        if (kind == providerKind) baseUrl.ifBlank { kind.defaultBaseUrl }
        else providerBaseUrls[kind]?.takeIf { it.isNotBlank() } ?: kind.defaultBaseUrl

    fun toProviderConfig(apiKey: String): ProviderConfig = ProviderConfig(
        kind = providerKind,
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        visionEnabled = visionEnabled,
        allowedInsecureHosts = allowedInsecureHosts,
    )
}

class SettingsStore(private val context: Context) {

    private object Keys {
        val PROVIDER_KIND = stringPreferencesKey("provider_kind")
        val BASE_URL = stringPreferencesKey("base_url")
        val MODEL = stringPreferencesKey("model")
        val VISION_ENABLED = booleanPreferencesKey("vision_enabled")
        val VOICE_MODE = stringPreferencesKey("voice_mode")
        val STT_ENDPOINT = stringPreferencesKey("stt_endpoint_url")
        val STT_MODEL = stringPreferencesKey("stt_model")
        val TTS_REPLIES = booleanPreferencesKey("tts_replies_enabled")
        val LIVE_AUTO_SPEAK = booleanPreferencesKey("live_auto_speak")
        val CUSTOM_BLOCKED = stringSetPreferencesKey("custom_blocked_pkgs")
        val CUSTOM_ALLOWED = stringSetPreferencesKey("custom_allowed_pkgs")
        val CONSENTED_HOSTS = stringSetPreferencesKey("consented_hosts")
        val ALLOWED_INSECURE_HOSTS = stringSetPreferencesKey("allowed_insecure_hosts")
        val DISCLOSURE_ACCEPTED = booleanPreferencesKey("disclosure_accepted")
        val SETUP_COMPLETED = booleanPreferencesKey("setup_completed")

        fun modelFor(kind: ProviderKind) = stringPreferencesKey("model_${kind.name}")
        fun baseUrlFor(kind: ProviderKind) = stringPreferencesKey("base_url_${kind.name}")
    }

    val settingsFlow: Flow<AppSettings> = context.freefallDataStore.data.map { prefs ->
        val kindName = prefs[Keys.PROVIDER_KIND] ?: ProviderKind.GEMINI.name
        val kind = ProviderKind.entries.firstOrNull { it.name == kindName } ?: ProviderKind.GEMINI
        val voiceName = prefs[Keys.VOICE_MODE] ?: VoiceRecognitionMode.AUTO.name
        val voiceMode = VoiceRecognitionMode.entries.firstOrNull { it.name == voiceName } ?: VoiceRecognitionMode.AUTO
        val savedModels = ProviderKind.entries.associateWith { k ->
            prefs[Keys.modelFor(k)] ?: if (k == kind) (prefs[Keys.MODEL] ?: k.defaultModel) else k.defaultModel
        }
        val savedUrls = ProviderKind.entries.associateWith { k ->
            prefs[Keys.baseUrlFor(k)] ?: if (k == kind) (prefs[Keys.BASE_URL] ?: k.defaultBaseUrl) else k.defaultBaseUrl
        }
        AppSettings(
            providerKind = kind,
            baseUrl = prefs[Keys.BASE_URL] ?: savedUrls[kind] ?: kind.defaultBaseUrl,
            model = prefs[Keys.MODEL] ?: savedModels[kind] ?: kind.defaultModel,
            providerModels = savedModels,
            providerBaseUrls = savedUrls,
            visionEnabled = prefs[Keys.VISION_ENABLED] ?: true,
            voiceMode = voiceMode,
            sttEndpointUrl = prefs[Keys.STT_ENDPOINT] ?: "https://api.openai.com/v1/audio/transcriptions",
            sttModel = prefs[Keys.STT_MODEL] ?: "whisper-1",
            ttsRepliesEnabled = prefs[Keys.TTS_REPLIES] ?: false,
            liveAutoSpeak = prefs[Keys.LIVE_AUTO_SPEAK] ?: true,
            customBlockedPackages = prefs[Keys.CUSTOM_BLOCKED] ?: emptySet(),
            customAllowedPackages = prefs[Keys.CUSTOM_ALLOWED] ?: emptySet(),
            consentedHosts = prefs[Keys.CONSENTED_HOSTS] ?: emptySet(),
            allowedInsecureHosts = prefs[Keys.ALLOWED_INSECURE_HOSTS] ?: emptySet(),
            accessibilityDisclosureAccepted = prefs[Keys.DISCLOSURE_ACCEPTED] ?: false,
            setupCompleted = prefs[Keys.SETUP_COMPLETED] ?: false,
        )
    }

    suspend fun current(): AppSettings = settingsFlow.first()

    suspend fun updateProvider(kind: ProviderKind, baseUrl: String, model: String, visionEnabled: Boolean) {
        val cleanUrl = baseUrl.trim().ifBlank { kind.defaultBaseUrl }.trimEnd('/')
        val cleanModel = model.trim().ifBlank { kind.defaultModel }
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.PROVIDER_KIND] = kind.name
            prefs[Keys.BASE_URL] = cleanUrl
            prefs[Keys.MODEL] = cleanModel
            prefs[Keys.modelFor(kind)] = cleanModel
            prefs[Keys.baseUrlFor(kind)] = cleanUrl
            prefs[Keys.VISION_ENABLED] = visionEnabled
        }
    }

    suspend fun updateVoice(mode: VoiceRecognitionMode, sttEndpointUrl: String, sttModel: String, ttsEnabled: Boolean) {
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.VOICE_MODE] = mode.name
            prefs[Keys.STT_ENDPOINT] = sttEndpointUrl.trim().ifBlank { "https://api.openai.com/v1/audio/transcriptions" }
            prefs[Keys.STT_MODEL] = sttModel.trim().ifBlank { "whisper-1" }
            prefs[Keys.TTS_REPLIES] = ttsEnabled
        }
    }

    suspend fun setLiveAutoSpeak(enabled: Boolean) {
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.LIVE_AUTO_SPEAK] = enabled
        }
    }

    suspend fun addBlockedPackage(packageName: String) {
        val pkg = packageName.trim().lowercase()
        if (pkg.isBlank()) return
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_BLOCKED] = (prefs[Keys.CUSTOM_BLOCKED] ?: emptySet()) + pkg
            prefs[Keys.CUSTOM_ALLOWED] = (prefs[Keys.CUSTOM_ALLOWED] ?: emptySet()) - pkg
        }
    }

    suspend fun removeBlockedPackage(packageName: String) {
        val pkg = packageName.trim().lowercase()
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_BLOCKED] = (prefs[Keys.CUSTOM_BLOCKED] ?: emptySet()) - pkg
            prefs[Keys.CUSTOM_ALLOWED] = (prefs[Keys.CUSTOM_ALLOWED] ?: emptySet()) + pkg
        }
    }

    suspend fun grantHostConsent(host: String) {
        val normalized = host.trim().lowercase()
        if (normalized.isBlank()) return
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.CONSENTED_HOSTS] = (prefs[Keys.CONSENTED_HOSTS] ?: emptySet()) + normalized
        }
    }

    suspend fun revokeAllHostConsent() {
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.CONSENTED_HOSTS] = emptySet()
        }
    }

    suspend fun toggleAllowedInsecureHost(host: String, allow: Boolean) {
        val normalized = host.trim().lowercase()
        if (normalized.isBlank()) return
        context.freefallDataStore.edit { prefs ->
            val current = prefs[Keys.ALLOWED_INSECURE_HOSTS] ?: emptySet()
            prefs[Keys.ALLOWED_INSECURE_HOSTS] = if (allow) current + normalized else current - normalized
        }
    }

    suspend fun setAccessibilityDisclosureAccepted(accepted: Boolean) {
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.DISCLOSURE_ACCEPTED] = accepted
        }
    }

    suspend fun setSetupCompleted(completed: Boolean) {
        context.freefallDataStore.edit { prefs ->
            prefs[Keys.SETUP_COMPLETED] = completed
        }
    }
}
