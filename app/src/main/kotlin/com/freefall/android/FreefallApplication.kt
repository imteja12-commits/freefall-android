/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android

import android.app.Application
import android.content.ComponentCallbacks2
import com.freefall.android.agent.AgentLoop
import com.freefall.android.agent.AgentStatus
import com.freefall.android.agent.InstantCommands
import com.freefall.android.agent.InstantMatchResult
import com.freefall.android.agent.TaskRunSummary
import com.freefall.android.data.KeyVault
import com.freefall.android.data.SettingsStore
import com.freefall.android.data.TaskHistoryEntry
import com.freefall.android.data.TaskHistoryStore
import com.freefall.android.device.AccessibilityBridge
import com.freefall.android.device.ActionExecutor
import com.freefall.android.device.AndroidActionExecutor
import com.freefall.android.device.AndroidScreenObserver
import com.freefall.android.device.DeviceController
import com.freefall.android.device.IntentLauncher
import com.freefall.android.device.ScreenshotHelper
import com.freefall.android.model.HttpClientFactory
import com.freefall.android.model.ProviderFactory
import com.freefall.android.model.ProviderKind
import com.freefall.android.overlay.AgentNotificationHelper
import com.freefall.android.overlay.OverlayManager
import com.freefall.android.safety.AppBlockList
import com.freefall.android.safety.SafetyGate
import com.freefall.android.voice.SpeechCaptureManager
import com.freefall.android.voice.VoiceReplySpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

class FreefallApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }
}

/**
 * Manual dependency container for the single-process Freefall Android app.
 */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val backgroundExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "freefall-bg").apply { isDaemon = true }
    }
    val backgroundDispatcher = backgroundExecutor.asCoroutineDispatcher()

    val settingsStore: SettingsStore = SettingsStore(app)
    val keyVault: KeyVault = KeyVault(app)
    val historyStore: TaskHistoryStore = TaskHistoryStore(app)

    val accessibilityBridge: AccessibilityBridge = AccessibilityBridge()
    val intentLauncher: IntentLauncher = IntentLauncher(app)
    val deviceController: DeviceController = DeviceController(app)
    val screenshotHelper: ScreenshotHelper = ScreenshotHelper(backgroundExecutor)
    val notificationHelper: AgentNotificationHelper = AgentNotificationHelper(app)
    val speechCaptureManager: SpeechCaptureManager = SpeechCaptureManager(app, appScope)
    val voiceSpeaker: VoiceReplySpeaker = VoiceReplySpeaker(app)

    @Volatile
    private var latestSettingsSnapshot = com.freefall.android.data.AppSettings()

    val overlayManager: OverlayManager = OverlayManager(
        context = app,
        bridge = accessibilityBridge,
        onHoldTalkStart = { startBubbleVoice() },
        onHoldTalkEnd = { finishBubbleVoice() },
        onStopRequested = { requestEmergencyStop("Stopped from overlay") },
    )

    val safetyGate: SafetyGate = SafetyGate(
        prompter = overlayManager,
        blockedAppsChecker = { pkg, label ->
            AppBlockList.isBlocked(
                packageName = pkg,
                appLabel = label,
                customBlocked = latestSettingsSnapshot.customBlockedPackages,
                customAllowed = latestSettingsSnapshot.customAllowedPackages,
            )
        },
    )

    val screenObserver: AndroidScreenObserver = AndroidScreenObserver(
        bridge = accessibilityBridge,
        screenshotHelper = screenshotHelper,
        bgContext = backgroundDispatcher,
        blockedPackagesProvider = {
            (AppBlockList.DEFAULT_BLOCKED_PACKAGES + latestSettingsSnapshot.customBlockedPackages) -
                latestSettingsSnapshot.customAllowedPackages
        },
        beforeScreenshot = { overlayManager.hideForScreenshot() },
        afterScreenshot = { overlayManager.restoreAfterScreenshot() },
    )

    val actionExecutor: ActionExecutor = AndroidActionExecutor(
        bridge = accessibilityBridge,
        intentLauncher = intentLauncher,
        deviceController = deviceController,
        bgContext = backgroundDispatcher,
    )

    val agentLoop: AgentLoop = AgentLoop(
        observer = screenObserver,
        executor = actionExecutor,
        safetyGate = safetyGate,
        highlighter = overlayManager,
        onSay = { text ->
            if (latestSettingsSnapshot.ttsRepliesEnabled) {
                voiceSpeaker.speak(text)
            }
        },
        appNotesProvider = { pkg -> historyStore.notesForApp(pkg) },
    )

    init {
        settingsStore.settingsFlow
            .onEach { settings ->
                latestSettingsSnapshot = settings
                HttpClientFactory.updateAllowedInsecureHosts(settings.allowedInsecureHosts)
                if (!settings.ttsRepliesEnabled) {
                    voiceSpeaker.stop()
                }
            }
            .launchIn(appScope)

        accessibilityBridge.emergencyStopEvents
            .onEach { reason -> requestEmergencyStop(reason) }
            .launchIn(appScope)

        accessibilityBridge.userTakeoverEvents
            .onEach { agentLoop.pauseByUserTouch() }
            .launchIn(appScope)

        agentLoop.state
            .onEach { uiState ->
                overlayManager.updateState(uiState)
                when (uiState.status) {
                    AgentStatus.THINKING, AgentStatus.ACTING, AgentStatus.WAITING_CONFIRMATION -> {
                        val text = uiState.steps.lastOrNull()?.text ?: uiState.currentTask
                        notificationHelper.showActive(text)
                    }
                    else -> notificationHelper.dismiss()
                }
            }
            .launchIn(appScope)

        speechCaptureManager.state
            .onEach { st ->
                if (st.isListening || st.isTranscribing) {
                    agentLoop.setListening(true, st.partialText)
                } else if (agentLoop.state.value.status == AgentStatus.LISTENING) {
                    agentLoop.setListening(false)
                }
            }
            .launchIn(appScope)
    }

    fun startBubbleVoice() {
        voiceSpeaker.stop()
        val settings = latestSettingsSnapshot
        val sttKey = keyVault.readKey(keyVault.slotFor(ProviderKind.OPENAI_COMPATIBLE))
        speechCaptureManager.startPushToTalk(
            settings = settings,
            apiKey = sttKey,
            onPartial = { partial -> agentLoop.setListening(true, partial) },
            onFinal = { finalText -> submitTask(finalText) },
        )
    }

    fun finishBubbleVoice() {
        speechCaptureManager.finishPushToTalk()
    }

    private val appContext = app.applicationContext

    fun isScreenLocked(): Boolean {
        val km = appContext.getSystemService(android.app.KeyguardManager::class.java)
        return km?.isKeyguardLocked == true
    }

    fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = appContext.getSystemService(android.os.PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(appContext.packageName) == true
    }

    fun submitTask(
        rawTask: String,
        overrideProviderKind: ProviderKind? = null,
        onComplete: (TaskRunSummary) -> Unit = {},
    ) {
        appScope.launch {
            if (isScreenLocked()) {
                val msg = "Phone screen is locked. Unlock your phone before running a task."
                agentLoop.stop(msg)
                onComplete(TaskRunSummary("error", msg, 0, 0, 0))
                return@launch
            }
            val settings = settingsStore.current()
            val kind = overrideProviderKind ?: settings.providerKind
            val config = settings.toProviderConfig(
                apiKey = if (kind == ProviderKind.FAKE_DEMO) "" else keyVault.readKey(keyVault.slotFor(kind)),
            ).copy(kind = kind)

            val table = screenObserver.currentTable()
            val isInstant = InstantCommands.match(rawTask.trim(), table = table) is InstantMatchResult.Matched
            if (!isInstant && kind != ProviderKind.FAKE_DEMO) {
                val host = config.targetHost().lowercase()
                if (host !in settings.consentedHosts) {
                    val msg = "Consent required before sending screen context to $host. Confirm in Setup or Settings > Privacy."
                    agentLoop.stop(msg)
                    onComplete(TaskRunSummary("error", msg, 0, 0, 0))
                    return@launch
                }
            }

            val provider = ProviderFactory.create(config)
            val summary = agentLoop.runTask(rawTask, provider, settings.visionEnabled)
            if (summary.status == "done" && latestSettingsSnapshot.ttsRepliesEnabled && summary.summary.isNotBlank()) {
                voiceSpeaker.speak(summary.summary)
            }
            historyStore.recordTask(
                TaskHistoryEntry(
                    timestampMs = System.currentTimeMillis(),
                    task = rawTask.trim(),
                    mode = agentLoop.state.value.mode.label,
                    status = summary.status,
                    summary = summary.summary.take(180),
                ),
            )
            onComplete(summary)
        }
    }

    fun requestEmergencyStop(reason: String) {
        speechCaptureManager.cancel()
        voiceSpeaker.stop()
        agentLoop.stop(reason)
        notificationHelper.dismiss()
    }

    fun onTrimMemory(level: Int) {
        accessibilityBridge.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            screenshotHelper.clearCache()
            voiceSpeaker.shutdown()
        }
    }
}
