/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(
            packageName = "com.freefall.android",
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            device.wait(Until.hasObject(By.textContains("Freefall")), 5_000)

            // Exercise Setup disclosure and navigation across the 3 screens
            device.findObject(By.text("I Understand, Continue"))?.click()
            device.waitForIdle()
            device.findObject(By.desc("Settings screen"))?.click()
            device.waitForIdle()
            device.findObject(By.desc("Home screen"))?.click()
            device.waitForIdle()
        }
    }
}
