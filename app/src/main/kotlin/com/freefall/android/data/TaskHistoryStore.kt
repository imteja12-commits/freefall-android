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
)

@Serializable
data class LocalExtrasSnapshot(
    val history: List<TaskHistoryEntry> = emptyList(),
    val appNotes: Map<String, List<String>> = emptyMap(),
    val routines: List<SavedRoutine> = emptyList(),
)

/**
 * Stores short-text task history (no images), sanitized per-app notes, and saved routines.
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
        val cleanTitle = PromptBuilder.plainNote(title).take(48)
        val cleanCmd = commandText.trim().take(240)
        if (cleanTitle.isBlank() || cleanCmd.isBlank()) return
        val current = _snapshot.value
        val routine = SavedRoutine(
            id = "r_${System.currentTimeMillis()}",
            title = cleanTitle,
            commandText = cleanCmd,
        )
        val updated = (listOf(routine) + current.routines).take(MAX_ROUTINES)
        persist(current.copy(routines = updated))
    }

    suspend fun deleteRoutine(id: String) {
        val current = _snapshot.value
        persist(current.copy(routines = current.routines.filterNot { it.id == id }))
    }
}
