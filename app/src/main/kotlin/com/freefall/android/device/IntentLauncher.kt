/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.net.URI

data class LaunchableApp(
    val packageName: String,
    val label: String,
)

sealed interface LinkCheckResult {
    data class ValidUrl(val url: String) : LinkCheckResult
    data object NotAUrl : LinkCheckResult
    data class Rejected(val reason: String) : LinkCheckResult
}

object OpenLinkValidator {
    private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val DOMAIN_REGEX = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}", RegexOption.IGNORE_CASE)
    private val ALLOWED_MAILTO_FIELDS = setOf("subject", "body")
    private val LOCAL_SUFFIXES = listOf(".app", ".exe", ".txt", ".md", ".pdf", ".docx", ".xlsx")
    private val COMMON_TLDS = setOf(
        "com", "org", "net", "edu", "gov", "io", "ai", "dev", "app", "co", "me", "us", "uk", "de",
        "fr", "es", "it", "nl", "jp", "kr", "cn", "in", "ca", "au", "br", "info", "biz", "tv", "cc",
        "xyz", "cloud", "run", "site", "online", "news", "shop", "store", "wiki",
    )

    fun inferUrlIfDomain(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (SCHEME_REGEX.containsMatchIn(trimmed)) return trimmed
        val hostPart = trimmed.split('/', '#', '?', limit = 2)[0]
        val domain = hostPart.substringBefore(':')
        val port = hostPart.substringAfter(':', "")
        val lower = domain.lowercase()
        val looksLikePackageOrFile = (lower.startsWith("com.") || lower.startsWith("org.") || lower.startsWith("net.") || lower.startsWith("io.")) &&
            lower.count { it == '.' } >= 2
        val hasLocalSuffix = LOCAL_SUFFIXES.any { lower.endsWith(it) }
        val tld = lower.substringAfterLast('.', "")
        if (!looksLikePackageOrFile && !hasLocalSuffix && tld in COMMON_TLDS &&
            DOMAIN_REGEX.matches(domain) && (port.isEmpty() || port.all { it.isDigit() })
        ) {
            return "https://$trimmed"
        }
        return null
    }

    fun validate(rawTarget: String): LinkCheckResult {
        val target = rawTarget.trim()
        if (target.isEmpty()) return LinkCheckResult.Rejected("open needs an app name or URL")
        if (!SCHEME_REGEX.containsMatchIn(target)) {
            return LinkCheckResult.NotAUrl
        }
        val scheme = target.substringBefore(':').lowercase()
        if (scheme !in setOf("http", "https", "mailto")) {
            return LinkCheckResult.Rejected("Only http, https, or mailto links are allowed")
        }
        if (target.any { it.isWhitespace() || it == '\\' || it == '"' || it == '<' || it == '>' }) {
            return LinkCheckResult.Rejected("Invalid characters in URL")
        }
        return try {
            val uri = URI(target)
            if (scheme == "mailto") {
                val ssp = uri.rawSchemeSpecificPart ?: ""
                if (ssp.startsWith("//") || '#' in target) {
                    return LinkCheckResult.Rejected("Invalid mailto link")
                }
                val address = ssp.substringBefore('?')
                if (!Regex("[^@/:,;?&%]+@[\\w.-]+").matches(address)) {
                    return LinkCheckResult.Rejected("Invalid email address in mailto link")
                }
                val query = ssp.substringAfter('?', "")
                if (query.isNotEmpty()) {
                    val badField = query.split('&').any { field ->
                        '=' !in field || field.substringBefore('=').lowercase() !in ALLOWED_MAILTO_FIELDS
                    }
                    if (badField) return LinkCheckResult.Rejected("Unsupported mailto query parameter")
                }
            } else {
                val host = uri.host
                if (host.isNullOrBlank() || '@' in (uri.userInfo ?: "") || uri.port == 0) {
                    return LinkCheckResult.Rejected("Invalid URL host")
                }
            }
            LinkCheckResult.ValidUrl(target)
        } catch (_: Exception) {
            LinkCheckResult.Rejected("Invalid URL format")
        }
    }
}

object AppMatcher {
    fun normalize(name: String): String =
        name.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun findBestMatch(query: String, installed: List<LaunchableApp>): LaunchableApp? {
        val rawLower = query.trim().lowercase()
        val normQuery = normalize(query)
        if (normQuery.isBlank() && rawLower.isBlank()) return null

        // Exact package name match
        installed.firstOrNull { it.packageName.equals(rawLower, ignoreCase = true) }?.let { return it }
        // Exact label match
        installed.firstOrNull { it.label.equals(query.trim(), ignoreCase = true) }?.let { return it }
        // Normalized label match
        installed.firstOrNull { normalize(it.label) == normQuery }?.let { return it }
        // Prefix match
        installed.firstOrNull { normalize(it.label).startsWith(normQuery) }?.let { return it }
        // Word/substring match
        installed.firstOrNull { normalize(it.label).contains(normQuery) }?.let { return it }
        // Package segment match (e.g., "youtube", "whatsapp")
        val compact = normQuery.replace(" ", "")
        if (compact.length >= 3) {
            installed.firstOrNull { it.packageName.lowercase().contains(compact) }?.let { return it }
        }
        return null
    }
}

class IntentLauncher(private val context: Context) {

    fun listLaunchableApps(): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolves.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm).toString().ifBlank { pkg }
            LaunchableApp(packageName = pkg, label = label)
        }.distinctBy { it.packageName }
    }

    fun open(target: String): Result<String> {
        val trimmed = target.trim()
        val inferred = OpenLinkValidator.inferUrlIfDomain(trimmed) ?: trimmed
        when (val check = OpenLinkValidator.validate(inferred)) {
            is LinkCheckResult.ValidUrl -> {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(check.url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return runCatching {
                    context.startActivity(intent)
                    "Opened ${check.url}"
                }
            }
            is LinkCheckResult.Rejected -> return Result.failure(IllegalArgumentException(check.reason))
            is LinkCheckResult.NotAUrl -> Unit
        }

        val apps = listLaunchableApps()
        val match = AppMatcher.findBestMatch(trimmed, apps)
            ?: return Result.failure(IllegalStateException("Could not find installed app \"$trimmed\""))

        val launchIntent = context.packageManager.getLaunchIntentForPackage(match.packageName)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            ?: return Result.failure(IllegalStateException("App \"${match.label}\" cannot be launched"))

        return runCatching {
            context.startActivity(launchIntent)
            "Opened ${match.label}"
        }
    }
}
