package com.ai.assistance.quro.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import com.ai.assistance.quro.R
import com.ai.assistance.quro.logging.AppLogger
import com.ai.assistance.quro.logging.ErrorLog
import com.ai.assistance.quro.ui.components.MinisTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-error-log] "Error log" section at the top of Settings › Logs.
 *
 * The error log is always on (no switch): crashes, failed model calls, failed
 * tools, sub-agents that ended without an answer, and AppLogger.error lines.
 * Rows: view (the existing LogDetailScreen on errors.log), copy all, export /
 * share as one .txt file, clear (with a confirm).
 */
@Composable
fun ErrorLogSection(
    onView: (fileName: String) -> Unit,
    /** Changes when the parent deletes all logs, so the counts reload. */
    refreshKey: Any,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var count by remember { mutableStateOf(0) }
    var size by remember { mutableStateOf(0L) }
    var hasCurrent by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey, reload) {
        val (c, s, cur) = withContext(Dispatchers.IO) {
            ErrorLog.flush()
            Triple(ErrorLog.entryCount(), ErrorLog.totalSize(), ErrorLog.currentFile()?.isFile == true)
        }
        count = c; size = s; hasCurrent = cur
    }

    val empty = count == 0
    val onCopy: () -> Unit = {
        scope.launch {
            val text = withContext(Dispatchers.IO) { ErrorLog.clipboardText() }
            copyToClipboard(context, text)
        }
    }
    val onExport: () -> Unit = {
        scope.launch {
            val file = withContext(Dispatchers.IO) { runCatching { ErrorLog.writeExportFile(context) }.getOrNull() }
            if (file != null) shareExport(context, file)
            else Toast.makeText(context, context.getString(R.string.error_log_export_failed), Toast.LENGTH_SHORT).show()
        }
    }
    val onAskClear: () -> Unit = { confirmClear = true }
    val onViewCurrent: () -> Unit = { onView(ErrorLog.FILE_NAME) }
    SettingsSection(
        header = stringResource(R.string.error_log_header),
        footer = stringResource(R.string.error_log_footer),
    ) {
        SettingsValueRow(
            title = stringResource(R.string.error_log_view),
            value = if (empty) stringResource(R.string.error_log_none)
            else stringResource(R.string.error_log_count, count, Formatter.formatFileSize(context, size)),
            onClick = if (hasCurrent) onViewCurrent else null,
        )
        SettingsRow(
            title = stringResource(R.string.error_log_copy),
            onClick = if (empty) null else onCopy,
            showChevron = false,
        )
        SettingsRow(
            title = stringResource(R.string.error_log_export),
            subtitle = stringResource(R.string.error_log_export_subtitle),
            onClick = if (empty) null else onExport,
            showChevron = false,
        )
        SettingsRow(
            title = stringResource(R.string.error_log_clear),
            titleColor = if (empty) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            onClick = if (empty) null else onAskClear,
            showChevron = false,
            showDivider = false,
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.error_log_clear_confirm_title)) },
            text = { Text(stringResource(R.string.error_log_clear_confirm_text, count)) },
            confirmButton = {
                MinisTextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { ErrorLog.clear() }
                        reload++
                    }
                }) {
                    Text(stringResource(R.string.error_log_clear), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                MinisTextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

private fun copyToClipboard(context: Context, text: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("OAN error log", text))
        Toast.makeText(context, context.getString(R.string.error_log_copied), Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        AppLogger.warning("ErrorLog", "copy failed: ${e.message}")
        Toast.makeText(context, context.getString(R.string.error_log_export_failed), Toast.LENGTH_SHORT).show()
    }
}

private fun shareExport(context: Context, file: java.io.File) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, context.getString(R.string.error_log_export))
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    } catch (e: Exception) {
        AppLogger.warning("ErrorLog", "share failed: ${e.message}")
        Toast.makeText(context, context.getString(R.string.error_log_export_failed), Toast.LENGTH_SHORT).show()
    }
}
