/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.freefall.android.agent.AgentStatus
import com.freefall.android.device.Bounds
import kotlin.math.abs

/**
 * 56 dp plain-View floating Freefall bubble supporting tap-to-type, hold-to-talk, and drag.
 */
@SuppressLint("ViewConstructor")
class FloatingBubbleView(
    context: Context,
    private val onHoldTalkStart: () -> Unit,
    private val onHoldTalkEnd: () -> Unit,
    private val onTapIdle: () -> Unit = {},
    private val onTapWhileActive: () -> Unit,
    private val onDragDelta: (dx: Int, dy: Int) -> Unit,
    private val onDragEnd: () -> Unit,
) : TextView(context) {

    private var currentStatus: AgentStatus = AgentStatus.IDLE
    private var liveVoiceActive: Boolean = false
    private val bgDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false
    private var holdingTalk = false
    private var holdRunnable: Runnable? = null

    init {
        val sizePx = OverlayPalette.dp(context, 56)
        width = sizePx
        height = sizePx
        gravity = Gravity.CENTER
        textSize = 12f
        typeface = Typeface.DEFAULT_BOLD
        background = bgDrawable
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        applyStatus(AgentStatus.IDLE, isLive = false)
    }

    fun applyStatus(status: AgentStatus, isLive: Boolean = false) {
        currentStatus = status
        liveVoiceActive = isLive
        val strokePx = OverlayPalette.dp(context, 2)
        when (status) {
            AgentStatus.IDLE -> {
                if (isLive) {
                    bgDrawable.setColor(OverlayPalette.ACCENT)
                    bgDrawable.setStroke(strokePx, Color.WHITE)
                    setTextColor(Color.WHITE)
                    text = "LIVE"
                    contentDescription = "Freefall Live active. Tap to type or stop."
                } else {
                    bgDrawable.setColor(OverlayPalette.bubbleIdleFill(context))
                    bgDrawable.setStroke(strokePx, OverlayPalette.ACCENT)
                    setTextColor(OverlayPalette.ACCENT)
                    text = "FF"
                    contentDescription = "Freefall bubble idle. Tap to type or hold to speak."
                }
            }
            AgentStatus.LISTENING -> {
                bgDrawable.setColor(OverlayPalette.ACCENT)
                bgDrawable.setStroke(strokePx, Color.WHITE)
                setTextColor(Color.WHITE)
                text = "MIC"
                contentDescription = "Freefall listening. Release or speak command."
            }
            AgentStatus.THINKING -> {
                bgDrawable.setColor(OverlayPalette.cardBackground(context))
                bgDrawable.setStroke(strokePx, OverlayPalette.ACCENT)
                setTextColor(OverlayPalette.ACCENT)
                text = "..."
                contentDescription = "Freefall thinking. Tap to stop."
            }
            AgentStatus.ACTING, AgentStatus.WAITING_CONFIRMATION -> {
                bgDrawable.setColor(OverlayPalette.ACCENT)
                bgDrawable.setStroke(strokePx, OverlayPalette.cardStroke(context))
                setTextColor(Color.WHITE)
                text = "ACT"
                contentDescription = "Freefall acting. Tap to stop."
            }
            AgentStatus.PAUSED -> {
                bgDrawable.setColor(OverlayPalette.cardBackground(context))
                bgDrawable.setStroke(strokePx, OverlayPalette.PAUSED_AMBER)
                setTextColor(OverlayPalette.PAUSED_AMBER)
                text = "II"
                contentDescription = "Freefall paused. Tap to type or hold to speak."
            }
            AgentStatus.ERROR -> {
                bgDrawable.setColor(OverlayPalette.cardBackground(context))
                bgDrawable.setStroke(strokePx, OverlayPalette.ERROR_RED)
                setTextColor(OverlayPalette.ERROR_RED)
                text = "!"
                contentDescription = "Freefall error. Tap to open command bar."
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                dragging = false
                holdingTalk = false

                if (!liveVoiceActive && (currentStatus == AgentStatus.IDLE || currentStatus == AgentStatus.PAUSED || currentStatus == AgentStatus.ERROR)) {
                    val runnable = Runnable {
                        if (!dragging) {
                            holdingTalk = true
                            onHoldTalkStart()
                        }
                    }
                    holdRunnable = runnable
                    postDelayed(runnable, 220L)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dxTotal = event.rawX - downRawX
                val dyTotal = event.rawY - downRawY
                if (!dragging && !holdingTalk && (abs(dxTotal) > touchSlop || abs(dyTotal) > touchSlop)) {
                    dragging = true
                    holdRunnable?.let(::removeCallbacks)
                    holdRunnable = null
                }
                if (dragging) {
                    val dx = (event.rawX - lastRawX).toInt()
                    val dy = (event.rawY - lastRawY).toInt()
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    if (dx != 0 || dy != 0) onDragDelta(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                holdRunnable?.let(::removeCallbacks)
                holdRunnable = null
                if (holdingTalk) {
                    holdingTalk = false
                    onHoldTalkEnd()
                } else if (dragging) {
                    dragging = false
                    onDragEnd()
                } else if (currentStatus == AgentStatus.THINKING || currentStatus == AgentStatus.ACTING || currentStatus == AgentStatus.LISTENING) {
                    onTapWhileActive()
                } else {
                    onTapIdle()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Floating "Type & Go Live" quick command bar shown over any app when tapping the Freefall bubble.
 */
@SuppressLint("ViewConstructor")
class QuickCommandOverlayView(
    context: Context,
    private val onSubmitText: (String) -> Unit,
    private val onToggleLive: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onClose: () -> Unit,
) : LinearLayout(context) {

    private val inputField: EditText
    private val liveButton: Button
    private val cardBg = GradientDrawable()

    init {
        orientation = VERTICAL
        val pad = OverlayPalette.dp(context, 16)
        setPadding(pad, pad, pad, pad)
        cardBg.cornerRadius = OverlayPalette.dpF(context, 20f)
        cardBg.setColor(OverlayPalette.cardBackground(context))
        cardBg.setStroke(OverlayPalette.dp(context, 1), OverlayPalette.cardStroke(context))
        background = cardBg

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "Freefall Live Command"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(OverlayPalette.ACCENT)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val openAppBtn = Button(context).apply {
            text = "App"
            isAllCaps = false
            textSize = 13f
            setTextColor(OverlayPalette.textPrimary(context))
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 10f)
                setColor(OverlayPalette.cancelButtonBg(context))
            }
            minHeight = OverlayPalette.dp(context, 48)
            setPadding(OverlayPalette.dp(context, 12), 0, OverlayPalette.dp(context, 12), 0)
            contentDescription = "Open Freefall app"
            setOnClickListener { onOpenApp() }
        }
        val closeBtn = Button(context).apply {
            text = "Close"
            isAllCaps = false
            textSize = 13f
            setTextColor(OverlayPalette.textPrimary(context))
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 10f)
                setColor(OverlayPalette.cancelButtonBg(context))
            }
            minHeight = OverlayPalette.dp(context, 48)
            setPadding(OverlayPalette.dp(context, 12), 0, OverlayPalette.dp(context, 12), 0)
            contentDescription = "Close command bar"
            setOnClickListener { onClose() }
        }
        headerRow.addView(title)
        headerRow.addView(openAppBtn, LayoutParams(LayoutParams.WRAP_CONTENT, OverlayPalette.dp(context, 48)).apply {
            marginEnd = OverlayPalette.dp(context, 8)
        })
        headerRow.addView(closeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, OverlayPalette.dp(context, 48)))

        inputField = EditText(context).apply {
            hint = "Type a command for this screen…"
            textSize = 15f
            setTextColor(OverlayPalette.textPrimary(context))
            setHintTextColor(OverlayPalette.textSecondary(context))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            minHeight = OverlayPalette.dp(context, 48)
            setPadding(
                OverlayPalette.dp(context, 14),
                OverlayPalette.dp(context, 10),
                OverlayPalette.dp(context, 14),
                OverlayPalette.dp(context, 10),
            )
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 12f)
                setColor(OverlayPalette.cancelButtonBg(context))
                setStroke(OverlayPalette.dp(context, 1), OverlayPalette.cardStroke(context))
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitCurrent()
                    true
                } else {
                    false
                }
            }
        }

        val actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        liveButton = Button(context).apply {
            text = "Go Live"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(OverlayPalette.dp(context, 12), 0, OverlayPalette.dp(context, 12), 0)
            setTextColor(OverlayPalette.textPrimary(context))
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 12f)
                setColor(OverlayPalette.cancelButtonBg(context))
            }
            minHeight = OverlayPalette.dp(context, 48)
            contentDescription = "Toggle Live Voice Mode"
            setOnClickListener { onToggleLive() }
        }
        val runButton = Button(context).apply {
            text = "Run"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(OverlayPalette.dp(context, 12), 0, OverlayPalette.dp(context, 12), 0)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 12f)
                setColor(OverlayPalette.ACCENT)
            }
            minHeight = OverlayPalette.dp(context, 48)
            contentDescription = "Run typed command"
            setOnClickListener { submitCurrent() }
        }
        actionsRow.addView(liveButton, LayoutParams(0, OverlayPalette.dp(context, 48), 1.1f).apply {
            marginEnd = OverlayPalette.dp(context, 10)
        })
        actionsRow.addView(runButton, LayoutParams(0, OverlayPalette.dp(context, 48), 0.9f))

        addView(headerRow)
        addView(inputField, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 12)
        })
        addView(actionsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 12)
        })
    }

    private fun submitCurrent() {
        val text = inputField.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) {
            inputField.setText("")
            onSubmitText(text)
        }
    }

    fun updateLiveState(isLive: Boolean) {
        liveButton.text = if (isLive) "End Live" else "Go Live"
        val bg = liveButton.background as? GradientDrawable
        bg?.setColor(if (isLive) OverlayPalette.ACCENT else OverlayPalette.cancelButtonBg(context))
        liveButton.setTextColor(if (isLive) Color.WHITE else OverlayPalette.textPrimary(context))
    }
}

/**
 * Compact plain-View step card with breathable spacing and a 48 dp Stop button.
 */
@SuppressLint("ViewConstructor")
class StepCardView(
    context: Context,
    onStopClicked: () -> Unit,
) : LinearLayout(context) {

    private val titleView: TextView
    private val detailView: TextView
    private val stopButton: Button
    private val cardBg = GradientDrawable()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val padH = OverlayPalette.dp(context, 16)
        val padV = OverlayPalette.dp(context, 14)
        setPadding(padH, padV, padH, padV)

        cardBg.cornerRadius = OverlayPalette.dpF(context, 18f)
        cardBg.setColor(OverlayPalette.cardBackground(context))
        cardBg.setStroke(OverlayPalette.dp(context, 1), OverlayPalette.cardStroke(context))
        background = cardBg

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(OverlayPalette.ACCENT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        detailView = TextView(context).apply {
            textSize = 14f
            setLineSpacing(OverlayPalette.dpF(context, 2f), 1.15f)
            setTextColor(OverlayPalette.textPrimary(context))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        textColumn.addView(titleView)
        textColumn.addView(detailView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 4)
        })

        val stopBg = GradientDrawable().apply {
            cornerRadius = OverlayPalette.dpF(context, 12f)
            setColor(OverlayPalette.ACCENT)
        }
        stopButton = Button(context).apply {
            text = "Stop"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = stopBg
            minHeight = OverlayPalette.dp(context, 48)
            minWidth = OverlayPalette.dp(context, 80)
            setPadding(OverlayPalette.dp(context, 16), 0, OverlayPalette.dp(context, 16), 0)
            contentDescription = "Stop Freefall agent"
            setOnClickListener { onStopClicked() }
        }

        addView(textColumn)
        addView(
            stopButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, OverlayPalette.dp(context, 48)).apply {
                marginStart = OverlayPalette.dp(context, 14)
            },
        )
    }

    fun update(statusLabel: String, stepText: String, showStop: Boolean) {
        cardBg.setColor(OverlayPalette.cardBackground(context))
        cardBg.setStroke(OverlayPalette.dp(context, 1), OverlayPalette.cardStroke(context))
        titleView.text = statusLabel
        detailView.setTextColor(OverlayPalette.textPrimary(context))
        detailView.text = stepText
        stopButton.visibility = if (showStop) VISIBLE else GONE
    }
}

/**
 * Plain-View confirmation card with breathable spacing and 48 dp Cancel and Allow touch targets.
 */
@SuppressLint("ViewConstructor")
class ConfirmCardView(
    context: Context,
    private val onDecision: (Boolean) -> Unit,
) : LinearLayout(context) {

    private val headerView: TextView
    private val actionView: TextView
    private val reasonView: TextView
    private val cardBg = GradientDrawable()

    init {
        orientation = VERTICAL
        val pad = OverlayPalette.dp(context, 18)
        setPadding(pad, pad, pad, pad)
        cardBg.cornerRadius = OverlayPalette.dpF(context, 18f)
        cardBg.setColor(OverlayPalette.cardBackground(context))
        cardBg.setStroke(OverlayPalette.dp(context, 2), OverlayPalette.ACCENT)
        background = cardBg

        headerView = TextView(context).apply {
            text = "Confirm action"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(OverlayPalette.ACCENT)
        }
        actionView = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setLineSpacing(OverlayPalette.dpF(context, 2f), 1.15f)
            setTextColor(OverlayPalette.textPrimary(context))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        reasonView = TextView(context).apply {
            textSize = 13f
            setLineSpacing(OverlayPalette.dpF(context, 2f), 1.15f)
            setTextColor(OverlayPalette.textSecondary(context))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }

        val buttonRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.END
        }
        val cancelBtn = Button(context).apply {
            text = "Cancel"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(OverlayPalette.textPrimary(context))
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 12f)
                setColor(OverlayPalette.cancelButtonBg(context))
            }
            minHeight = OverlayPalette.dp(context, 48)
            contentDescription = "Cancel action"
            setOnClickListener { onDecision(false) }
        }
        val allowBtn = Button(context).apply {
            text = "Allow"
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = OverlayPalette.dpF(context, 12f)
                setColor(OverlayPalette.ACCENT)
            }
            minHeight = OverlayPalette.dp(context, 48)
            contentDescription = "Allow action"
            setOnClickListener { onDecision(true) }
        }

        buttonRow.addView(
            cancelBtn,
            LayoutParams(0, OverlayPalette.dp(context, 48), 1f).apply {
                marginEnd = OverlayPalette.dp(context, 12)
            },
        )
        buttonRow.addView(
            allowBtn,
            LayoutParams(0, OverlayPalette.dp(context, 48), 1f),
        )

        addView(headerView)
        addView(actionView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 8)
        })
        addView(reasonView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 6)
        })
        addView(buttonRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = OverlayPalette.dp(context, 16)
        })
    }

    fun bind(actionDescription: String, reason: String) {
        actionView.text = actionDescription
        reasonView.text = reason
        contentDescription = "Confirm action: $actionDescription. Reason: $reason"
    }
}

/**
 * Non-touchable overlay that draws a crisp Skyfall Blue outline and label badge around a target
 * element for Preview and Guide modes.
 */
class TargetHighlightOverlayView(context: Context) : View(context) {
    private var targetBounds: Bounds? = null
    private var targetLabel: String = ""
    private var isGuideMode: Boolean = false

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = OverlayPalette.dpF(context, 3f)
        color = OverlayPalette.ACCENT
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OverlayPalette.ACCENT_SOFT
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = OverlayPalette.ACCENT
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = OverlayPalette.dpF(context, 12f)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val rectF = RectF()
    private val badgeRectF = RectF()
    private val radius = OverlayPalette.dpF(context, 10f)
    private val pad = OverlayPalette.dpF(context, 6f)

    fun showTarget(bounds: Bounds?, label: String, isGuide: Boolean) {
        targetBounds = bounds
        targetLabel = label.take(40)
        isGuideMode = isGuide
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = targetBounds ?: return
        rectF.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        canvas.drawRoundRect(rectF, radius, radius, fillPaint)
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)

        if (targetLabel.isNotBlank()) {
            val prefix = if (isGuideMode) "Guide: " else "Preview: "
            val text = prefix + targetLabel
            val textW = badgeTextPaint.measureText(text)
            val fm = badgeTextPaint.fontMetrics
            val textH = fm.bottom - fm.top
            val badgeH = textH + pad * 2
            val badgeTop = (rectF.top - badgeH - pad).coerceAtLeast(pad)
            val badgeLeft = rectF.left.coerceIn(pad, (width - textW - pad * 3).coerceAtLeast(pad))
            badgeRectF.set(badgeLeft, badgeTop, badgeLeft + textW + pad * 2, badgeTop + badgeH)
            canvas.drawRoundRect(badgeRectF, radius, radius, badgeBgPaint)
            canvas.drawText(text, badgeLeft + pad, badgeTop + pad - fm.top, badgeTextPaint)
        }
    }
}
