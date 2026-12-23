/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.agent

import com.freefall.android.device.Bounds
import com.freefall.android.device.ElementTable
import com.freefall.android.device.quoteCommandString

enum class ScrollDirection { UP, DOWN }

enum class VolumeAction { UP, DOWN, MUTE, UNMUTE }

sealed interface AgentCommand {
    val raw: String
    val isMutating: Boolean
    val isNonActing: Boolean get() = !isMutating

    data class PressElement(val id: Int, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class LongPressElement(val id: Int, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class TypeElement(val id: Int, val text: String, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class TypeFocused(val text: String, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class TapPoint(val x: Int, val y: Int, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class SwipePoints(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        override val raw: String,
    ) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Scroll(
        val direction: ScrollDirection,
        val targetId: Int? = null,
        val pages: Float = 0.75f,
        override val raw: String,
    ) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Back(override val raw: String = "back") : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Home(override val raw: String = "home") : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Recents(override val raw: String = "recents") : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Notifications(override val raw: String = "notifications") : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Open(val target: String, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Look(val zoom: Bounds? = null, override val raw: String = "look") : AgentCommand {
        override val isMutating: Boolean = false
    }

    data class WaitMs(val ms: Long, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = false
    }

    data class Say(val text: String, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = false
    }

    data class Done(val summary: String, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = false
    }

    data class Torch(val enabled: Boolean?, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }

    data class Volume(val action: VolumeAction, override val raw: String) : AgentCommand {
        override val isMutating: Boolean = true
    }
}

fun AgentCommand.targetElementId(): Int? = when (this) {
    is AgentCommand.PressElement -> id
    is AgentCommand.LongPressElement -> id
    is AgentCommand.TypeElement -> id
    is AgentCommand.Scroll -> targetId
    else -> null
}

fun AgentCommand.describeForDisplay(table: ElementTable?): String {
    val id = targetElementId()
    val node = if (id != null) table?.get(id) else null
    return when {
        this is AgentCommand.TypeElement -> {
            val what = node?.describeForSafety() ?: "element #$id"
            val preview = if (node?.isPassword == true) "***" else quoteCommandString(text.take(40))
            "type $preview into $what"
        }
        this is AgentCommand.TypeFocused -> "type ${quoteCommandString(text.take(40))} into focused field"
        node != null -> "$raw (${node.describeForSafety()})"
        else -> raw
    }
}

fun AgentCommand.canonicalKey(): String = when (this) {
    is AgentCommand.PressElement -> "press:#$id"
    is AgentCommand.LongPressElement -> "long:#$id"
    is AgentCommand.TypeElement -> "type:#$id:$text"
    is AgentCommand.TypeFocused -> "type:$text"
    is AgentCommand.TapPoint -> "tap:${x / 16},${y / 16}"
    is AgentCommand.SwipePoints -> "swipe:${x1 / 16},${y1 / 16}->${x2 / 16},${y2 / 16}"
    is AgentCommand.Scroll -> "scroll:$direction:${targetId ?: -1}"
    is AgentCommand.Back -> "back"
    is AgentCommand.Home -> "home"
    is AgentCommand.Recents -> "recents"
    is AgentCommand.Notifications -> "notifications"
    is AgentCommand.Open -> "open:${target.lowercase()}"
    is AgentCommand.Look -> "look"
    is AgentCommand.WaitMs -> "wait:$ms"
    is AgentCommand.Say -> "say:$text"
    is AgentCommand.Done -> "done:$summary"
    is AgentCommand.Torch -> "torch:$enabled"
    is AgentCommand.Volume -> "volume:$action"
}
