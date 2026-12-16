package com.ai.assistance.quro.core.novel.room

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-room] 写作群聊引擎：@ 解析、唤醒、接力上限、组长、未读打包、备忘、存储。 */
class RoomEngineTest {

    private fun engine(): Pair<RoomEngine, RoomStore> {
        val dir = Files.createTempDirectory("rooms").toFile()
        var t = 1_000L
        val store = RoomStore(dir)
        return RoomEngine(store) { t++ } to store
    }

    private fun member(id: String, name: String, status: MemberStatus = MemberStatus.ACTIVE) =
        RoomMember(id = id, displayName = name, sessionId = "s-$id", status = status)

    // ── @ 解析 ──

    @Test fun mentionsMatchLongestNameAndSkipCodeAndEmail() {
        val ms = listOf(member("a", "小明"), member("b", "小明同学"), member("c", "Bob"))
        val r = RoomMentions.parse("@小明同学 看下，邮件 x@Bob.com，`@Bob` 不算，```\n@小明\n```", ms)
        assertEquals(setOf("b"), r.memberIds)
        assertFalse(r.all)
    }

    @Test fun mentionsAllWordsAndFullWidthAt() {
        val ms = listOf(member("a", "小明"), member("c", "Bob"))
        assertTrue(RoomMentions.parse("＠所有人 开会", ms).all)
        assertEquals(setOf("a"), RoomMentions.parse("＠小明你看", ms).memberIds)
        assertTrue(RoomMentions.parse("@Bobby 你好", ms).isEmpty)
        assertEquals(setOf("c"), RoomMentions.parse("@bob 你好", ms).memberIds)
    }

    // ── 路由 ──

    private fun room(vararg ms: RoomMember, leader: String? = null, limit: Int = 10) = Room(
        id = "r", title = "t", anchorSessionId = "anchor", members = ms.toList(),
        leaderMemberId = leader, relayLimit = limit, createdAt = 0, updatedAt = 0,
    )

    @Test fun humanWithoutMentionGoesToLeaderOnly() {
        val r = room(member("a", "甲"), member("b", "乙"), leader = "b")
        assertEquals(listOf("b"), RoomRouter.onHumanMessage(r, RoomMentions.Result(emptySet(), false)).wake)
        val noLeader = room(member("a", "甲"))
        assertTrue(RoomRouter.onHumanMessage(noLeader, RoomMentions.Result(emptySet(), false)).wake.isEmpty())
    }

    @Test fun mutedMembersAreNeverWoken() {
        val r = room(member("a", "甲"), member("b", "乙", MemberStatus.MUTED))
        assertEquals(listOf("a"), RoomRouter.onHumanMessage(r, RoomMentions.Result(emptySet(), true)).wake)
        assertTrue(RoomRouter.onHumanMessage(r, RoomMentions.Result(setOf("b"), false)).wake.isEmpty())
    }

    @Test fun agentNeverWakesItself() {
        val r = room(member("a", "甲"), member("b", "乙"))
        assertEquals(listOf("b"), RoomRouter.onAgentMessage(r, "a", RoomMentions.Result(setOf("a", "b"), false)).wake)
    }

    @Test fun relayLimitPausesUntilHumanSpeaks() {
        var r = room(member("a", "甲"), member("b", "乙"), member("c", "丙"), limit = 3)
        var d = RoomRouter.onAgentMessage(r, "a", RoomMentions.Result(setOf("b", "c"), false))
        assertEquals(listOf("b", "c"), d.wake)
        r = d.room
        d = RoomRouter.onAgentMessage(r, "b", RoomMentions.Result(emptySet(), true))
        assertEquals(1, d.wake.size)
        assertTrue(d.room.paused)
        assertTrue(RoomRouter.Note.PAUSED_AT_LIMIT in d.notes)
        d = RoomRouter.onAgentMessage(d.room, "c", RoomMentions.Result(setOf("a"), false))
        assertTrue(d.wake.isEmpty())
        assertTrue(RoomRouter.Note.STILL_PAUSED in d.notes)
        val h = RoomRouter.onHumanMessage(d.room, RoomMentions.Result(setOf("a"), false))
        assertFalse(h.room.paused)
        assertEquals(0, h.room.relayCount)
        assertEquals(listOf("a"), h.wake)
    }

    @Test fun leaderModeMembersCanOnlyHandToLeader() {
        val r = room(member("a", "甲"), member("b", "乙"), member("l", "组长"), leader = "l")
        val d = RoomRouter.onAgentMessage(r, "a", RoomMentions.Result(setOf("b", "l"), false))
        assertEquals(listOf("l"), d.wake)
        assertTrue(RoomRouter.Note.LEADER_ONLY in d.notes)
        assertEquals(listOf("a", "b"), RoomRouter.onAgentMessage(r, "l", RoomMentions.Result(setOf("a", "b"), false)).wake)
    }

    // ── 未读打包 ──

    private fun msg(seq: Long, text: String) = RoomMessage(seq, "m$seq", AuthorKind.HUMAN, null, text, createdAt = seq)

    @Test fun unreadKeepsNewestAndTruncatesLongMessages() {
        val long = "字".repeat(3000)
        val p = RoomUnread.pack(listOf(msg(1, "早".repeat(500)), msg(2, long), msg(3, "晚")), { "我" }, totalBytes = 5000, messageBytes = 4096)
        assertEquals(3, p.lastSeq)
        assertEquals(listOf(2L), p.truncatedSeqs)
        assertEquals(1, p.omittedEarlier)
        assertTrue(p.text.contains("room_read 读第 2 条"))
        assertTrue(RoomUnread.utf8Len(p.text) <= 5000 + 200)
        assertFalse(p.text.contains("[#1 "))
    }

    @Test fun takeUtf8NeverSplitsACharacter() {
        assertEquals("中", RoomUnread.takeUtf8("中文", 5))
        assertEquals("a", RoomUnread.takeUtf8("a😀", 4))
        assertEquals(4, RoomUnread.utf8Len("😀"))
    }

    // ── 引擎 + 存储 ──

    @Test fun humanMessageWakesMentionedAndPersists() {
        val (e, store) = engine()
        val r = e.createRoom("第一章", "anchor", id = "room1")
        e.addMember(r.id, "对白", "s1", id = "a")
        e.addMember(r.id, "情节", "s2", id = "b")
        val p = e.postHuman(r.id, "@对白 写一段吵架")
        assertEquals(listOf("a"), p.wake)
        assertEquals(1L, p.message!!.seq)
        assertEquals(2L, store.getRoom(r.id)!!.nextSeq)
        assertEquals(listOf("a"), store.recentMessages(r.id, 10).single().mentions)
    }

    @Test fun noReplyIsNotPosted() {
        val (e, store) = engine()
        val r = e.createRoom("t", "anchor", id = "room1")
        e.addMember(r.id, "甲", "s1", id = "a")
        val p = e.postAgent(r.id, "a", "  [[NO_REPLY]] ")
        assertNull(p.message)
        assertTrue(store.recentMessages(r.id, 10).isEmpty())
    }

    @Test fun promptSendsRosterAndMemoryOnlyWhenChanged() {
        val (e, _) = engine()
        val r = e.createRoom("t", "anchor", id = "room1")
        e.addMember(r.id, "甲", "s1", id = "a")
        e.updateMemory(r.id, "主角叫林晚")
        e.postHuman(r.id, "@甲 开始")
        val first = e.promptFor(r.id, "a")
        assertTrue(first.contains("【成员】"))
        assertTrue(first.contains("主角叫林晚"))
        assertTrue(first.contains("[#1 我] @甲 开始"))
        e.postHuman(r.id, "@甲 继续")
        val second = e.promptFor(r.id, "a")
        assertFalse(second.contains("【成员】"))
        assertFalse(second.contains("【共享备忘】"))
        assertFalse(second.contains("[#1 "))
        assertTrue(second.contains("[#2 我] @甲 继续"))
        assertTrue(e.promptFor(r.id, "a", contextCompacted = true).contains("【共享备忘】"))
    }

    @Test fun memoryOverLimitIsRejected() {
        val (e, store) = engine()
        val r = e.createRoom("t", "anchor", id = "room1")
        val res = e.updateMemory(r.id, "字".repeat(2000))
        assertTrue(res is RoomMemory.Update.TooLong)
        assertEquals("", store.readMemory(r.id))
        assertEquals(RoomMemory.Update.Unchanged, e.updateMemory(r.id, ""))
    }

    @Test fun removedLeaderIsCleared() {
        val (e, _) = engine()
        val r = e.createRoom("t", "anchor", id = "room1")
        e.addMember(r.id, "甲", "s1", id = "a")
        val v = e.setLeader(r.id, "a").rosterVersion
        val after = e.setStatus(r.id, "a", MemberStatus.REMOVED)
        assertNull(after.leaderMemberId)
        assertEquals(v + 1, after.rosterVersion)
    }

    @Test fun tornLastLineIsSkippedAndRepaired() {
        val dir = Files.createTempDirectory("rooms").toFile()
        val store = RoomStore(dir)
        val e = RoomEngine(store) { 5L }
        val r = e.createRoom("t", "anchor", id = "room1")
        e.postHuman(r.id, "一")
        File(dir, "room1.messages.jsonl").appendText("{\"seq\":2,\"id\":\"x\"", Charsets.UTF_8)
        assertEquals(1, store.recentMessages(r.id, 10).size)
        e.postHuman(r.id, "二")
        assertEquals(listOf("一", "二"), store.recentMessages(r.id, 10).map { it.text })
    }

    @Test(expected = Exception::class)
    fun corruptMiddleLineThrows() {
        val dir = Files.createTempDirectory("rooms").toFile()
        val store = RoomStore(dir)
        val e = RoomEngine(store) { 5L }
        val r = e.createRoom("t", "anchor", id = "room1")
        e.postHuman(r.id, "一")
        File(dir, "room1.messages.jsonl").appendText("garbage\n", Charsets.UTF_8)
        store.recentMessages(r.id, 10)
    }

    @Test(expected = IllegalArgumentException::class)
    fun roomIdCannotEscapeTheFolder() {
        RoomStore(Files.createTempDirectory("rooms").toFile()).getRoom("../x")
    }
}
