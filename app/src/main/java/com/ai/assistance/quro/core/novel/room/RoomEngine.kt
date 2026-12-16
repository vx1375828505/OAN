package com.ai.assistance.quro.core.novel.room

import java.util.UUID

/**
 * [T-novel-room] 写作群聊的调度核心（流程照 Codex Host 群聊重写）：把存储、@ 解析、
 * 唤醒路由、未读打包、提示拼装、共享备忘串起来。不碰模型、不碰界面，跑模型的那一层
 * （B2）拿 [Posted.wake] 去叫醒成员，拿 [promptFor] 的结果发给成员会话，成员回完再调 [postAgent]。
 */
class RoomEngine(private val store: RoomStore, private val clock: () -> Long = System::currentTimeMillis) {

    data class Posted(
        /** 存进群的消息；角色回 [[NO_REPLY]] 时为空（不进群）。 */
        val message: RoomMessage?,
        val room: Room,
        /** 要叫醒的成员 id，按顺序。 */
        val wake: List<String>,
        val notes: Set<RoomRouter.Note> = emptySet(),
    )

    fun createRoom(title: String, anchorSessionId: String, workId: String? = null, id: String = newId()): Room {
        val now = clock()
        val room = Room(
            id = id,
            title = title.trim().ifEmpty { error("room title is blank") },
            anchorSessionId = anchorSessionId,
            workId = workId,
            createdAt = now,
            updatedAt = now,
        )
        check(store.getRoom(id) == null) { "room exists: $id" }
        store.saveRoom(room)
        return room
    }

    fun addMember(roomId: String, displayName: String, sessionId: String, note: String = "", id: String = newId()): Room =
        editRoster(roomId) { room ->
            val name = displayName.trim()
            require(name.isNotEmpty()) { "member name is blank" }
            require(!name.contains('@') && !name.contains('＠') && name.none { it.isWhitespace() }) {
                "member name must not contain @ or spaces: $name"
            }
            require(room.members.none { it.status != MemberStatus.REMOVED && it.displayName.equals(name, ignoreCase = true) }) {
                "member name taken: $name"
            }
            room.copy(members = room.members + RoomMember(id = id, displayName = name, note = note.trim(), sessionId = sessionId))
        }

    fun setStatus(roomId: String, memberId: String, status: MemberStatus): Room = editRoster(roomId) { room ->
        require(room.member(memberId) != null) { "no member $memberId" }
        val members = room.members.map { if (it.id == memberId) it.copy(status = status) else it }
        val leader = room.leaderMemberId.takeUnless { it == memberId && status != MemberStatus.ACTIVE }
        room.copy(members = members, leaderMemberId = leader)
    }

    /** [memberId] 为空 = 取消组长。 */
    fun setLeader(roomId: String, memberId: String?): Room = editRoster(roomId) { room ->
        if (memberId != null) {
            require(room.member(memberId)?.status == MemberStatus.ACTIVE) { "leader must be an active member" }
        }
        room.copy(leaderMemberId = memberId)
    }

    /**
     * [T-novel-room-model] 给成员单独指定模型；[modelEntryId] 为空 = 跟随默认。
     * 模型不写进名单，所以不涨名单版本（不用重发名单）。
     */
    fun setMemberModel(roomId: String, memberId: String, modelEntryId: String?): Room {
        val room = requireRoom(roomId)
        require(room.member(memberId) != null) { "no member $memberId" }
        val members = room.members.map { if (it.id == memberId) it.copy(modelEntryId = modelEntryId) else it }
        val next = room.copy(members = members, updatedAt = clock())
        store.saveRoom(next)
        return next
    }

    fun setRelayLimit(roomId: String, limit: Int): Room {
        val room = requireRoom(roomId)
        val next = room.copy(relayLimit = limit.coerceIn(1, Room.MAX_RELAY_LIMIT), updatedAt = clock())
        store.saveRoom(next)
        return next
    }

    /** 人在群里说话。 */
    fun postHuman(roomId: String, text: String): Posted {
        require(text.isNotBlank()) { "message is blank" }
        val before = requireRoom(roomId)
        val mentions = RoomMentions.parse(text, mentionable(before))
        val (msg, room) = store.appendMessage(roomId) { seq ->
            RoomMessage(seq, newId(), AuthorKind.HUMAN, null, text, mentions.memberIds.toList(), mentions.all, clock())
        }
        val d = RoomRouter.onHumanMessage(room, mentions)
        store.saveRoom(d.room)
        return Posted(msg, d.room, d.wake, d.notes)
    }

    /** 成员回话；回 [[NO_REPLY]] 或空白就不进群、不叫醒谁。 */
    fun postAgent(roomId: String, memberId: String, text: String): Posted {
        val before = requireRoom(roomId)
        require(before.member(memberId) != null) { "no member $memberId" }
        if (isNoReply(text)) return Posted(null, before, emptyList())
        val mentions = RoomMentions.parse(text, mentionable(before))
        val (msg, room) = store.appendMessage(roomId) { seq ->
            RoomMessage(seq, newId(), AuthorKind.AGENT, memberId, text, mentions.memberIds.toList(), mentions.all, clock())
        }
        // 自己说的话算自己读过。
        val readOwn = room.copy(members = room.members.map {
            if (it.id == memberId) it.copy(lastReadSeq = maxOf(it.lastReadSeq, msg.seq)) else it
        })
        val d = RoomRouter.onAgentMessage(readOwn, memberId, mentions)
        store.saveRoom(d.room)
        return Posted(msg, d.room, d.wake, d.notes)
    }

    /** 系统提示（谁没回上、到线暂停之类），进群给人看，不叫醒谁。 */
    fun postSystem(roomId: String, text: String): RoomMessage {
        require(text.isNotBlank()) { "message is blank" }
        val (msg, _) = store.appendMessage(roomId) { seq ->
            RoomMessage(seq, newId(), AuthorKind.SYSTEM, null, text, createdAt = clock())
        }
        return msg
    }

    fun room(roomId: String): Room? = store.getRoom(roomId)

    fun rooms(): List<Room> = store.listRooms()

    fun recentMessages(roomId: String, limit: Int): List<RoomMessage> = store.recentMessages(roomId, limit)

    fun memory(roomId: String): String = store.readMemory(roomId)

    /**
     * 叫醒 [memberId] 时发给它的话；同时把它的已读、已见名单版本、已见备忘版本存回。
     * [contextCompacted]：它的会话刚被压缩过，名单和备忘要重发。
     */
    fun promptFor(roomId: String, memberId: String, contextCompacted: Boolean = false): String {
        val room = requireRoom(roomId)
        val member = room.member(memberId) ?: error("no member $memberId")
        val unread = store.messagesAfter(roomId, member.lastReadSeq).filter { it.memberId != memberId }
        val pack = RoomUnread.pack(unread, { nameOf(room, it) })
        val built = RoomPrompt.build(room, member, store.readMemory(roomId), pack, contextCompacted)
        val updated = built.member.copy(lastReadSeq = maxOf(built.member.lastReadSeq, room.nextSeq - 1))
        store.saveRoom(room.copy(members = room.members.map { if (it.id == memberId) updated else it }))
        return built.text
    }

    fun updateMemory(roomId: String, next: String): RoomMemory.Update {
        val room = requireRoom(roomId)
        val result = RoomMemory.update(room, store.readMemory(roomId), next, clock())
        if (result is RoomMemory.Update.Ok) {
            store.writeMemory(roomId, result.text)
            store.saveRoom(result.room)
        }
        return result
    }

    fun nameOf(room: Room, m: RoomMessage): String = when (m.kind) {
        AuthorKind.HUMAN -> "我"
        AuthorKind.SYSTEM -> "系统"
        AuthorKind.AGENT -> room.member(m.memberId)?.displayName ?: "已移出的成员"
    }

    private fun mentionable(room: Room) = room.members.filter { it.status != MemberStatus.REMOVED }

    private fun editRoster(roomId: String, change: (Room) -> Room): Room {
        val room = requireRoom(roomId)
        val changed = change(room)
        val next = changed.copy(rosterVersion = room.rosterVersion + 1, updatedAt = clock())
        store.saveRoom(next)
        return next
    }

    private fun requireRoom(roomId: String): Room = store.getRoom(roomId) ?: error("room not found: $roomId")

    private fun newId(): String = UUID.randomUUID().toString().replace("-", "")
}
