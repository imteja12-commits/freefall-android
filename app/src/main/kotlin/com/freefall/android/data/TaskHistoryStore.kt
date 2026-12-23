/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.data

import android.content.Context
import com.freefall.android.agent.PromptBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

private const val MAX_HISTORY_ITEMS = 40
private const val MAX_APPS_WITH_NOTES = 10
private const val MAX_NOTES_PER_APP = 5
private const val MAX_ROUTINES = 20

@Serializable
data class TaskHistoryEntry(
    val timestampMs: Long,
    val task: String,
    val mode: String,
    val status: String,
    val summary: String,
)

@Serializable
data class SavedRoutine(
    val id: String,
    val title: String,
    val commandText: String,
    val hour: Int? = null,
    val minute: Int? = null,
    val daysOfWeek: Set<Int> = emptySet(),
    val enabled: Boolean = true,
    val lastRunAtMs: Long? = null,
    val lastRunStatus: String? = null,
)

@Serializable
data class LocalExtrasSnapshot(
    val history: List<TaskHistoryEntry> = emptyList(),
    val appNotes: Map<String, List<String>> = emptyMap(),
    val routines: List<SavedRoutine> = emptyList(),
)

/**
 * Stores short-text task history (no images), sanitized per-app notes, and scheduled/quick routines.
 */
class TaskHistoryStore(
    private val storageFile: File,
) {
    constructor(context: Context) : this(File(context.filesDir, "freefall_extras.json"))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _snapshot = MutableStateFlow(loadInitial())
    val snapshot: StateFlow<LocalExtrasSnapshot> = _snapshot.asStateFlow()

    private fun loadInitial(): LocalExtrasSnapshot {
        if (!storageFile.exists()) return LocalExtrasSnapshot()
        return runCatching {
            json.decodeFromString(LocalExtrasSnapshot.serializer(), storageFile.readText())
        }.getOrDefault(LocalExtrasSnapshot())
    }

    private suspend fun persist(next: LocalExtrasSnapshot) {
        _snapshot.value = next
        withContext(Dispatchers.IO) {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(LocalExtrasSnapshot.serializer(), next))
        }
    }

    suspend fun recordTask(entry: TaskHistoryEntry) {
        val current = _snapshot.value
        val updated = (listOf(entry) + current.history).take(MAX_HISTORY_ITEMS)
        persist(current.copy(history = updated))
    }

    suspend fun clearHistory() {
        persist(_snapshot.value.copy(history = emptyList()))
    }

    suspend fun addAppNote(packageName: String, rawNote: String) {
        val pkg = PromptBuilder.plainNote(packageName).lowercase()
        val note = PromptBuilder.plainNote(rawNote).take(140)
        if (pkg.isBlank() || note.isBlank()) return

        val current = _snapshot.value
        val map = current.appNotes.toMutableMap()
        if (pkg !in map && map.size >= MAX_APPS_WITH_NOTES) {
            map.keys.firstOrNull()?.let { map.remove(it) }
        }
        val existing = map[pkg].orEmpty()
        map[pkg] = (existing + note).distinct().takeLast(MAX_NOTES_PER_APP)
        persist(current.copy(appNotes = map))
    }

    suspend fun removeAppNotes(packageName: String) {
        val pkg = packageName.trim().lowercase()
        val current = _snapshot.value
        val map = current.appNotes.toMutableMap().apply { remove(pkg) }
        persist(current.copy(appNotes = map))
    }

    fun notesForApp(packageName: String): List<String> =
        _snapshot.value.appNotes[packageName.trim().lowercase()].orEmpty()

    suspend fun saveRoutine(title: String, commandText: String) {
        upsertRoutine(
            id = null,
            title = title,
            commandText = commandText,
            hour = null,
            minute = null,
            daysOfWeek = emptySet(),
            enabled = true,
        )
    }

    suspend fun upsertRoutine(
        id: String?,
        title: String,
        commandText: String,
        hour: Int?,
        minute: Int?,
        daysOfWeek: Set<Int>,
        enabled: Boolean = true,
    ): SavedRoutine? {
        val cleanTitle = PromptBuilder.plainNote(title).take(48)
        val cleanCmd = commandText.trim().take(240)
        if (cleanTitle.isBlank() || cleanCmd.isBlank()) return null

        val validHour = hour?.takeIf { it in 0..23 }
        val validMinute = if (validHour != null) minute?.takeIf { it in 0..59 } ?: 0 else null
        val validDays = if (validHour != null) daysOfWeek.filter { it in 1..7 }.toSet() else emptySet()

        val current = _snapshot.value
        val existing = id?.let { targetId -> current.routines.firstOrNull { it.id == targetId } }
        val routine = SavedRoutine(
            id = existing?.id ?: "r_${System.currentTimeMillis()}_${(current.routines.size + 1)}",
            title = cleanTitle,
            commandText = cleanCmd,
            hour = validHour,
            minute = validMinute,
            daysOfWeek = validDays,
            enabled = enabled,
            lastRunAtMs = existing?.lastRunAtMs,
            lastRunStatus = existing?.lastRunStatus,
        )
        val updated = if (existing != null) {
            current.routines.map { if (it.id == routine.id) routine else it }
        } else {
            (listOf(routine) + current.routines).take(MAX_ROUTINES)
        }
        persist(current.copy(routines = updated))
        return routine
    }

    suspend fun setRoutineEnabled(id: String, enabled: Boolean): SavedRoutine? {
        val current = _snapshot.value
        var modified: SavedRoutine? = null
        val updated = current.routines.map { r ->
            if (r.id == id) {
                r.copy(enabled = enabled).also { modified = it }
            } else {
                r
            }
        }
        if (modified != null) {
            persist(current.copy(routines = updated))
        }
        return modified
    }

    suspend fun markRoutineExecuted(id: String, status: String, disableAfterOneShot: Boolean) {
        val current = _snapshot.value
        val now = System.currentTimeMillis()
        val updated = current.routines.map { r ->
            if (r.id == id) {
                r.copy(
                    enabled = if (disableAfterOneShot && r.daysOfWeek.isEmpty()) false else r.enabled,
                    lastRunAtMs = now,
                    lastRunStatus = status.take(64),
                )
            } else {
                r
            }
        }
        persist(current.copy(routines = updated))
    }

    suspend fun deleteRoutine(id: String) {
        val current = _snapshot.value
        persist(current.copy(routines = current.routines.filterNot { it.id == id }))
    }
}
