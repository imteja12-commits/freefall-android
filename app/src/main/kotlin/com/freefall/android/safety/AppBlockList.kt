/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.safety

/**
 * Per-app block list with banking, payment, wallet, and authenticator apps blocked by default.
 */
object AppBlockList {

    val DEFAULT_BLOCKED_PACKAGES: Set<String> = setOf(
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.squareup.cash",
        "com.coinbase.android",
        "com.chase.sig.android",
        "com.infonow.bofa",
        "com.wf.wellsfargomobile",
        "com.citi.citimobile",
        "com.capitalone.mobile.android",
        "com.revolut.revolut",
        "com.transferwise.android",
        "co.uk.getmondo",
        "com.starlingbank.android",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.dashlane",
        "com.android.vending", // Play Store purchases/installs protected unless user unblocks
    )

    private val BANKING_PACKAGE_KEYWORDS = listOf(
        ".bank", "banking", "mobilebank", "fintech", "wallet", "upi", "paytm", "phonepe",
        "authenticator", "onepassword", "bitwarden", "keepass", "binance", "metamask", "phantom",
    )

    private val BANKING_LABEL_KEYWORDS = Regex(
        "\\b(?:bank|banking|wallet|authenticator|1password|bitwarden|crypto|trading)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isBlocked(
        packageName: String,
        appLabel: String = "",
        customBlocked: Set<String> = emptySet(),
        customAllowed: Set<String> = emptySet(),
    ): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isBlank()) return false
        val allowedLower = customAllowed.map { it.trim().lowercase() }.toSet()
        if (pkg in allowedLower) return false

        val blockedLower = customBlocked.map { it.trim().lowercase() }.toSet()
        if (pkg in blockedLower || pkg in DEFAULT_BLOCKED_PACKAGES) return true

        if (BANKING_PACKAGE_KEYWORDS.any { it in pkg }) return true
        if (appLabel.isNotBlank() && BANKING_LABEL_KEYWORDS.containsMatchIn(appLabel)) return true
        return false
    }
}
