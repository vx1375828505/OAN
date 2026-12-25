package com.ai.assistance.quro.ui.sessions

import com.ai.assistance.quro.agent.userask.PendingAsk
import com.ai.assistance.quro.agent.userask.UserAskQuestion
import com.ai.assistance.quro.agent.userask.UserAskQuestionType
import com.ai.assistance.quro.agent.userask.UserAskState
import com.ai.assistance.quro.data.db.ChatSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-session-review-sidebar] 待你审核/待你决定标记派生：只认真实 PENDING
 * ask，confirm=审核、options=决定，处理一条只清一条，跨会话不串。
 */
class SessionReviewMarkersTest {

    private fun ask(
        id: String,
        session: String,
        type: UserAskQuestionType,
        state: UserAskState = UserAskState.PENDING,
    ) = PendingAsk(
        requestId = id,
        sessionId = session,
        toolCallId = "tool-$id",
        questions = listOf(UserAskQuestion(type = type, question = "q")),
        answers = emptyList(),
        state = state,
        createdAtMs = 0,
        expiresAtMs = null,
        timeoutMinutes = 0,
    )

    @Test
    fun `confirm is review and options is decide`() {
        val markers = SessionReviewMarkers.derive(
            listOf(
                ask("1", "child-a", UserAskQuestionType.CONFIRM),
                ask("2", "child-b", UserAskQuestionType.OPTIONS),
            ),
        )
        assertEquals(SessionReviewMarkers.Kind.REVIEW, markers["child-a"]!!.kind)
        assertEquals(SessionReviewMarkers.Kind.DECIDE, markers["child-b"]!!.kind)
    }

    @Test
    fun `resolved asks produce no marker`() {
        val markers = SessionReviewMarkers.derive(
            listOf(
                ask("1", "child-a", UserAskQuestionType.CONFIRM, UserAskState.ANSWERED),
                ask("2", "child-a", UserAskQuestionType.OPTIONS, UserAskState.DISMISSED),
                ask("3", "child-a", UserAskQuestionType.CONFIRM, UserAskState.TIMED_OUT),
            ),
        )
        assertTrue(markers.isEmpty())
    }

    @Test
    fun `handling one ask clears only that prompt`() {
        val pending = listOf(
            ask("1", "child-a", UserAskQuestionType.CONFIRM),
            ask("2", "child-a", UserAskQuestionType.CONFIRM),
            ask("3", "child-b", UserAskQuestionType.OPTIONS),
        )
        val before = SessionReviewMarkers.derive(pending)
        assertEquals(2, before["child-a"]!!.reviewCount)

        // 作者处理掉 child-a 的第一条：只少一条，child-b 原样保留。
        val after = SessionReviewMarkers.derive(
            pending.map { if (it.requestId == "1") it.copy(state = UserAskState.ANSWERED) else it },
        )
        assertEquals(1, after["child-a"]!!.reviewCount)
        assertEquals(1, after["child-b"]!!.decideCount)

        // 全部处理完标记消失，不残留。
        val done = SessionReviewMarkers.derive(
            pending.map { it.copy(state = UserAskState.ANSWERED) },
        )
        assertNull(done["child-a"])
        assertNull(done["child-b"])
    }

    @Test
    fun `review wins display while counts stay separate`() {
        val marker = SessionReviewMarkers.derive(
            listOf(
                ask("1", "child-a", UserAskQuestionType.OPTIONS),
                ask("2", "child-a", UserAskQuestionType.CONFIRM),
            ),
        )["child-a"]!!
        assertEquals(SessionReviewMarkers.Kind.REVIEW, marker.kind)
        assertEquals(1, marker.reviewCount)
        assertEquals(1, marker.decideCount)
    }

    @Test
    fun `summary counts descendants only and never leaks across roots`() {
        fun s(id: String, parent: String? = null) =
            ChatSessionEntity(id = id, modelId = "m", createdAt = 0, updatedAt = 0, parentSessionId = parent)
        val index = SessionTreeModel.childrenIndex(
            listOf(s("root1"), s("a", "root1"), s("root2"), s("b", "root2")),
        )
        val markers = SessionReviewMarkers.derive(
            listOf(
                ask("1", "a", UserAskQuestionType.CONFIRM),
                ask("2", "root1", UserAskQuestionType.CONFIRM),
                ask("3", "b", UserAskQuestionType.OPTIONS),
            ),
        )
        val sum1 = SessionReviewMarkers.summary("root1", index, markers)
        assertEquals(1, sum1.review)
        assertEquals(0, sum1.decide)
        val sum2 = SessionReviewMarkers.summary("root2", index, markers)
        assertEquals(0, sum2.review)
        assertEquals(1, sum2.decide)
    }
}
