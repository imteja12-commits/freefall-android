/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freefall.android.data.AppSettings
import com.freefall.android.ui.AppScreen
import com.freefall.android.ui.FreefallUiController
import com.freefall.android.ui.HomeScreen
import com.freefall.android.ui.SettingsScreen
import com.freefall.android.ui.SetupScreen
import com.freefall.android.ui.theme.FreefallAndroidTheme

class MainActivity : ComponentActivity() {

    private lateinit var uiController: FreefallUiController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as FreefallApplication).container
        uiController = FreefallUiController(this, container)

        setContent {
            FreefallAndroidTheme {
                FreefallAppRoot(
                    controller = uiController,
                    onOpenAccessibilitySettings = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onOpenOverlaySettings = {
                        val uri = Uri.parse("package:$packageName")
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
                    },
                    onOpenExactAlarmSettings = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val uri = Uri.parse("package:$packageName")
                            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri))
                        }
                    },
                    onOpenBatterySettings = {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreefallAppRoot(
    controller: FreefallUiController,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit = {},
    onOpenBatterySettings: () -> Unit,
) {
    val settings by controller.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val agentState by controller.agentStateFlow.collectAsStateWithLifecycle()
    val liveState by controller.liveStateFlow.collectAsStateWithLifecycle()
    val axState by controller.accessibilityStateFlow.collectAsStateWithLifecycle()
    val speechState by controller.speechStateFlow.collectAsStateWithLifecycle()
    val extras by controller.extrasFlow.collectAsStateWithLifecycle()
    val permissions by controller.permissions.collectAsStateWithLifecycle()
    val savedKeyPreviews by controller.savedKeyPreviews.collectAsStateWithLifecycle()
    val discoveredModels by controller.discoveredModels.collectAsStateWithLifecycle()
    val modelFetchState by controller.modelFetchState.collectAsStateWithLifecycle()
    val testState by controller.testState.collectAsStateWithLifecycle()
    val settingsFeedback by controller.settingsFeedback.collectAsStateWithLifecycle()
    val pendingConsentTask by controller.pendingConsentTask.collectAsStateWithLifecycle()

    var currentScreen by rememberSaveable { mutableStateOf<AppScreen?>(null) }
    LaunchedEffect(settings.setupCompleted, settings.accessibilityDisclosureAccepted) {
        if (currentScreen == null) {
            currentScreen = if (settings.setupCompleted) AppScreen.HOME else AppScreen.SETUP
        }
    }
    val activeScreen = currentScreen ?: AppScreen.HOME

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                controller.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        controller.refreshPermissions()
    }
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        controller.refreshPermissions()
    }

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val imeBottom = with(density) { WindowInsets.ime.getBottom(this).toDp() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_freefall_mark),
                            contentDescription = null,
                            modifier = Modifier.size(26.dp),
                        )
                        Text(
                            when (activeScreen) {
                                AppScreen.HOME -> "Freefall"
                                AppScreen.SETTINGS -> "Settings"
                                AppScreen.SETUP -> "Setup"
                            },
                        )
                    }
                },
                actions = {
                    if (liveState.active) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.padding(end = 12.dp),
                        ) {
                            Text(
                                text = "LIVE",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeScreen == AppScreen.HOME,
                    onClick = { currentScreen = AppScreen.HOME },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_live),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = { Text("Home") },
                    modifier = Modifier.semantics { contentDescription = "Home screen" },
                )
                NavigationBarItem(
                    selected = activeScreen == AppScreen.SETTINGS,
                    onClick = { currentScreen = AppScreen.SETTINGS },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_settings),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = { Text("Settings") },
                    modifier = Modifier.semantics { contentDescription = "Settings screen" },
                )
                NavigationBarItem(
                    selected = activeScreen == AppScreen.SETUP,
                    onClick = { currentScreen = AppScreen.SETUP },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_setup),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = { Text("Setup") },
                    modifier = Modifier.semantics { contentDescription = "Setup screen" },
                )
            }
        },
    ) { innerPadding ->
        val effectivePadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
            bottom = maxOf(innerPadding.calculateBottomPadding(), imeBottom),
        )
        val mod = Modifier
            .padding(effectivePadding)
            .consumeWindowInsets(effectivePadding)
        when (activeScreen) {
            AppScreen.HOME -> HomeScreen(
                agentState = agentState,
                liveState = liveState,
                accessibilityState = axState,
                speechState = speechState,
                settings = settings,
                extras = extras,
                permissions = permissions,
                pendingConsentTask = pendingConsentTask,
                onModeSelected = controller::setMode,
                onSubmitTask = controller::submitTaskText,
                onStop = controller::stopAgent,
                onToggleLive = {
                    if (liveState.active || permissions.microphoneEnabled) {
                        controller.toggleLiveMode()
                    } else {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onStartVoiceHold = {
                    if (permissions.microphoneEnabled) {
                        controller.startVoiceHold()
                    } else {
                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onStopVoiceHold = controller::stopVoiceHold,
                onShowBubble = controller::showBubble,
                onOpenSetup = { currentScreen = AppScreen.SETUP },
                onOpenSettings = { currentScreen = AppScreen.SETTINGS },
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                onRefreshTree = controller::refreshElementTree,
                onConfirmConsent = { controller.confirmHostConsentAndRun(settings) },
                onDismissConsent = controller::dismissConsentPrompt,
                onUpsertRoutine = controller::upsertRoutine,
                onToggleRoutine = controller::toggleRoutine,
                onDeleteRoutine = controller::deleteRoutine,
                modifier = mod,
            )
            AppScreen.SETTINGS -> SettingsScreen(
                settings = settings,
                extras = extras,
                permissions = permissions,
                initialApiKey = controller::readKey,
                savedKeyPreviews = savedKeyPreviews,
                discoveredModels = discoveredModels,
                modelFetchState = modelFetchState,
                testState = testState,
                saveFeedback = settingsFeedback,
                onSaveModel = controller::saveModelConfig,
                onDeleteProviderKey = controller::deleteKeyForProvider,
                onFetchModels = controller::fetchModelsForProvider,
                onTestModel = controller::testModelConnection,
                onSaveVoice = controller::saveVoiceConfig,
                onAddBlockedPackage = controller::addBlockedPackage,
                onRemoveBlockedPackage = controller::removeBlockedPackage,
                onRevokeConsents = controller::revokeHostConsents,
                onAddAppNote = controller::addAppNote,
                onRemoveAppNotes = controller::removeAppNotes,
                onClearHistory = controller::clearHistory,
                onClearKeys = controller::clearAllKeys,
                modifier = mod,
            )
            AppScreen.SETUP -> SetupScreen(
                settings = settings,
                permissions = permissions,
                initialApiKey = controller::readKey,
                savedKeyPreviews = savedKeyPreviews,
                onAcceptDisclosure = controller::acceptAccessibilityDisclosure,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onOpenOverlaySettings = onOpenOverlaySettings,
                onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                onRequestNotifications = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onRequestMicrophone = {
                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onOpenBatterySettings = onOpenBatterySettings,
                onSaveApiKeyAndConsent = { kind, baseUrl, model, key ->
                    controller.saveModelConfig(kind, baseUrl, model, key, visionEnabled = true, allowInsecureHttpHost = false)
                    val host = settings.copy(providerKind = kind, baseUrl = baseUrl).toProviderConfig("").targetHost().lowercase()
                    controller.grantHostConsent(host)
                },
                onRunPreviewDemo = controller::runSetupPreviewDemo,
                onFinishSetup = {
                    controller.completeSetup()
                    currentScreen = AppScreen.HOME
                },
                modifier = mod,
            )
        }
    }
}
