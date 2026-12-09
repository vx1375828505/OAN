package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.data.db.AppDatabase
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-task-board] 任务栏第一版：助理派给子代理的活，一张卡一件事。
 *
 * 每张卡回答五个问题里的四个——谁做、做什么、领了什么料、写到哪、结果；
 * 「验收点」软件里还没有记录来源，这一版不显示（见 [TaskBoard] 类注释）。
 *
 * 数据只读 `agent_tasks` + `agent_events`（S0 起就在双写），不新建存储、不改表结构。
 * 只看不改：取消/续跑这些动作仍归助理（12-09 定稿「生命周期归助理」）。
 */
@Composable
fun NovelTaskBoardScreen(
    onBack: () -> Unit,
    /** 跳到子代理那次运行的过程记录。 */
    onOpenTranscript: (String) -> Unit,
    /** [T-assistant-carry-over] 回到派这件活的那段对话，让助理接着做。 */
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cards by remember { mutableStateOf<List<TaskBoard.Card>>(emptyList()) }
    var carryOver by remember { mutableStateOf<List<TaskBoard.Card>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    suspend fun load() {
        isLoading = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val dao = AppDatabase.getInstance(context.applicationContext).agentRuntimeDao()
                val tasks = dao.recentTasks(TaskBoard.DEFAULT_LIMIT)
                val grants = if (tasks.isEmpty()) emptyList()
                else dao.eventsOfType(TaskBoard.EVENT_GRANT, tasks.map { it.id })
                TaskBoard.cards(tasks, grants)
            }
        }
        cards = result.getOrDefault(emptyList())
        carryOver = TaskBoard.carryOver(cards, startOfTodayMillis())
        loadError = result.exceptionOrNull()?.let { it.message ?: it.toString() }
        isLoading = false
    }

    LaunchedEffect(Unit) { load() }

    SettingsScaffold(
        title = stringResource(R.string.novel_tasks_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = { scope.launch { load() } }) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.novel_tasks_refresh))
            }
        },
    ) {
        when {
            isLoading && cards.isEmpty() -> NovelLoadingState(label = stringResource(R.string.novel_workspace_loading))
            loadError != null -> NovelEmptyState(
                title = stringResource(R.string.novel_tasks_error_title),
                body = loadError.orEmpty(),
            )
            cards.isEmpty() -> NovelEmptyState(
                title = stringResource(R.string.novel_tasks_empty_title),
                body = stringResource(R.string.novel_tasks_empty_body),
            )
            else -> {
            // [T-assistant-carry-over] 跨天接续：今天之前没做完的活放最上面，带「回到那段对话」。
            if (carryOver.isNotEmpty()) {
                NovelGlassSection(
                    header = stringResource(R.string.novel_tasks_carry_over_section),
                    footer = stringResource(R.string.novel_tasks_carry_over_footer),
                ) {
                    carryOver.forEachIndexed { index, card ->
                        TaskCardRow(
                            card = card,
                            expanded = expanded["c:" + card.taskId] == true,
                            onToggle = { expanded["c:" + card.taskId] = expanded["c:" + card.taskId] != true },
                            onOpenTranscript = onOpenTranscript,
                            onOpenSession = onOpenSession,
                        )
                        if (index != carryOver.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = NovelRhythm.dividerInset),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                }
            }
            NovelGlassSection(
                header = stringResource(R.string.novel_tasks_section),
                footer = stringResource(R.string.novel_tasks_footer),
            ) {
                cards.forEachIndexed { index, card ->
                    TaskCardRow(
                        card = card,
                        expanded = expanded[card.taskId] == true,
                        onToggle = { expanded[card.taskId] = expanded[card.taskId] != true },
                        onOpenTranscript = onOpenTranscript,
                        onOpenSession = null,
                    )
                    if (index != cards.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = NovelRhythm.dividerInset),
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                    }
                }
            }
            }
        }
    }
}

/** 本地时区今天零点（跨天接续的分界线）。 */
internal fun startOfTodayMillis(): Long = java.util.Calendar.getInstance().apply {
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

@Composable
private fun TaskCardRow(
    card: TaskBoard.Card,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenTranscript: (String) -> Unit,
    /** 非空时显示「回到那段对话」（跨天接续区用）。 */
    onOpenSession: ((String) -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 第一行：做什么 + 状态
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = card.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = NovelTextPrimary,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = statusLabel(card.status),
                style = MaterialTheme.typography.labelSmall,
                color = statusColor(card.status),
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        // 第二行：谁做 · 什么时候派的
        Text(
            text = stringResource(
                R.string.novel_tasks_who_when,
                card.agentName ?: stringResource(R.string.novel_tasks_default_agent),
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(card.createdAt)),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = NovelTextSecondary,
        )
        // 领了什么料 / 写到哪
        LabeledLine(
            label = stringResource(R.string.novel_tasks_claim),
            value = when {
                !card.grantKnown -> stringResource(R.string.novel_tasks_no_record)
                card.claimPaths.isEmpty() -> stringResource(R.string.novel_tasks_claim_none)
                expanded -> card.claimPaths.joinToString("\n")
                else -> stringResource(R.string.novel_tasks_count, card.claimPaths.size)
            },
        )
        LabeledLine(
            label = stringResource(R.string.novel_tasks_write),
            value = when {
                !card.grantKnown -> stringResource(R.string.novel_tasks_no_record)
                card.writePaths.isEmpty() -> stringResource(R.string.novel_tasks_read_only)
                else -> card.writePaths.joinToString(if (expanded) "\n" else ", ")
            },
        )
        // 结果：收起时一行预览，展开看全文
        val result = if (expanded) card.result else card.resultPreview
        if (result != null) {
            if (expanded) {
                SelectionContainer {
                    // [T-novel-xuanzhi] 展开结果时打字机 + 朱砂笔尖播一次（长文压在 1.5 秒内），播完是普通文字。
                    NovelTypewriterText(
                        text = result,
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelTextPrimary,
                    )
                }
            } else {
                Text(
                    text = result,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val runSession = card.runSessionId
        val parentSession = card.parentSessionId
        Row {
            if (onOpenSession != null && parentSession != null) {
                TextButton(onClick = { onOpenSession(parentSession) }) {
                    Text(stringResource(R.string.novel_tasks_continue))
                }
            }
            if (expanded && runSession != null) {
                TextButton(onClick = { onOpenTranscript(runSession) }) {
                    Text(stringResource(R.string.novel_tasks_open_transcript))
                }
            }
        }
    }
}

@Composable
private fun LabeledLine(label: String, value: String) {
    Row {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = NovelTextTertiary,
            modifier = Modifier.padding(end = 6.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            color = NovelTextSecondary,
        )
    }
}

@Composable
private fun statusLabel(s: TaskBoard.Status): String = stringResource(
    when (s) {
        TaskBoard.Status.PENDING -> R.string.novel_tasks_status_pending
        TaskBoard.Status.RUNNING -> R.string.novel_tasks_status_running
        TaskBoard.Status.DONE -> R.string.novel_tasks_status_done
        TaskBoard.Status.FAILED -> R.string.novel_tasks_status_failed
        TaskBoard.Status.CANCELLED -> R.string.novel_tasks_status_cancelled
        TaskBoard.Status.TIMEOUT -> R.string.novel_tasks_status_timeout
        TaskBoard.Status.UNKNOWN -> R.string.novel_tasks_status_unknown
    },
)

@Composable
private fun statusColor(s: TaskBoard.Status): Color = when (s) {
    TaskBoard.Status.RUNNING, TaskBoard.Status.PENDING -> NovelAccent
    TaskBoard.Status.DONE -> NovelTextSecondary
    TaskBoard.Status.FAILED, TaskBoard.Status.TIMEOUT -> MaterialTheme.colorScheme.error
    TaskBoard.Status.CANCELLED, TaskBoard.Status.UNKNOWN -> NovelTextTertiary
}
