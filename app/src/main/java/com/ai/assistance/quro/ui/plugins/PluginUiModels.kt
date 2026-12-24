package com.ai.assistance.quro.ui.plugins

import com.ai.assistance.quro.plugin.ActivePluginCheckDialog
import com.ai.assistance.quro.plugin.InstalledPluginItem
import com.ai.assistance.quro.plugin.PendingPluginItem
import com.ai.assistance.quro.plugin.PluginCheckVerdict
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
)

data class PendingPluginRowUi(
    val pendingId: String,
    val displayName: String,
    val statusLabel: String,
    val actionLabel: String,
    val isChecking: Boolean,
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
)

data class PluginsScreenUiModel(
    val isEmpty: Boolean,
    val pendingRows: List<PendingPluginRowUi>,
    val installedRows: List<InstalledPluginRowUi>,
    val dialog: PluginDialogUiModel?,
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
    ): PluginDialogUiModel {
        val verdict: PluginCheckVerdict = activeDialog.verdict
        val baseSummary = verdict.summary.trim().ifEmpty { strings.noSummaryFallback }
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
            dialog = snapshot.activeDialog?.let { toDialogUiModel(it, strings) },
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
