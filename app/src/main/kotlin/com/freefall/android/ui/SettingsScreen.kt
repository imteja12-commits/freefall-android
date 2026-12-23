/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefall.android.data.AppSettings
import com.freefall.android.data.LocalExtrasSnapshot
import com.freefall.android.data.VoiceRecognitionMode
import com.freefall.android.model.ModelCatalog
import com.freefall.android.model.ModelOption
import com.freefall.android.model.ProviderKind
import com.freefall.android.safety.AppBlockList

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    extras: LocalExtrasSnapshot,
    permissions: PermissionSnapshot,
    initialApiKey: (ProviderKind) -> String,
    savedKeyPreviews: Map<ProviderKind, String>,
    discoveredModels: Map<ProviderKind, List<ModelOption>>,
    modelFetchState: ModelFetchState,
    testState: ConnectionTestState,
    saveFeedback: SettingsFeedback?,
    onSaveModel: (ProviderKind, String, String, String, Boolean, Boolean) -> Unit,
    onDeleteProviderKey: (ProviderKind) -> Unit,
    onFetchModels: (ProviderKind, String, String) -> Unit,
    onTestModel: (ProviderKind, String, String, String, Boolean) -> Unit,
    onSaveVoice: (VoiceRecognitionMode, String, String, Boolean, Boolean) -> Unit,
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
    var baseUrl by rememberSaveable(settings.providerKind, settings.baseUrl) {
        mutableStateOf(settings.baseUrlFor(selectedKind))
    }
    var modelName by rememberSaveable(settings.providerKind, settings.model) {
        mutableStateOf(settings.modelFor(selectedKind))
    }
    var apiKeyInput by rememberSaveable(selectedKind) { mutableStateOf(initialApiKey(selectedKind)) }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var showModelDialog by rememberSaveable { mutableStateOf(false) }
    var customModelDraft by rememberSaveable { mutableStateOf("") }

    var visionEnabled by rememberSaveable(settings.visionEnabled) { mutableStateOf(settings.visionEnabled) }
    var allowHttpHost by rememberSaveable(settings.allowedInsecureHosts, baseUrl) {
        val host = settings.copy(providerKind = selectedKind, baseUrl = baseUrl).toProviderConfig("").targetHost().lowercase()
        mutableStateOf(host in settings.allowedInsecureHosts)
    }

    var voiceMode by rememberSaveable(settings.voiceMode) { mutableStateOf(settings.voiceMode) }
    var sttEndpoint by rememberSaveable(settings.sttEndpointUrl) { mutableStateOf(settings.sttEndpointUrl) }
    var sttModel by rememberSaveable(settings.sttModel) { mutableStateOf(settings.sttModel) }
    var ttsReplies by rememberSaveable(settings.ttsRepliesEnabled) { mutableStateOf(settings.ttsRepliesEnabled) }
    var liveAutoSpeak by rememberSaveable(settings.liveAutoSpeak) { mutableStateOf(settings.liveAutoSpeak) }

    var blockPkgInput by rememberSaveable { mutableStateOf("") }
    var notePkgInput by rememberSaveable { mutableStateOf("") }
    var noteTextInput by rememberSaveable { mutableStateOf("") }

    val availableModels = rememberMergedModels(
        presets = ModelCatalog.presetsFor(selectedKind),
        live = discoveredModels[selectedKind].orEmpty(),
    )

    if (showModelDialog) {
        ModelPickerDialog(
            providerName = selectedKind.displayName,
            currentModel = modelName,
            models = availableModels,
            fetchState = modelFetchState,
            customDraft = customModelDraft.ifBlank { modelName },
            onCustomDraftChange = { customModelDraft = it },
            onRefresh = { onFetchModels(selectedKind, baseUrl, apiKeyInput) },
            onSelect = { chosen ->
                modelName = chosen
                customModelDraft = chosen
                showModelDialog = false
            },
            onDismiss = { showModelDialog = false },
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (saveFeedback != null) {
            item(key = "sec_feedback") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (saveFeedback.isError) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer,
                    border = BorderStroke(
                        1.dp,
                        if (saveFeedback.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = saveFeedback.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (saveFeedback.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        // 1. MODEL & API KEYS
        item(key = "sec_model") {
            SectionCard(title = "Model & API Keys") {
                Text(
                    text = "Provider",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    listOf(
                        ProviderKind.GEMINI,
                        ProviderKind.GROQ,
                        ProviderKind.OPENAI_COMPATIBLE,
                        ProviderKind.ANTHROPIC,
                        ProviderKind.FAKE_DEMO,
                    ).forEach { kind ->
                        val hasKey = !savedKeyPreviews[kind].isNullOrBlank()
                        FilterChip(
                            selected = selectedKind == kind,
                            onClick = {
                                selectedKind = kind
                                baseUrl = settings.baseUrlFor(kind)
                                modelName = settings.modelFor(kind)
                                apiKeyInput = initialApiKey(kind)
                                showApiKey = false
                            },
                            label = {
                                val shortName = when (kind) {
                                    ProviderKind.OPENAI_COMPATIBLE -> "OpenAI"
                                    ProviderKind.GROQ -> "Groq"
                                    ProviderKind.ANTHROPIC -> "Anthropic"
                                    ProviderKind.GEMINI -> "Gemini"
                                    ProviderKind.FAKE_DEMO -> "Demo"
                                }
                                Text(if (hasKey && kind != ProviderKind.FAKE_DEMO) "$shortName •" else shortName)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                // Saved key status pill
                val preview = savedKeyPreviews[selectedKind].orEmpty()
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = when {
                                    selectedKind == ProviderKind.FAKE_DEMO -> "Offline demo active (no API key needed)"
                                    preview.isNotBlank() -> "Stored ${selectedKind.displayName} key: $preview"
                                    else -> "No ${selectedKind.displayName} key stored yet"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Encrypted in Android Keystore AES-256-GCM",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selectedKind != ProviderKind.FAKE_DEMO && preview.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    onDeleteProviderKey(selectedKind)
                                    apiKeyInput = ""
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }

                // API Key input & save/update directly at top of card
                if (selectedKind != ProviderKind.FAKE_DEMO) {
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = {
                            Text(
                                if (preview.isNotBlank()) "API Key (leave as-is or paste new key to update)"
                                else "API Key",
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(
                                onClick = { showApiKey = !showApiKey },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (showApiKey) "Hide" else "Show")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Selectable model card + live model refresh
                Text(
                    text = "Model",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val matchedPreset = availableModels.firstOrNull { it.id == modelName }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            customModelDraft = modelName
                            showModelDialog = true
                        }
                        .semantics { contentDescription = "Select model" },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = matchedPreset?.label ?: modelName,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append(modelName)
                                    matchedPreset?.note?.let { append(" · ").append(it) }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "Change",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            customModelDraft = modelName
                            showModelDialog = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Select Model")
                    }
                    if (selectedKind != ProviderKind.FAKE_DEMO) {
                        OutlinedButton(
                            enabled = !modelFetchState.running,
                            onClick = { onFetchModels(selectedKind, baseUrl, apiKeyInput) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(if (modelFetchState.running) "Loading…" else "Fetch Live Models")
                        }
                    }
                }
                modelFetchState.message?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (modelFetchState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { onSaveModel(selectedKind, baseUrl, modelName, apiKeyInput, visionEnabled, allowHttpHost) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (preview.isNotBlank()) "Update Key & Save" else "Save Key & Model")
                    }
                    OutlinedButton(
                        enabled = !testState.running,
                        onClick = { onTestModel(selectedKind, baseUrl, modelName, apiKeyInput, visionEnabled) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (testState.running) "Testing…" else "Test Connection")
                    }
                }
                testState.message?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testState.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }

                if (selectedKind == ProviderKind.GROQ && visionEnabled && !ModelCatalog.isLikelyVisionCapable(ProviderKind.GROQ, modelName)) {
                    Text(
                        text = "Tip: $modelName uses the fast accessibility tree (text-only). Select qwen/qwen3.8-27b if a screen requires screenshots.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (selectedKind != ProviderKind.FAKE_DEMO) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                SwitchSettingRow(
                    title = "Vision screenshots when needed",
                    subtitle = "Captures an on-demand screenshot only if the element tree is empty or unchanged",
                    checked = visionEnabled,
                    onCheckedChange = { visionEnabled = it },
                    contentDesc = "Toggle Vision screenshots",
                )

                if (selectedKind != ProviderKind.FAKE_DEMO) {
                    SwitchSettingRow(
                        title = "Allow plain HTTP for this host",
                        subtitle = "Only turn on for trusted local network servers (e.g. Ollama)",
                        checked = allowHttpHost,
                        onCheckedChange = { allowHttpHost = it },
                        contentDesc = "Allow HTTP for this host",
                    )
                }
            }
        }

        // 2. VOICE & LIVE MODE
        item(key = "sec_voice") {
            SectionCard(title = "Voice & Live Mode") {
                Text(
                    text = if (permissions.onDeviceSpeechAvailable) {
                        "On-device speech recognizer is ready on this device."
                    } else {
                        "Using system speech recognizer or transcription endpoint fallback."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SwitchSettingRow(
                    title = "Auto-speak replies in Live mode",
                    subtitle = "Hands-free Freefall Live reads short outcomes aloud before listening again",
                    checked = liveAutoSpeak,
                    onCheckedChange = { liveAutoSpeak = it },
                    contentDesc = "Toggle Live auto speak",
                )
                SwitchSettingRow(
                    title = "Always speak replies (TextToSpeech)",
                    subtitle = "Speaks task results even after typed or hold-to-talk commands",
                    checked = ttsReplies,
                    onCheckedChange = { ttsReplies = it },
                    contentDesc = "Toggle spoken replies",
                )

                Text(
                    text = "Speech recognition source",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VoiceRecognitionMode.entries.forEach { mode ->
                        FilterChip(
                            selected = voiceMode == mode,
                            onClick = { voiceMode = mode },
                            label = { Text(mode.label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                if (voiceMode != VoiceRecognitionMode.ON_DEVICE_ONLY) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                sttEndpoint = "https://api.groq.com/openai/v1/audio/transcriptions"
                                sttModel = "whisper-large-v3-turbo"
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Use Groq Whisper")
                        }
                        OutlinedButton(
                            onClick = {
                                sttEndpoint = "https://api.openai.com/v1/audio/transcriptions"
                                sttModel = "whisper-1"
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Use OpenAI Whisper")
                        }
                    }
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

                Button(
                    onClick = { onSaveVoice(voiceMode, sttEndpoint, sttModel, ttsReplies, liveAutoSpeak) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Save Voice Settings")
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Block", maxLines = 1)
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
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = pkg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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

        // 4. PRIVACY & APP NOTES
        item(key = "sec_privacy") {
            SectionCard(title = "Privacy & App Notes") {
                Text(
                    text = "Consented hosts: ${if (settings.consentedHosts.isEmpty()) "none" else settings.consentedHosts.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "HTTPS is enforced unless explicitly allowed above. Stored keys live inside encrypted Android Keystore storage excluded from backup.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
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
                    TextButton(
                        onClick = onClearKeys,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Delete All Keys", color = MaterialTheme.colorScheme.error)
                    }
                }

                Spacer(Modifier.height(4.dp))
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
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "$pkg (${notes.size})",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    contentDesc: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = contentDesc },
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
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

@Composable
private fun ModelPickerDialog(
    providerName: String,
    currentModel: String,
    models: List<ModelOption>,
    fetchState: ModelFetchState,
    customDraft: String,
    onCustomDraftChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose $providerName Model") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = fetchState.message ?: "Presets & live models",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (fetchState.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    TextButton(
                        enabled = !fetchState.running,
                        onClick = onRefresh,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (fetchState.running) "Loading…" else "Refresh")
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    models.forEach { option ->
                        val selected = option.id == currentModel
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(option.id) },
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${option.id} · ${option.note}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = customDraft,
                    onValueChange = onCustomDraftChange,
                    label = { Text("Or enter custom model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = customDraft.trim()
                    if (clean.isNotEmpty()) onSelect(clean) else onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Use Model")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel")
            }
        },
    )
}

private fun rememberMergedModels(presets: List<ModelOption>, live: List<ModelOption>): List<ModelOption> {
    if (live.isEmpty()) return presets
    val presetIds = presets.map { it.id }.toSet()
    return presets + live.filterNot { it.id in presetIds }
}
