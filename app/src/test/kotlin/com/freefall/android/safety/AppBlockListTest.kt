/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.safety

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBlockListTest {

    @Test
    fun blocksDefaultBankingAndWalletAppsUnlessExplicitlyAllowed() {
        assertTrue(AppBlockList.isBlocked("com.chase.sig.android", "Chase"))
        assertTrue(AppBlockList.isBlocked("com.example.mybank", "My Bank"))
        assertTrue(AppBlockList.isBlocked("com.google.android.apps.authenticator2", "Authenticator"))
        assertFalse(AppBlockList.isBlocked("com.google.android.gm", "Gmail"))

        assertFalse(
            AppBlockList.isBlocked(
                packageName = "com.chase.sig.android",
                appLabel = "Chase",
                customAllowed = setOf("com.chase.sig.android"),
            ),
        )
        assertTrue(
            AppBlockList.isBlocked(
                packageName = "com.example.notes",
                appLabel = "Notes",
                customBlocked = setOf("com.example.notes"),
            ),
        )
    }
}
