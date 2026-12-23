/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.safety

import com.freefall.android.agent.AgentCommand
import com.freefall.android.agent.SafetyGatePort
import com.freefall.android.agent.SafetyVerdict
import com.freefall.android.agent.describeForDisplay
import com.freefall.android.agent.targetElementId
import com.freefall.android.device.ElementNode
import com.freefall.android.device.ElementTable

fun interface ConfirmationPrompter {
    /**
     * Asks the user to approve or deny a risky action.
     * Returning false (or failing/timing out) always rejects ("no answer means no").
     */
    suspend fun confirm(actionDescription: String, reason: String): Boolean
}

/**
 * Local deterministic safety gate.
 * Always confirms: send, delete, pay, buy, submit, install, uninstall, permission dialogs,
 * and credential fields — decided locally from target label, dialog, and active app.
 */
class SafetyGate(
    private val prompter: ConfirmationPrompter = ConfirmationPrompter { _, _ -> false },
    private val blockedAppsChecker: (packageName: String, appLabel: String) -> Boolean = { pkg, label ->
        AppBlockList.isBlocked(pkg, label)
    },
) : SafetyGatePort {

    companion object {
        private val PERMISSION_PACKAGES = setOf(
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.miui.securitycenter",
        )
    }

    fun evaluateLocalRule(command: AgentCommand, table: ElementTable?): SafetyVerdict {
        if (!command.isMutating) return SafetyVerdict.Allow

        if (table != null && blockedAppsChecker(table.packageName, table.appLabel)) {
            return SafetyVerdict.Deny("Active app (${table.appLabel.ifBlank { table.packageName }}) is blocked by Safety rules.")
        }

        val targetNode = resolveTargetNode(command, table)
        val display = command.describeForDisplay(table)

        // 1. Password / credential field always requires confirmation before typing or pressing enter
        if (targetNode?.isPassword == true) {
            if (command is AgentCommand.TypeElement || command is AgentCommand.LongPressElement) {
                return SafetyVerdict.Confirm("Credential password field", display)
            }
            if (command is AgentCommand.PressElement) {
                // Focusing a password field is harmless; typing into it asks
                return SafetyVerdict.Allow
            }
        }
        if (command is AgentCommand.TypeFocused) {
            val focusedPassword = table?.elements?.any { it.focused && it.isPassword } == true
            if (focusedPassword) {
                return SafetyVerdict.Confirm("Credential password field", display)
            }
            val focusedCredentialField = table?.elements?.firstOrNull { it.focused }
            if (focusedCredentialField != null) {
                val cat = classifyNode(focusedCredentialField, table)
                if (cat == RiskCategory.CREDENTIALS) {
                    return SafetyVerdict.Confirm("Credential field: ${focusedCredentialField.describeForSafety()}", display)
                }
            }
            if ('\n' in command.text) {
                return SafetyVerdict.Confirm("Multiline text may submit a form or message", display)
            }
            return SafetyVerdict.Allow
        }

        // 2. Typing into a non-password field: check if credential/payment field or multiline newline
        if (command is AgentCommand.TypeElement && targetNode != null) {
            if ('\n' in command.text) {
                return SafetyVerdict.Confirm("Multiline text may submit a message or form", display)
            }
            val cat = classifyNode(targetNode, table)
            if (cat == RiskCategory.CREDENTIALS || cat == RiskCategory.PAYMENT) {
                return SafetyVerdict.Confirm("${cat.label}: ${targetNode.describeForSafety()}", display)
            }
            return SafetyVerdict.Allow
        }

        // 3. Pressing / tapping / long-pressing a known target element
        if (targetNode != null) {
            if (RiskClassifier.isBackOutButton(targetNode.label)) {
                return SafetyVerdict.Allow
            }
            val cat = classifyNode(targetNode, table)
            if (cat != null) {
                return SafetyVerdict.Confirm("${cat.label}: ${targetNode.describeForSafety()}", display)
            }
            // Check if the element sits inside a risky dialog (unless it backs out)
            if (targetNode.dialogTitle.isNotBlank()) {
                val dialogCat = RiskClassifier.classifyText(targetNode.dialogTitle)
                if (dialogCat != null) {
                    return SafetyVerdict.Confirm("${dialogCat.label} dialog (${targetNode.dialogTitle})", display)
                }
            }
            // Check Android system permission controller / package installer screens
            if (isPermissionOrInstallContext(targetNode, table)) {
                return SafetyVerdict.Confirm("Android permission or install prompt", display)
            }
            return SafetyVerdict.Allow
        }

        // 4. Raw tap X Y when no element matched in table: check if screen itself is a permission/risk dialog
        if (command is AgentCommand.TapPoint) {
            if (table == null || table.elements.isEmpty()) {
                return SafetyVerdict.Confirm("Unknown screen target at ${command.x},${command.y}", display)
            }
            val screenHasPermissionOrInstall = table.packageName.lowercase() in PERMISSION_PACKAGES
            if (screenHasPermissionOrInstall) {
                return SafetyVerdict.Confirm("Permission or install screen tap", display)
            }
        }

        return SafetyVerdict.Allow
    }

    override suspend fun check(command: AgentCommand, table: ElementTable?, task: String): SafetyVerdict {
        val local = evaluateLocalRule(command, table)
        if (local !is SafetyVerdict.Confirm) return local

        val approved = runCatching {
            prompter.confirm(local.targetDescription, local.reason)
        }.getOrDefault(false)

        return if (approved) {
            SafetyVerdict.Allow
        } else {
            SafetyVerdict.Confirm(local.reason, local.targetDescription)
        }
    }

    private fun resolveTargetNode(command: AgentCommand, table: ElementTable?): ElementNode? {
        val id = command.targetElementId()
        if (id != null) return table?.get(id)
        if (command is AgentCommand.TapPoint) return table?.findAtPoint(command.x, command.y)
        return null
    }

    private fun classifyNode(node: ElementNode, table: ElementTable?): RiskCategory? {
        if (node.isPassword) return RiskCategory.CREDENTIALS

        val names = node.displayNames()
        for (name in names) {
            // Skip "text" role false positives unless inside clickable/button container
            if (node.role == "text" && !node.clickable) continue
            val cat = RiskClassifier.classifyText(name)
            if (cat != null) return cat
        }

        if (isPermissionOrInstallContext(node, table)) {
            return RiskCategory.PERMISSION
        }
        return null
    }

    private fun isPermissionOrInstallContext(node: ElementNode, table: ElementTable?): Boolean {
        val pkg = (node.packageName.ifBlank { table?.packageName.orEmpty() }).lowercase()
        val inInstallerPkg = pkg in PERMISSION_PACKAGES
        if (inInstallerPkg && !RiskClassifier.isBackOutButton(node.label) &&
            (RiskClassifier.isPermissionGrantButton(node.label) || RiskClassifier.classifyText(node.label) == RiskCategory.INSTALL)
        ) {
            return true
        }
        if (RiskClassifier.isPermissionGrantButton(node.label)) {
            val screenText = table?.elements?.joinToString(" ") { "${it.label} ${it.dialogTitle}" }.orEmpty()
            if (RiskClassifier.isPermissionDialogText(screenText) || inInstallerPkg) {
                return true
            }
        }
        return false
    }
}
