package com.ai.assistance.quro.agent.runtime

import org.json.JSONObject

/**
 * 子会话单次交付回执（纯逻辑层，无 Android / Room 依赖）。
 *
 * 只做**留痕**与跳转信息：
 * - 不自动再派任务、不触发下一 Agent、不自动唤醒主 Agent、不发系统推送。
 * - 只认明确终态（已完成 / 失败 / 已取消 / 已超时），禁止把计划中、进行中或未知状态冒充为成功。
 * - 按 `delegationKey` 与 `taskId` 去重，刷新、重启、重试或续跑都不产生重复成功回执。
 * - 严格按 `parentSessionId` 隔离，两部作品或相邻会话绝不串结果。
 * - 涉及草稿改写时明确区分「待审草稿（未改动正式稿）」与「已确认合入正式稿」。
 */
object DeliveryReceipt {

    /** 事件表里单次交付回执的类型名；复用现有 `agent_events` 表，不做 Room 迁移。 */
    const val EVENT_TYPE = "task.delivery_receipt"

    /** 结果摘要最多展示的字数（单行）。 */
    const val SUMMARY_MAX_CHARS = 120

    /**
     * 确定的终态；刻意不包含 PENDING / RUNNING / UNKNOWN，
     * 防止未完成或未运行测试的任务被展示成交付回执。
     */
    enum class DeliveryState(val wire: String, val label: String) {
        COMPLETED("done", "已完成"),
        FAILED("failed", "失败"),
        CANCELLED("cancelled", "已取消"),
        TIMEOUT("timeout", "已超时"),
    }

    /** 涉及改稿时的状态标注：禁止擅自声称正式稿已改动。 */
    enum class DraftNotice(val label: String?) {
        NONE(null),
        PENDING_DRAFT("待审草稿，未改动正式稿"),
        CONFIRMED_MERGED("已确认合入正式稿"),
    }

    data class Receipt(
        val taskId: String,
        val delegationKey: String,
        val parentSessionId: String,
        val runSessionId: String?,
        val title: String,
        val agentName: String?,
        val state: DeliveryState,
        val draftNotice: DraftNotice,
        val resultSummary: String?,
        val createdAt: Long,
        val finishedAt: Long,
    ) {
        val stateLabel: String get() = state.label
        val draftLabel: String? get() = draftNotice.label
        val eventId: String get() = eventId(taskId)
    }

    /** 确定性事件主键：配合 `OnConflictStrategy.REPLACE`，重试/重启不会写多条回执事件。 */
    fun eventId(taskId: String): String = "delivery_receipt:$taskId"

    fun stateOf(status: TaskBoard.Status): DeliveryState? = when (status) {
        TaskBoard.Status.DONE -> DeliveryState.COMPLETED
        TaskBoard.Status.FAILED -> DeliveryState.FAILED
        TaskBoard.Status.CANCELLED -> DeliveryState.CANCELLED
        TaskBoard.Status.TIMEOUT -> DeliveryState.TIMEOUT
        TaskBoard.Status.PENDING,
        TaskBoard.Status.RUNNING,
        TaskBoard.Status.UNKNOWN,
        -> null
    }

    /** 从单个任务行构造回执（用于终态落库事件）；非终态或无来源主会话时返回 null。 */
    fun fromTaskRow(row: AgentTaskEntity, writePaths: List<String> = emptyList()): Receipt? {
        val parent = row.parentSessionId?.takeIf { it.isNotBlank() } ?: return null
        val state = stateOf(TaskBoard.statusOf(row.state)) ?: return null
        val rawResult = (if (state == DeliveryState.FAILED) row.lastError ?: row.resultText else row.resultText)
            ?.takeIf { it.isNotBlank() }
        val summary = compactSummary(rawResult, state)
        val draftNotice = classifyDraftNotice(writePaths, rawResult, row.summaryLine)
        return Receipt(
            taskId = row.id,
            delegationKey = TaskBoard.delegationKey(row),
            parentSessionId = parent,
            runSessionId = row.runSessionId?.takeIf { it.isNotBlank() },
            title = row.title,
            agentName = row.agentName?.takeIf { it.isNotBlank() },
            state = state,
            draftNotice = draftNotice,
            resultSummary = summary,
            createdAt = row.createdAt,
            finishedAt = row.finishedAt ?: row.updatedAt,
        )
    }

    /** 序列化为 `agent_events` 行（固定主键，保证幂等写入）。 */
    fun toEvent(receipt: Receipt): AgentEventEntity = AgentEventEntity(
        id = eventId(receipt.taskId),
        taskId = receipt.taskId,
        correlationId = receipt.delegationKey,
        type = EVENT_TYPE,
        payloadJson = JSONObject()
            .put("parent_session_id", receipt.parentSessionId)
            .put("run_session_id", receipt.runSessionId ?: JSONObject.NULL)
            .put("title", receipt.title)
            .put("state", receipt.state.wire)
            .put("draft_notice", receipt.draftNotice.name.lowercase())
            .put("summary", receipt.resultSummary ?: JSONObject.NULL)
            .put("finished_at", receipt.finishedAt)
            .toString(),
        createdAt = receipt.finishedAt,
    )

    /**
     * 为指定主会话生成去重后的交付回执列表（按完成时间从新到旧）。
     *
     * 规则：
     * 1. `parentSessionId` 必须精确匹配且非空，绝不混入其他会话或其他作品的任务。
     * 2. 只包含终态任务（`done` / `failed` / `cancelled` / `timeout`）。
     * 3. 同一 `delegationKey`（如重试或续跑）只保留最新那一次交付回执；
     *    两次独立人工派活因 `delegationKey` 不同，会各自保留一条。
     */
    fun forParentSession(
        parentSessionId: String,
        tasks: List<AgentTaskEntity>,
        events: List<AgentEventEntity> = emptyList(),
    ): List<Receipt> {
        if (parentSessionId.isBlank()) return emptyList()
        val scopedTasks = tasks.filter { it.parentSessionId == parentSessionId }
        if (scopedTasks.isEmpty()) return emptyList()

        val cards = TaskBoard.latestPerTask(TaskBoard.cards(scopedTasks, events))
        val taskById = scopedTasks.associateBy { it.id }

        return cards.mapNotNull { card ->
            val state = stateOf(card.status) ?: return@mapNotNull null
            val row = taskById[card.taskId] ?: return@mapNotNull null
            val rawResult = card.result
            Receipt(
                taskId = card.taskId,
                delegationKey = card.correlationId,
                parentSessionId = parentSessionId,
                runSessionId = card.runSessionId?.takeIf { it.isNotBlank() },
                title = card.title,
                agentName = card.agentName,
                state = state,
                draftNotice = classifyDraftNotice(card.writePaths, rawResult, card.summary),
                resultSummary = compactSummary(rawResult, state),
                createdAt = card.createdAt,
                finishedAt = card.finishedAt ?: row.updatedAt,
            )
        }
            .distinctBy { it.delegationKey }
            .distinctBy { it.taskId }
            .sortedWith(compareByDescending<Receipt> { it.finishedAt }.thenByDescending { it.createdAt })
    }

    /** 过滤出尚未在本会话标记查看过的回执，避免重复弹窗。 */
    fun unseen(receipts: List<Receipt>, seenTaskIds: Set<String>): List<Receipt> =
        receipts.filter { it.taskId !in seenTaskIds }

    /** 把结果压成单行简短摘要；失败/取消/超时没有正文时给真实状态说明，不编造成功内容。 */
    internal fun compactSummary(raw: String?, state: DeliveryState): String? {
        val singleLine = raw
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (singleLine != null) {
            return if (singleLine.length <= SUMMARY_MAX_CHARS) {
                singleLine
            } else {
                singleLine.take(SUMMARY_MAX_CHARS) + "…"
            }
        }
        return when (state) {
            DeliveryState.COMPLETED -> null
            DeliveryState.FAILED -> "执行失败，未返回详情"
            DeliveryState.CANCELLED -> "任务已取消"
            DeliveryState.TIMEOUT -> "任务已超时"
        }
    }

    /**
     * 区分待审草稿与已确认合入正式稿：
     * - 仅当出现明确的「已确认合入」标记时才标为 [DraftNotice.CONFIRMED_MERGED]。
     * - 若写入路径或结果文本涉及草稿/分支且未明确确认合入，一律标为 [DraftNotice.PENDING_DRAFT]。
     * - 不涉及改稿（如纯审稿、大纲分析）返回 [DraftNotice.NONE]。
     */
    internal fun classifyDraftNotice(
        writePaths: List<String>,
        resultText: String?,
        summaryText: String?,
    ): DraftNotice {
        val combined = buildString {
            writePaths.forEach { append(it).append(' ') }
            if (!resultText.isNullOrBlank()) append(resultText).append(' ')
            if (!summaryText.isNullOrBlank()) append(summaryText)
        }
        if (combined.isBlank()) return DraftNotice.NONE

        val lower = combined.lowercase()
        val confirmedMerged = listOf(
            "已确认合入",
            "已合入正式稿",
            "确认合入正式稿",
            "confirmed_merged",
            "merged_into_formal",
        ).any { lower.contains(it) }
        if (confirmedMerged) return DraftNotice.CONFIRMED_MERGED

        val touchesDraft = writePaths.any { path ->
            val p = path.lowercase()
            p.contains("草稿") || p.contains("draft") || p.contains(".drafts") || p.contains("branch")
        } || listOf(
            "待审草稿",
            "写入草稿",
            "保存至草稿",
            "保存到草稿",
            "草稿分支",
            "草稿区",
            "pending_draft",
            "draft branch",
        ).any { lower.contains(it) }
        return if (touchesDraft) DraftNotice.PENDING_DRAFT else DraftNotice.NONE
    }
}
