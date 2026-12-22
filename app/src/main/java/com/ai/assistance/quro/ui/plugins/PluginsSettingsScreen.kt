package com.ai.assistance.quro.ui.plugins

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.plugin.OaoHostEnvironment
import com.ai.assistance.quro.plugin.PluginAiInspector
import com.ai.assistance.quro.plugin.PluginFormat
import com.ai.assistance.quro.plugin.PluginManager
import com.ai.assistance.quro.ui.components.safeLaunchPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-oao-plugin-system] Self-contained "Settings -> Plugins" management screen.
 *
 * Designed as an isolated composable using standard Material 3 primitives so it does
 * not conflict with shared settings/navigation files edited by concurrent branches.
 *
 * - First open: empty list.
 * - Top-left "+": launches the phone file picker via [safeLaunchPicker] to import a
 *   local `.oaoplugin` package into the dedicated pending directory only.
 * - Top-right "Plugin Market": opens the chosen community URL in OAO's built-in
 *   browser when configured; otherwise notifies that the community source is TBD.
 * - Pending items show ONLY name, "Not installed", and a single "AI Check & Install" button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsSettingsScreen(
    pluginManager: PluginManager,
    aiInspector: PluginAiInspector,
    onBack: (() -> Unit)? = null,
    marketCommunityUrl: String? = null,
    onOpenInBuiltInBrowser: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot by pluginManager.state.collectAsState()
    val scheme = MaterialTheme.colorScheme

    LaunchedEffect(pluginManager) {
        withContext(Dispatchers.IO) {
            pluginManager.scanPendingDirectory()
        }
    }

    val notInstalledLabel = stringResource(R.string.plugins_status_not_installed)
    val installedLabel = stringResource(R.string.plugins_status_installed)
    val aiCheckInstallLabel = stringResource(R.string.plugins_action_ai_check_install)
    val checkingLabel = stringResource(R.string.plugins_action_checking)
    val uninstallLabel = stringResource(R.string.plugins_action_uninstall)
    val dialogTitleAvailable = stringResource(R.string.plugins_dialog_title_available)
    val dialogTitleUnavailable = stringResource(R.string.plugins_dialog_title_unavailable)
    val dialogInstallQuestion = stringResource(R.string.plugins_dialog_install_question)
    val dialogYes = stringResource(R.string.plugins_dialog_yes)
    val dialogNo = stringResource(R.string.plugins_dialog_no)
    val noSummaryFallback = stringResource(R.string.plugins_no_summary)
    val reasonTemplate = stringResource(R.string.plugins_dialog_reason_prefix)

    val uiStrings = remember(
        notInstalledLabel,
        installedLabel,
        aiCheckInstallLabel,
        uninstallLabel,
        dialogTitleAvailable,
        dialogTitleUnavailable,
        dialogInstallQuestion,
        dialogYes,
        dialogNo,
        noSummaryFallback,
        reasonTemplate,
    ) {
        PluginUiStrings(
            notInstalledLabel = notInstalledLabel,
            installedLabel = installedLabel,
            aiCheckInstallLabel = aiCheckInstallLabel,
            uninstallLabel = uninstallLabel,
            dialogTitleAvailable = dialogTitleAvailable,
            dialogTitleUnavailable = dialogTitleUnavailable,
            dialogInstallQuestion = dialogInstallQuestion,
            dialogYes = dialogYes,
            dialogNo = dialogNo,
            noSummaryFallback = noSummaryFallback,
            reasonPrefixFormat = { reason -> String.format(reasonTemplate, reason) },
        )
    }

    val uiModel = remember(snapshot, uiStrings) {
        PluginUiMapper.toScreenUiModel(snapshot, uiStrings)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                importPluginFromUri(context, uri, pluginManager)
            }
            val msgRes = when (outcome) {
                ImportOutcome.IMPORTED -> R.string.plugins_import_added
                ImportOutcome.UNSUPPORTED_FORMAT -> R.string.plugins_import_unsupported_format
                ImportOutcome.FAILED -> R.string.plugins_import_failed
            }
            Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.plugins_title)) },
                navigationIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.settings_back),
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                importLauncher.safeLaunchPicker(
                                    input = arrayOf("*/*"),
                                    context = context,
                                    tag = "PluginsSettings",
                                )
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.plugins_import_cd),
                            )
                        }
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            val url = marketCommunityUrl?.trim().orEmpty()
                            if (url.isNotEmpty()) {
                                onOpenInBuiltInBrowser(url)
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.plugins_market_tbd_hint),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    ) {
                        Text(stringResource(R.string.plugins_market_action))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = scheme.background,
                ),
            )
        },
        containerColor = scheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (uiModel.isEmpty) {
                EmptyPluginsPlaceholder()
            } else {
                if (uiModel.pendingRows.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.plugins_section_pending),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    uiModel.pendingRows.forEach { row ->
                        PendingPluginCard(
                            row = row,
                            checkingLabel = checkingLabel,
                            onCheckClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        pluginManager.checkCompatibility(
                                            pendingId = row.pendingId,
                                            host = OaoHostEnvironment.fromRuntime(),
                                            aiInspector = aiInspector,
                                        )
                                    }
                                }
                            },
                        )
                    }
                }

                if (uiModel.installedRows.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.plugins_section_installed),
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    uiModel.installedRows.forEach { row ->
                        InstalledPluginCard(
                            row = row,
                            onUninstallClick = {
                                scope.launch {
                                    val removed = withContext(Dispatchers.IO) {
                                        pluginManager.uninstall(row.pluginId)
                                    }
                                    val msgRes = if (removed) {
                                        R.string.plugins_uninstall_success
                                    } else {
                                        R.string.plugins_uninstall_failed
                                    }
                                    Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_SHORT).show()
                                }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    val dialogModel = uiModel.dialog
    if (dialogModel != null) {
        PluginCheckResultDialog(
            model = dialogModel,
            onCloseOrDecline = { pluginManager.dismissCheckDialog() },
            onConfirmInstall = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { pluginManager.confirmInstall(dialogModel.pendingId) }
                    }
                    result.onSuccess {
                        Toast.makeText(
                            context,
                            context.getString(R.string.plugins_install_success),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.plugins_install_failed,
                                err.message ?: err.javaClass.simpleName,
                            ),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            },
        )
    }
}

@Composable
private fun EmptyPluginsPlaceholder() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Extension,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = stringResource(R.string.plugins_empty_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
            )
            Text(
                text = stringResource(R.string.plugins_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PendingPluginCard(
    row: PendingPluginRowUi,
    checkingLabel: String,
    onCheckClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = row.statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(
                onClick = onCheckClick,
                enabled = !row.isChecking,
            ) {
                if (row.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = scheme.onPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(checkingLabel)
                } else {
                    Text(row.actionLabel)
                }
            }
        }
    }
}

@Composable
private fun InstalledPluginCard(
    row: InstalledPluginRowUi,
    onUninstallClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${row.statusLabel} · ${stringResource(R.string.plugins_version_format, row.version)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = row.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = onUninstallClick) {
                Text(row.uninstallLabel, color = scheme.error)
            }
        }
    }
}

private enum class ImportOutcome { IMPORTED, UNSUPPORTED_FORMAT, FAILED }

private fun importPluginFromUri(
    context: Context,
    uri: Uri,
    pluginManager: PluginManager,
): ImportOutcome {
    val displayName = resolveDisplayName(context, uri)
    if (!PluginFormat.isSupportedFileName(displayName)) {
        return ImportOutcome.UNSUPPORTED_FORMAT
    }
    return try {
        val stream = context.contentResolver.openInputStream(uri) ?: return ImportOutcome.FAILED
        stream.use { input ->
            if (pluginManager.importFromStream(input, displayName) != null) {
                ImportOutcome.IMPORTED
            } else {
                ImportOutcome.FAILED
            }
        }
    } catch (_: Exception) {
        ImportOutcome.FAILED
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                val name = cursor.getString(idx)?.trim()
                if (!name.isNullOrEmpty()) return name
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
}
