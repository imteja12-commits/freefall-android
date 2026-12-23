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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    onOpenBatterySettings: () -> Unit,
) {
    val settings by controller.settingsFlow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val agentState by controller.agentStateFlow.collectAsStateWithLifecycle()
    val axState by controller.accessibilityStateFlow.collectAsStateWithLifecycle()
    val speechState by controller.speechStateFlow.collectAsStateWithLifecycle()
    val extras by controller.extrasFlow.collectAsStateWithLifecycle()
    val permissions by controller.permissions.collectAsStateWithLifecycle()
    val testState by controller.testState.collectAsStateWithLifecycle()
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

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (activeScreen) {
                            AppScreen.HOME -> "Freefall"
                            AppScreen.SETTINGS -> "Settings"
                            AppScreen.SETUP -> "Setup"
                        },
                    )
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = activeScreen == AppScreen.HOME,
                    onClick = { currentScreen = AppScreen.HOME },
                    icon = { Text("H") },
                    label = { Text("Home") },
                    modifier = Modifier.semantics { contentDescription = "Home screen" },
                )
                NavigationBarItem(
                    selected = activeScreen == AppScreen.SETTINGS,
                    onClick = { currentScreen = AppScreen.SETTINGS },
                    icon = { Text("S") },
                    label = { Text("Settings") },
                    modifier = Modifier.semantics { contentDescription = "Settings screen" },
                )
                NavigationBarItem(
                    selected = activeScreen == AppScreen.SETUP,
                    onClick = { currentScreen = AppScreen.SETUP },
                    icon = { Text("+") },
                    label = { Text("Setup") },
                    modifier = Modifier.semantics { contentDescription = "Setup screen" },
                )
            }
        },
    ) { innerPadding ->
        val mod = Modifier.padding(innerPadding)
        when (activeScreen) {
            AppScreen.HOME -> HomeScreen(
                agentState = agentState,
                accessibilityState = axState,
                speechState = speechState,
                settings = settings,
                extras = extras,
                pendingConsentTask = pendingConsentTask,
                onModeSelected = controller::setMode,
                onSubmitTask = controller::submitTaskText,
                onStop = controller::stopAgent,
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
                onRefreshTree = controller::refreshElementTree,
                onConfirmConsent = { controller.confirmHostConsentAndRun(settings) },
                onDismissConsent = controller::dismissConsentPrompt,
                onSaveRoutine = controller::saveRoutine,
                modifier = mod,
            )
            AppScreen.SETTINGS -> SettingsScreen(
                settings = settings,
                extras = extras,
                permissions = permissions,
                initialApiKey = controller::readKey,
                testState = testState,
                onSaveModel = controller::saveModelConfig,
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
                onAcceptDisclosure = controller::acceptAccessibilityDisclosure,
                onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                onOpenOverlaySettings = onOpenOverlaySettings,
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
