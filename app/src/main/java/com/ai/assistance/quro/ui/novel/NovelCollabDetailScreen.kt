package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.agent.runtime.AgentEventEntity
import com.ai.assistance.quro.agent.runtime.CollabInbox
import com.ai.assistance.quro.agent.runtime.CollabLog
import com.ai.assistance.quro.agent.runtime.CollabToolEdit
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.data.db.AppDatabase
import com.ai.assistance.quro.ui.settings.SettingsScaffold
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * [T-collab-feed] 协作动态里点开一张卡：这件活的概况 + 总管和子代理之间的原话往来 + 用户留言。
 *
 * 原话全部来自系统自动记录（子代理的隐藏子会话 + 事件表），见 [CollabLog]。
 * 留言写进事件表，总管那段对话下次拼系统提示时由 [CollabInbox] 带过去。
 */
@Composable
fun NovelCollabDetailScreen(
    taskId: String,
    onBack: () -> Unit,
    /** 看子代理完整的过程（含工具调用）。 */
    onOpenTranscript: (String) -> Unit,
    /** 回到派这件活的那段对话。 */
    onOpenSession: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var card by remember { mutableStateOf<TaskBoard.Card?>(null) }
    var lines by remember { mutableStateOf<List<CollabLog.Line>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var noteText by remember { mutableStateOf("") }
    var noteError by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    // [T-collab-tool-edit] 手动加减工具
    var canEditTools by remember { mutableStateOf(false) }
    var toolOptions by remember { mutableStateOf<List<CollabToolEdit.Option>?>(null) }
    var toolSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var toolEditError by remember { mutableStateOf<String?>(null) }
    var savingTools by remember { mutableStateOf(false) }

    suspend fun load() {
        isLoading = true
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val dao = AppDatabase.getInstance(context.applicationContext).agentRuntimeDao()
                val task = dao.task(taskId) ?: return@runCatching null
                // [T-resume-keeps-tools] 同一次派活的各行（续跑过会有几行），按派活那次工具调用认；
                // 事件只取这几行的，别把同一段对话里别的活的记录混进来。
                val key = TaskBoard.delegationKey(task)
                val rows = (
                    task.parentSessionId?.let { dao.tasksOfParent(it, 200) }.orEmpty()
                        .filter { TaskBoard.delegationKey(it) == key } + task
                    ).distinctBy { it.id }
                val events = dao.eventsOfTypes(TaskBoard.CARD_EVENT_TYPES, rows.map { it.id })
                val c = TaskBoard.latestPerTask(TaskBoard.cards(rows, events)).firstOrNull()
                val repo = (context.applicationContext as? MinisApp)?.chatRepositoryOrNull
                val msgs = task.runSessionId?.let { sid ->
                    repo?.loadMessages(sid)?.map { CollabLog.Msg(it.role, it.partsJson, it.createdAt) }
                }.orEmpty()
                c to CollabLog.exchange(msgs, events)
            }
        }
        canEditTools = CollabToolEdit.canEdit(taskId)
        result.onSuccess { pair ->
            card = pair?.first
            lines = pair?.second.orEmpty()
            loadError = null
        }.onFailure { loadError = it.message ?: it.toString() }
        isLoading = false
    }

    suspend fun sendNote() {
        val c = card ?: return
        val text = noteText.trim()
        if (text.isEmpty()) return
        sending = true
        val r = withContext(Dispatchers.IO) {
            runCatching {
                AppDatabase.getInstance(context.applicationContext).agentRuntimeDao().insertEvent(
                    AgentEventEntity(
                        id = UUID.randomUUID().toString(),
                        taskId = c.taskId,
                        correlationId = c.correlationId,
                        type = TaskBoard.EVENT_USER_NOTE,
                        payloadJson = JSONObject().put("text", text).toString(),
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
        sending = false
        r.onSuccess {
            noteText = ""
            noteError = null
            // 让总管那段对话下次回话时看到这句留言。
            c.parentSessionId?.let { CollabInbox.refresh(context, it) }
            load()
        }.onFailure { noteError = it.message ?: it.toString() }
    }

    suspend fun saveTools() {
        val c = card ?: return
        savingTools = true
        val ok = withContext(Dispatchers.IO) {
            runCatching { CollabToolEdit.apply(context, c, toolSelection.toList()) }.getOrDefault(false)
        }
        savingTools = false
        toolOptions = null
        toolEditError = if (ok) null else context.getString(R.string.novel_collab_edit_failed)
        load()
    }

    LaunchedEffect(taskId) { load() }

    toolOptions?.let { options ->
        AlertDialog(
            onDismissRequest = { if (!savingTools) toolOptions = null },
            title = { Text(stringResource(R.string.novel_collab_edit_title)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.novel_collab_edit_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = NovelTextSecondary,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    if (options.isEmpty()) {
                        Text(
                            text = stringResource(R.string.novel_collab_edit_none),
                            style = MaterialTheme.typography.bodySmall,
                            color = NovelTextSecondary,
                        )
                    }
                    options.forEach { o ->
                        val checked = o.id in toolSelection
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { on ->
                                    toolSelection = if (on) toolSelection + o.id else toolSelection - o.id
                                },
                            )
                            Text(
                                text = o.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = NovelTextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = stringResource(
                                    when (o.kind) {
                                        CollabToolEdit.Kind.SKILL -> R.string.novel_collab_kind_skill
                                        CollabToolEdit.Kind.MCP -> R.string.novel_collab_kind_mcp
                                        CollabToolEdit.Kind.BROWSER -> R.string.novel_collab_kind_browser
                                    },
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = NovelTextTertiary,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { scope.launch { saveTools() } }, enabled = !savingTools) {
                    Text(stringResource(R.string.novel_collab_edit_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { toolOptions = null }, enabled = !savingTools) {
                    Text(stringResource(R.string.novel_collab_edit_cancel))
                }
            },
        )
    }

    SettingsScaffold(
        title = stringResource(R.string.novel_collab_detail_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = { scope.launch { load() } }) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.novel_tasks_refresh))
            }
        },
    ) {
        val c = card
        when {
            isLoading && c == null -> NovelLoadingState(label = stringResource(R.string.novel_workspace_loading))
            loadError != null -> NovelEmptyState(
                title = stringResource(R.string.novel_tasks_error_title),
                body = loadError.orEmpty(),
            )
            c == null -> NovelEmptyState(
                title = stringResource(R.string.novel_collab_detail_title),
                body = stringResource(R.string.novel_collab_not_found),
            )
            else -> {
                val agentName = c.agentName ?: stringResource(R.string.novel_tasks_default_agent)
                // 概况：做什么、状态、谁、工具、领料、写到、总管的一句话
                NovelGlassSection(header = null) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = c.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = NovelTextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = boardStateLabel(c.boardState),
                                style = MaterialTheme.typography.labelMedium,
                                color = boardStateColor(c.boardState),
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Text(
                            text = stringResource(
                                R.string.novel_tasks_who_when,
                                agentName,
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.createdAt)),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = NovelTextSecondary,
                        )
                        c.summary?.let { LabeledLine(label = stringResource(R.string.novel_collab_summary), value = it) }
                        LabeledLine(label = stringResource(R.string.novel_collab_tools), value = toolsLine(c))
                        // [T-collab-tool-edit] 子代理还在干活时，可以自己给它加减工具。
                        if (canEditTools && c.boardState == TaskBoard.BoardState.RUNNING) {
                            TextButton(onClick = {
                                val opts = CollabToolEdit.options(context)
                                // 现有的工具哪怕不在可选清单里（比如设置里刚关了浏览器）也列出来，好让你取消勾选。
                                val missing = c.tools.filter { t -> opts.none { it.id == t } }
                                    .map { CollabToolEdit.Option(it, it, CollabToolEdit.Kind.SKILL) }
                                toolSelection = c.tools.toSet()
                                toolEditError = null
                                toolOptions = missing + opts
                            }) {
                                Text(stringResource(R.string.novel_collab_edit_tools))
                            }
                        }
                        toolEditError?.let {
                            Text(text = it, style = MaterialTheme.typography.bodySmall, color = NovelWarning)
                        }
                        LabeledLine(
                            label = stringResource(R.string.novel_tasks_claim),
                            value = when {
                                !c.grantKnown -> stringResource(R.string.novel_tasks_no_record)
                                c.claimPaths.isEmpty() -> stringResource(R.string.novel_tasks_claim_none)
                                else -> c.claimPaths.joinToString(stringResource(R.string.novel_list_separator)) { it.substringAfterLast('/') }
                            },
                        )
                        // [T-subagent-acceptance] 验收点：一条一行，旧任务（没记录）不显示这一栏。
                        if (c.grantKnown) {
                            LabeledLine(
                                label = stringResource(R.string.novel_tasks_acceptance),
                                value = if (c.acceptance.isEmpty()) stringResource(R.string.novel_tasks_acceptance_none)
                                else c.acceptance.mapIndexed { i, a -> "${i + 1}. $a" }.joinToString("\n"),
                            )
                        }
                        LabeledLine(
                            label = stringResource(R.string.novel_tasks_write),
                            value = when {
                                !c.grantKnown -> stringResource(R.string.novel_tasks_no_record)
                                c.writePaths.isEmpty() -> stringResource(R.string.novel_tasks_read_only)
                                else -> c.writePaths.joinToString(stringResource(R.string.novel_list_separator))
                            },
                        )
                        Row {
                            c.runSessionId?.let { sid ->
                                TextButton(onClick = { onOpenTranscript(sid) }) {
                                    Text(stringResource(R.string.novel_tasks_open_transcript))
                                }
                            }
                            c.parentSessionId?.let { sid ->
                                TextButton(onClick = { onOpenSession(sid) }) {
                                    Text(stringResource(R.string.novel_tasks_continue))
                                }
                            }
                        }
                    }
                }

                // 原话往来
                NovelGlassSection(
                    header = stringResource(R.string.novel_collab_exchange_section),
                    footer = stringResource(R.string.novel_collab_exchange_footer),
                ) {
                    if (lines.isEmpty()) {
                        Text(
                            text = stringResource(R.string.novel_collab_exchange_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = NovelTextSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    } else {
                        SelectionContainer {
                            Column {
                                // [T-novel-xuanzhi-fix] 第一批「打字机 + 朱砂笔尖」在任务栏改成协作动态时丢了：
                                // 接回到这件活做完后子代理的最后一段回话（也就是交上来的结果）。
                                val resultIndex = if (card?.boardState == TaskBoard.BoardState.DONE) {
                                    lines.indexOfLast {
                                        it.speaker == CollabLog.Speaker.AGENT && it.kind == CollabLog.Kind.TEXT && it.text.isNotEmpty()
                                    }
                                } else {
                                    -1
                                }
                                lines.forEachIndexed { index, line ->
                                    ExchangeLine(line = line, agentName = agentName, typewriter = index == resultIndex)
                                    if (index != lines.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(start = 16.dp),
                                            thickness = 0.5.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 留言
                NovelGlassSection(
                    header = stringResource(R.string.novel_collab_note_section),
                    footer = stringResource(R.string.novel_collab_note_footer),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = noteText,
                            onValueChange = { noteText = it },
                            placeholder = { Text(stringResource(R.string.novel_collab_note_hint)) },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        noteError?.let {
                            Text(
                                text = stringResource(R.string.novel_collab_note_failed, it),
                                style = MaterialTheme.typography.bodySmall,
                                color = NovelWarning,
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(
                                onClick = { scope.launch { sendNote() } },
                                enabled = !sending && noteText.isNotBlank(),
                            ) {
                                Text(stringResource(R.string.novel_collab_note_send))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExchangeLine(line: CollabLog.Line, agentName: String, typewriter: Boolean = false) {
    val who = when (line.speaker) {
        CollabLog.Speaker.SUPERVISOR -> stringResource(R.string.novel_collab_speaker_supervisor)
        CollabLog.Speaker.AGENT -> agentName
        CollabLog.Speaker.USER -> stringResource(R.string.novel_collab_speaker_user)
    }
    val whoColor = when (line.speaker) {
        CollabLog.Speaker.SUPERVISOR -> NovelAccent
        CollabLog.Speaker.AGENT -> NovelTextPrimary
        CollabLog.Speaker.USER -> NovelSuccess
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = who,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = whoColor,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(line.at)),
                style = MaterialTheme.typography.labelSmall,
                color = NovelTextTertiary,
            )
        }
        // [T-subagent-tool-request] 申请 / 批准工具单独成行，一眼看出要了什么、给了什么。
        when (line.kind) {
            CollabLog.Kind.TOOL_REQUEST -> Text(
                text = stringResource(R.string.novel_collab_tool_request, line.items.joinToString(stringResource(R.string.novel_list_separator))),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = NovelAccent,
            )
            CollabLog.Kind.TOOL_GRANT -> Text(
                text = stringResource(R.string.novel_collab_tool_grant, line.items.joinToString(stringResource(R.string.novel_list_separator))),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = NovelSuccess,
            )
            CollabLog.Kind.TOOL_REVOKE -> Text(
                text = stringResource(R.string.novel_collab_tool_revoke, line.items.joinToString(stringResource(R.string.novel_list_separator))),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = NovelWarning,
            )
            CollabLog.Kind.TEXT -> Unit
        }
        if (line.text.isNotEmpty()) {
            if (typewriter) {
                NovelTypewriterText(
                    text = line.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextPrimary,
                )
            } else {
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextPrimary,
                )
            }
        }
    }
}
