package com.ai.assistance.quro.agent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 子会话单次交付回执（纯逻辑层，无 Android / Room 依赖）。
 *
 * 只做**留痕**与跳转信息：
 * - 不自动再派任务、不触发下一 Agent、不自动唤醒主 Agent、不发系统推送。
 * - 只认明确终态（已完成 / 失败 / 已取消 / 已超时），禁止把计划中、进行中或未知状态冒充为成功。
 * - 按 `delegationKey` 与 `taskId` 去重，刷新、重启、重试或续跑都不产生重复成功回执。
 * - 严格按 `parentSessionId` 隔离，两部作品或相邻会话绝不串结果。
 * - **严禁用子会话正文/摘要关键词判定「已合入正式稿」**；
 *   仅读取与作品和草稿分支严格对应、经用户批准且实际成功的合并记录，
 *   没有可靠记录时一律不显示已合入。
 */
object DeliveryReceipt {

    /** 事件表里单次交付回执的类型名；复用现有 `agent_events` 表，不做 Room 迁移。 */
    const val EVENT_TYPE = "task.delivery_receipt"

    /** 事件表里经用户批准的草稿合入记录类型名。 */
    const val EVENT_DRAFT_MERGE_RECORD = "draft.merge_record"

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

    /** 涉及改稿时的状态标注：禁止凭正文关键词擅自声称正式稿已改动。 */
    enum class DraftNotice(val label: String?) {
        NONE(null),
        PENDING_DRAFT("待审草稿，未改动正式稿"),
        CONFIRMED_MERGED("已确认合入正式稿"),
    }

    /**
     * 结构化的草稿合入凭据：只有与目标作品、目标草稿分支严格对应，
     * 且同时满足「用户已批准 + 合入实际成功 + 未退回」才算已合入。
     */
    data class MergeProof(
        val workId: String,
        val branchId: String,
        val mergeId: String,
        val approvedByUser: Boolean,
        val mergeSucceeded: Boolean,
        val rolledBack: Boolean = false,
        val mergedPaths: List<String> = emptyList(),
    )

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
    fun fromTaskRow(
        row: AgentTaskEntity,
        writePaths: List<String> = emptyList(),
        workId: String? = null,
        branchId: String? = row.runSessionId,
        mergeProofs: List<MergeProof> = emptyList(),
    ): Receipt? {
        val parent = row.parentSessionId?.takeIf { it.isNotBlank() } ?: return null
        val state = stateOf(TaskBoard.statusOf(row.state)) ?: return null
        val rawResult = (if (state == DeliveryState.FAILED) row.lastError ?: row.resultText else row.resultText)
            ?.takeIf { it.isNotBlank() }
        val summary = compactSummary(rawResult, state)
        val draftNotice = classifyDraftNotice(
            writePaths = writePaths,
            workId = workId,
            branchId = branchId,
            mergeProofs = mergeProofs,
        )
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

    /** 序列化一条结构化草稿合入记录事件。 */
    fun mergeRecordEvent(
        id: String,
        taskId: String,
        proof: MergeProof,
        createdAt: Long,
        correlationId: String? = null,
    ): AgentEventEntity = AgentEventEntity(
        id = id,
        taskId = taskId,
        correlationId = correlationId,
        type = EVENT_DRAFT_MERGE_RECORD,
        payloadJson = JSONObject()
            .put("work_id", proof.workId)
            .put("branch_id", proof.branchId)
            .put("merge_id", proof.mergeId)
            .put("approved_by_user", proof.approvedByUser)
            .put("merge_succeeded", proof.mergeSucceeded)
            .put("rolled_back", proof.rolledBack)
            .put("merged_paths", JSONArray(proof.mergedPaths))
            .toString(),
        createdAt = createdAt,
    )

    /** 从事件行解析结构化合入凭据；非合入事件或字段缺失返回 null。 */
    fun parseMergeProof(event: AgentEventEntity): MergeProof? {
        if (event.type != EVENT_DRAFT_MERGE_RECORD) return null
        val json = runCatching { JSONObject(event.payloadJson) }.getOrNull() ?: return null
        val workId = json.optString("work_id").trim().takeIf { it.isNotEmpty() } ?: return null
        val branchId = json.optString("branch_id").trim().takeIf { it.isNotEmpty() } ?: return null
        val mergeId = json.optString("merge_id").trim().takeIf { it.isNotEmpty() } ?: return null
        val pathsArr = json.optJSONArray("merged_paths")
        val paths = buildList {
            if (pathsArr != null) {
                for (i in 0 until pathsArr.length()) {
                    val p = pathsArr.optString(i).trim()
                    if (p.isNotEmpty()) add(p)
                }
            }
        }
        return MergeProof(
            workId = workId,
            branchId = branchId,
            mergeId = mergeId,
            approvedByUser = json.optBoolean("approved_by_user", false),
            mergeSucceeded = json.optBoolean("merge_succeeded", false),
            rolledBack = json.optBoolean("rolled_back", false),
            mergedPaths = paths,
        )
    }

    /**
     * 为指定主会话生成去重后的交付回执列表（按完成时间从新到旧）。
     *
     * 规则：
     * 1. `parentSessionId` 必须精确匹配且非空，绝不混入其他会话或其他作品的任务。
     * 2. 只包含终态任务（`done` / `failed` / `cancelled` / `timeout`）。
     * 3. 同一 `delegationKey`（如重试或续跑）只保留最新那一次交付回执；
     *    两次独立人工派活因 `delegationKey` 不同，会各自保留一条。
     * 4. 合入状态只认 [mergeProofs] 或 [EVENT_DRAFT_MERGE_RECORD] 结构化记录，
     *    绝不读取正文/摘要关键词。
     */
    fun forParentSession(
        parentSessionId: String,
        tasks: List<AgentTaskEntity>,
        events: List<AgentEventEntity> = emptyList(),
        workId: String? = null,
        mergeProofs: List<MergeProof> = emptyList(),
    ): List<Receipt> {
        if (parentSessionId.isBlank()) return emptyList()
        val scopedTasks = tasks.filter { it.parentSessionId == parentSessionId }
        if (scopedTasks.isEmpty()) return emptyList()

        val cards = TaskBoard.latestPerTask(TaskBoard.cards(scopedTasks, events))
        val taskById = scopedTasks.associateBy { it.id }
        val allProofs = mergeProofs + events.mapNotNull(::parseMergeProof)

        return cards.mapNotNull { card ->
            val state = stateOf(card.status) ?: return@mapNotNull null
            val row = taskById[card.taskId] ?: return@mapNotNull null
            val rawResult = card.result
            val branchId = card.runSessionId?.takeIf { it.isNotBlank() }
            Receipt(
                taskId = card.taskId,
                delegationKey = card.correlationId,
                parentSessionId = parentSessionId,
                runSessionId = branchId,
                title = card.title,
                agentName = card.agentName,
                state = state,
                draftNotice = classifyDraftNotice(
                    writePaths = card.writePaths,
                    workId = workId,
                    branchId = branchId,
                    mergeProofs = allProofs,
                ),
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
     * 仅依据结构化合入记录判断是否为「已确认合入正式稿」。
     * 绝不检查子会话结果正文或摘要中的任何词语。
     */
    internal fun isConfirmedMerged(
        workId: String?,
        branchId: String?,
        mergeProofs: List<MergeProof>,
    ): Boolean {
        val targetWork = workId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val targetBranch = branchId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return mergeProofs.any { proof ->
            proof.workId == targetWork &&
                proof.branchId == targetBranch &&
                proof.mergeId.isNotBlank() &&
                proof.approvedByUser &&
                proof.mergeSucceeded &&
                !proof.rolledBack
        }
    }

    /**
     * 区分待审草稿与已确认合入正式稿：
     * - 仅当存在与作品和草稿分支严格对应、经用户批准且实际成功（未退回）的合入记录时，
     *   才标为 [DraftNotice.CONFIRMED_MERGED]。
     * - 若写入路径涉及草稿/分支但没有可靠合入记录，一律标为 [DraftNotice.PENDING_DRAFT]。
     * - 不涉及改稿返回 [DraftNotice.NONE]。
     */
    internal fun classifyDraftNotice(
        writePaths: List<String>,
        workId: String? = null,
        branchId: String? = null,
        mergeProofs: List<MergeProof> = emptyList(),
    ): DraftNotice {
        if (isConfirmedMerged(workId, branchId, mergeProofs)) {
            return DraftNotice.CONFIRMED_MERGED
        }

        val touchesDraft = writePaths.any { path ->
            val p = path.lowercase()
            p.contains("草稿") || p.contains("draft") || p.contains(".drafts") || p.contains("branch")
        }
        return if (touchesDraft) DraftNotice.PENDING_DRAFT else DraftNotice.NONE
    }
}
