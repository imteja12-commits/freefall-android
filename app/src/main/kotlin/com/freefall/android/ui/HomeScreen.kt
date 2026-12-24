/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freefall.android.LiveSessionUiState
import com.freefall.android.R
import com.freefall.android.agent.AgentMode
import com.freefall.android.agent.AgentStatus
import com.freefall.android.agent.AgentUiState
import com.freefall.android.agent.TaskStepEntry
import com.freefall.android.data.AppSettings
import com.freefall.android.data.LocalExtrasSnapshot
import com.freefall.android.data.SavedRoutine
import com.freefall.android.device.AccessibilitySnapshotState
import com.freefall.android.scheduler.RoutineTimeCalculator
import com.freefall.android.voice.SpeechUiState
import java.util.Calendar
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    agentState: AgentUiState,
    liveState: LiveSessionUiState,
    accessibilityState: AccessibilitySnapshotState,
    speechState: SpeechUiState,
    settings: AppSettings,
    extras: LocalExtrasSnapshot,
    permissions: PermissionSnapshot,
    pendingConsentTask: String?,
    onModeSelected: (AgentMode) -> Unit,
    onSubmitTask: (String) -> Unit,
    onStop: () -> Unit,
    onToggleLive: () -> Unit,
    onStartVoiceHold: () -> Unit,
    onStopVoiceHold: () -> Unit,
    onShowBubble: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onRefreshTree: () -> Unit,
    onConfirmConsent: () -> Unit,
    onDismissConsent: () -> Unit,
    onUpsertRoutine: (String?, String, String, Int?, Int?, Set<Int>, Boolean) -> Unit,
    onToggleRoutine: (String, Boolean) -> Unit,
    onDeleteRoutine: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var activeTab by rememberSaveable { mutableStateOf(HomeTab.LIVE) }
    var taskInput by rememberSaveable { mutableStateOf("") }

    var showRoutineDialog by rememberSaveable { mutableStateOf(false) }
    var editingRoutineId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftRoutineTitle by rememberSaveable { mutableStateOf("") }
    var draftRoutineCommand by rememberSaveable { mutableStateOf("") }
    var draftHasSchedule by rememberSaveable { mutableStateOf(true) }
    var draftHour by rememberSaveable { mutableIntStateOf(8) }
    var draftMinute by rememberSaveable { mutableIntStateOf(0) }
    var draftDays by rememberSaveable { mutableStateOf(emptySet<Int>()) }

    fun openNewRoutineDialog(prefillCommand: String = "") {
        editingRoutineId = null
        draftRoutineTitle = prefillCommand.take(28).ifBlank { "" }
        draftRoutineCommand = prefillCommand
        draftHasSchedule = true
        draftHour = 8
        draftMinute = 0
        draftDays = emptySet()
        showRoutineDialog = true
    }

    fun openEditRoutineDialog(routine: SavedRoutine) {
        editingRoutineId = routine.id
        draftRoutineTitle = routine.title
        draftRoutineCommand = routine.commandText
        draftHasSchedule = routine.hour != null
        draftHour = routine.hour ?: 8
        draftMinute = routine.minute ?: 0
        draftDays = routine.daysOfWeek
        showRoutineDialog = true
    }

    val motionMs = rememberMotionDurationMs(180)
    val orbPulse by animateFloatAsState(
        targetValue = if (speechState.isListening || liveState.active) 1.12f else 1.0f,
        animationSpec = tween(durationMillis = motionMs),
        label = "orbPulse",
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

    if (showRoutineDialog) {
        RoutineEditorDialog(
            isEditing = editingRoutineId != null,
            title = draftRoutineTitle,
            commandText = draftRoutineCommand,
            hasSchedule = draftHasSchedule,
            hour = draftHour,
            minute = draftMinute,
            daysOfWeek = draftDays,
            onTitleChange = { draftRoutineTitle = it },
            onCommandChange = { draftRoutineCommand = it },
            onHasScheduleChange = { draftHasSchedule = it },
            onHourChange = { draftHour = it },
            onMinuteChange = { draftMinute = it },
            onDaysChange = { draftDays = it },
            onSave = {
                val finalTitle = draftRoutineTitle.trim().ifBlank { draftRoutineCommand.trim().take(28) }
                onUpsertRoutine(
                    editingRoutineId,
                    finalTitle,
                    draftRoutineCommand.trim(),
                    if (draftHasSchedule) draftHour else null,
                    if (draftHasSchedule) draftMinute else null,
                    if (draftHasSchedule) draftDays else emptySet(),
                    true,
                )
                showRoutineDialog = false
                activeTab = HomeTab.ROUTINES
            },
            onDismiss = { showRoutineDialog = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Spacious 3-pill sub-tab switcher (Live | Routines | Screen)
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                HomeTab.entries.forEach { tab ->
                    val selected = activeTab == tab
                    val label = if (tab == HomeTab.ROUTINES && extras.routines.isNotEmpty()) {
                        "${tab.label} (${extras.routines.size})"
                    } else {
                        tab.label
                    }
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clickable { activeTab = tab }
                            .semantics { contentDescription = "${tab.label} tab" },
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        when (activeTab) {
            HomeTab.TREE -> {
                Surface(
                    shape = MaterialTheme.shapes.large,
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
            }

            HomeTab.ROUTINES -> {
                RoutinesTabContent(
                    routines = extras.routines,
                    exactAlarmsAllowed = permissions.exactAlarmsAllowed,
                    onOpenExactAlarmSettings = onOpenExactAlarmSettings,
                    onCreateNew = { openNewRoutineDialog() },
                    onRunNow = { routine ->
                        onSubmitTask(routine.commandText)
                        activeTab = HomeTab.LIVE
                    },
                    onToggle = onToggleRoutine,
                    onEdit = { routine -> openEditRoutineDialog(routine) },
                    onDelete = onDeleteRoutine,
                    modifier = Modifier.weight(1f),
                )
            }

            HomeTab.LIVE -> {
                val activeError = agentState.errorMessage ?: speechState.error

                // Scrollable middle section: error/Live status hero/accessibility banner/steps
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("home_live_list"),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(bottom = 4.dp),
                ) {
                    if (activeError != null) {
                        item(key = "active_err_banner") {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = activeError,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if ("key" in activeError.lowercase() || "consent" in activeError.lowercase() || "settings" in activeError.lowercase()) {
                                            OutlinedButton(
                                                onClick = onOpenSettings,
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text("Open Settings")
                                            }
                                        }
                                        if ("microphone" in activeError.lowercase() || "permission" in activeError.lowercase()) {
                                            OutlinedButton(
                                                onClick = onOpenSetup,
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) {
                                                Text("Open Setup")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item(key = "live_hero") {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (liveState.active || isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .graphicsLayer {
                                                scaleX = orbPulse
                                                scaleY = orbPulse
                                            }
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    liveState.active || isRunning || speechState.isListening -> MaterialTheme.colorScheme.primary
                                                    else -> MaterialTheme.colorScheme.outline
                                                },
                                            ),
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        val headline = when {
                                            liveState.active -> "Freefall Live · ${liveState.phase}"
                                            agentState.currentTask.isNotBlank() -> agentState.currentTask
                                            else -> "Ready · ${settings.providerKind.displayName}"
                                        }
                                        Text(
                                            text = headline,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val sub = when {
                                            speechState.isListening -> "Listening: ${speechState.partialText}".trimEnd(':', ' ')
                                            speechState.isTranscribing -> "Transcribing voice…"
                                            liveState.active && liveState.note.isNotBlank() -> liveState.note
                                            agentState.turn > 0 -> "${agentState.status.name.lowercase().replaceFirstChar { it.uppercase() }} · Turn ${agentState.turn}/${agentState.maxTurns}"
                                            agentState.spokenOrStatusMessage.isNotBlank() -> agentState.spokenOrStatusMessage
                                            else -> "Go Live for continuous voice, tap Bubble to work over any app, or type below."
                                        }
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                // Action buttons neatly separated using FlowRow
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Button(
                                        onClick = onToggleLive,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (liveState.active) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics {
                                                contentDescription = if (liveState.active) "End Live session" else "Go Live"
                                            },
                                    ) {
                                        Icon(
                                            painter = painterResource(if (liveState.active) R.drawable.ic_stop else R.drawable.ic_tab_live),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text(if (liveState.active) "End Live" else "Go Live")
                                    }

                                    if (isRunning) {
                                        Button(
                                            onClick = onStop,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .semantics { contentDescription = "Stop running task" },
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_stop),
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.size(8.dp))
                                            Text("Stop")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = onShowBubble,
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .semantics { contentDescription = "Show floating bubble" },
                                        ) {
                                            Text("Floating Bubble")
                                        }
                                    }

                                    if (!isRunning && agentState.currentTask.isNotBlank()) {
                                        OutlinedButton(
                                            onClick = { openNewRoutineDialog(agentState.currentTask) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text("Schedule / Save")
                                        }
                                    }
                                }

                                // Mode selector on its own dedicated wrapping row
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "Execution mode",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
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
                                }
                            }
                        }
                    }

                    if (!accessibilityState.serviceConnected) {
                        item(key = "ax_off_banner") {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "Accessibility service is off",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "Enable Freefall Agent to read screen elements and tap for you.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = if (settings.accessibilityDisclosureAccepted) onOpenAccessibilitySettings else onOpenSetup,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text("Enable")
                                    }
                                }
                            }
                        }
                    }

                    if (agentState.steps.isNotEmpty()) {
                        item(key = "hdr_steps") {
                            Text(
                                text = "Live Steps",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        items(
                            items = agentState.steps,
                            key = { it.id },
                        ) { step ->
                            StepRow(step)
                        }
                    } else {
                        item(key = "quick_prompts") {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        text = "Quick actions & recent",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        listOf(
                                            "Open Settings",
                                            "Scroll down",
                                            "Open notifications",
                                            "Explain what is on screen",
                                        ).forEach { prompt ->
                                            FilterChip(
                                                selected = false,
                                                onClick = { onSubmitTask(prompt) },
                                                label = { Text(prompt) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                    if (extras.routines.isNotEmpty()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "Saved routines",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            extras.routines.take(3).forEach { r ->
                                                OutlinedButton(
                                                    onClick = { onSubmitTask(r.commandText) },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .heightIn(min = 48.dp),
                                                ) {
                                                    Text(
                                                        text = "${r.title} · ${RoutineTimeCalculator.formatScheduleSummary(r)}",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (extras.history.isNotEmpty()) {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = "Recent tasks",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            extras.history.take(4).forEach { h ->
                                                Text(
                                                    text = "• ${h.task} (${h.status})",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Breathable bottom "Type & Do" composer card (matched 1-line buttons, zero clipping)
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("home_composer_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val submitCurrentTask = {
                            val trimmed = taskInput.trim()
                            if (trimmed.isNotEmpty()) {
                                taskInput = ""
                                onSubmitTask(trimmed)
                            }
                        }

                        OutlinedTextField(
                            value = taskInput,
                            onValueChange = { taskInput = it },
                            placeholder = { Text("Type what Freefall should do…") },
                            minLines = 1,
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = { submitCurrentTask() },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "Task command input" },
                        )

                        val fontScale = LocalDensity.current.fontScale
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val sideBySide = maxWidth >= 260.dp && fontScale <= 1.2f
                            if (sideBySide) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(
                                        enabled = taskInput.isNotBlank(),
                                        onClick = submitCurrentTask,
                                        shape = MaterialTheme.shapes.medium,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                        modifier = Modifier
                                            .weight(0.45f)
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = "Run typed task" },
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_send),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(6.dp))
                                        Text(
                                            text = "Run",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    Surface(
                                        shape = MaterialTheme.shapes.medium,
                                        color = if (speechState.isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .weight(0.55f)
                                            .heightIn(min = 48.dp)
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
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_mic),
                                                contentDescription = null,
                                                tint = if (speechState.isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.size(6.dp))
                                            Text(
                                                text = if (speechState.isListening) "Listening…" else "Hold to Talk",
                                                color = if (speechState.isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Button(
                                        enabled = taskInput.isNotBlank(),
                                        onClick = submitCurrentTask,
                                        shape = MaterialTheme.shapes.medium,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = "Run typed task" },
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_send),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text(
                                            text = "Run Command",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }

                                    Surface(
                                        shape = MaterialTheme.shapes.medium,
                                        color = if (speechState.isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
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
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_mic),
                                                contentDescription = null,
                                                tint = if (speechState.isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.size(8.dp))
                                            Text(
                                                text = if (speechState.isListening) "Listening…" else "Hold to Talk",
                                                color = if (speechState.isListening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutinesTabContent(
    routines: List<SavedRoutine>,
    exactAlarmsAllowed: Boolean,
    onOpenExactAlarmSettings: () -> Unit,
    onCreateNew: () -> Unit,
    onRunNow: (SavedRoutine) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onEdit: (SavedRoutine) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("routines_list"),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "routines_hdr") {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Scheduled Routines & Alarms",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Save tasks to run automatically at an exact time and repeat schedule, just like an alarm.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onCreateNew,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_alarm),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("New Scheduled Routine")
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !exactAlarmsAllowed) {
            item(key = "exact_alarm_perm") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Exact Alarms permission needed",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Allow Alarms & Reminders so routines fire at the exact minute you choose.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = onOpenExactAlarmSettings,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Allow Exact Alarms")
                        }
                    }
                }
            }
        }

        if (routines.isEmpty()) {
            item(key = "routines_empty") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "No routines yet. Tap \"New Scheduled Routine\" to set an exact-time task (for example: 8:00 AM daily check).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }
        } else {
            items(routines, key = { it.id }) { routine ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                val h = routine.hour
                                Text(
                                    text = if (h != null) {
                                        RoutineTimeCalculator.formatTime12Hour(h, routine.minute ?: 0)
                                    } else {
                                        "Manual Shortcut"
                                    },
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = if (h != null && routine.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (h != null) RoutineTimeCalculator.formatDaysSummary(routine.daysOfWeek) else "Tap Run anytime",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (routine.hour != null) {
                                Switch(
                                    checked = routine.enabled,
                                    onCheckedChange = { enabled -> onToggle(routine.id, enabled) },
                                    modifier = Modifier.semantics { contentDescription = "Toggle routine ${routine.title}" },
                                )
                            }
                        }

                        Text(
                            text = routine.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = routine.commandText,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                        if (!routine.lastRunStatus.isNullOrBlank()) {
                            Text(
                                text = "Last run status: ${routine.lastRunStatus}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onRunNow(routine) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Run Now")
                            }
                            OutlinedButton(
                                onClick = { onEdit(routine) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Edit Time")
                            }
                            TextButton(
                                onClick = { onDelete(routine.id) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutineEditorDialog(
    isEditing: Boolean,
    title: String,
    commandText: String,
    hasSchedule: Boolean,
    hour: Int,
    minute: Int,
    daysOfWeek: Set<Int>,
    onTitleChange: (String) -> Unit,
    onCommandChange: (String) -> Unit,
    onHasScheduleChange: (Boolean) -> Unit,
    onHourChange: (Int) -> Unit,
    onMinuteChange: (Int) -> Unit,
    onDaysChange: (Set<Int>) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dayItems = listOf(
        Calendar.MONDAY to "M",
        Calendar.TUESDAY to "T",
        Calendar.WEDNESDAY to "W",
        Calendar.THURSDAY to "T",
        Calendar.FRIDAY to "F",
        Calendar.SATURDAY to "S",
        Calendar.SUNDAY to "S",
    )

    val isPm = hour >= 12
    val displayHour12 = when {
        hour == 0 -> 12
        hour > 12 -> hour - 12
        else -> hour
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEditing) "Edit Routine" else "New Scheduled Routine") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = onTitleChange,
                    label = { Text("Routine name") },
                    placeholder = { Text("e.g. Morning Brief") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = commandText,
                    onValueChange = onCommandChange,
                    label = { Text("Task to run") },
                    placeholder = { Text("e.g. Open Gmail and check unread") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Alarm schedule", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (hasSchedule) "Fires at exact time" else "Quick 1-tap shortcut only",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = hasSchedule,
                        onCheckedChange = onHasScheduleChange,
                    )
                }

                if (hasSchedule) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = RoutineTimeCalculator.formatTime12Hour(hour, minute),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // Hour control
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text("Hour", style = MaterialTheme.typography.labelSmall)
                                    OutlinedButton(
                                        onClick = { onHourChange((hour + 1) % 24) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) { Text("+") }
                                    Text(
                                        text = String.format(Locale.US, "%02d", displayHour12),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    OutlinedButton(
                                        onClick = { onHourChange((hour + 23) % 24) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) { Text("-") }
                                }
                                // Minute control
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text("Min", style = MaterialTheme.typography.labelSmall)
                                    OutlinedButton(
                                        onClick = { onMinuteChange((minute + 1) % 60) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) { Text("+") }
                                    Text(
                                        text = String.format(Locale.US, "%02d", minute),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    OutlinedButton(
                                        onClick = { onMinuteChange((minute + 59) % 60) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) { Text("-") }
                                }
                                // AM / PM toggle
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text("Period", style = MaterialTheme.typography.labelSmall)
                                    FilterChip(
                                        selected = !isPm,
                                        onClick = { if (isPm) onHourChange(hour - 12) },
                                        label = {
                                            Text(
                                                "AM",
                                                maxLines = 1,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    )
                                    FilterChip(
                                        selected = isPm,
                                        onClick = { if (!isPm) onHourChange((hour + 12) % 24) },
                                        label = {
                                            Text(
                                                "PM",
                                                maxLines = 1,
                                                textAlign = TextAlign.Center,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    )
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                listOf(
                                    Triple("7:00 AM", 7, 0),
                                    Triple("9:00 AM", 9, 0),
                                    Triple("6:00 PM", 18, 0),
                                    Triple("9:00 PM", 21, 0),
                                ).forEach { (label, h, m) ->
                                    FilterChip(
                                        selected = hour == h && minute == m,
                                        onClick = {
                                            onHourChange(h)
                                            onMinuteChange(m)
                                        },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                    }

                    Text("Repeat days", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val allDays = dayItems.map { it.first }.toSet()
                        val weekdays = setOf(
                            Calendar.MONDAY,
                            Calendar.TUESDAY,
                            Calendar.WEDNESDAY,
                            Calendar.THURSDAY,
                            Calendar.FRIDAY,
                        )
                        FilterChip(
                            selected = daysOfWeek.isEmpty(),
                            onClick = { onDaysChange(emptySet()) },
                            label = { Text("Once") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = daysOfWeek == allDays,
                            onClick = { onDaysChange(allDays) },
                            label = { Text("Daily") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = daysOfWeek == weekdays,
                            onClick = { onDaysChange(weekdays) },
                            label = { Text("Weekdays") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        dayItems.forEach { (dow, shortLabel) ->
                            val picked = dow in daysOfWeek
                            FilterChip(
                                selected = picked,
                                onClick = {
                                    onDaysChange(if (picked) daysOfWeek - dow else daysOfWeek + dow)
                                },
                                label = { Text(shortLabel) },
                                modifier = Modifier
                                    .widthIn(min = 48.dp)
                                    .heightIn(min = 48.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = commandText.isNotBlank(),
                onClick = onSave,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Save Routine")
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

@Composable
private fun StepRow(step: TaskStepEntry) {
    val badgeColor = when (step.status) {
        TaskStepEntry.StepStatus.DONE -> MaterialTheme.colorScheme.primary
        TaskStepEntry.StepStatus.PREVIEW -> MaterialTheme.colorScheme.primary
        TaskStepEntry.StepStatus.RUNNING -> MaterialTheme.colorScheme.onSurface
        TaskStepEntry.StepStatus.DENIED, TaskStepEntry.StepStatus.FAILED -> MaterialTheme.colorScheme.error
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = step.text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = step.status.name.lowercase(),
                style = MaterialTheme.typography.labelMedium,
                color = badgeColor,
            )
        }
    }
}
