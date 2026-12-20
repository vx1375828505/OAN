package com.ai.assistance.quro.ui.novel

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.agent.jobs.AgentJobRegistry
import com.ai.assistance.quro.agent.runtime.DeliveryReceipt
import com.ai.assistance.quro.agent.runtime.TaskBoard
import com.ai.assistance.quro.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val RECEIPT_PREFS = "subagent_delivery_receipts"
private const val KEY_DISMISSED_PREFIX = "dismissed_"
private const val LOOKBACK_TASKS = 40

/**
 * 在派活的原主会话顶部（标题栏下方）展示单次交付回执。
 *
 * 刻意只做**可见留痕**：
 * - 不向主会话历史插入伪造消息，不唤醒主 Agent，不自动再派活。
 * - 只读取 `parentSessionId == sessionId` 的终态任务，按任务去重。
 * - 点击「查看子会话」直接回到原子会话，点击「任务详情」打开对应协作详情页。
 */
@Composable
fun SubAgentDeliveryReceiptOverlay(
    sessionId: String,
    onOpenChildSession: (String) -> Unit,
    onOpenTaskDetail: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sessionId.isBlank() || sessionId.startsWith("__new__")) return

    val context = LocalContext.current
    val prefs = remember(context) {
        context.applicationContext.getSharedPreferences(RECEIPT_PREFS, Context.MODE_PRIVATE)
    }
    var receipts by remember(sessionId) { mutableStateOf<List<DeliveryReceipt.Receipt>>(emptyList()) }
    var dismissedIds by remember(sessionId) {
        mutableStateOf(loadDismissed(prefs, sessionId))
    }
    var showAllExpanded by remember(sessionId) { mutableStateOf(false) }
    var reloadTick by remember(sessionId) { mutableIntStateOf(0) }

    // 监听当前进程内子任务完成事件，实时刷新当前主会话的回执列表。
    LaunchedEffect(sessionId) {
        AgentJobRegistry.completions.collect {
            reloadTick += 1
        }
    }

    LaunchedEffect(sessionId, reloadTick) {
        receipts = withContext(Dispatchers.IO) {
            runCatching {
                val dao = AppDatabase.getInstance(context.applicationContext).agentRuntimeDao()
                val tasks = dao.tasksOfParent(sessionId, LOOKBACK_TASKS)
                if (tasks.isEmpty()) {
                    emptyList()
                } else {
                    val events = dao.eventsOfTypes(
                        types = TaskBoard.CARD_EVENT_TYPES + DeliveryReceipt.EVENT_TYPE,
                        taskIds = tasks.map { it.id },
                    )
                    DeliveryReceipt.forParentSession(sessionId, tasks, events)
                }
            }.getOrDefault(emptyList())
        }
    }

    if (receipts.isEmpty()) return

    val unseen = remember(receipts, dismissedIds) {
        DeliveryReceipt.unseen(receipts, dismissedIds)
    }

    fun dismiss(taskId: String) {
        val next = dismissedIds + taskId
        dismissedIds = next
        saveDismissed(prefs, sessionId, next)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 有未收起的新回执时默认只展示最新一条，避免多条回执遮挡对话。
        val activeReceipt = unseen.firstOrNull()
        AnimatedVisibility(
            visible = activeReceipt != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            activeReceipt?.let { receipt ->
                DeliveryReceiptCard(
                    receipt = receipt,
                    extraCount = (unseen.size - 1).coerceAtLeast(0),
                    onOpenChildSession = onOpenChildSession,
                    onOpenTaskDetail = onOpenTaskDetail,
                    onDismiss = { dismiss(receipt.taskId) },
                )
            }
        }

        // 所有回执都收起后，保留一条轻量留痕入口，刷新/重启仍可点开查看原任务与子会话。
        if (activeReceipt == null && receipts.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .align(Alignment.End)
                    .clickable { showAllExpanded = !showAllExpanded },
            ) {
                Text(
                    text = if (showAllExpanded) "收起回执" else "交付回执 · ${receipts.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            if (showAllExpanded) {
                receipts.take(5).forEach { receipt ->
                    DeliveryReceiptCard(
                        receipt = receipt,
                        extraCount = 0,
                        onOpenChildSession = onOpenChildSession,
                        onOpenTaskDetail = onOpenTaskDetail,
                        onDismiss = { showAllExpanded = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun DeliveryReceiptCard(
    receipt: DeliveryReceipt.Receipt,
    extraCount: Int,
    onOpenChildSession: (String) -> Unit,
    onOpenTaskDetail: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val stateColor = when (receipt.state) {
        DeliveryReceipt.DeliveryState.COMPLETED -> Color(0xFF2E7D32)
        DeliveryReceipt.DeliveryState.FAILED,
        DeliveryReceipt.DeliveryState.TIMEOUT,
        -> MaterialTheme.colorScheme.error
        DeliveryReceipt.DeliveryState.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenTaskDetail(receipt.taskId) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "子会话回执",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = receipt.stateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = stateColor,
                )
                receipt.draftLabel?.let { draftLabel ->
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = draftLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (receipt.draftNotice == DeliveryReceipt.DraftNotice.PENDING_DRAFT) {
                            Color(0xFFB26A00)
                        } else {
                            Color(0xFF2E7D32)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (extraCount > 0) {
                    Text(
                        text = "另 $extraCount 条",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "收起回执",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = receipt.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 8.dp),
            )

            receipt.resultSummary?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onOpenTaskDetail(receipt.taskId) }) {
                    Text(text = "任务详情", style = MaterialTheme.typography.labelMedium)
                }
                receipt.runSessionId?.let { childSessionId ->
                    TextButton(onClick = { onOpenChildSession(childSessionId) }) {
                        Text(text = "查看子会话", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

private fun loadDismissed(prefs: android.content.SharedPreferences, sessionId: String): Set<String> =
    prefs.getStringSet(KEY_DISMISSED_PREFIX + sessionId, emptySet())?.toSet().orEmpty()

private fun saveDismissed(
    prefs: android.content.SharedPreferences,
    sessionId: String,
    ids: Set<String>,
) {
    prefs.edit().putStringSet(KEY_DISMISSED_PREFIX + sessionId, ids).apply()
}
