package com.ai.assistance.quro.core.novel.room

import com.ai.assistance.quro.agent.runtime.TurnResult
import com.ai.assistance.quro.agent.runtime.TurnStatus
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-room-ui] 群聊调度：叫醒谁、接力、没回上、到线暂停、跑着又被叫。 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomSchedulerTest {

    private fun newRoom(): Pair<RoomEngine, Room> {
        val dir = Files.createTempDirectory("rooms").toFile()
        var t = 1_000L
        val engine = RoomEngine(RoomStore(dir)) { t++ }
        var room = engine.createRoom("测试群", "anchor")
        room = engine.addMember(room.id, "写手", "s-写手", "写正文")
        room = engine.addMember(room.id, "编辑", "s-编辑", "看情节")
        return engine to room
    }

    private fun texts(engine: RoomEngine, roomId: String) =
        engine.recentMessages(roomId, 100).map { it.kind to it.text }

    @Test fun humanMentionWakesMemberAndRelayFollows() = runTest {
        val (engine, room) = newRoom()
        val calls = mutableListOf<String>()
        val previews = mutableListOf<String>()
        val s = RoomScheduler(
            engine = engine,
            scope = this,
            runTurn = { sid, prompt ->
                calls += sid
                when (sid) {
                    "s-写手" -> {
                        assertTrue(prompt.contains("写第一段"))
                        TurnResult(TurnStatus.COMPLETED, text = "写好了 @编辑 看看")
                    }
                    else -> TurnResult(TurnStatus.COMPLETED, text = "通过")
                }
            },
            onMessage = { _, p -> previews += p },
        )
        s.send(room.id, "@写手 写第一段")
        advanceUntilIdle()
        assertEquals(listOf("s-写手", "s-编辑"), calls)
        val msgs = texts(engine, room.id)
        assertEquals(
            listOf(AuthorKind.HUMAN, AuthorKind.AGENT, AuthorKind.AGENT),
            msgs.map { it.first },
        )
        assertEquals("通过", msgs.last().second)
        assertEquals(listOf("我: @写手 写第一段", "写手: 写好了 @编辑 看看", "编辑: 通过"), previews)
        assertTrue(s.busy.value.isEmpty())
    }

    @Test fun noMentionWakesNobody() = runTest {
        val (engine, room) = newRoom()
        var called = 0
        val s = RoomScheduler(engine, this, { _, _ -> called++; TurnResult(TurnStatus.COMPLETED, text = "x") })
        s.send(room.id, "大家好")
        advanceUntilIdle()
        assertEquals(0, called)
    }

    @Test fun failedTurnLeavesSystemNoteAndDoesNotBlockOthers() = runTest {
        val (engine, room) = newRoom()
        val s = RoomScheduler(engine, this, { sid, _ ->
            if (sid == "s-写手") TurnResult(TurnStatus.ERROR, error = "没有网络")
            else TurnResult(TurnStatus.COMPLETED, text = "我在")
        })
        s.send(room.id, "@所有人 在吗")
        advanceUntilIdle()
        val msgs = texts(engine, room.id)
        assertTrue(msgs.contains(AuthorKind.SYSTEM to "「写手」没回上：没有网络"))
        assertTrue(msgs.contains(AuthorKind.AGENT to "我在"))
    }

    @Test fun thrownErrorAndTimeoutBecomeNotes() = runTest {
        val (engine, room) = newRoom()
        val s = RoomScheduler(engine, this, { sid, _ ->
            if (sid == "s-写手") error("炸了") else TurnResult(TurnStatus.TIMEOUT, timedOut = true)
        })
        s.send(room.id, "@所有人 在吗")
        advanceUntilIdle()
        val notes = texts(engine, room.id).filter { it.first == AuthorKind.SYSTEM }.map { it.second }
        assertTrue(notes.contains("「写手」没回上：炸了"))
        assertTrue(notes.contains("「编辑」这一轮太久没回完，先停下了。"))
    }

    @Test fun noReplyStaysOutOfRoom() = runTest {
        val (engine, room) = newRoom()
        val s = RoomScheduler(engine, this, { _, _ -> TurnResult(TurnStatus.COMPLETED, text = NO_REPLY_TOKEN) })
        s.send(room.id, "@写手 随便")
        advanceUntilIdle()
        assertEquals(1, texts(engine, room.id).size)
    }

    @Test fun pingPongStopsAtRelayLimitWithNote() = runTest {
        val (engine, room) = newRoom()
        engine.setRelayLimit(room.id, 3)
        var turns = 0
        val s = RoomScheduler(engine, this, { sid, _ ->
            turns++
            TurnResult(TurnStatus.COMPLETED, text = if (sid == "s-写手") "@编辑 你说" else "@写手 你说")
        })
        s.send(room.id, "@写手 开始")
        advanceUntilIdle()
        assertTrue("turns=$turns", turns in 2..6)
        val notes = texts(engine, room.id).filter { it.first == AuthorKind.SYSTEM }.map { it.second }
        assertTrue(notes.contains(RoomScheduler.pausedNote(3)))
        assertTrue(s.busy.value.isEmpty())
    }

    @Test fun wokenWhileBusyRunsOnceMore() = runTest {
        val (engine, room) = newRoom()
        val gate = CompletableDeferred<Unit>()
        var turns = 0
        val s = RoomScheduler(engine, this, { _, _ ->
            turns++
            if (turns == 1) gate.await()
            TurnResult(TurnStatus.COMPLETED, text = "收到$turns")
        })
        s.send(room.id, "@写手 一")
        advanceUntilIdle()
        assertEquals(setOf(room.members.first { it.displayName == "写手" }.id), s.busy.value[room.id])
        s.send(room.id, "@写手 二")
        s.send(room.id, "@写手 三")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, turns)
        assertNull(s.busy.value[room.id])
    }

    // ── 输入框 @ 补全、成员名 ──

    @Test fun mentionDraftCompletion() {
        val (_, room) = newRoom()
        assertEquals("", RoomMentionDraft.pendingQuery("你好 @"))
        assertEquals("写", RoomMentionDraft.pendingQuery("@写"))
        assertEquals("编", RoomMentionDraft.pendingQuery("看下＠编"))
        assertNull(RoomMentionDraft.pendingQuery("@写手 好的"))
        assertNull(RoomMentionDraft.pendingQuery("mail a@b"))
        assertNull(RoomMentionDraft.pendingQuery("没有"))
        assertEquals(listOf("写手", "编辑"), RoomMentionDraft.candidates(room, ""))
        assertEquals(listOf("写手"), RoomMentionDraft.candidates(room, "写"))
        assertEquals(emptyList<String>(), RoomMentionDraft.candidates(room, "写手"))
        assertEquals("看下 @编辑 ", RoomMentionDraft.complete("看下 ＠编", "编辑"))
    }

    @Test fun memberNameRules() {
        assertNull(RoomNames.problem("写手"))
        assertTrue(RoomNames.problem("") != null)
        assertTrue(RoomNames.problem("小 明") != null)
        assertTrue(RoomNames.problem("a@b") != null)
        assertTrue(RoomNames.problem("一二三四五六七八九十一二三四五六七") != null)
        assertEquals("群聊 · 第一卷", RoomNames.anchorTitle("第一卷"))
    }

    @Test fun previewFlattensAndCuts() {
        assertEquals("a b", RoomScheduler.previewOf(" a\n\n b "))
        assertEquals(81, RoomScheduler.previewOf("字".repeat(200)).length)
    }
}
