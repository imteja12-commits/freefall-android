/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.ElementTable
import com.freefall.android.device.quoteCommandString

private const val REPEAT_WINDOW_MS = 15_000L
private const val MAX_TYPE_CHARS = 2000
private const val MAX_OPEN_CHARS = 120

sealed interface InstantMatchResult {
    data class Matched(val command: AgentCommand) : InstantMatchResult
    data class Feedback(val message: String) : InstantMatchResult
    data object NotInstant : InstantMatchResult
}

data class LastScrollState(
    val timestampMs: Long,
    val direction: ScrollDirection,
    val pages: Float,
)

/**
 * Local instant command matcher (zero model or network calls).
 * Matches: open <app/url>, scroll up/down, back, home, recents, notifications,
 * tap <visible label>, type <text>, torch, volume, and repeat ("again", "a little more").
 */
object InstantCommands {

    private val POLITE_PREFIX = Regex("^(?:please\\s+|hey\\s+freefall[,\\s]+|freefall[,\\s]+|can\\s+you\\s+|could\\s+you\\s+)+", RegexOption.IGNORE_CASE)
    private val POLITE_SUFFIX = Regex("(?:\\s+please)?[.!?]*$", RegexOption.IGNORE_CASE)
    private val MULTI_TASK_WORDS = Regex("\\b(?:and|then|into|onto|with|after|before|until|so|that|which|if)\\b|[,;:!?]", RegexOption.IGNORE_CASE)
    private val ARTICLE_PREFIX = Regex("^(?:a|an|the|my|some|this|that|new)\\b", RegexOption.IGNORE_CASE)

    private val SCROLL_REGEX = Regex(
        "^(?:scroll|swipe|move)\\s+(up|down)(?:\\s+(?:by\\s+)?(?:(\\d{1,2})\\s*(?:times?|steps?|notches?|lines?)?|(half)\\s+(?:a\\s+|of\\s+a\\s+)?page|(a|one|two|three|four|five|\\d{1,2})\\s+(?:full\\s+|whole\\s+)?pages?|(a\\s+little|a\\s+bit|a\\s+lot|more)))?$",
        RegexOption.IGNORE_CASE,
    )
    private val PAGE_KEY_REGEX = Regex("^page\\s+(up|down)$", RegexOption.IGNORE_CASE)
    private val REPEAT_REGEX = Regex("^(?:(again|once\\s+more|one\\s+more\\s+time|keep\\s+going|keep\\s+scrolling|scroll\\s+more|more)|((?:a\\s+)?(?:little|tiny|bit|wee)(?:\\s+bit)?\\s+more))$", RegexOption.IGNORE_CASE)
    private val BACK_REGEX = Regex("^(?:go\\s+)?back$|^navigate\\s+back$", RegexOption.IGNORE_CASE)
    private val HOME_REGEX = Regex("^(?:go\\s+)?(?:home|to\\s+home\\s+screen)$", RegexOption.IGNORE_CASE)
    private val RECENTS_REGEX = Regex("^(?:open\\s+|show\\s+)?(?:recents|recent\\s+apps|app\\s+switcher|overview)$", RegexOption.IGNORE_CASE)
    private val NOTIF_REGEX = Regex("^(?:open\\s+|show\\s+|pull\\s+down\\s+)?notifications?(?:\\s+shade|\\s+panel)?$", RegexOption.IGNORE_CASE)
    private val TORCH_REGEX = Regex("^(?:turn\\s+)?(?:torch|flashlight)(?:\\s+(on|off|toggle))?$|^(turn\\s+(?:on|off)\\s+(?:the\\s+)?(?:torch|flashlight))$", RegexOption.IGNORE_CASE)
    private val VOLUME_REGEX = Regex("^(?:turn\\s+)?volume\\s+(up|down|mute|unmute)$|^(mute|unmute)(?:\\s+(?:the\\s+)?(?:volume|sound|audio))?$|^volume\\s+(?:louder|quieter)$", RegexOption.IGNORE_CASE)
    private val TAP_LABEL_REGEX = Regex("^(?:tap|press|click)\\s+(?:on\\s+)?(?:the\\s+)?(.+)$", RegexOption.IGNORE_CASE)
    private val OPEN_REGEX = Regex("^open\\s+(?:the\\s+)?(.+)$", RegexOption.IGNORE_CASE)
    private val TYPE_REGEX = Regex("^type\\s+(.+)$", RegexOption.IGNORE_CASE)

    private val WORD_NUMBERS = mapOf("a" to 1f, "one" to 1f, "two" to 2f, "three" to 3f, "four" to 4f, "five" to 5f)

    fun match(
        input: String,
        table: ElementTable? = null,
        lastScroll: LastScrollState? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): InstantMatchResult {
        if (input.isBlank() || '\n' in input.trim() || input.length > MAX_TYPE_CHARS + 32) {
            return InstantMatchResult.NotInstant
        }

        val stripped = POLITE_PREFIX.subSequence(input.trim())
            .let { POLITE_SUFFIX.replace(it, "").trim() }
        if (stripped.isBlank()) return InstantMatchResult.NotInstant

        // 1. Fixed navigation & system controls
        if (BACK_REGEX.matches(stripped)) return InstantMatchResult.Matched(AgentCommand.Back())
        if (HOME_REGEX.matches(stripped)) return InstantMatchResult.Matched(AgentCommand.Home())
        if (RECENTS_REGEX.matches(stripped)) return InstantMatchResult.Matched(AgentCommand.Recents())
        if (NOTIF_REGEX.matches(stripped)) return InstantMatchResult.Matched(AgentCommand.Notifications())

        // 2. Torch / Flashlight
        TORCH_REGEX.matchEntire(stripped)?.let { m ->
            val arg = (m.groupValues.getOrNull(1).orEmpty().ifBlank { m.groupValues.getOrNull(2).orEmpty() }).lowercase()
            val desired = when {
                "on" in arg -> true
                "off" in arg -> false
                else -> null
            }
            val raw = "torch ${desired?.let { if (it) "on" else "off" } ?: "toggle"}"
            return InstantMatchResult.Matched(AgentCommand.Torch(desired, raw))
        }

        // 3. Volume
        VOLUME_REGEX.matchEntire(stripped)?.let { m ->
            val token = (m.groupValues.getOrNull(1).orEmpty().ifBlank { m.groupValues.getOrNull(2).orEmpty() }).lowercase()
            val action = when {
                token == "up" || "louder" in stripped.lowercase() -> VolumeAction.UP
                token == "down" || "quieter" in stripped.lowercase() -> VolumeAction.DOWN
                token == "mute" -> VolumeAction.MUTE
                token == "unmute" -> VolumeAction.UNMUTE
                else -> null
            }
            if (action != null) {
                return InstantMatchResult.Matched(AgentCommand.Volume(action, "volume ${action.name.lowercase()}"))
            }
        }

        // 4. Scroll
        SCROLL_REGEX.matchEntire(stripped)?.let { m ->
            val dir = if (m.groupValues[1].equals("up", ignoreCase = true)) ScrollDirection.UP else ScrollDirection.DOWN
            val countStr = m.groupValues[2]
            val halfStr = m.groupValues[3]
            val pagesWord = m.groupValues[4].lowercase()
            val qual = m.groupValues[5].lowercase()
            val pages = when {
                halfStr.isNotBlank() -> 0.5f
                pagesWord.isNotBlank() -> (WORD_NUMBERS[pagesWord] ?: pagesWord.toFloatOrNull() ?: 1f).coerceIn(0.5f, 3f)
                countStr.isNotBlank() -> (countStr.toFloatOrNull() ?: 1f).coerceIn(0.25f, 3f)
                "lot" in qual -> 1.3f
                "little" in qual || "bit" in qual -> 0.4f
                else -> 0.75f
            }
            return InstantMatchResult.Matched(AgentCommand.Scroll(dir, null, pages, "scroll ${dir.name.lowercase()}"))
        }

        PAGE_KEY_REGEX.matchEntire(stripped)?.let { m ->
            val dir = if (m.groupValues[1].equals("up", ignoreCase = true)) ScrollDirection.UP else ScrollDirection.DOWN
            return InstantMatchResult.Matched(AgentCommand.Scroll(dir, null, 0.9f, "scroll ${dir.name.lowercase()}"))
        }

        // 5. Repeat ("again", "a little more")
        REPEAT_REGEX.matchEntire(stripped)?.let { m ->
            if (lastScroll != null && nowMs - lastScroll.timestampMs in 0..REPEAT_WINDOW_MS) {
                val scale = if (m.groupValues[2].isNotBlank()) 0.5f else 1f
                val pages = (lastScroll.pages * scale).coerceAtLeast(0.3f)
                return InstantMatchResult.Matched(
                    AgentCommand.Scroll(lastScroll.direction, null, pages, "scroll ${lastScroll.direction.name.lowercase()}"),
                )
            }
            return InstantMatchResult.NotInstant
        }

        // 6. Type <text>
        TYPE_REGEX.matchEntire(stripped)?.let { m ->
            val rest = m.groupValues[1].trim()
            val quoted = unquoteExact(rest)
            val body = if (quoted != null) {
                quoted
            } else {
                if (ARTICLE_PREFIX.containsMatchIn(rest) || MULTI_TASK_WORDS.containsMatchIn(rest)) {
                    return InstantMatchResult.NotInstant
                }
                rest
            }
            if (body.isBlank() || body.length > MAX_TYPE_CHARS || body.any { Character.isISOControl(it) }) {
                return InstantMatchResult.NotInstant
            }
            return InstantMatchResult.Matched(AgentCommand.TypeFocused(body, "type ${quoteCommandString(body)}"))
        }

        // 7. Open <app or url>
        OPEN_REGEX.matchEntire(stripped)?.let { m ->
            val rest = m.groupValues[1].trim()
            val target = (unquoteExact(rest) ?: rest)
                .replace(Regex("\\s+(?:app|application)$", RegexOption.IGNORE_CASE), "")
                .trim()
            if (target.isBlank() || target.length > MAX_OPEN_CHARS) return InstantMatchResult.NotInstant
            if (unquoteExact(rest) == null && (ARTICLE_PREFIX.containsMatchIn(target) || MULTI_TASK_WORDS.containsMatchIn(target) || target.split(Regex("\\s+")).size > 4)) {
                return InstantMatchResult.NotInstant
            }
            if (target.lowercase() in setOf("it", "this", "that", "up", "notifications")) {
                return InstantMatchResult.NotInstant
            }
            return InstantMatchResult.Matched(AgentCommand.Open(target, "open ${quoteCommandString(target)}"))
        }

        // 8. Tap <visible label>
        TAP_LABEL_REGEX.matchEntire(stripped)?.let { m ->
            val rawLabel = m.groupValues[1].trim()
            val label = unquoteExact(rawLabel) ?: rawLabel
            if (label.isBlank() || label.lowercase() in setOf("here", "there", "it", "this", "that")) {
                return InstantMatchResult.NotInstant
            }
            if (unquoteExact(rawLabel) == null && MULTI_TASK_WORDS.containsMatchIn(label)) {
                return InstantMatchResult.NotInstant
            }
            val match = table?.findByVisibleLabel(label)
            return if (match != null) {
                InstantMatchResult.Matched(AgentCommand.PressElement(match.id, "press #${match.id}"))
            } else {
                // Only fall back to model if not found in current element table
                InstantMatchResult.NotInstant
            }
        }

        return InstantMatchResult.NotInstant
    }

    private fun Regex.subSequence(input: String): String = replace(input, "")

    private fun unquoteExact(raw: String): String? {
        val s = raw.trim()
        if (s.length < 2) return null
        val first = s.first()
        val last = s.last()
        val matched = (first == '"' && last == '"') ||
            (first == '\'' && last == '\'') ||
            (first == '“' && last == '”')
        if (!matched) return null
        return s.substring(1, s.length - 1)
    }
}
