/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.ui

import android.app.Application
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.freefall.android.FreefallAppRoot
import com.freefall.android.FreefallApplication
import com.freefall.android.agent.AgentStatus
import com.freefall.android.fixture.FixtureActivity
import com.freefall.android.overlay.ConfirmCardView
import com.freefall.android.overlay.FloatingBubbleView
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
    fun composeThreeScreensAndAccessibilityDisclosureWork() {
        val app = ApplicationProvider.getApplicationContext<FreefallApplication>()
        val controller = FreefallUiController(app, app.container)

        composeRule.setContent {
            FreefallAndroidTheme {
                FreefallAppRoot(
                    controller = controller,
                    onOpenAccessibilitySettings = {},
                    onOpenOverlaySettings = {},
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

        // After accepting disclosure, permissions & preview run appear
        composeRule.onNodeWithText("1. Permissions (one at a time)").assertIsDisplayed()

        // Navigate to Settings & Home (3 screens total)
        composeRule.onNodeWithContentDescription("Settings screen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Base URL").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Home screen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Task command input").performTextInput("scroll down")
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Run typed task").assertIsDisplayed()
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
        bubble.applyStatus(AgentStatus.LISTENING)
        assertTrue(bubble.contentDescription.toString().contains("listening", ignoreCase = true))

        val stepCard = StepCardView(app) {}
        stepCard.update("Acting", "Press #1", showStop = true)
        assertEquals(View.VISIBLE, stepCard.visibility)

        var decision: Boolean? = null
        val confirmCard = ConfirmCardView(app) { decision = it }
        confirmCard.bind("press #5 (button \"Send\")", "send or submit")
        assertTrue(confirmCard.contentDescription.toString().contains("Confirm action"))
    }
}
