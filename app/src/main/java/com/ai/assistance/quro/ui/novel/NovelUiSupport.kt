package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelChapterStatus

/**
 * 小说域三页（作品 / 章节目录 / 正文编辑器）共用的空态、加载态与状态色。
 *
 * 视觉全部取自 [NovelDesign] 的 iOS grouped 令牌，不新增设计语言。
 */

@Composable
fun NovelLoadingState(modifier: Modifier = Modifier, label: String? = null) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(180.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = NovelAccent,
                strokeWidth = 2.dp,
            )
            if (label != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                )
            }
        }
    }
}

@Composable
fun NovelEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = NovelRhythm.screenHorizontalPadding, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = NovelTextPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = NovelTextSecondary,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAction) {
                Text(actionLabel, color = NovelAccent)
            }
        }
    }
}

/**
 * 单输入框的 iOS 风格新建对话框（新建作品 / 卷 / 章节共用）。
 * 空白输入不允许确认；[errorMessage] 由调用方在写入失败时传入，不做静默兜底。
 */
@Composable
fun NovelTextInputDialog(
    title: String,
    label: String,
    confirmLabel: String,
    cancelLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    initialValue: String = "",
    confirmEnabled: Boolean = true,
    errorMessage: String? = null,
) {
    var value by remember(title) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(label) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (errorMessage != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelDanger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(value.trim()) },
                enabled = confirmEnabled && value.isNotBlank(),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(cancelLabel)
            }
        },
    )
}

@Composable
fun novelChapterStatusLabel(status: NovelChapterStatus): String = stringResource(
    when (status) {
        NovelChapterStatus.UNWRITTEN -> R.string.novel_status_unwritten
        NovelChapterStatus.DRAFT -> R.string.novel_status_draft
        NovelChapterStatus.POLISHING -> R.string.novel_status_polishing
        NovelChapterStatus.COMPLETED -> R.string.novel_status_completed
    },
)

@Composable
fun novelChapterStatusColor(status: NovelChapterStatus): Color = when (status) {
    NovelChapterStatus.UNWRITTEN -> NovelTextTertiary
    NovelChapterStatus.DRAFT -> NovelAccent
    NovelChapterStatus.POLISHING -> NovelWarning
    NovelChapterStatus.COMPLETED -> NovelSuccess
}
