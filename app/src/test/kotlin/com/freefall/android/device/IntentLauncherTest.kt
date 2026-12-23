/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentLauncherTest {

    @Test
    fun validatesAllowedSchemesAndRejectsUnsafeSchemes() {
        assertTrue(OpenLinkValidator.validate("https://example.com/search?q=1") is LinkCheckResult.ValidUrl)
        assertTrue(OpenLinkValidator.validate("mailto:sam@example.com?subject=Hi") is LinkCheckResult.ValidUrl)
        assertTrue(OpenLinkValidator.validate("file:///etc/passwd") is LinkCheckResult.Rejected)
        assertTrue(OpenLinkValidator.validate("intent://foo#Intent;end") is LinkCheckResult.Rejected)
        assertTrue(OpenLinkValidator.validate("javascript:alert(1)") is LinkCheckResult.Rejected)
        assertEquals(LinkCheckResult.NotAUrl, OpenLinkValidator.validate("Settings"))
    }

    @Test
    fun infersHttpsOnlyForRealDomainsNotPackagesOrFiles() {
        assertEquals("https://wikipedia.org", OpenLinkValidator.inferUrlIfDomain("wikipedia.org"))
        assertNull(OpenLinkValidator.inferUrlIfDomain("com.android.settings"))
        assertNull(OpenLinkValidator.inferUrlIfDomain("notes.txt"))
        assertNull(OpenLinkValidator.inferUrlIfDomain("Messages"))
    }

    @Test
    fun matchesInstalledAppsByLabelOrNormalizedName() {
        val apps = listOf(
            LaunchableApp("com.android.settings", "Settings"),
            LaunchableApp("com.google.android.gm", "Gmail"),
            LaunchableApp("com.whatsapp", "WhatsApp"),
        )
        assertEquals("com.google.android.gm", AppMatcher.findBestMatch("gmail", apps)?.packageName)
        assertEquals("com.whatsapp", AppMatcher.findBestMatch("whats app", apps)?.packageName)
        assertEquals("com.android.settings", AppMatcher.findBestMatch("com.android.settings", apps)?.packageName)
        assertNull(AppMatcher.findBestMatch("NonExistentApp", apps))
    }

    @Test
    fun scalesScreenshotLongEdgeTo720Or1080PreservingAspect() {
        assertEquals(324 to 720, BitmapScaler.computeScaledDimensions(1080, 2400, SCREENSHOT_LONG_EDGE_PX))
        assertEquals(486 to 1080, BitmapScaler.computeScaledDimensions(1080, 2400, SCREENSHOT_ZOOM_LONG_EDGE_PX))
        assertEquals(640 to 480, BitmapScaler.computeScaledDimensions(640, 480, SCREENSHOT_LONG_EDGE_PX))
    }
}
