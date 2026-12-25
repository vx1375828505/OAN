package com.ai.assistance.quro.ui.sessions

import com.ai.assistance.quro.agent.userask.PendingAsk
import com.ai.assistance.quro.agent.userask.UserAskQuestionType
import com.ai.assistance.quro.agent.userask.UserAskState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [T-session-review-sidebar] 侧栏「待你审核 / 待你决定」标记的纯逻辑。
 *
 * 覆盖口径（Dot seq750/751 澄清后）：
 * - 唯一数据源是 UserAskCenter.asks 里仍为 PENDING 的 user_ask。逐题
 *   计数：confirm 题 =「待你审核」，options 题（含开放式普通提问）
 *   =「待你决定」，普通提问绝不计入审核；一条 ask 同时含两类题时
 *   两边各计其题数，不整条吞掉另一类。
 * - 写操作确认不是独立队列：WriteConfirmationGate 的批准本身就来自
 *   user_ask(confirm)，已由上面覆盖，不重复计。
 * - ConfigConfirmationGate 是全局弹窗队列、请求不带 sessionId，无法
 *   归属到某个子会话，硬挂会串会话；它在前台全局呈现，不在此列。
 * - 草稿待审（NovelDraftBranchStore）是项目级数据、没有会话归属，
 *   硬挂子会话会跨作品串扰，不在此列（走作品页待审入口）。
 *
 * 标记是派生态，不单独落盘：
 * - 每条标记携带具体 Target（requestId + toolCallId），胶囊点击按
 *   toolCallId 定位到原审核卡，不是只打开会话；
 * - 处理完一个 ask 只清它自己那条，胶囊目标自动推进到下一条；
 * - 重启不丢：ask 由既有恢复流程（UserAskRecovery）以相同
 *   requestId/toolCallId 重新登记，标记与定位目标随之恢复；
 * - 跨作品不串：严格按 sessionId 归属；未读/运行中不算待审。
 */
object SessionReviewMarkers {

    enum class Kind { REVIEW, DECIDE }

    /** 一条待处理 ask 的定位目标：原审核卡由 toolCallId 唯一确定。 */
    data class Target(
        val requestId: String,
        val toolCallId: String,
        val kind: Kind,
        val createdAtMs: Long,
    )

    /**
     * 一个会话的待处理标记：kind 为显示口径，计数为待处理题数，
     * targets 按「审核优先、再按创建时间」排序，胶囊点击去第一条；
     * 处理掉第一条后下一条自动成为目标。
     */
    data class Marker(
        val kind: Kind,
        val reviewCount: Int,
        val decideCount: Int,
        val targets: List<Target> = emptyList(),
    ) {
        val total: Int get() = reviewCount + decideCount
        val primaryTarget: Target? get() = targets.firstOrNull()
    }

    /** 收起摘要里后代的待处理计数。 */
    data class Summary(val review: Int, val decide: Int) {
        val isEmpty: Boolean get() = review == 0 && decide == 0
    }

    /**
     * 由当前全部 ask 派生 sessionId 到标记。只有 PENDING 计入；
     * 已回答/已忽略/已超时的 ask 不产生标记。同一 requestId 重复出现
     * （恢复重登记与旧登记并存的瞬间）只算一条，以后到者为准。
     */
    fun derive(asks: Collection<PendingAsk>): Map<String, Marker> {
        val byRequest = LinkedHashMap<String, PendingAsk>()
        for (ask in asks) byRequest[ask.requestId] = ask
        val grouped = byRequest.values
            .filter { it.state == UserAskState.PENDING }
            .groupBy { it.sessionId }
        return grouped.mapValues { (_, sessionAsks) ->
            var review = 0
            var decide = 0
            val targets = sessionAsks.map { ask ->
                val r = ask.questions.count { it.type == UserAskQuestionType.CONFIRM }
                val d = ask.questions.size - r
                review += r
                decide += d
                Target(
                    requestId = ask.requestId,
                    toolCallId = ask.toolCallId,
                    kind = if (r > 0) Kind.REVIEW else Kind.DECIDE,
                    createdAtMs = ask.createdAtMs,
                )
            }.sortedWith(
                compareBy<Target> { if (it.kind == Kind.REVIEW) 0 else 1 }
                    .thenBy { it.createdAtMs }
                    .thenBy { it.requestId },
            )
            Marker(
                kind = if (review > 0) Kind.REVIEW else Kind.DECIDE,
                reviewCount = review,
                decideCount = decide,
                targets = targets,
            )
        }
    }

    /** rootId 全部后代的待处理计数（收起摘要用），不含根自己。 */
    fun summary(
        rootId: String,
        index: Map<String, List<com.ai.assistance.quro.data.db.ChatSessionEntity>>,
        markers: Map<String, Marker>,
    ): Summary {
        var review = 0
        var decide = 0
        for (row in SessionTreeModel.descendants(rootId, index)) {
            val marker = markers[row.session.id] ?: continue
            review += marker.reviewCount
            decide += marker.decideCount
        }
        return Summary(review = review, decide = decide)
    }
}

/**
 * 胶囊点击的定位请求：侧栏发出、目标会话的 ChatScreen 消费。
 * 携带 sessionId + requestId + toolCallId，聊天页按 toolCallId 找到
 * 原 user_ask 工具块所在行并滚动过去（折叠组先展开）。
 * nonce 让同一目标的重复点击也能再次触发定位。
 */
object ReviewLocateRequest {
    data class Request(
        val sessionId: String,
        val requestId: String,
        val toolCallId: String,
        val nonce: Long,
    )

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    fun request(sessionId: String, target: SessionReviewMarkers.Target) {
        _pending.value = Request(
            sessionId = sessionId,
            requestId = target.requestId,
            toolCallId = target.toolCallId,
            nonce = System.nanoTime(),
        )
    }

    /** 只清掉自己那条，别的会话/新请求不受影响。 */
    fun consume(request: Request) {
        if (_pending.value == request) _pending.value = null
    }
}
