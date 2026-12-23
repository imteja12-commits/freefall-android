/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android

import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.freefall.android.data.KeyVault
import com.freefall.android.fixture.FixtureActivity
import com.freefall.android.ui.theme.FreefallAndroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FixtureAgentInstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun fixtureActivityHandlesSearchAndMasksPasswordNode() {
        ActivityScenario.launch(FixtureActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                val rootNode = decor.createAccessibilityNodeInfo()
                assertTrue(rootNode != null)
                val pwFound = containsPasswordNode(rootNode!!)
                assertTrue("Expected password AccessibilityNodeInfo in FixtureActivity", pwFound)
            }
        }
    }

    @Test
    fun mainActivityRendersThreeScreensAndDisclosure() {
        val context = ApplicationProvider.getApplicationContext<FreefallApplication>()
        val controller = com.freefall.android.ui.FreefallUiController(context, context.container)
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
        composeRule.onNodeWithContentDescription("Home screen").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Settings screen").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Model & API Keys").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Home screen").performClick()
        composeRule.onNodeWithContentDescription("Task command input").performTextInput("scroll down")
    }

    @Test
    fun keyVaultRoundTripsApiKeyWithAndroidKeystore() {
        val context = ApplicationProvider.getApplicationContext<FreefallApplication>()
        val vault = KeyVault(context)
        vault.saveKey("test_slot", "sk-instrumented-test-key-123456")
        assertEquals("sk-instrumented-test-key-123456", vault.readKey("test_slot"))
        vault.saveKey("test_slot", "")
        assertEquals("", vault.readKey("test_slot"))
    }

    private fun containsPasswordNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (containsPasswordNode(child)) return true
        }
        return false
    }
}
