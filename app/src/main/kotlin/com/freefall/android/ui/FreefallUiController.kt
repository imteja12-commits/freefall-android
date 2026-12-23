/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.freefall.android.AppContainer
import com.freefall.android.agent.AgentMode
import com.freefall.android.agent.InstantCommands
import com.freefall.android.agent.InstantMatchResult
import com.freefall.android.data.AppSettings
import com.freefall.android.data.VoiceRecognitionMode
import com.freefall.android.model.ModelDiscoveryClient
import com.freefall.android.model.ModelOption
import com.freefall.android.model.ProviderException
import com.freefall.android.model.ProviderFactory
import com.freefall.android.model.ProviderKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ConnectionTestState(
    val running: Boolean = false,
    val message: String? = null,
    val success: Boolean = false,
)

data class ModelFetchState(
    val running: Boolean = false,
    val message: String? = null,
    val isError: Boolean = false,
)

data class SettingsFeedback(
    val message: String,
    val isError: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

class FreefallUiController(
    private val context: Context,
    private val container: AppContainer,
) {
    val settingsFlow = container.settingsStore.settingsFlow
    val agentStateFlow = container.agentLoop.state
    val liveStateFlow = container.liveState
    val accessibilityStateFlow = container.accessibilityBridge.state
    val speechStateFlow = container.speechCaptureManager.state
    val extrasFlow = container.historyStore.snapshot

    private val _permissions = MutableStateFlow(readPermissions())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _testState = MutableStateFlow(ConnectionTestState())
    val testState: StateFlow<ConnectionTestState> = _testState.asStateFlow()

    private val _modelFetchState = MutableStateFlow(ModelFetchState())
    val modelFetchState: StateFlow<ModelFetchState> = _modelFetchState.asStateFlow()

    private val _discoveredModels = MutableStateFlow<Map<ProviderKind, List<ModelOption>>>(emptyMap())
    val discoveredModels: StateFlow<Map<ProviderKind, List<ModelOption>>> = _discoveredModels.asStateFlow()

    private val _savedKeyPreviews = MutableStateFlow(container.keyVault.allMaskedPreviews())
    val savedKeyPreviews: StateFlow<Map<ProviderKind, String>> = _savedKeyPreviews.asStateFlow()

    private val _settingsFeedback = MutableStateFlow<SettingsFeedback?>(null)
    val settingsFeedback: StateFlow<SettingsFeedback?> = _settingsFeedback.asStateFlow()

    private val _pendingConsentTask = MutableStateFlow<String?>(null)
    val pendingConsentTask: StateFlow<String?> = _pendingConsentTask.asStateFlow()

    fun refreshPermissions() {
        _permissions.value = readPermissions()
        _savedKeyPreviews.value = container.keyVault.allMaskedPreviews()
    }

    fun readPermissions(): PermissionSnapshot {
        val ax = container.accessibilityBridge.state.value.serviceConnected
        val overlay = ax || Settings.canDrawOverlays(context)
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return PermissionSnapshot(
            accessibilityEnabled = ax,
            overlayEnabled = overlay,
            notificationsEnabled = notif,
            microphoneEnabled = mic,
            exactAlarmsAllowed = container.routineAlarmScheduler.canScheduleExactAlarms(),
            ignoringBatteryOptimizations = container.isIgnoringBatteryOptimizations(),
            onDeviceSpeechAvailable = container.speechCaptureManager.isOnDeviceAvailable(),
        )
    }

    fun setMode(mode: AgentMode) {
        container.agentLoop.setMode(mode)
    }

    fun stopAgent() {
        container.requestEmergencyStop("Stopped by user.")
    }

    fun toggleLiveMode() {
        container.toggleLiveMode()
    }

    fun submitTaskText(rawText: String) {
        val task = rawText.trim()
        if (task.isEmpty()) return

        container.appScope.launch {
            val settings = container.settingsStore.current()
            val table = container.screenObserver.currentTable()
            val isInstant = InstantCommands.match(task, table = table) is InstantMatchResult.Matched
            if (!isInstant && settings.providerKind != ProviderKind.FAKE_DEMO) {
                val cfg = settings.toProviderConfig(readKey(settings.providerKind))
                val host = cfg.targetHost().lowercase()
                if (host !in settings.consentedHosts) {
                    _pendingConsentTask.value = task
                    return@launch
                }
            }
            container.submitTask(task)
        }
    }

    fun confirmHostConsentAndRun(settings: AppSettings) {
        val pending = _pendingConsentTask.value
        _pendingConsentTask.value = null
        val host = settings.toProviderConfig("").targetHost().lowercase()
        container.appScope.launch {
            container.settingsStore.grantHostConsent(host)
            if (!pending.isNullOrBlank()) {
                container.submitTask(pending)
            }
        }
    }

    fun dismissConsentPrompt() {
        _pendingConsentTask.value = null
    }

    fun startVoiceHold() {
        container.startBubbleVoice()
    }

    fun stopVoiceHold() {
        container.finishBubbleVoice()
    }

    fun showBubble() {
        container.overlayManager.showBubble()
    }

    fun readKey(kind: ProviderKind): String =
        container.keyVault.readKey(container.keyVault.slotFor(kind))

    fun clearFeedback() {
        _settingsFeedback.value = null
    }

    fun saveModelConfig(
        kind: ProviderKind,
        baseUrl: String,
        model: String,
        apiKey: String,
        visionEnabled: Boolean,
        allowInsecureHttpHost: Boolean,
    ) {
        container.appScope.launch {
            val cleanKey = apiKey.trim()
            val hadKey = container.keyVault.hasKey(container.keyVault.slotFor(kind))
            if (kind != ProviderKind.FAKE_DEMO && cleanKey.isNotEmpty()) {
                container.keyVault.saveKey(container.keyVault.slotFor(kind), cleanKey)
            }
            val effectiveModel = model.trim().ifBlank { kind.defaultModel }
            val effectiveUrl = baseUrl.trim().ifBlank { kind.defaultBaseUrl }
            container.settingsStore.updateProvider(kind, effectiveUrl, effectiveModel, visionEnabled)
            val host = container.settingsStore.current().toProviderConfig("").targetHost()
            container.settingsStore.toggleAllowedInsecureHost(host, allowInsecureHttpHost)
            _savedKeyPreviews.value = container.keyVault.allMaskedPreviews()

            val msg = when {
                kind == ProviderKind.FAKE_DEMO -> "Switched to Offline Demo mode."
                cleanKey.isNotEmpty() && hadKey -> "Updated ${kind.displayName} key (${_savedKeyPreviews.value[kind]}) and model $effectiveModel."
                cleanKey.isNotEmpty() -> "Saved ${kind.displayName} key (${_savedKeyPreviews.value[kind]}) and model $effectiveModel."
                hadKey -> "Saved ${kind.displayName} model $effectiveModel (keeping stored key)."
                else -> "Saved ${kind.displayName} model $effectiveModel (enter an API key to run live tasks)."
            }
            _settingsFeedback.value = SettingsFeedback(message = msg, isError = false)
        }
    }

    fun deleteKeyForProvider(kind: ProviderKind) {
        container.keyVault.deleteKey(kind)
        _savedKeyPreviews.value = container.keyVault.allMaskedPreviews()
        _settingsFeedback.value = SettingsFeedback(
            message = "Removed saved API key for ${kind.displayName}.",
            isError = false,
        )
    }

    fun fetchModelsForProvider(
        kind: ProviderKind,
        baseUrl: String,
        apiKeyInput: String,
    ) {
        container.appScope.launch {
            _modelFetchState.value = ModelFetchState(running = true, message = "Fetching ${kind.displayName} models…")
            val settings = container.settingsStore.current()
            val effectiveKey = apiKeyInput.trim().ifBlank { readKey(kind) }
            val cfg = settings.toProviderConfig(effectiveKey).copy(
                kind = kind,
                baseUrl = baseUrl.trim().ifBlank { kind.defaultBaseUrl },
            )
            val res = ModelDiscoveryClient.fetchModels(cfg)
            res.fold(
                onSuccess = { models ->
                    _discoveredModels.value = _discoveredModels.value + (kind to models)
                    _modelFetchState.value = ModelFetchState(
                        running = false,
                        message = if (models.isEmpty()) "No chat models returned; using presets." else "Loaded ${models.size} live models.",
                        isError = false,
                    )
                },
                onFailure = { err ->
                    val msg = (err as? ProviderException)?.plainUserGuidance() ?: (err.message ?: "Failed to load models")
                    _modelFetchState.value = ModelFetchState(running = false, message = msg, isError = true)
                },
            )
        }
    }

    fun testModelConnection(
        kind: ProviderKind,
        baseUrl: String,
        model: String,
        apiKey: String,
        visionEnabled: Boolean,
    ) {
        container.appScope.launch {
            val effectiveModel = model.trim().ifBlank { kind.defaultModel }
            _testState.value = ConnectionTestState(running = true, message = "Testing $effectiveModel…")
            val settings = container.settingsStore.current()
            val effectiveKey = apiKey.trim().ifBlank { readKey(kind) }
            val cfg = settings.toProviderConfig(effectiveKey).copy(
                kind = kind,
                baseUrl = baseUrl.trim().ifBlank { kind.defaultBaseUrl },
                model = effectiveModel,
                visionEnabled = visionEnabled,
            )
            val provider = ProviderFactory.create(cfg)
            val res = provider.testConnection()
            _testState.value = res.fold(
                onSuccess = { ms -> ConnectionTestState(running = false, success = true, message = "Connected (${ms} ms)") },
                onFailure = { err ->
                    val msg = (err as? ProviderException)?.plainUserGuidance() ?: (err.message ?: "Connection failed")
                    ConnectionTestState(running = false, success = false, message = msg)
                },
            )
        }
    }

    fun saveVoiceConfig(
        mode: VoiceRecognitionMode,
        sttUrl: String,
        sttModel: String,
        ttsEnabled: Boolean,
        liveAutoSpeak: Boolean,
    ) {
        container.appScope.launch {
            container.settingsStore.updateVoice(mode, sttUrl, sttModel, ttsEnabled)
            container.settingsStore.setLiveAutoSpeak(liveAutoSpeak)
            _settingsFeedback.value = SettingsFeedback(message = "Saved voice & Live settings.", isError = false)
        }
    }

    fun addBlockedPackage(pkg: String) {
        container.appScope.launch { container.settingsStore.addBlockedPackage(pkg) }
    }

    fun removeBlockedPackage(pkg: String) {
        container.appScope.launch { container.settingsStore.removeBlockedPackage(pkg) }
    }

    fun revokeHostConsents() {
        container.appScope.launch {
            container.settingsStore.revokeAllHostConsent()
            _settingsFeedback.value = SettingsFeedback(message = "Cleared consented model hosts.", isError = false)
        }
    }

    fun addAppNote(pkg: String, note: String) {
        container.appScope.launch { container.historyStore.addAppNote(pkg, note) }
    }

    fun removeAppNotes(pkg: String) {
        container.appScope.launch { container.historyStore.removeAppNotes(pkg) }
    }

    fun saveRoutine(title: String, commandText: String) {
        upsertRoutine(null, title, commandText, hour = null, minute = null, daysOfWeek = emptySet(), enabled = true)
    }

    fun upsertRoutine(
        id: String?,
        title: String,
        commandText: String,
        hour: Int?,
        minute: Int?,
        daysOfWeek: Set<Int>,
        enabled: Boolean,
    ) {
        container.appScope.launch {
            val saved = container.historyStore.upsertRoutine(
                id = id,
                title = title,
                commandText = commandText,
                hour = hour,
                minute = minute,
                daysOfWeek = daysOfWeek,
                enabled = enabled,
            ) ?: return@launch
            if (saved.enabled && saved.hour != null && saved.minute != null) {
                container.routineAlarmScheduler.scheduleRoutine(saved)
            } else {
                container.routineAlarmScheduler.cancelRoutine(saved.id)
            }
        }
    }

    fun toggleRoutine(id: String, enabled: Boolean) {
        container.appScope.launch {
            val updated = container.historyStore.setRoutineEnabled(id, enabled) ?: return@launch
            if (updated.enabled && updated.hour != null && updated.minute != null) {
                container.routineAlarmScheduler.scheduleRoutine(updated)
            } else {
                container.routineAlarmScheduler.cancelRoutine(updated.id)
            }
        }
    }

    fun deleteRoutine(id: String) {
        container.appScope.launch {
            container.routineAlarmScheduler.cancelRoutine(id)
            container.historyStore.deleteRoutine(id)
        }
    }

    fun clearHistory() {
        container.appScope.launch { container.historyStore.clearHistory() }
    }

    fun clearAllKeys() {
        container.keyVault.clearAll()
        _savedKeyPreviews.value = container.keyVault.allMaskedPreviews()
        _settingsFeedback.value = SettingsFeedback(message = "Deleted all stored API keys.", isError = false)
    }

    fun acceptAccessibilityDisclosure() {
        container.appScope.launch { container.settingsStore.setAccessibilityDisclosureAccepted(true) }
    }

    fun grantHostConsent(host: String) {
        container.appScope.launch { container.settingsStore.grantHostConsent(host) }
    }

    fun completeSetup() {
        container.appScope.launch { container.settingsStore.setSetupCompleted(true) }
    }

    fun runSetupPreviewDemo(onDone: (String) -> Unit) {
        container.agentLoop.setMode(AgentMode.PREVIEW)
        container.submitTask(
            rawTask = "Show me where the first button is",
            overrideProviderKind = ProviderKind.FAKE_DEMO,
        ) { summary ->
            onDone(summary.summary)
        }
    }

    fun refreshElementTree() {
        container.accessibilityBridge.requestRefresh()
    }
}
