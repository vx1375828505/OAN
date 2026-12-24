package com.ai.assistance.quro.ui.plugins

import com.ai.assistance.quro.plugin.ActivePluginCheckDialog
import com.ai.assistance.quro.plugin.InstalledPluginItem
import com.ai.assistance.quro.plugin.PendingPluginItem
import com.ai.assistance.quro.plugin.PluginCheckVerdict
import com.ai.assistance.quro.plugin.PluginImportSource
import com.ai.assistance.quro.plugin.PluginRegistrySnapshot

/**
 * [T-oao-plugin-system] Pure UI models and mappers so dialog rules, pending/installed
 * states, and More-page ordering are directly unit-testable without Compose/Android.
 */
data class PluginUiStrings(
    val notInstalledLabel: String,
    val installedLabel: String,
    val aiCheckInstallLabel: String,
    val uninstallLabel: String,
    val dialogTitleAvailable: String,
    val dialogTitleUnavailable: String,
    val dialogInstallQuestion: String,
    val dialogYes: String,
    val dialogNo: String,
    val noSummaryFallback: String,
    val reasonPrefixFormat: (String) -> String,
    val deleteLabel: String = "Delete",
    val detailIdFormat: (String) -> String = { "Plugin ID: $it" },
    val detailVersionFormat: (String) -> String = { "Version: $it" },
    val detailVersionReplaceFormat: (String, String) -> String = { old, new -> "Version: $old → $new" },
    val detailSourceFormat: (String) -> String = { "Source: $it" },
    val detailShaFormat: (String) -> String = { "Package SHA-256: $it" },
    val detailCapabilitiesFormat: (String) -> String = { "Required capabilities: $it" },
    val detailEntryFormat: (String) -> String = { "Entry: $it" },
    val replaceWarning: String = "This will replace the currently installed plugin with the same ID. " +
        "There is no publisher signature check, so only continue if you trust this package.",
    val downgradeWarning: String = "Warning: this is a downgrade to an older version.",
    val sourceLabel: (PluginImportSource) -> String = { it.wireName },
)

data class PendingPluginRowUi(
    val pendingId: String,
    val displayName: String,
    val statusLabel: String,
    val actionLabel: String,
    val isChecking: Boolean,
    val deleteLabel: String = "Delete",
    val isActionEnabled: Boolean = true,
)

data class InstalledPluginRowUi(
    val pluginId: String,
    val displayName: String,
    val version: String,
    val summary: String,
    val statusLabel: String,
    val uninstallLabel: String,
)

data class PluginDialogUiModel(
    val pendingId: String,
    val title: String,
    val showTopLeftClose: Boolean,
    val isAvailable: Boolean,
    val descriptionBody: String,
    val installQuestion: String?,
    val yesLabel: String?,
    val noLabel: String?,
    val detailLines: List<String> = emptyList(),
    val isInstalling: Boolean = false,
)

data class PluginsScreenUiModel(
    val isEmpty: Boolean,
    val pendingRows: List<PendingPluginRowUi>,
    val installedRows: List<InstalledPluginRowUi>,
    val dialog: PluginDialogUiModel?,
    val installRecoveryBlocked: Boolean = false,
)

data class MorePluginTileUi(
    val pluginId: String,
    val title: String,
    val iconKey: String,
    val installSequence: Long,
)

object PluginUiMapper {

    fun toDialogUiModel(
        activeDialog: ActivePluginCheckDialog,
        strings: PluginUiStrings,
        isInstalling: Boolean = false,
    ): PluginDialogUiModel {
        val verdict: PluginCheckVerdict = activeDialog.verdict
        val baseSummary = verdict.summary.trim().ifEmpty { strings.noSummaryFallback }
        val detailLines = buildList {
            verdict.pluginId?.takeIf { it.isNotBlank() }?.let { add(strings.detailIdFormat(it)) }
            val newVersion = verdict.pluginVersion?.takeIf { it.isNotBlank() }
            val oldVersion = activeDialog.existingVersion?.takeIf { it.isNotBlank() }
            when {
                oldVersion != null && newVersion != null ->
                    add(strings.detailVersionReplaceFormat(oldVersion, newVersion))
                newVersion != null -> add(strings.detailVersionFormat(newVersion))
            }
            activeDialog.source?.let { add(strings.detailSourceFormat(strings.sourceLabel(it))) }
            activeDialog.packageSha256?.takeIf { it.isNotBlank() }
                ?.let { add(strings.detailShaFormat(it)) }
            if (activeDialog.requiredCapabilities.isNotEmpty()) {
                add(strings.detailCapabilitiesFormat(activeDialog.requiredCapabilities.joinToString(", ")))
            }
            activeDialog.entryDescription?.takeIf { it.isNotBlank() }
                ?.let { add(strings.detailEntryFormat(it)) }
            if (activeDialog.isReplacement) add(strings.replaceWarning)
            if (activeDialog.isDowngrade) add(strings.downgradeWarning)
        }
        return if (verdict.available) {
            PluginDialogUiModel(
                pendingId = activeDialog.pendingId,
                title = strings.dialogTitleAvailable,
                showTopLeftClose = true,
                isAvailable = true,
                descriptionBody = baseSummary,
                installQuestion = strings.dialogInstallQuestion,
                yesLabel = strings.dialogYes,
                noLabel = strings.dialogNo,
                detailLines = detailLines,
                isInstalling = isInstalling,
            )
        } else {
            val reasonsText = verdict.incompatibilityReasons
                .filter { it.isNotBlank() }
                .joinToString("\n")
            val body = if (reasonsText.isNotEmpty()) {
                "$baseSummary\n\n${strings.reasonPrefixFormat(reasonsText)}"
            } else {
                baseSummary
            }
            PluginDialogUiModel(
                pendingId = activeDialog.pendingId,
                title = strings.dialogTitleUnavailable,
                showTopLeftClose = true,
                isAvailable = false,
                descriptionBody = body,
                installQuestion = null,
                yesLabel = null,
                noLabel = null,
                detailLines = detailLines,
                isInstalling = isInstalling,
            )
        }
    }

    fun toScreenUiModel(
        snapshot: PluginRegistrySnapshot,
        strings: PluginUiStrings,
    ): PluginsScreenUiModel {
        val pendingRows = snapshot.pending.map { item: PendingPluginItem ->
            PendingPluginRowUi(
                pendingId = item.pendingId,
                displayName = item.displayName,
                statusLabel = strings.notInstalledLabel,
                actionLabel = strings.aiCheckInstallLabel,
                isChecking = snapshot.checkingPendingId == item.pendingId,
                deleteLabel = strings.deleteLabel,
                isActionEnabled = snapshot.checkingPendingId == null &&
                    snapshot.installingPendingId == null,
            )
        }
        val installedRows = snapshot.installed
            .sortedBy { it.installSequence }
            .map { item: InstalledPluginItem ->
                InstalledPluginRowUi(
                    pluginId = item.pluginId,
                    displayName = item.name,
                    version = item.version,
                    summary = item.summary.ifBlank { strings.noSummaryFallback },
                    statusLabel = strings.installedLabel,
                    uninstallLabel = strings.uninstallLabel,
                )
            }
        return PluginsScreenUiModel(
            isEmpty = pendingRows.isEmpty() && installedRows.isEmpty(),
            pendingRows = pendingRows,
            installedRows = installedRows,
            dialog = snapshot.activeDialog?.let {
                toDialogUiModel(
                    it,
                    strings,
                    isInstalling = snapshot.installingPendingId == it.pendingId,
                )
            },
            installRecoveryBlocked = snapshot.installRecoveryBlocked,
        )
    }

    fun toMoreToolsTiles(installed: List<InstalledPluginItem>): List<MorePluginTileUi> =
        installed
            .filter { it.hasDisplayUi }
            .sortedBy { it.installSequence }
            .map { item ->
                MorePluginTileUi(
                    pluginId = item.pluginId,
                    title = item.entry?.title?.takeIf { it.isNotBlank() } ?: item.name,
                    iconKey = item.entry?.icon?.takeIf { it.isNotBlank() } ?: "extension",
                    installSequence = item.installSequence,
                )
            }
}
