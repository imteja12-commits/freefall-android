/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.freefall.android.data.AppSettings
import com.freefall.android.data.LocalExtrasSnapshot
import com.freefall.android.data.VoiceRecognitionMode
import com.freefall.android.model.ProviderKind
import com.freefall.android.safety.AppBlockList

@Composable
fun SettingsScreen(
    settings: AppSettings,
    extras: LocalExtrasSnapshot,
    permissions: PermissionSnapshot,
    initialApiKey: (ProviderKind) -> String,
    testState: ConnectionTestState,
    onSaveModel: (ProviderKind, String, String, String, Boolean, Boolean) -> Unit,
    onTestModel: (ProviderKind, String, String, String, Boolean) -> Unit,
    onSaveVoice: (VoiceRecognitionMode, String, String, Boolean) -> Unit,
    onAddBlockedPackage: (String) -> Unit,
    onRemoveBlockedPackage: (String) -> Unit,
    onRevokeConsents: () -> Unit,
    onAddAppNote: (String, String) -> Unit,
    onRemoveAppNotes: (String) -> Unit,
    onClearHistory: () -> Unit,
    onClearKeys: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedKind by rememberSaveable(settings.providerKind) { mutableStateOf(settings.providerKind) }
    var baseUrl by rememberSaveable(settings.baseUrl, selectedKind) {
        mutableStateOf(if (selectedKind == settings.providerKind) settings.baseUrl else selectedKind.defaultBaseUrl)
    }
    var modelName by rememberSaveable(settings.model, selectedKind) {
        mutableStateOf(if (selectedKind == settings.providerKind) settings.model else selectedKind.defaultModel)
    }
    var apiKeyInput by rememberSaveable(selectedKind) { mutableStateOf(initialApiKey(selectedKind)) }
    var visionEnabled by rememberSaveable(settings.visionEnabled) { mutableStateOf(settings.visionEnabled) }
    var allowHttpHost by rememberSaveable(settings.allowedInsecureHosts, baseUrl) {
        val host = settings.copy(providerKind = selectedKind, baseUrl = baseUrl).toProviderConfig("").targetHost().lowercase()
        mutableStateOf(host in settings.allowedInsecureHosts)
    }

    var voiceMode by rememberSaveable(settings.voiceMode) { mutableStateOf(settings.voiceMode) }
    var sttEndpoint by rememberSaveable(settings.sttEndpointUrl) { mutableStateOf(settings.sttEndpointUrl) }
    var sttModel by rememberSaveable(settings.sttModel) { mutableStateOf(settings.sttModel) }
    var ttsReplies by rememberSaveable(settings.ttsRepliesEnabled) { mutableStateOf(settings.ttsRepliesEnabled) }

    var blockPkgInput by rememberSaveable { mutableStateOf("") }
    var notePkgInput by rememberSaveable { mutableStateOf("") }
    var noteTextInput by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. MODEL
        item(key = "sec_model") {
            SectionCard(title = "Model") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ProviderKind.GEMINI,
                        ProviderKind.OPENAI_COMPATIBLE,
                        ProviderKind.ANTHROPIC,
                    ).forEach { kind ->
                        FilterChip(
                            selected = selectedKind == kind,
                            onClick = {
                                selectedKind = kind
                                baseUrl = kind.defaultBaseUrl
                                modelName = kind.defaultModel
                                apiKeyInput = initialApiKey(kind)
                            },
                            label = {
                                Text(
                                    when (kind) {
                                        ProviderKind.OPENAI_COMPATIBLE -> "OpenAI"
                                        ProviderKind.ANTHROPIC -> "Anthropic"
                                        ProviderKind.GEMINI -> "Gemini"
                                        ProviderKind.FAKE_DEMO -> "Demo"
                                    },
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("Model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("API Key (stored in Android Keystore)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Vision (screenshots when needed)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = visionEnabled,
                        onCheckedChange = { visionEnabled = it },
                        modifier = Modifier.semantics { contentDescription = "Toggle Vision screenshots" },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Allow plain HTTP for this host", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = allowHttpHost,
                        onCheckedChange = { allowHttpHost = it },
                        modifier = Modifier.semantics { contentDescription = "Allow HTTP for this host" },
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onSaveModel(selectedKind, baseUrl, modelName, apiKeyInput, visionEnabled, allowHttpHost) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Save Model")
                    }
                    OutlinedButton(
                        enabled = !testState.running,
                        onClick = { onTestModel(selectedKind, baseUrl, modelName, apiKeyInput, visionEnabled) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (testState.running) "Testing…" else "Test")
                    }
                }
                testState.message?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testState.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        // 2. VOICE
        item(key = "sec_voice") {
            SectionCard(title = "Voice") {
                Text(
                    text = if (permissions.onDeviceSpeechAvailable) {
                        "On-device speech recognizer available on this phone."
                    } else {
                        "On-device recognizer unavailable; using system recognizer or transcription endpoint."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                VoiceRecognitionMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = voiceMode == mode,
                            onClick = { voiceMode = mode },
                            label = { Text(mode.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                if (voiceMode != VoiceRecognitionMode.ON_DEVICE_ONLY) {
                    OutlinedTextField(
                        value = sttEndpoint,
                        onValueChange = { sttEndpoint = it },
                        label = { Text("Transcription endpoint URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sttModel,
                        onValueChange = { sttModel = it },
                        label = { Text("Transcription model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Spoken replies (TextToSpeech)", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = ttsReplies,
                        onCheckedChange = { ttsReplies = it },
                        modifier = Modifier.semantics { contentDescription = "Toggle spoken replies" },
                    )
                }
                Button(
                    onClick = { onSaveVoice(voiceMode, sttEndpoint, sttModel, ttsReplies) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Save Voice")
                }
            }
        }

        // 3. SAFETY
        item(key = "sec_safety") {
            SectionCard(title = "Safety") {
                Text(
                    text = "Send, delete, pay, buy, submit, install, uninstall, permission dialogs, and password fields always ask for confirmation. Banking and wallet apps are blocked by default. Stop anytime via bubble Stop, notification Stop, or pressing Volume Down twice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = blockPkgInput,
                        onValueChange = { blockPkgInput = it },
                        label = { Text("Block app package") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (blockPkgInput.isNotBlank()) {
                                onAddBlockedPackage(blockPkgInput)
                                blockPkgInput = ""
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Block")
                    }
                }
                Text(
                    text = "Default blocked: ${AppBlockList.DEFAULT_BLOCKED_PACKAGES.size} banking/wallet apps · Custom blocked: ${settings.customBlockedPackages.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                settings.customBlockedPackages.sorted().forEach { pkg ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(pkg, style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = { onRemoveBlockedPackage(pkg) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Unblock")
                        }
                    }
                }
            }
        }

        // 4. PRIVACY
        item(key = "sec_privacy") {
            SectionCard(title = "Privacy") {
                Text(
                    text = "Consented hosts: ${if (settings.consentedHosts.isEmpty()) "none" else settings.consentedHosts.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "HTTPS is enforced for every request unless you explicitly allow a custom host above. API keys are encrypted with Android Keystore AES-GCM and excluded from backup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onRevokeConsents,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Revoke Consent")
                    }
                    OutlinedButton(
                        onClick = onClearHistory,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Clear History")
                    }
                }
                TextButton(
                    onClick = onClearKeys,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Delete Stored API Keys", color = MaterialTheme.colorScheme.error)
                }

                Text("Per-app notes (optional)", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value = notePkgInput,
                    onValueChange = { notePkgInput = it },
                    label = { Text("App package (e.g. com.google.android.gm)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = noteTextInput,
                    onValueChange = { noteTextInput = it },
                    label = { Text("Preference note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (notePkgInput.isNotBlank() && noteTextInput.isNotBlank()) {
                            onAddAppNote(notePkgInput, noteTextInput)
                            noteTextInput = ""
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Save App Note")
                }
                extras.appNotes.forEach { (pkg, notes) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("$pkg (${notes.size})", style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = { onRemoveAppNotes(pkg) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Remove")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            content()
        }
    }
}
