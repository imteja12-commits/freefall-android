/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.speech.SpeechRecognizer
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
import com.freefall.android.scheduler.RoutineAlarmScheduler
import com.freefall.android.voice.SpeechCaptureManager
import com.freefall.android.voice.VoiceReplySpeaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

data class LiveSessionUiState(
    val active: Boolean = false,
    val phase: String = "Off",
    val turnsCount: Int = 0,
    val note: String = "",
)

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
    private val appContext = app.applicationContext

    val backgroundExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "freefall-bg").apply { isDaemon = true }
    }
    val backgroundDispatcher = backgroundExecutor.asCoroutineDispatcher()

    val settingsStore: SettingsStore = SettingsStore(app)
    val keyVault: KeyVault = KeyVault(app)
    val historyStore: TaskHistoryStore = TaskHistoryStore(app)
    val routineAlarmScheduler: RoutineAlarmScheduler = RoutineAlarmScheduler(app)

    val accessibilityBridge: AccessibilityBridge = AccessibilityBridge()
    val intentLauncher: IntentLauncher = IntentLauncher(app)
    val deviceController: DeviceController = DeviceController(app)
    val screenshotHelper: ScreenshotHelper = ScreenshotHelper(backgroundExecutor)
    val notificationHelper: AgentNotificationHelper = AgentNotificationHelper(app)
    val speechCaptureManager: SpeechCaptureManager = SpeechCaptureManager(app, appScope)
    val voiceSpeaker: VoiceReplySpeaker = VoiceReplySpeaker(app)

    @Volatile
    private var latestSettingsSnapshot = com.freefall.android.data.AppSettings()

    private val _liveState = MutableStateFlow(LiveSessionUiState())
    val liveState: StateFlow<LiveSessionUiState> = _liveState.asStateFlow()

    private var liveLoopJob: Job? = null
    private var quietRetryCount = 0

    val overlayManager: OverlayManager = OverlayManager(
        context = app,
        bridge = accessibilityBridge,
        onHoldTalkStart = { startBubbleVoice() },
        onHoldTalkEnd = { finishBubbleVoice() },
        onStopRequested = { requestEmergencyStop("Stopped from overlay") },
        onSubmitText = { text -> submitTask(text) },
        onToggleLive = { toggleLiveMode() },
        onOpenApp = {
            val open = Intent(appContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(open)
        },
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
            if (latestSettingsSnapshot.ttsRepliesEnabled || (_liveState.value.active && latestSettingsSnapshot.liveAutoSpeak)) {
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
                if (!settings.ttsRepliesEnabled && !_liveState.value.active) {
                    voiceSpeaker.stop()
                }
            }
            .launchIn(appScope)

        routineAlarmScheduler.rescheduleAll(historyStore.snapshot.value.routines)

        accessibilityBridge.emergencyStopEvents
            .onEach { reason -> requestEmergencyStop(reason) }
            .launchIn(appScope)

        accessibilityBridge.userTakeoverEvents
            .onEach {
                stopLiveMode("Paused because you touched the screen.")
                agentLoop.pauseByUserTouch()
            }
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

    private fun resolveSttApiKey(settings: com.freefall.android.data.AppSettings): String {
        val url = settings.sttEndpointUrl.lowercase()
        return if ("groq.com" in url) {
            keyVault.readKey(keyVault.slotFor(ProviderKind.GROQ))
                .ifBlank { keyVault.readKey(keyVault.slotFor(ProviderKind.OPENAI_COMPATIBLE)) }
        } else {
            keyVault.readKey(keyVault.slotFor(ProviderKind.OPENAI_COMPATIBLE))
                .ifBlank { keyVault.readKey(keyVault.slotFor(ProviderKind.GROQ)) }
        }
    }

    fun startBubbleVoice() {
        voiceSpeaker.stop()
        val settings = latestSettingsSnapshot
        val sttKey = resolveSttApiKey(settings)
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

    fun toggleLiveMode() {
        if (_liveState.value.active) {
            stopLiveMode("Live mode ended.")
        } else {
            startLiveMode()
        }
    }

    fun startLiveMode() {
        if (!speechCaptureManager.hasMicPermission()) {
            _liveState.value = LiveSessionUiState(
                active = false,
                phase = "Mic needed",
                note = "Allow Microphone permission in Setup to start Live mode.",
            )
            return
        }
        voiceSpeaker.stop()
        quietRetryCount = 0
        _liveState.value = LiveSessionUiState(
            active = true,
            phase = "Listening",
            turnsCount = 0,
            note = "Freefall Live started — speak naturally.",
        )
        overlayManager.setLiveMode(true)
        overlayManager.updateState(agentLoop.state.value)
        scheduleNextLiveListen(delayMs = 150L)
    }

    fun stopLiveMode(reason: String = "Live mode ended.") {
        liveLoopJob?.cancel()
        liveLoopJob = null
        quietRetryCount = 0
        if (_liveState.value.active) {
            speechCaptureManager.cancel()
            voiceSpeaker.stop()
        }
        _liveState.value = LiveSessionUiState(active = false, phase = "Off", note = reason)
        overlayManager.setLiveMode(false)
        overlayManager.updateState(agentLoop.state.value)
    }

    private fun scheduleNextLiveListen(delayMs: Long) {
        liveLoopJob?.cancel()
        liveLoopJob = appScope.launch {
            if (delayMs > 0) delay(delayMs)
            if (!_liveState.value.active) return@launch
            beginLiveListenTurn()
        }
    }

    private fun beginLiveListenTurn() {
        if (!_liveState.value.active) return
        val settings = latestSettingsSnapshot
        val sttKey = resolveSttApiKey(settings)
        _liveState.value = _liveState.value.copy(phase = "Listening", note = "Listening for your request…")
        speechCaptureManager.startPushToTalk(
            settings = settings,
            apiKey = sttKey,
            onPartial = { partial ->
                _liveState.value = _liveState.value.copy(phase = "Listening", note = partial)
                agentLoop.setListening(true, partial)
            },
            onError = { errCode, msg ->
                if (!_liveState.value.active) return@startPushToTalk
                val isSilence = errCode == SpeechRecognizer.ERROR_NO_MATCH ||
                    errCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                if (isSilence && quietRetryCount < 3) {
                    quietRetryCount++
                    _liveState.value = _liveState.value.copy(
                        phase = "Listening",
                        note = "Listening… speak when ready",
                    )
                    scheduleNextLiveListen(delayMs = 500L)
                } else {
                    stopLiveMode(msg)
                }
            },
            onFinal = { spoken ->
                if (!_liveState.value.active) return@startPushToTalk
                quietRetryCount = 0
                val turns = _liveState.value.turnsCount + 1
                _liveState.value = _liveState.value.copy(
                    phase = "Acting",
                    turnsCount = turns,
                    note = spoken,
                )
                submitTask(spoken) { summary ->
                    if (!_liveState.value.active) return@submitTask
                    val canSpeak = latestSettingsSnapshot.liveAutoSpeak && summary.summary.isNotBlank()
                    val stopWords = summary.status == "stopped" || summary.status == "paused" || summary.status == "blocked"
                    if (stopWords) {
                        stopLiveMode(summary.summary)
                        return@submitTask
                    }
                    if (canSpeak) {
                        _liveState.value = _liveState.value.copy(phase = "Speaking", note = summary.summary)
                        voiceSpeaker.speak(summary.summary) {
                            if (_liveState.value.active) {
                                scheduleNextLiveListen(delayMs = 450L)
                            }
                        }
                    } else {
                        scheduleNextLiveListen(delayMs = 600L)
                    }
                }
            },
        )
    }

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
            val apiKey = if (kind == ProviderKind.FAKE_DEMO) "" else keyVault.readKey(keyVault.slotFor(kind))
            val config = settings.toProviderConfig(apiKey).copy(
                kind = kind,
                baseUrl = settings.baseUrlFor(kind),
                model = settings.modelFor(kind),
            )

            val table = screenObserver.currentTable()
            val isInstant = InstantCommands.match(rawTask.trim(), table = table) is InstantMatchResult.Matched
            if (!isInstant && kind != ProviderKind.FAKE_DEMO) {
                if (apiKey.isBlank()) {
                    val msg = "No API key saved for ${kind.displayName}. Open Settings to save your API key."
                    agentLoop.stop(msg)
                    onComplete(TaskRunSummary("error", msg, 0, 0, 0))
                    return@launch
                }
                val host = config.targetHost().lowercase()
                if (host !in settings.consentedHosts) {
                    val msg = "Consent required before sending screen context to $host. Confirm when prompted or in Settings."
                    agentLoop.stop(msg)
                    onComplete(TaskRunSummary("error", msg, 0, 0, 0))
                    return@launch
                }
            }

            val provider = ProviderFactory.create(config)
            val summary = agentLoop.runTask(rawTask, provider, settings.visionEnabled)
            if (summary.status == "done" && latestSettingsSnapshot.ttsRepliesEnabled && summary.summary.isNotBlank() && !_liveState.value.active) {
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
        stopLiveMode(reason)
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
