/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefall.android.agent.AgentMode
import com.freefall.android.agent.AgentStatus
import com.freefall.android.agent.AgentUiState
import com.freefall.android.agent.TaskStepEntry
import com.freefall.android.data.AppSettings
import com.freefall.android.data.LocalExtrasSnapshot
import com.freefall.android.device.AccessibilitySnapshotState
import com.freefall.android.voice.SpeechUiState

@Composable
fun HomeScreen(
    agentState: AgentUiState,
    accessibilityState: AccessibilitySnapshotState,
    speechState: SpeechUiState,
    settings: AppSettings,
    extras: LocalExtrasSnapshot,
    pendingConsentTask: String?,
    onModeSelected: (AgentMode) -> Unit,
    onSubmitTask: (String) -> Unit,
    onStop: () -> Unit,
    onStartVoiceHold: () -> Unit,
    onStopVoiceHold: () -> Unit,
    onShowBubble: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRefreshTree: () -> Unit,
    onConfirmConsent: () -> Unit,
    onDismissConsent: () -> Unit,
    onSaveRoutine: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var taskInput by rememberSaveable { mutableStateOf("") }
    var showInspectDrawer by rememberSaveable { mutableStateOf(false) }

    val motionMs = rememberMotionDurationMs(180)
    val micScale by animateFloatAsState(
        targetValue = if (speechState.isListening) 1.08f else 1.0f,
        animationSpec = tween(durationMillis = motionMs),
        label = "micScale",
    )

    val isRunning = agentState.status == AgentStatus.THINKING ||
        agentState.status == AgentStatus.ACTING ||
        agentState.status == AgentStatus.WAITING_CONFIRMATION

    if (pendingConsentTask != null) {
        val host = settings.toProviderConfig("").targetHost()
        val scopeDesc = if (settings.visionEnabled) {
            "visible element labels, bounds, your task text, and an on-demand screenshot when needed"
        } else {
            "visible element labels, bounds, and your task text (Vision is off)"
        }
        AlertDialog(
            onDismissRequest = onDismissConsent,
            title = { Text("Share screen context?") },
            text = {
                Text("Before sending your first request, Freefall will send $scopeDesc to $host using your ${settings.providerKind.displayName} key. Password values are never included.")
            },
            confirmButton = {
                Button(
                    onClick = onConfirmConsent,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Allow & Run")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissConsent,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Mode switch (Act / Preview / Guide) + Bubble & Debug toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AgentMode.entries.forEach { mode ->
                    FilterChip(
                        selected = agentState.mode == mode,
                        onClick = { onModeSelected(mode) },
                        label = { Text(mode.label) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Mode ${mode.label}" },
                    )
                }
            }
            TextButton(
                onClick = { showInspectDrawer = !showInspectDrawer },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (showInspectDrawer) "Hide tree" else "Tree")
            }
        }

        if (!accessibilityState.serviceConnected) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Accessibility service is off",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Enable Freefall Agent to read UI elements and act.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = if (settings.accessibilityDisclosureAccepted) onOpenAccessibilitySettings else onOpenSetup,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Enable")
                    }
                }
            }
        }

        val activeError = agentState.errorMessage ?: speechState.error
        if (activeError != null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = activeError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if ("key" in activeError.lowercase() || "consent" in activeError.lowercase()) {
                        TextButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Open Settings")
                        }
                    }
                }
            }
        }

        if (showInspectDrawer) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                ElementDebugViewer(
                    snapshot = accessibilityState,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onRefreshTree = onRefreshTree,
                )
            }
        } else {
            // Current task and steps
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (agentState.currentTask.isBlank()) "Ready" else agentState.currentTask,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                speechState.isListening -> "Listening… ${speechState.partialText}".trim()
                                speechState.isTranscribing -> "Transcribing speech…"
                                agentState.turn > 0 -> "${agentState.status.name.lowercase().replaceFirstChar { it.uppercase() }} · Turn ${agentState.turn}/${agentState.maxTurns}"
                                agentState.spokenOrStatusMessage.isNotBlank() -> agentState.spokenOrStatusMessage
                                else -> "Hold the mic or type a command (e.g., \"scroll down\", \"open Settings\")"
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isRunning) {
                            Button(
                                onClick = onStop,
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = "Stop running task" },
                            ) {
                                Text("Stop")
                            }
                        } else {
                            OutlinedButton(
                                onClick = onShowBubble,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .semantics { contentDescription = "Show floating bubble" },
                            ) {
                                Text("Bubble")
                            }
                        }
                    }

                    if (agentState.steps.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(
                                items = agentState.steps,
                                key = { it.id },
                            ) { step ->
                                StepRow(step)
                            }
                        }
                        if (!isRunning && agentState.currentTask.isNotBlank()) {
                            TextButton(
                                onClick = { onSaveRoutine(agentState.currentTask.take(28), agentState.currentTask) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Save as routine")
                            }
                        }
                    } else if (extras.routines.isNotEmpty() || extras.history.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (extras.routines.isNotEmpty()) {
                                item(key = "hdr_routines") {
                                    Text(
                                        text = "Saved routines",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                items(extras.routines.take(4), key = { "r_${it.id}" }) { routine ->
                                    OutlinedButton(
                                        onClick = { onSubmitTask(routine.commandText) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(
                                            text = routine.title,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            if (extras.history.isNotEmpty()) {
                                item(key = "hdr_history") {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "Recent tasks",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                items(extras.history.take(5), key = { "h_${it.timestampMs}_${it.task.hashCode()}" }) { h ->
                                    Text(
                                        text = "${h.task} (${h.status})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // Single text field + single hold-to-talk mic button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = taskInput,
                onValueChange = { taskInput = it },
                placeholder = { Text("Ask Freefall…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        val trimmed = taskInput.trim()
                        if (trimmed.isNotEmpty()) {
                            taskInput = ""
                            onSubmitTask(trimmed)
                        }
                    },
                ),
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Task command input" },
            )

            if (taskInput.isNotBlank()) {
                Button(
                    onClick = {
                        val trimmed = taskInput.trim()
                        taskInput = ""
                        onSubmitTask(trimmed)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Run typed task" },
                ) {
                    Text("Run")
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (speechState.isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .widthIn(min = 68.dp)
                    .heightIn(min = 52.dp)
                    .graphicsLayer {
                        scaleX = micScale
                        scaleY = micScale
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onPress = {
                                onStartVoiceHold()
                                tryAwaitRelease()
                                onStopVoiceHold()
                            },
                        )
                    }
                    .semantics {
                        contentDescription = if (speechState.isListening) "Listening, release to finish" else "Hold to talk"
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (speechState.isListening) "Listening" else "Talk",
                        color = if (speechState.isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRow(step: TaskStepEntry) {
    val badgeColor = when (step.status) {
        TaskStepEntry.StepStatus.DONE -> MaterialTheme.colorScheme.primary
        TaskStepEntry.StepStatus.PREVIEW -> MaterialTheme.colorScheme.primary
        TaskStepEntry.StepStatus.RUNNING -> MaterialTheme.colorScheme.onSurface
        TaskStepEntry.StepStatus.DENIED, TaskStepEntry.StepStatus.FAILED -> MaterialTheme.colorScheme.error
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = step.text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = step.status.name.lowercase(),
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}
