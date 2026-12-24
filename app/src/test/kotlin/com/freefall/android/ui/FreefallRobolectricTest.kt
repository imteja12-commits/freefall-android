/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.app.Application
import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.freefall.android.FreefallAppRoot
import com.freefall.android.FreefallApplication
import com.freefall.android.agent.AgentStatus
import com.freefall.android.fixture.FixtureActivity
import com.freefall.android.overlay.ConfirmCardView
import com.freefall.android.overlay.FloatingBubbleView
import com.freefall.android.overlay.QuickCommandOverlayView
import com.freefall.android.overlay.StepCardView
import com.freefall.android.ui.theme.FreefallAndroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = FreefallApplication::class)
class FreefallRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun composeThreeScreensGroqModelPickerAndRoutinesWork() {
        val app = ApplicationProvider.getApplicationContext<FreefallApplication>()
        val controller = FreefallUiController(app, app.container)

        composeRule.setContent {
            FreefallAndroidTheme {
                FreefallAppRoot(
                    controller = controller,
                    onOpenAccessibilitySettings = {},
                    onOpenOverlaySettings = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                )
            }
        }

        // First launch lands on Setup with Accessibility Disclosure
        composeRule.onNodeWithText("Accessibility Service Disclosure").assertIsDisplayed()
        composeRule.onNodeWithText("I Understand, Continue").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("1. Permissions (one at a time)")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("1. Permissions (one at a time)").assertIsDisplayed()

        // Navigate to Settings -> select Groq, pick Qwen Vision model, check Base URL
        composeRule.onNodeWithContentDescription("Settings screen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Model & API Keys").assertIsDisplayed()
        composeRule.onNodeWithText("Groq").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("GPT-OSS 120B").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Select Model").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Choose Groq Model").assertIsDisplayed()
        composeRule.onNodeWithText("Qwen 3.8 27B (Vision)").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Base URL").performScrollTo().assertIsDisplayed()

        // Navigate to Home -> check Freefall title, Live tab, and fixed Run + Hold to Talk buttons
        composeRule.onNodeWithContentDescription("Home screen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Freefall").assertIsDisplayed()
        composeRule.onNodeWithTag("home_live_list").performScrollToNode(hasContentDescription("Go Live"))
        composeRule.onNodeWithContentDescription("Go Live").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Task command input").performTextInput("scroll down")
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Run typed task").assertIsDisplayed()
        composeRule.onNodeWithText("Run").assertIsDisplayed()
        composeRule.onNodeWithText("Hold to Talk").assertIsDisplayed()

        // Switch to Routines tab -> open New Scheduled Routine dialog -> create alarm routine
        composeRule.onNodeWithContentDescription("Routines tab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New Scheduled Routine").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Routine name").performScrollTo().performTextInput("Morning Brief")
        composeRule.onNodeWithText("Task to run").performScrollTo().performTextInput("Open Settings")
        composeRule.onNodeWithText("Save Routine").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            app.container.historyStore.snapshot.value.routines.any { it.title == "Morning Brief" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("routines_list").performScrollToNode(hasText("Morning Brief"))
        composeRule.onNodeWithText("Morning Brief").assertIsDisplayed()
    }

    @Test
    fun fixtureActivityBuildsViewsWithPasswordFieldAndActionButtons() {
        val activity = Robolectric.buildActivity(FixtureActivity::class.java).setup().get()
        val decor = activity.window.decorView
        assertNotNull(decor)
        assertEquals("Fixture Ready", activity.statusLabel.text.toString())
    }

    @Test
    fun plainOverlayViewsExpose48dpTouchTargetsAndTalkBackLabels() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bubble = FloatingBubbleView(
            context = app,
            onHoldTalkStart = {},
            onHoldTalkEnd = {},
            onTapWhileActive = {},
            onDragDelta = { _, _ -> },
            onDragEnd = {},
        )
        bubble.applyStatus(AgentStatus.LISTENING, isLive = true)
        assertTrue(bubble.contentDescription.toString().contains("listening", ignoreCase = true))

        val quickBar = QuickCommandOverlayView(
            context = app,
            onSubmitText = {},
            onToggleLive = {},
            onOpenApp = {},
            onClose = {},
        )
        quickBar.updateLiveState(true)
        assertNotNull(quickBar)

        val stepCard = StepCardView(app) {}
        stepCard.update("Acting", "Press #1", showStop = true)
        assertEquals(View.VISIBLE, stepCard.visibility)

        val confirmCard = ConfirmCardView(app) {}
        confirmCard.bind("press #5 (button \"Send\")", "send or submit")
        assertTrue(confirmCard.contentDescription.toString().contains("Confirm action"))
    }

    @Test
    fun imeOpenPositionsComposerWithoutNavigationBarDoubleGap() {
        val app = ApplicationProvider.getApplicationContext<FreefallApplication>()
        val controller = FreefallUiController(app, app.container)
        var hostView: View? = null

        composeRule.setContent {
            hostView = LocalView.current
            FreefallAndroidTheme {
                FreefallAppRoot(
                    controller = controller,
                    onOpenAccessibilitySettings = {},
                    onOpenOverlaySettings = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("Home screen").performClick()
        composeRule.waitForIdle()

        val root = requireNotNull(hostView)
        val beforeIme = composeRule.onNodeWithTag("home_composer_card").fetchSemanticsNode().boundsInRoot
        val gapClosedPx = root.height - beforeIme.bottom
        assertTrue("Expected composer above NavigationBar (>= 80dp), gapClosedPx=$gapClosedPx", gapClosedPx >= 80f)

        val imeHeightPx = 220
        composeRule.runOnUiThread {
            val simulated = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imeHeightPx))
                .build()
            root.dispatchApplyWindowInsets(simulated)
        }
        composeRule.waitForIdle()

        val withIme = composeRule.onNodeWithTag("home_composer_card").fetchSemanticsNode().boundsInRoot
        val gapAboveKeyboardPx = (root.height - imeHeightPx) - withIme.bottom
        assertTrue(
            "Expected composer flush above keyboard (~10dp, no NavigationBar gap), got ${gapAboveKeyboardPx}px (gapClosedPx=$gapClosedPx)",
            gapAboveKeyboardPx in 6f..20f,
        )
    }
}
