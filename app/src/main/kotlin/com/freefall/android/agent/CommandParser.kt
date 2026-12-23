/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementTable
import com.freefall.android.device.OpenLinkValidator
import com.freefall.android.device.LinkCheckResult
import com.freefall.android.device.quoteCommandString
import com.freefall.android.model.CoordinateSpace
import kotlin.math.roundToInt

private const val GRID_MAX = 1000
private const val MAX_TYPE_CHARS = 2000
private const val MAX_OPEN_CHARS = 200
private const val MAX_WAIT_MS = 10_000L

sealed interface ParsedLine {
    data class Command(val command: AgentCommand, val index: Int) : ParsedLine
    data class Rejected(val raw: String, val reason: String, val index: Int) : ParsedLine
}

/**
 * Incremental line-by-line parser for Freefall Android command grammar:
 * press #N | long #N | type #N "text" | tap X Y | swipe X1 Y1 X2 Y2 |
 * scroll up|down [#N] | back | home | recents | open "App or URL" |
 * look | wait MS | say "text" | done "summary"
 */
class LineParser(
    private val width: Int,
    private val height: Int,
    private val space: CoordinateSpace = CoordinateSpace.PIXELS,
    private val table: ElementTable? = null,
) {
    private val buffer = StringBuilder()
    var count: Int = 0
        private set
    val prose = mutableListOf<String>()

    fun feed(chunk: String): List<ParsedLine> {
        buffer.append(chunk)
        val out = mutableListOf<ParsedLine>()
        while (true) {
            val nl = buffer.indexOf('\n')
            if (nl < 0) break
            val line = buffer.substring(0, nl)
            buffer.delete(0, nl + 1)
            parseSingle(line)?.let { out += it }
        }
        return out
    }

    fun flush(): List<ParsedLine> {
        val line = buffer.toString()
        buffer.setLength(0)
        if (line.isBlank()) return emptyList()
        return listOfNotNull(parseSingle(line))
    }

    private fun parseSingle(rawLine: String): ParsedLine? {
        val stripped = rawLine.trim()
        if (stripped.startsWith("```")) {
            val rest = stripped.trimStart('`').trim()
            if (rest.isEmpty() || (Regex("[A-Za-z0-9_-]+").matches(rest) && rest.lowercase() !in KNOWN_VERBS)) {
                return null
            }
            return parseSingle(rest)
        }

        val cleaned = cleanLine(rawLine)
        if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//")) return null

        val match = VERB_LINE.matchEntire(cleaned) ?: run {
            if (stripped.isNotEmpty()) prose += stripped
            return null
        }

        val verbWord = match.groupValues[1]
        val rest = match.groupValues[2].trim()
        val verbRaw = verbWord.lowercase()
        val verb = VERB_ALIASES[verbRaw] ?: verbRaw
        if (verb !in KNOWN_VERBS) {
            if (stripped.isNotEmpty()) prose += stripped
            return null
        }

        val idx = count
        val result = parseVerb(verb, verbWord, rest, cleaned, idx)
        if (result == null) {
            if (stripped.isNotEmpty()) prose += stripped
            return null
        }
        count++
        return result
    }

    private fun parseVerb(
        verb: String,
        verbWord: String,
        rest: String,
        raw: String,
        index: Int,
    ): ParsedLine? {
        fun reject(reason: String) = ParsedLine.Rejected(raw = raw, reason = reason, index = index)

        val boundW = if (space == CoordinateSpace.NORM_1000) GRID_MAX + 1 else width
        val boundH = if (space == CoordinateSpace.NORM_1000) GRID_MAX + 1 else height
        fun inBounds(x: Int, y: Int): Boolean = x in 0 until boundW && y in 0 until boundH

        fun toPixelX(v: Int): Int = if (space == CoordinateSpace.NORM_1000) {
            ((v.coerceIn(0, GRID_MAX - 1) / GRID_MAX.toDouble()) * width).toInt().coerceIn(0, (width - 1).coerceAtLeast(0))
        } else {
            v
        }

        fun toPixelY(v: Int): Int = if (space == CoordinateSpace.NORM_1000) {
            ((v.coerceIn(0, GRID_MAX - 1) / GRID_MAX.toDouble()) * height).toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
        } else {
            v
        }

        when (verb) {
            "back" -> {
                if (rest.isNotEmpty()) return if (verbWord[0].isUpperCase()) null else reject("back takes no arguments")
                return ParsedLine.Command(AgentCommand.Back(raw), index)
            }
            "home" -> {
                if (rest.isNotEmpty()) return if (verbWord[0].isUpperCase()) null else reject("home takes no arguments")
                return ParsedLine.Command(AgentCommand.Home(raw), index)
            }
            "recents" -> {
                if (rest.isNotEmpty()) return if (verbWord[0].isUpperCase()) null else reject("recents takes no arguments")
                return ParsedLine.Command(AgentCommand.Recents(raw), index)
            }
            "notifications" -> {
                if (rest.isNotEmpty()) return if (verbWord[0].isUpperCase()) null else reject("notifications takes no arguments")
                return ParsedLine.Command(AgentCommand.Notifications(raw), index)
            }
            "look" -> {
                if (rest.isEmpty()) return ParsedLine.Command(AgentCommand.Look(null, "look"), index)
                val nums = parseInts(rest, 4) ?: return reject("look takes no arguments or X Y W H")
                if (nums[2] <= 0 || nums[3] <= 0) return reject("look W and H must be positive")
                val x = toPixelX(nums[0])
                val y = toPixelY(nums[1])
                val w = if (space == CoordinateSpace.NORM_1000) ((nums[2] / GRID_MAX.toDouble()) * width).roundToInt().coerceAtLeast(1) else nums[2]
                val h = if (space == CoordinateSpace.NORM_1000) ((nums[3] / GRID_MAX.toDouble()) * height).roundToInt().coerceAtLeast(1) else nums[3]
                return ParsedLine.Command(AgentCommand.Look(Bounds(x, y, x + w, y + h), "look $x $y $w $h"), index)
            }
            "wait" -> {
                val nums = parseInts(rest, 1) ?: return if (verbWord[0].isUpperCase()) null else reject("wait needs MS")
                val ms = nums[0].toLong()
                if (ms !in 0L..MAX_WAIT_MS) return reject("wait must be 0-$MAX_WAIT_MS ms")
                return ParsedLine.Command(AgentCommand.WaitMs(ms, "wait $ms"), index)
            }
            "press", "long" -> {
                val elemMatch = ELEMENT_ID_REGEX.matchEntire(rest)
                if (elemMatch == null) {
                    return if (verbWord[0].isUpperCase()) null else reject("$verb needs #N from the element table")
                }
                if (elemMatch.groupValues[2].isNotBlank()) {
                    return reject("$verb #N takes no extra options")
                }
                val id = elemMatch.groupValues[1].toIntOrNull() ?: return reject("invalid element id")
                val node = table?.get(id) ?: return reject("no element #$id in table")
                if (!node.enabled) return reject("element #$id is disabled")
                return if (verb == "long") {
                    ParsedLine.Command(AgentCommand.LongPressElement(id, "long #$id"), index)
                } else {
                    ParsedLine.Command(AgentCommand.PressElement(id, "press #$id"), index)
                }
            }
            "type" -> {
                if (rest.startsWith("#")) {
                    val elemMatch = ELEMENT_ID_REGEX.matchEntire(rest)
                        ?: return reject("type #N needs quoted text: type #N \"text\"")
                    val id = elemMatch.groupValues[1].toIntOrNull() ?: return reject("invalid element id")
                    val tail = elemMatch.groupValues[2].trim().removePrefix(":").trim()
                    if (unterminatedQuote(tail)) return reject("unterminated quoted string")
                    val text = extractExactQuoted(tail) ?: return reject("type #N needs quoted text: type #N \"text\"")
                    if (text.isEmpty()) return reject("type needs text")
                    if (text.length > MAX_TYPE_CHARS) return reject("type text longer than $MAX_TYPE_CHARS chars")
                    val node = table?.get(id) ?: return reject("no element #$id in table")
                    if (!node.enabled) return reject("element #$id is disabled")
                    return ParsedLine.Command(AgentCommand.TypeElement(id, text, "type #$id ${quoteCommandString(text)}"), index)
                } else {
                    val tail = rest.removePrefix(":").trim()
                    val quoted = extractExactQuoted(tail)
                    if (quoted == null) {
                        if (verbWord[0].isUpperCase()) return null
                        if (unterminatedQuote(tail)) return reject("unterminated quoted string")
                        return reject("type needs quoted text: type #N \"text\"")
                    }
                    if (quoted.isEmpty()) return reject("type needs text")
                    if (quoted.length > MAX_TYPE_CHARS) return reject("type text longer than $MAX_TYPE_CHARS chars")
                    return ParsedLine.Command(AgentCommand.TypeFocused(quoted, "type ${quoteCommandString(quoted)}"), index)
                }
            }
            "tap" -> {
                if (rest.startsWith("#")) {
                    val elemMatch = ELEMENT_ID_REGEX.matchEntire(rest)
                    if (elemMatch != null && elemMatch.groupValues[2].isBlank()) {
                        val id = elemMatch.groupValues[1].toIntOrNull() ?: return reject("invalid element id")
                        val node = table?.get(id) ?: return reject("no element #$id in table")
                        if (!node.enabled) return reject("element #$id is disabled")
                        return ParsedLine.Command(AgentCommand.PressElement(id, "press #$id"), index)
                    }
                }
                val nums = parseInts(rest, 2) ?: return if (verbWord[0].isUpperCase()) null else reject("tap needs X Y")
                if (!inBounds(nums[0], nums[1])) return reject("tap ${nums[0]},${nums[1]} outside screen")
                val px = toPixelX(nums[0])
                val py = toPixelY(nums[1])
                return ParsedLine.Command(AgentCommand.TapPoint(px, py, "tap $px $py"), index)
            }
            "swipe" -> {
                val nums = parseInts(rest, 4) ?: return if (verbWord[0].isUpperCase()) null else reject("swipe needs X1 Y1 X2 Y2")
                if (!inBounds(nums[0], nums[1]) || !inBounds(nums[2], nums[3])) {
                    return reject("swipe coordinates outside screen")
                }
                val x1 = toPixelX(nums[0])
                val y1 = toPixelY(nums[1])
                val x2 = toPixelX(nums[2])
                val y2 = toPixelY(nums[3])
                return ParsedLine.Command(AgentCommand.SwipePoints(x1, y1, x2, y2, "swipe $x1 $y1 $x2 $y2"), index)
            }
            "scroll" -> {
                val tokens = rest.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
                if (tokens.isEmpty()) return if (verbWord[0].isUpperCase()) null else reject("scroll needs up|down [#N]")
                val dirToken = tokens[0].lowercase()
                val dir = when (dirToken) {
                    "up" -> ScrollDirection.UP
                    "down" -> ScrollDirection.DOWN
                    else -> return reject("scroll direction must be up or down")
                }
                val targetId = if (tokens.size >= 2 && tokens[1].startsWith("#")) {
                    val id = tokens[1].removePrefix("#").toIntOrNull()
                        ?: return reject("invalid element id in scroll")
                    if (table?.get(id) == null) return reject("no element #$id in table")
                    id
                } else {
                    null
                }
                val canonical = if (targetId != null) "scroll ${dir.name.lowercase()} #$targetId" else "scroll ${dir.name.lowercase()}"
                return ParsedLine.Command(AgentCommand.Scroll(dir, targetId, 0.75f, canonical), index)
            }
            "open" -> {
                val tail = rest.removePrefix(":").trim()
                if (unterminatedQuote(tail)) return reject("unterminated quoted string")
                val target = extractExactQuoted(tail) ?: tail
                if (target.isBlank() && verbWord[0].isUpperCase()) return null
                if (target.isBlank() || target.length > MAX_OPEN_CHARS) {
                    return reject("open needs an app name or URL (1-$MAX_OPEN_CHARS chars)")
                }
                val inferred = OpenLinkValidator.inferUrlIfDomain(target) ?: target
                val check = OpenLinkValidator.validate(inferred)
                if (check is LinkCheckResult.Rejected) return reject(check.reason)
                return ParsedLine.Command(AgentCommand.Open(target, "open ${quoteCommandString(target)}"), index)
            }
            "say" -> {
                val tail = rest.removePrefix(":").trim()
                if (unterminatedQuote(tail)) return reject("unterminated quoted string")
                val text = extractExactQuoted(tail) ?: tail
                if (text.isBlank()) return if (verbWord[0].isUpperCase()) null else reject("say needs text")
                return ParsedLine.Command(AgentCommand.Say(text, "say ${quoteCommandString(text)}"), index)
            }
            "done" -> {
                val tail = rest.removePrefix(":").trim()
                if (unterminatedQuote(tail)) return reject("unterminated quoted string")
                val summary = extractExactQuoted(tail) ?: tail
                val finalSummary = summary.ifBlank { "Task completed." }
                return ParsedLine.Command(AgentCommand.Done(finalSummary, "done ${quoteCommandString(finalSummary)}"), index)
            }
            else -> return null
        }
    }

    companion object {
        private val KNOWN_VERBS = setOf(
            "press", "long", "type", "tap", "swipe", "scroll",
            "back", "home", "recents", "notifications", "open", "look", "wait", "say", "done",
        )
        private val VERB_ALIASES = mapOf(
            "click" to "tap",
            "longpress" to "long",
            "long_press" to "long",
            "drag" to "swipe",
            "sleep" to "wait",
            "finish" to "done",
            "write" to "type",
        )
        private val PREFIX_REGEX = Regex("^\\s*(?:[-*•>]+\\s*|\\d+[.)]\\s+|`+)?")
        private val CALL_SYNTAX = Regex("^([A-Za-z_]+)\\((.*)\\)\\s*;?$")
        private val VERB_LINE = Regex("^([A-Za-z_]+)\\b(.*)$")
        private val ELEMENT_ID_REGEX = Regex("^#(\\d{1,6})\\b(.*)$")
        private val INT_OR_FLOAT = Regex("-?\\d+(?:\\.\\d+)?")

        fun parseAll(
            text: String,
            width: Int,
            height: Int,
            space: CoordinateSpace = CoordinateSpace.PIXELS,
            table: ElementTable? = null,
        ): List<ParsedLine> {
            val parser = LineParser(width, height, space, table)
            return parser.feed(text) + parser.flush()
        }

        private fun cleanLine(line: String): String {
            val normalizedQuotes = line
                .replace('“', '"')
                .replace('”', '"')
                .replace('„', '"')
                .replace('‘', '\'')
                .replace('’', '\'')
                .trim()
            val noBullet = PREFIX_REGEX.replaceFirst(normalizedQuotes, "").trimEnd('`').trim()
            return CALL_SYNTAX.replace(noBullet, "$1 $2").trim()
        }

        private fun parseInts(rest: String, countNeeded: Int): List<Int>? {
            val tokens = rest.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            if (tokens.size < countNeeded) return null
            val out = ArrayList<Int>(countNeeded)
            for (i in 0 until countNeeded) {
                val tok = tokens[i]
                if (!INT_OR_FLOAT.matches(tok)) return null
                val d = tok.toDoubleOrNull() ?: return null
                if (!d.isFinite() || d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
                out += d.roundToInt()
            }
            return out
        }

        private fun extractExactQuoted(s: String): String? {
            if (s.length < 2) return null
            val quote = s.first()
            if ((quote != '"' && quote != '\'') || s.last() != quote) return null
            val inner = s.substring(1, s.length - 1)
            val sb = StringBuilder(inner.length)
            var i = 0
            while (i < inner.length) {
                val ch = inner[i]
                if (ch == '\\' && i + 1 < inner.length) {
                    val nxt = inner[i + 1]
                    when (nxt) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        '"' -> sb.append('"')
                        '\'' -> sb.append('\'')
                        '\\' -> sb.append('\\')
                        else -> sb.append('\\').append(nxt)
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        private fun unterminatedQuote(s: String): Boolean {
            if (s.isEmpty() || (s[0] != '"' && s[0] != '\'')) return false
            val quote = s[0]
            var i = 1
            while (i < s.length) {
                if (s[i] == '\\') {
                    i += 2
                } else if (s[i] == quote) {
                    return false
                } else {
                    i++
                }
            }
            return true
        }
    }
}
