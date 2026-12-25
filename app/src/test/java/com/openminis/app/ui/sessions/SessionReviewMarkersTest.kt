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
        createdAtMs: Long = 0,
    ) = askOf(id, session, listOf(type), state, createdAtMs)

    private fun askOf(
        id: String,
        session: String,
        types: List<UserAskQuestionType>,
        state: UserAskState = UserAskState.PENDING,
        createdAtMs: Long = 0,
    ) = PendingAsk(
        requestId = id,
        sessionId = session,
        toolCallId = "tool-$id",
        questions = types.map { UserAskQuestion(type = it, question = "q") },
        answers = emptyList(),
        state = state,
        createdAtMs = createdAtMs,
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

    @Test
    fun `mixed ask counts per question and ordinary question is not review`() {
        val marker = SessionReviewMarkers.derive(
            listOf(
                askOf(
                    "1", "child-a",
                    listOf(UserAskQuestionType.CONFIRM, UserAskQuestionType.OPTIONS),
                ),
                // 开放式普通提问（options 无选项）只算决定，绝不算审核。
                ask("2", "child-a", UserAskQuestionType.OPTIONS),
            ),
        )["child-a"]!!
        assertEquals(1, marker.reviewCount)
        assertEquals(2, marker.decideCount)
        assertEquals(SessionReviewMarkers.Kind.REVIEW, marker.kind)
    }

    @Test
    fun `multi pending targets review first oldest first and advance after handling`() {
        val pending = listOf(
            ask("decide-new", "child-a", UserAskQuestionType.OPTIONS, createdAtMs = 30),
            ask("review-new", "child-a", UserAskQuestionType.CONFIRM, createdAtMs = 20),
            ask("review-old", "child-a", UserAskQuestionType.CONFIRM, createdAtMs = 10),
            ask("other", "child-b", UserAskQuestionType.CONFIRM, createdAtMs = 5),
        )
        val marker = SessionReviewMarkers.derive(pending)["child-a"]!!
        assertEquals(
            listOf("review-old", "review-new", "decide-new"),
            marker.targets.map { it.requestId },
        )
        // 胶囊目标带原卡的 toolCallId，不是只有 sessionId。
        assertEquals("tool-review-old", marker.primaryTarget!!.toolCallId)

        // 处理掉第一条，目标推进到下一条；别的会话不受影响。
        val after = SessionReviewMarkers.derive(
            pending.map {
                if (it.requestId == "review-old") it.copy(state = UserAskState.ANSWERED) else it
            },
        )
        assertEquals("review-new", after["child-a"]!!.primaryTarget!!.requestId)
        assertEquals("other", after["child-b"]!!.primaryTarget!!.requestId)
    }

    @Test
    fun `restart recovery restores same marker and locate target`() {
        val before = listOf(
            ask("1", "child-a", UserAskQuestionType.CONFIRM, createdAtMs = 10),
            ask("2", "child-a", UserAskQuestionType.OPTIONS, createdAtMs = 20),
        )
        // 进程重启：asks 先空，恢复流程以相同 requestId/toolCallId 重登记。
        assertTrue(SessionReviewMarkers.derive(emptyList()).isEmpty())
        val restored = SessionReviewMarkers.derive(before)["child-a"]!!
        assertEquals(1, restored.reviewCount)
        assertEquals(1, restored.decideCount)
        assertEquals("1", restored.primaryTarget!!.requestId)
        assertEquals("tool-1", restored.primaryTarget!!.toolCallId)

        // 恢复后处理一条只清一条，目标推进。
        val after = SessionReviewMarkers.derive(
            before.map {
                if (it.requestId == "1") it.copy(state = UserAskState.ANSWERED) else it
            },
        )["child-a"]!!
        assertEquals(SessionReviewMarkers.Kind.DECIDE, after.kind)
        assertEquals("2", after.primaryTarget!!.requestId)
    }

    @Test
    fun `duplicate requestId from recovery overlap counts once`() {
        val a = ask("1", "child-a", UserAskQuestionType.CONFIRM)
        val marker = SessionReviewMarkers.derive(listOf(a, a.copy()))["child-a"]!!
        assertEquals(1, marker.reviewCount)
        assertEquals(1, marker.targets.size)
    }

    @Test
    fun `locate request carries ids and consume only clears itself`() {
        val target = SessionReviewMarkers.Target(
            requestId = "r1",
            toolCallId = "tool-r1",
            kind = SessionReviewMarkers.Kind.REVIEW,
            createdAtMs = 0,
        )
        ReviewLocateRequest.request("child-a", target)
        val req = ReviewLocateRequest.pending.value!!
        assertEquals("child-a", req.sessionId)
        assertEquals("r1", req.requestId)
        assertEquals("tool-r1", req.toolCallId)
        // 别的请求不能清掉它；自己消费后清空。
        ReviewLocateRequest.consume(req.copy(nonce = req.nonce + 1))
        assertEquals(req, ReviewLocateRequest.pending.value)
        ReviewLocateRequest.consume(req)
        assertNull(ReviewLocateRequest.pending.value)
    }
}
