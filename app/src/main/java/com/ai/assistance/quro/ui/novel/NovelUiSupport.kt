package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelChapterStatus
import com.ai.assistance.quro.ui.components.MinisMenu
import com.ai.assistance.quro.ui.settings.SettingsRow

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
        // [T-novel-bookshelf] 空页先画一笔墨圈，再出标题：空白页也该像这本软件的一页纸，而不是一行提示。
        NovelEnsoMark()
        Spacer(Modifier.height(16.dp))
        // [T-novel-serif] 空状态标题走衬线 + 虚化聚焦：这是用户进来第一眼看到的那句话，
        // 值得给一次入场动效（只播一次，见 NovelMotion 的说明）。
        NovelSerifTitle(
            text = title,
            size = MaterialTheme.typography.titleMedium.fontSize,
            color = NovelTextPrimary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = NovelTextSecondary,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            // [T-novel-bookshelf] 空页唯一能做的事给一颗实心朱砂按钮，比一行文字链接好找
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(50),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
            ) {
                Text(actionLabel)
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

/**
 * 行内「⋯」菜单的一项。[destructive] 只影响文字配色（危险色），不做二次确认——
 * 确认由调用方在 [onClick] 里弹 [NovelConfirmDialog]。
 */
class NovelActionEntry(
    val label: String,
    val onClick: () -> Unit,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
)

/**
 * 列表行尾的操作按钮（MoreVert + [MinisMenu]，与计划任务页同一套弹层）。
 *
 * 目录页的章节行 / 卷行、工作台的作品行共用；菜单项由调用方按当前数据状态拼出来，
 * 这里不猜业务（比如「只有一卷时不给上移」由调用方用 [NovelActionEntry.enabled] 表达）。
 */
@Composable
fun NovelActionsMenu(
    entries: List<NovelActionEntry>,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(entries) { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = contentDescription,
                tint = NovelTextSecondary,
            )
        }
        MinisMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            entries.forEach { entry ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = entry.label,
                            color = if (entry.destructive) NovelDanger else NovelTextPrimary,
                        )
                    },
                    enabled = entry.enabled,
                    onClick = {
                        expanded = false
                        entry.onClick()
                    },
                )
            }
        }
    }
}

/**
 * 删除类操作的确认对话框（删作品会级联删卷与章节，删卷级联删章节，故必须确认）。
 * [body] 由调用方填入具体数量，不写「确定吗」这种不含信息的话。
 */
@Composable
fun NovelConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    cancelLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    errorMessage: String? = null,
    /**
     * [T-novel-ui-polish] 确认键是不是「危险动作」：删除用朱红警示色；
     * 「去绑定」「下载并开启」这类正常动作用朱砂强调色，不该看着像要删东西。
     */
    destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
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
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(
                    confirmLabel,
                    color = (if (destructive) NovelDanger else NovelAccent)
                        .copy(alpha = if (confirmEnabled) 1f else 0.38f),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(cancelLabel)
            }
        },
    )
}

/**
 * 章节状态徽标（点即改）：目录页与编辑器底栏共用。
 * 写库走 `NovelRepository.setChapterStatus`，允许任意方向流转（人工纠偏）。
 */
@Composable
fun NovelStatusChip(
    status: NovelChapterStatus,
    menuDescription: String,
    onSelect: (NovelChapterStatus) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(status) { mutableStateOf(false) }
    val color = novelChapterStatusColor(status)
    Box(modifier) {
        Row(
            modifier = Modifier
                .clickable { expanded = true }
                .semantics { contentDescription = menuDescription },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(color, CircleShape),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = novelChapterStatusLabel(status),
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
        MinisMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            NovelChapterStatus.entries.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(stringResource(R.string.novel_status_set_to, novelChapterStatusLabel(item)))
                    },
                    enabled = item != status,
                    onClick = {
                        expanded = false
                        onSelect(item)
                    },
                )
            }
        }
    }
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

/**
 * [T-novel-session-binding] 会话选择器：把作品绑到一个已有聊天会话上。
 *
 * 只列最近 30 个非子会话，够用且不用分页；选中即绑定，绑定失败把错误显示在对话框里，
 * 不关窗——用户能看清为什么失败再重选。
 */
@Composable
fun NovelSessionPickerDialog(
    title: String,
    choices: List<Pair<String, String>>,
    isLoading: Boolean,
    errorMessage: String?,
    cancelLabel: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.heightIn(max = 320.dp)) {
                when {
                    isLoading -> NovelLoadingState(label = null)
                    choices.isEmpty() -> Text(
                        text = stringResource(R.string.novel_session_picker_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelTextSecondary,
                    )
                    else -> Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        choices.forEach { (sessionId, label) ->
                            SettingsRow(
                                title = label,
                                onClick = { onPick(sessionId) },
                                showDivider = false,
                            )
                        }
                    }
                }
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
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(cancelLabel) }
        },
    )
}
