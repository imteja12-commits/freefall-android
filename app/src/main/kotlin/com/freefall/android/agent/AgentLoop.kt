/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.ActionExecutor
import com.freefall.android.device.ActionResult
import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementTable
import com.freefall.android.model.ModelProvider
import com.freefall.android.model.ProviderException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

const val MAX_TURNS_PER_TASK = 15
const val MAX_COMMANDS_PER_TURN = 6
const val MAX_USELESS_TURNS = 3
const val MAX_SAME_ACTION_REPEAT = 3
const val SETTLE_QUIET_MS = 250L
const val SETTLE_CAP_MS = 3_000L

enum class AgentStatus {
    IDLE,
    LISTENING,
    THINKING,
    ACTING,
    WAITING_CONFIRMATION,
    PAUSED,
    ERROR,
}

data class TaskStepEntry(
    val id: Long,
    val text: String,
    val status: StepStatus,
) {
    enum class StepStatus { RUNNING, DONE, PREVIEW, DENIED, FAILED }
}

data class AgentUiState(
    val status: AgentStatus = AgentStatus.IDLE,
    val mode: AgentMode = AgentMode.ACT,
    val currentTask: String = "",
    val turn: Int = 0,
    val maxTurns: Int = MAX_TURNS_PER_TASK,
    val steps: List<TaskStepEntry> = emptyList(),
    val spokenOrStatusMessage: String = "",
    val errorMessage: String? = null,
    val highlightedBounds: Bounds? = null,
    val highlightedLabel: String = "",
)

sealed interface SafetyVerdict {
    data object Allow : SafetyVerdict
    data class Confirm(val reason: String, val targetDescription: String) : SafetyVerdict
    data class Deny(val reason: String) : SafetyVerdict
}

interface SafetyGatePort {
    suspend fun check(command: AgentCommand, table: ElementTable?, task: String): SafetyVerdict
}

object PermissiveSafetyGatePort : SafetyGatePort {
    override suspend fun check(command: AgentCommand, table: ElementTable?, task: String): SafetyVerdict =
        SafetyVerdict.Allow
}

interface ScreenObserver {
    suspend fun currentTable(): ElementTable?
    suspend fun refreshTable(): ElementTable?
    suspend fun waitForSettle(quietMs: Long = SETTLE_QUIET_MS, capMs: Long = SETTLE_CAP_MS)
    suspend fun captureScreenshot(zoom: Boolean = false): ByteArray?
    fun isAppBlocked(packageName: String): Boolean = false
}

interface OverlayHighlighter {
    fun showPreviewTarget(bounds: Bounds?, label: String, isGuide: Boolean)
    fun clearHighlight()
}

object NoOpOverlayHighlighter : OverlayHighlighter {
    override fun showPreviewTarget(bounds: Bounds?, label: String, isGuide: Boolean) = Unit
    override fun clearHighlight() = Unit
}

data class TaskRunSummary(
    val status: String, // done | stopped | paused | max_turns | stuck | blocked | error
    val summary: String,
    val turns: Int,
    val commandsExecuted: Int,
    val usedScreenshotCount: Int,
)

class AgentLoop(
    private val observer: ScreenObserver,
    private val executor: ActionExecutor,
    private val safetyGate: SafetyGatePort = PermissiveSafetyGatePort,
    private val highlighter: OverlayHighlighter = NoOpOverlayHighlighter,
    private val onSay: (String) -> Unit = {},
    private val appNotesProvider: (String) -> List<String> = { emptyList() },
) {
    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    private var stepSeq = 0L
    private var lastScrollState: LastScrollState? = null
    private var activeTaskJob: Job? = null

    fun setMode(mode: AgentMode) {
        _state.value = _state.value.copy(mode = mode)
        if (mode == AgentMode.ACT) {
            highlighter.clearHighlight()
        }
    }

    fun setListening(listening: Boolean, partialText: String = "") {
        val current = _state.value
        if (current.status == AgentStatus.THINKING || current.status == AgentStatus.ACTING) return
        _state.value = current.copy(
            status = if (listening) AgentStatus.LISTENING else AgentStatus.IDLE,
            spokenOrStatusMessage = partialText.ifBlank { current.spokenOrStatusMessage },
            errorMessage = null,
        )
    }

    fun stop(reason: String = "Stopped by user.") {
        activeTaskJob?.cancel()
        activeTaskJob = null
        highlighter.clearHighlight()
        _state.value = _state.value.copy(
            status = AgentStatus.IDLE,
            spokenOrStatusMessage = reason,
            highlightedBounds = null,
            highlightedLabel = "",
        )
    }

    fun pauseByUserTouch() {
        val st = _state.value.status
        if (st == AgentStatus.THINKING || st == AgentStatus.ACTING) {
            activeTaskJob?.cancel()
            activeTaskJob = null
            _state.value = _state.value.copy(
                status = AgentStatus.PAUSED,
                spokenOrStatusMessage = "Paused because you touched the screen.",
            )
        }
    }

    fun launchTask(
        scope: CoroutineScope,
        task: String,
        provider: ModelProvider?,
        visionEnabled: Boolean,
        onFinished: (TaskRunSummary) -> Unit = {},
    ): Job {
        activeTaskJob?.cancel()
        val job = scope.launch {
            val summary = runTask(task, provider, visionEnabled)
            onFinished(summary)
        }
        activeTaskJob = job
        return job
    }

    suspend fun runTask(
        rawTask: String,
        provider: ModelProvider?,
        visionEnabled: Boolean,
    ): TaskRunSummary {
        val task = rawTask.trim()
        if (task.isEmpty()) {
            return TaskRunSummary("error", "Enter or speak a task first.", 0, 0, 0)
        }

        val mode = _state.value.mode
        _state.value = _state.value.copy(
            status = AgentStatus.ACTING,
            currentTask = task,
            turn = 0,
            steps = emptyList(),
            errorMessage = null,
            spokenOrStatusMessage = "",
            highlightedBounds = null,
            highlightedLabel = "",
        )

        val currentTable = observer.refreshTable() ?: observer.currentTable()
        if (currentTable != null && observer.isAppBlocked(currentTable.packageName)) {
            val msg = "Blocked app (${currentTable.appLabel.ifBlank { currentTable.packageName }}). Switch away or allow it in Settings > Safety."
            _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = msg)
            return TaskRunSummary("blocked", msg, 0, 0, 0)
        }

        // Fast local path: instant commands with zero model call
        val instant = InstantCommands.match(task, table = currentTable, lastScroll = lastScrollState)
        if (instant is InstantMatchResult.Matched) {
            return executeInstantCommand(task, instant.command, currentTable, mode)
        }

        if (provider == null) {
            val msg = "No model provider configured. Add an API key in Settings > Model or run Offline Demo in Setup."
            _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = msg)
            return TaskRunSummary("error", msg, 0, 0, 0)
        }

        val historyLines = mutableListOf<String>()
        val feedbackLines = mutableListOf<String>()
        var forceScreenshotNextTurn = false
        var zoomRequestedNextTurn = false
        var screenshotCount = 0
        var totalCommandsExecuted = 0
        var uselessTurnStreak = 0
        var lastActionKey: String? = null
        var sameActionStreak = 0
        var lastTableSignature = currentTable?.stateSignature().orEmpty()

        for (turn in 1..MAX_TURNS_PER_TASK) {
            _state.value = _state.value.copy(status = AgentStatus.THINKING, turn = turn)

            val table = if (turn == 1) currentTable else (observer.refreshTable() ?: observer.currentTable())
            if (table != null && observer.isAppBlocked(table.packageName)) {
                val msg = "Stopped: opened blocked app (${table.appLabel.ifBlank { table.packageName }})."
                _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = msg)
                return TaskRunSummary("blocked", msg, turn, totalCommandsExecuted, screenshotCount)
            }

            val needScreenshot = visionEnabled && provider.supportsVision && (
                zoomRequestedNextTurn ||
                    forceScreenshotNextTurn ||
                    table == null ||
                    table.isEmptyOrPoor()
                )

            val screenshotBytes = if (needScreenshot) {
                val bytes = observer.captureScreenshot(zoom = zoomRequestedNextTurn)
                if (bytes != null) screenshotCount++
                bytes
            } else {
                null
            }
            forceScreenshotNextTurn = false
            zoomRequestedNextTurn = false

            val appNotes = table?.packageName?.let(appNotesProvider).orEmpty()
            val messages = PromptBuilder.buildTurnMessages(
                task = task,
                table = table,
                turn = turn,
                maxTurns = MAX_TURNS_PER_TASK,
                mode = mode,
                space = provider.coordinateSpace,
                visionEnabled = visionEnabled && provider.supportsVision,
                historyLines = historyLines,
                feedbackLines = feedbackLines,
                appNotes = appNotes,
                hasScreenshotThisTurn = screenshotBytes != null,
            )

            val screenW = table?.screenWidth ?: 1080
            val screenH = table?.screenHeight ?: 2400
            val guard = StreamGuard()
            val parser = LineParser(screenW, screenH, provider.coordinateSpace, table)

            var commandsThisTurn = 0
            var mutatedThisTurn = false
            var doneSummary: String? = null
            var abortStreamReason: String? = null
            var retryNeeded = false

            try {
                coroutineScope {
                    val streamJob = coroutineContext[Job]!!
                    provider.stream(messages, screenshotBytes, maxTokens = 600).collect { chunk ->
                        val delta = guard.feed(chunk)
                        if (guard.diverged != null) {
                            abortStreamReason = "Stream diverged: ${guard.diverged}"
                            streamJob.cancel(CancellationException(abortStreamReason))
                            return@collect
                        }
                        if (delta.isEmpty()) return@collect

                        val parsed = parser.feed(delta)
                        for (item in parsed) {
                            when (item) {
                                is ParsedLine.Rejected -> {
                                    feedbackLines += "Rejected line '${item.raw}': ${item.reason}"
                                    appendStep("Rejected: ${item.raw}", TaskStepEntry.StepStatus.DENIED)
                                    abortStreamReason = item.reason
                                    streamJob.cancel(CancellationException(item.reason))
                                    return@collect
                                }
                                is ParsedLine.Command -> {
                                    if (commandsThisTurn >= MAX_COMMANDS_PER_TURN) {
                                        feedbackLines += "Turn command limit ($MAX_COMMANDS_PER_TURN) reached."
                                        abortStreamReason = "command_limit"
                                        streamJob.cancel(CancellationException("command_limit"))
                                        return@collect
                                    }
                                    commandsThisTurn++
                                    val outcome = dispatchSingleCommand(
                                        cmd = item.command,
                                        table = table,
                                        task = task,
                                        mode = mode,
                                    )
                                    when (outcome) {
                                        is DispatchOutcome.Executed -> {
                                            totalCommandsExecuted++
                                            historyLines += item.command.raw
                                            if (item.command is AgentCommand.Scroll) {
                                                lastScrollState = LastScrollState(System.currentTimeMillis(), item.command.direction, item.command.pages)
                                            }
                                            if (item.command.isMutating) {
                                                mutatedThisTurn = true
                                                val key = item.command.canonicalKey()
                                                if (key == lastActionKey) sameActionStreak++ else {
                                                    lastActionKey = key
                                                    sameActionStreak = 1
                                                }
                                                if (sameActionStreak >= MAX_SAME_ACTION_REPEAT) {
                                                    abortStreamReason = "same_action_repeat"
                                                    streamJob.cancel(CancellationException("same_action_repeat"))
                                                    return@collect
                                                }
                                            }
                                            if (item.command is AgentCommand.Look) {
                                                zoomRequestedNextTurn = item.command.zoom != null
                                                forceScreenshotNextTurn = true
                                            }
                                        }
                                        is DispatchOutcome.DoneReached -> {
                                            doneSummary = outcome.summary
                                            historyLines += item.command.raw
                                            streamJob.cancel(CancellationException("done"))
                                            return@collect
                                        }
                                        is DispatchOutcome.StopTurnAndReobserve -> {
                                            feedbackLines += outcome.feedback
                                            if (outcome.requestScreenshot) forceScreenshotNextTurn = true
                                            abortStreamReason = outcome.feedback
                                            streamJob.cancel(CancellationException(outcome.feedback))
                                            return@collect
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Flush any final line without trailing newline if stream finished cleanly
                    if (abortStreamReason == null && doneSummary == null) {
                        for (item in parser.flush()) {
                            when (item) {
                                is ParsedLine.Rejected -> {
                                    feedbackLines += "Rejected line '${item.raw}': ${item.reason}"
                                    appendStep("Rejected: ${item.raw}", TaskStepEntry.StepStatus.DENIED)
                                    break
                                }
                                is ParsedLine.Command -> {
                                    if (commandsThisTurn >= MAX_COMMANDS_PER_TURN) break
                                    commandsThisTurn++
                                    when (val outcome = dispatchSingleCommand(item.command, table, task, mode)) {
                                        is DispatchOutcome.Executed -> {
                                            totalCommandsExecuted++
                                            historyLines += item.command.raw
                                            if (item.command.isMutating) {
                                                mutatedThisTurn = true
                                                val key = item.command.canonicalKey()
                                                if (key == lastActionKey) sameActionStreak++ else {
                                                    lastActionKey = key
                                                    sameActionStreak = 1
                                                }
                                            }
                                            if (item.command is AgentCommand.Look) {
                                                zoomRequestedNextTurn = item.command.zoom != null
                                                forceScreenshotNextTurn = true
                                            }
                                        }
                                        is DispatchOutcome.DoneReached -> {
                                            doneSummary = outcome.summary
                                            historyLines += item.command.raw
                                        }
                                        is DispatchOutcome.StopTurnAndReobserve -> {
                                            feedbackLines += outcome.feedback
                                            if (outcome.requestScreenshot) forceScreenshotNextTurn = true
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                if (abortStreamReason == null && doneSummary == null) {
                    // External task cancellation (Stop or user touch)
                    throw ce
                }
            } catch (pe: ProviderException) {
                if (pe.isHalfStream && commandsThisTurn == 0 && !retryNeeded) {
                    feedbackLines += pe.plainUserGuidance()
                    forceScreenshotNextTurn = true
                } else {
                    val guidance = pe.plainUserGuidance()
                    _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = guidance)
                    return TaskRunSummary("error", guidance, turn, totalCommandsExecuted, screenshotCount)
                }
            }

            val finalDone = doneSummary
            if (finalDone != null) {
                _state.value = _state.value.copy(
                    status = AgentStatus.IDLE,
                    spokenOrStatusMessage = finalDone,
                )
                return TaskRunSummary("done", finalDone, turn, totalCommandsExecuted, screenshotCount)
            }

            if (sameActionStreak >= MAX_SAME_ACTION_REPEAT) {
                val msg = "Stopped after repeating the same action $MAX_SAME_ACTION_REPEAT times."
                _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = msg)
                return TaskRunSummary("stuck", msg, turn, totalCommandsExecuted, screenshotCount)
            }

            if (mutatedThisTurn && mode == AgentMode.ACT) {
                observer.waitForSettle(SETTLE_QUIET_MS, SETTLE_CAP_MS)
                val postTable = observer.refreshTable() ?: observer.currentTable()
                val newSig = postTable?.stateSignature().orEmpty()
                if (newSig == lastTableSignature) {
                    forceScreenshotNextTurn = true
                    uselessTurnStreak++
                    feedbackLines += "The last action changed nothing on screen."
                } else {
                    uselessTurnStreak = 0
                    lastTableSignature = newSig
                }
            } else if (!mutatedThisTurn && mode == AgentMode.ACT && !forceScreenshotNextTurn) {
                uselessTurnStreak++
            } else if (mode != AgentMode.ACT) {
                // In Preview / Guide modes, stop after presenting the guidance/preview turn
                val msg = if (mode == AgentMode.PREVIEW) "Preview complete (no actions performed)." else "Guide shown."
                _state.value = _state.value.copy(status = AgentStatus.IDLE, spokenOrStatusMessage = msg)
                return TaskRunSummary("done", msg, turn, totalCommandsExecuted, screenshotCount)
            }

            if (uselessTurnStreak >= MAX_USELESS_TURNS) {
                val msg = "Stopped after $MAX_USELESS_TURNS turns with no progress."
                _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = msg)
                return TaskRunSummary("stuck", msg, turn, totalCommandsExecuted, screenshotCount)
            }
        }

        val maxMsg = "Reached maximum of $MAX_TURNS_PER_TASK turns."
        _state.value = _state.value.copy(status = AgentStatus.IDLE, spokenOrStatusMessage = maxMsg)
        return TaskRunSummary("max_turns", maxMsg, MAX_TURNS_PER_TASK, totalCommandsExecuted, screenshotCount)
    }

    private suspend fun executeInstantCommand(
        task: String,
        cmd: AgentCommand,
        table: ElementTable?,
        mode: AgentMode,
    ): TaskRunSummary {
        return when (val outcome = dispatchSingleCommand(cmd, table, task, mode)) {
            is DispatchOutcome.Executed -> {
                if (cmd is AgentCommand.Scroll) {
                    lastScrollState = LastScrollState(System.currentTimeMillis(), cmd.direction, cmd.pages)
                }
                _state.value = _state.value.copy(
                    status = AgentStatus.IDLE,
                    spokenOrStatusMessage = outcome.summary,
                )
                TaskRunSummary("done", outcome.summary, 0, 1, 0)
            }
            is DispatchOutcome.DoneReached -> {
                _state.value = _state.value.copy(status = AgentStatus.IDLE, spokenOrStatusMessage = outcome.summary)
                TaskRunSummary("done", outcome.summary, 0, 0, 0)
            }
            is DispatchOutcome.StopTurnAndReobserve -> {
                _state.value = _state.value.copy(status = AgentStatus.ERROR, errorMessage = outcome.feedback)
                TaskRunSummary("error", outcome.feedback, 0, 0, 0)
            }
        }
    }

    private sealed interface DispatchOutcome {
        data class Executed(val summary: String) : DispatchOutcome
        data class DoneReached(val summary: String) : DispatchOutcome
        data class StopTurnAndReobserve(val feedback: String, val requestScreenshot: Boolean = false) : DispatchOutcome
    }

    private suspend fun dispatchSingleCommand(
        cmd: AgentCommand,
        table: ElementTable?,
        task: String,
        mode: AgentMode,
    ): DispatchOutcome {
        if (cmd is AgentCommand.Say) {
            onSay(cmd.text)
            appendStep(cmd.text, TaskStepEntry.StepStatus.DONE)
            _state.value = _state.value.copy(spokenOrStatusMessage = cmd.text)
            return DispatchOutcome.Executed(cmd.text)
        }
        if (cmd is AgentCommand.Done) {
            appendStep(cmd.summary, TaskStepEntry.StepStatus.DONE)
            return DispatchOutcome.DoneReached(cmd.summary)
        }
        if (cmd is AgentCommand.Look) {
            appendStep("Checking screenshot", TaskStepEntry.StepStatus.DONE)
            return DispatchOutcome.Executed("Look requested")
        }
        if (cmd is AgentCommand.WaitMs) {
            delay(cmd.ms.coerceIn(0L, 10_000L))
            return DispatchOutcome.Executed("Waited ${cmd.ms} ms")
        }

        // Re-check node against latest table before acting
        val targetId = cmd.targetElementId()
        val targetNode = if (targetId != null) table?.get(targetId) else null
        if (targetId != null && targetNode == null) {
            appendStep("Missing #$targetId", TaskStepEntry.StepStatus.FAILED)
            return DispatchOutcome.StopTurnAndReobserve("Element #$targetId is no longer visible.", requestScreenshot = true)
        }

        // Preview & Guide modes highlight targets and NEVER mutate the phone
        if (mode == AgentMode.PREVIEW || mode == AgentMode.GUIDE) {
            val bounds = targetNode?.bounds ?: when (cmd) {
                is AgentCommand.TapPoint -> Bounds(cmd.x - 36, cmd.y - 36, cmd.x + 36, cmd.y + 36)
                is AgentCommand.SwipePoints -> Bounds(
                    minOf(cmd.x1, cmd.x2),
                    minOf(cmd.y1, cmd.y2),
                    maxOf(cmd.x1, cmd.x2) + 12,
                    maxOf(cmd.y1, cmd.y2) + 12,
                )
                else -> null
            }
            val desc = cmd.describeForDisplay(table)
            highlighter.showPreviewTarget(bounds, desc, isGuide = mode == AgentMode.GUIDE)
            _state.value = _state.value.copy(highlightedBounds = bounds, highlightedLabel = desc)
            appendStep("${mode.label}: $desc", TaskStepEntry.StepStatus.PREVIEW)
            return DispatchOutcome.Executed("${mode.label}: $desc")
        }

        // Safety gate check (runs locally in Act mode)
        _state.value = _state.value.copy(status = AgentStatus.WAITING_CONFIRMATION)
        when (val verdict = safetyGate.check(cmd, table, task)) {
            is SafetyVerdict.Allow -> Unit
            is SafetyVerdict.Confirm -> {
                appendStep("Cancelled: ${verdict.reason}", TaskStepEntry.StepStatus.DENIED)
                _state.value = _state.value.copy(status = AgentStatus.ACTING)
                return DispatchOutcome.StopTurnAndReobserve("User declined: ${verdict.reason}")
            }
            is SafetyVerdict.Deny -> {
                appendStep("Blocked: ${verdict.reason}", TaskStepEntry.StepStatus.DENIED)
                _state.value = _state.value.copy(status = AgentStatus.ACTING)
                return DispatchOutcome.StopTurnAndReobserve("Safety blocked: ${verdict.reason}")
            }
        }

        _state.value = _state.value.copy(status = AgentStatus.ACTING)
        val stepText = cmd.describeForDisplay(table)
        return when (val result = executor.execute(cmd, table)) {
            is ActionResult.Success -> {
                appendStep(stepText, TaskStepEntry.StepStatus.DONE)
                DispatchOutcome.Executed(result.summary)
            }
            is ActionResult.StaleTarget -> {
                appendStep("Stale: $stepText", TaskStepEntry.StepStatus.FAILED)
                DispatchOutcome.StopTurnAndReobserve(result.reason, requestScreenshot = true)
            }
            is ActionResult.Failed -> {
                appendStep("Failed: $stepText", TaskStepEntry.StepStatus.FAILED)
                DispatchOutcome.StopTurnAndReobserve(result.reason, requestScreenshot = true)
            }
        }
    }

    private fun appendStep(text: String, status: TaskStepEntry.StepStatus) {
        val next = (_state.value.steps + TaskStepEntry(++stepSeq, text, status)).takeLast(30)
        _state.value = _state.value.copy(steps = next)
    }
}
