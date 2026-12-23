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

class FreefallUiController(
    private val context: Context,
    private val container: AppContainer,
) {
    val settingsFlow = container.settingsStore.settingsFlow
    val agentStateFlow = container.agentLoop.state
    val accessibilityStateFlow = container.accessibilityBridge.state
    val speechStateFlow = container.speechCaptureManager.state
    val extrasFlow = container.historyStore.snapshot

    private val _permissions = MutableStateFlow(readPermissions())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    private val _testState = MutableStateFlow(ConnectionTestState())
    val testState: StateFlow<ConnectionTestState> = _testState.asStateFlow()

    private val _pendingConsentTask = MutableStateFlow<String?>(null)
    val pendingConsentTask: StateFlow<String?> = _pendingConsentTask.asStateFlow()

    fun refreshPermissions() {
        _permissions.value = readPermissions()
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

    fun saveModelConfig(
        kind: ProviderKind,
        baseUrl: String,
        model: String,
        apiKey: String,
        visionEnabled: Boolean,
        allowInsecureHttpHost: Boolean,
    ) {
        container.appScope.launch {
            if (kind != ProviderKind.FAKE_DEMO && apiKey.isNotBlank()) {
                container.keyVault.saveKey(container.keyVault.slotFor(kind), apiKey)
            }
            container.settingsStore.updateProvider(kind, baseUrl, model, visionEnabled)
            val host = container.settingsStore.current().toProviderConfig("").targetHost()
            container.settingsStore.toggleAllowedInsecureHost(host, allowInsecureHttpHost)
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
            _testState.value = ConnectionTestState(running = true, message = "Testing $model…")
            val settings = container.settingsStore.current()
            val effectiveKey = apiKey.ifBlank { readKey(kind) }
            val cfg = settings.toProviderConfig(effectiveKey).copy(
                kind = kind,
                baseUrl = baseUrl.ifBlank { kind.defaultBaseUrl },
                model = model.ifBlank { kind.defaultModel },
                visionEnabled = visionEnabled,
            )
            val provider = ProviderFactory.create(cfg)
            val res = provider.testConnection()
            _testState.value = res.fold(
                onSuccess = { ms -> ConnectionTestState(running = false, success = true, message = "Connected (${ms} ms)") },
                onFailure = { err ->
                    val msg = (err as? com.freefall.android.model.ProviderException)?.plainUserGuidance()
                        ?: (err.message ?: "Connection failed")
                    ConnectionTestState(running = false, success = false, message = msg)
                },
            )
        }
    }

    fun saveVoiceConfig(mode: VoiceRecognitionMode, sttUrl: String, sttModel: String, ttsEnabled: Boolean) {
        container.appScope.launch {
            container.settingsStore.updateVoice(mode, sttUrl, sttModel, ttsEnabled)
        }
    }

    fun addBlockedPackage(pkg: String) {
        container.appScope.launch { container.settingsStore.addBlockedPackage(pkg) }
    }

    fun removeBlockedPackage(pkg: String) {
        container.appScope.launch { container.settingsStore.removeBlockedPackage(pkg) }
    }

    fun revokeHostConsents() {
        container.appScope.launch { container.settingsStore.revokeAllHostConsent() }
    }

    fun addAppNote(pkg: String, note: String) {
        container.appScope.launch { container.historyStore.addAppNote(pkg, note) }
    }

    fun removeAppNotes(pkg: String) {
        container.appScope.launch { container.historyStore.removeAppNotes(pkg) }
    }

    fun saveRoutine(title: String, commandText: String) {
        container.appScope.launch { container.historyStore.saveRoutine(title, commandText) }
    }

    fun deleteRoutine(id: String) {
        container.appScope.launch { container.historyStore.deleteRoutine(id) }
    }

    fun clearHistory() {
        container.appScope.launch { container.historyStore.clearHistory() }
    }

    fun clearAllKeys() {
        container.keyVault.clearAll()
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
