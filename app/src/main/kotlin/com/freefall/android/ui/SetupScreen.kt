/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.freefall.android.data.AppSettings
import com.freefall.android.model.ModelCatalog
import com.freefall.android.model.ProviderKind

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(
    settings: AppSettings,
    permissions: PermissionSnapshot,
    initialApiKey: (ProviderKind) -> String,
    savedKeyPreviews: Map<ProviderKind, String>,
    onAcceptDisclosure: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onSaveApiKeyAndConsent: (ProviderKind, String, String, String) -> Unit,
    onRunPreviewDemo: ((String) -> Unit) -> Unit,
    onFinishSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Dedicated prominent accessibility disclosure screen before opening Accessibility settings
    if (!settings.accessibilityDisclosureAccepted) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Accessibility Service Disclosure",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Why Freefall needs Accessibility access:",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "• Reads visible screen elements (buttons, labels, and bounds) so you can navigate apps by voice or typing.\n\n" +
                                "• Takes a single on-demand screenshot only when the element tree is empty, you ask to look, or an action made no change.\n\n" +
                                "• Performs taps, swipes, and typing you request, and pauses immediately if you touch the screen.\n\n" +
                                "• Password field values are NEVER read or sent, and banking apps are blocked by default.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "Screen context is sent ONLY to the model host you configure and approve.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Button(
                onClick = onAcceptDisclosure,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Text("I Understand, Continue")
            }
        }
        return
    }

    var chosenKind by rememberSaveable(settings.providerKind) { mutableStateOf(settings.providerKind) }
    var chosenModel by rememberSaveable(chosenKind) { mutableStateOf(settings.modelFor(chosenKind)) }
    var apiKey by rememberSaveable(chosenKind) { mutableStateOf(initialApiKey(chosenKind)) }
    var showKey by rememberSaveable { mutableStateOf(false) }
    var savedBanner by rememberSaveable { mutableStateOf<String?>(null) }
    var previewStatus by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "setup_perms") {
            SetupCard(title = "1. Permissions (one at a time)") {
                PermissionRow(
                    title = "Accessibility Service",
                    subtitle = "Reads element tree and runs actions",
                    granted = permissions.accessibilityEnabled,
                    actionLabel = "Enable",
                    onAction = onOpenAccessibilitySettings,
                )
                PermissionRow(
                    title = "Overlay Window",
                    subtitle = "Floating bubble, live bar & Confirm dialog",
                    granted = permissions.overlayEnabled,
                    actionLabel = "Grant",
                    onAction = onOpenOverlaySettings,
                )
                PermissionRow(
                    title = "Microphone",
                    subtitle = "Hold-to-talk & hands-free Live mode",
                    granted = permissions.microphoneEnabled,
                    actionLabel = "Allow",
                    onAction = onRequestMicrophone,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PermissionRow(
                        title = "Exact Alarms (Routines)",
                        subtitle = "Runs scheduled routines at exact times",
                        granted = permissions.exactAlarmsAllowed,
                        actionLabel = "Allow",
                        onAction = onOpenExactAlarmSettings,
                    )
                }
                PermissionRow(
                    title = "Notifications",
                    subtitle = "Stop controls & scheduled routine alerts",
                    granted = permissions.notificationsEnabled,
                    actionLabel = "Allow",
                    onAction = onRequestNotifications,
                )
                PermissionRow(
                    title = "Unrestricted Battery (OEM)",
                    subtitle = "Prevents OEM battery saver from stopping agent",
                    granted = permissions.ignoringBatteryOptimizations,
                    actionLabel = "Check",
                    onAction = onOpenBatterySettings,
                )
            }
        }

        item(key = "setup_model") {
            SetupCard(title = "2. Model Key & Host Consent") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    listOf(
                        ProviderKind.GEMINI,
                        ProviderKind.GROQ,
                        ProviderKind.OPENAI_COMPATIBLE,
                        ProviderKind.ANTHROPIC,
                    ).forEach { kind ->
                        FilterChip(
                            selected = chosenKind == kind,
                            onClick = {
                                chosenKind = kind
                                chosenModel = settings.modelFor(kind)
                                apiKey = initialApiKey(kind)
                                savedBanner = null
                            },
                            label = {
                                Text(
                                    when (kind) {
                                        ProviderKind.GEMINI -> "Gemini"
                                        ProviderKind.GROQ -> "Groq"
                                        ProviderKind.OPENAI_COMPATIBLE -> "OpenAI"
                                        ProviderKind.ANTHROPIC -> "Anthropic"
                                        ProviderKind.FAKE_DEMO -> "Demo"
                                    },
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                Text(
                    text = "Quick model pick (${chosenKind.displayName})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ModelCatalog.presetsFor(chosenKind).take(3).forEach { preset ->
                        FilterChip(
                            selected = chosenModel == preset.id,
                            onClick = { chosenModel = preset.id },
                            label = { Text(preset.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                val host = chosenKind.defaultBaseUrl.removePrefix("https://").substringBefore('/')
                val preview = savedKeyPreviews[chosenKind].orEmpty()
                Text(
                    text = buildString {
                        append("Host: ").append(host)
                        if (preview.isNotBlank()) append(" · Saved key: ").append(preview)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key (optional for offline Preview)") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(
                            onClick = { showKey = !showKey },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (showKey) "Hide" else "Show")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onSaveApiKeyAndConsent(chosenKind, chosenKind.defaultBaseUrl, chosenModel, apiKey)
                        savedBanner = "Saved ${chosenKind.displayName} ($chosenModel) & approved $host"
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Save Key & Approve Host")
                }
                savedBanner?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        item(key = "setup_preview") {
            SetupCard(title = "3. Preview Run") {
                Text(
                    text = "Run a safe offline Preview pass to see target highlighting without tapping anything.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            onRunPreviewDemo { summary -> previewStatus = summary }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Run Preview")
                    }
                    Button(
                        onClick = onFinishSetup,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Done")
                    }
                }
                previewStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun SetupCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = if (granted) "Ready" else subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(
            onClick = onAction,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(if (granted) "OK" else actionLabel)
        }
    }
}
