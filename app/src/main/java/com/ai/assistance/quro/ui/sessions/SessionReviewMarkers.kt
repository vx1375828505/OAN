package com.ai.assistance.quro.ui.sessions

import com.ai.assistance.quro.agent.userask.PendingAsk
import com.ai.assistance.quro.agent.userask.UserAskQuestionType
import com.ai.assistance.quro.agent.userask.UserAskState

/**
 * [T-session-review-sidebar] 侧栏「待你审核 / 待你决定」标记的纯逻辑。
 *
 * 数据源只有一个真实来源：[com.ai.assistance.quro.agent.userask.UserAskCenter.asks]
 * 里仍为 PENDING 的 ask。标记是派生态，不单独落盘：
 * - confirm 型问题 = 需要作者审核/确认 → [Kind.REVIEW]「待你审核」；
 * - options 型问题 = 一般提问/决策 → [Kind.DECIDE]「待你决定」；
 * - 同一会话两者都有时只显示审核（优先级更高），数量分别计数。
 *
 * 派生态带来的保证（卡面要求）：
 * - 处理完一个 ask 只清它自己那条，别的会话/别的 ask 不受影响；
 * - 重启不丢：ask 由既有恢复流程（UserAskRecovery）重新登记回 asks，
 *   标记随之恢复，不需要第二份持久化状态，也不会和真实状态漂移；
 * - 跨作品不串：严格按 sessionId 归属，不做项目级推断。草稿待审是
 *   项目级数据、没有会话归属，硬挂到某个子会话会串作品，因此不在此列；
 * - 未读/运行中不是待审：本模型只看 PENDING ask，与 unread/running 无关。
 */
object SessionReviewMarkers {

    enum class Kind { REVIEW, DECIDE }

    /** 一个会话的待处理标记：[kind] 为显示口径，计数为真实条数。 */
    data class Marker(val kind: Kind, val reviewCount: Int, val decideCount: Int) {
        val total: Int get() = reviewCount + decideCount
    }

    /** 收起摘要里后代的待处理计数。 */
    data class Summary(val review: Int, val decide: Int) {
        val isEmpty: Boolean get() = review == 0 && decide == 0
    }

    /**
     * 由当前全部 ask 派生 sessionId → 标记。只有 PENDING 计入；
     * 已回答/已忽略/已超时的 ask 不产生标记。
     */
    fun derive(asks: Collection<PendingAsk>): Map<String, Marker> {
        val review = HashMap<String, Int>()
        val decide = HashMap<String, Int>()
        for (ask in asks) {
            if (ask.state != UserAskState.PENDING) continue
            // 一条 ask 里只要有 confirm 问题，整条按审核计；否则按决定计。
            val isReview = ask.questions.any { it.type == UserAskQuestionType.CONFIRM }
            val bucket = if (isReview) review else decide
            bucket[ask.sessionId] = (bucket[ask.sessionId] ?: 0) + 1
        }
        val ids = review.keys + decide.keys
        return ids.associateWith { id ->
            val r = review[id] ?: 0
            val d = decide[id] ?: 0
            Marker(kind = if (r > 0) Kind.REVIEW else Kind.DECIDE, reviewCount = r, decideCount = d)
        }
    }

    /** [rootId] 全部后代的待处理计数（收起摘要用），不含根自己。 */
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
