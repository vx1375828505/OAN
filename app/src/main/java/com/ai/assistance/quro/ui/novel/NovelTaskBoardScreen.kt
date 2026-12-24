package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
 * [T-collab-feed] 协作动态（原「任务栏」，主人 12-10 改名并改成独立板块，从首页进入）。
 *
 * 总管派给子代理的每件活一张卡：谁在做、做什么、给了哪些工具、一句话状态；
 * 状态只分「进行中 / 等你 / 卡住 / 完成」。点开卡片看总管和子代理之间的原话往来
 * （[NovelCollabDetailScreen]）。
 *
 * 记录全部由系统自动来：派活与结果在 `agent_tasks`，授权、总管补的一句话、用户留言在
 * `agent_events`，原话在子代理的隐藏子会话里。AI 只补那一句话（`collab_note`）。
 * 要用户拍板的提问不放这里，照常在和总管的对话里弹出来；这里只标一个「等你」。
 */
@Composable
fun NovelTaskBoardScreen(
    onBack: () -> Unit,
    /** 点卡片：看这件活的原话往来。 */
    onOpenCard: (String) -> Unit,
    /** [T-assistant-carry-over] 回到派这件活的那段对话，让总管接着做。 */
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cards by remember { mutableStateOf<List<TaskBoard.Card>>(emptyList()) }
    var carryOver by remember { mutableStateOf<List<TaskBoard.Card>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        isLoading = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val dao = AppDatabase.getInstance(context.applicationContext).agentRuntimeDao()
                val tasks = dao.recentTasks(TaskBoard.DEFAULT_LIMIT)
                val events = if (tasks.isEmpty()) emptyList()
                else dao.eventsOfTypes(TaskBoard.CARD_EVENT_TYPES, tasks.map { it.id })
                TaskBoard.latestPerTask(TaskBoard.cards(tasks, events))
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
            isLoading && cards.isEmpty() -> NovelSkeletonList(rows = 4, cover = false)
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
                            CollabCardRow(card = card, onOpen = { onOpenCard(card.taskId) }, onOpenSession = onOpenSession)
                            if (index != carryOver.lastIndex) CardDivider()
                        }
                    }
                }
                NovelGlassSection(
                    header = stringResource(R.string.novel_tasks_section),
                    footer = stringResource(R.string.novel_tasks_footer),
                ) {
                    cards.forEachIndexed { index, card ->
                        NovelStaggerReveal(index = index.coerceAtMost(8)) {
                            CollabCardRow(card = card, onOpen = { onOpenCard(card.taskId) }, onOpenSession = null)
                        }
                        if (index != cards.lastIndex) CardDivider()
                    }
                }
            }
        }
    }
}

/**
 * [T-novel-xuanzhi-2] 这次打开软件以来，每件活上一次在协作动态里显示的状态。
 *
 * 只为发现「进行中 / 等你 / 卡住 → 完成」好播一次落定动画；只在内存里，杀掉软件就清空
 * （重开后第一次看到的完成卡不播，不会把一屏旧卡全部重播一遍）。
 */
internal object NovelCollabSeen {
    private val last = java.util.concurrent.ConcurrentHashMap<String, TaskBoard.BoardState>()

    /** 记下这次看到的状态，返回上一次的（第一次看到返回 null）。 */
    fun swap(taskId: String, now: TaskBoard.BoardState): TaskBoard.BoardState? = last.put(taskId, now)
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = NovelRhythm.dividerInset),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

/** 本地时区今天零点（跨天接续的分界线）。 */
internal fun startOfTodayMillis(): Long = java.util.Calendar.getInstance().apply {
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

@Composable
private fun CollabCardRow(
    card: TaskBoard.Card,
    onOpen: () -> Unit,
    /** 非空时显示「回到那段对话」（跨天接续区用）。 */
    onOpenSession: ((String) -> Unit)?,
) {
    // [T-novel-polish] 第四批：点卡片轻点一下，和书架、目录行同一手感。
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                onOpen()
            }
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // [T-novel-xuanzhi-2] 第二批 ④：上次看还没完、这次看已完成 → 旧状态收起，对勾画出来再转正。
            val settleFrom = remember(card.taskId, card.boardState) {
                NovelCollabSeen.swap(card.taskId, card.boardState)
                    ?.takeIf { it != TaskBoard.BoardState.DONE && card.boardState == TaskBoard.BoardState.DONE }
            }
            val postNotice = LocalNotice.current
            val currentLabel = boardStateLabel(card.boardState)
            LaunchedEffect(card.taskId, settleFrom) {
                if (settleFrom != null) postNotice("${card.title} · $currentLabel")
            }
            NovelStateSettle(
                oldLabel = settleFrom?.let { boardStateLabel(it) }.orEmpty(),
                newLabel = currentLabel,
                oldColor = settleFrom?.let { boardStateColor(it) } ?: NovelTextSecondary,
                newColor = boardStateColor(card.boardState),
                play = settleFrom != null,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        // 第二行：谁在做 · 什么时候派的
        Text(
            text = stringResource(
                R.string.novel_tasks_who_when,
                card.agentName ?: stringResource(R.string.novel_tasks_default_agent),
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(card.createdAt)),
            ),
            style = MaterialTheme.typography.labelSmall,
            color = NovelTextSecondary,
        )
        // 做到哪了：总管补的一句话优先，没有就用结果开头
        (card.summary ?: card.resultPreview)?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = if (card.summary != null) NovelTextPrimary else NovelTextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LabeledLine(label = stringResource(R.string.novel_collab_tools), value = toolsLine(card))
        if (card.userNoteCount > 0) {
            Text(
                text = stringResource(R.string.novel_collab_note_count, card.userNoteCount),
                style = MaterialTheme.typography.labelSmall,
                color = NovelTextTertiary,
            )
        }
        val parentSession = card.parentSessionId
        if (onOpenSession != null && parentSession != null) {
            TextButton(onClick = { onOpenSession(parentSession) }) {
                Text(stringResource(R.string.novel_tasks_continue))
            }
        }
    }
}

/** 工具那一行：没有授权记录（老任务）、没给工具、给了哪些。 */
@Composable
internal fun toolsLine(card: TaskBoard.Card): String = when {
    !card.grantKnown -> stringResource(R.string.novel_tasks_no_record)
    card.tools.isEmpty() -> stringResource(R.string.novel_collab_tools_none)
    else -> card.tools.joinToString(stringResource(R.string.novel_list_separator))
}

@Composable
internal fun LabeledLine(label: String, value: String) {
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
internal fun boardStateLabel(s: TaskBoard.BoardState): String = stringResource(
    when (s) {
        TaskBoard.BoardState.RUNNING -> R.string.novel_collab_state_running
        TaskBoard.BoardState.WAITING -> R.string.novel_collab_state_waiting
        TaskBoard.BoardState.STUCK -> R.string.novel_collab_state_stuck
        TaskBoard.BoardState.DONE -> R.string.novel_collab_state_done
    },
)

@Composable
internal fun boardStateColor(s: TaskBoard.BoardState): Color = when (s) {
    TaskBoard.BoardState.RUNNING -> NovelTextSecondary
    TaskBoard.BoardState.WAITING -> NovelAccent
    TaskBoard.BoardState.STUCK -> NovelWarning
    TaskBoard.BoardState.DONE -> NovelSuccess
}
