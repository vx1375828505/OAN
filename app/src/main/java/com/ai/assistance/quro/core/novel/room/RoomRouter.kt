package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room] 一条新消息该唤醒谁（规则照 Codex Host 群聊重写）。纯函数。
 *
 * 人说话：
 * - `@所有人` → 全部在场成员；`@名字` → 被 @ 的在场成员（静音的、移出的不叫醒）；
 * - 谁都没 @：有组长交给组长，没组长谁也不叫。
 * - 人一说话，接力计数清零、暂停解除。
 *
 * 角色说话：
 * - 只叫醒它 @ 到的在场成员，不叫自己；
 * - 组长模式下，非组长成员只能把话递给组长（@ 别人不算）；
 * - 接力上限（默认 10，一对多每个都算一跳）：放得下的照叫，放不下就暂停房间，
 *   之后角色再 @ 谁都不叫醒，直到人说话。
 */
object RoomRouter {

    enum class Note {
        /** 这一下到了接力上限，房间暂停。 */
        PAUSED_AT_LIMIT,
        /** 房间已暂停，角色的 @ 没有叫醒任何人。 */
        STILL_PAUSED,
        /** 组长模式：非组长 @ 了组长以外的人，那部分没算。 */
        LEADER_ONLY,
    }

    data class Decision(val room: Room, val wake: List<String>, val notes: Set<Note> = emptySet())

    fun onHumanMessage(room: Room, mentions: RoomMentions.Result): Decision {
        val reset = room.copy(relayCount = 0, paused = false)
        val active = room.activeMembers.map { it.id }
        val targets = when {
            mentions.all -> active
            mentions.memberIds.isNotEmpty() -> active.filter { it in mentions.memberIds }
            else -> listOfNotNull(room.leader?.id)
        }
        return Decision(reset, targets)
    }

    fun onAgentMessage(room: Room, fromMemberId: String, mentions: RoomMentions.Result): Decision {
        val active = room.activeMembers.map { it.id }.filter { it != fromMemberId }
        var targets = when {
            mentions.all -> active
            else -> active.filter { it in mentions.memberIds }
        }
        val notes = mutableSetOf<Note>()
        val leaderId = room.leader?.id
        if (leaderId != null && fromMemberId != leaderId) {
            val onlyLeader = targets.filter { it == leaderId }
            if (onlyLeader.size != targets.size) notes += Note.LEADER_ONLY
            targets = onlyLeader
        }
        if (targets.isEmpty()) return Decision(room, emptyList(), notes)
        if (room.paused) return Decision(room, emptyList(), notes + Note.STILL_PAUSED)
        val room0 = room.copy(relayLimit = room.relayLimit.coerceIn(1, Room.MAX_RELAY_LIMIT))
        val left = (room0.relayLimit - room0.relayCount).coerceAtLeast(0)
        val allowed = targets.take(left)
        val dropped = targets.size - allowed.size
        val next = room.copy(
            relayCount = room.relayCount + allowed.size,
            paused = dropped > 0,
        )
        if (dropped > 0) notes += Note.PAUSED_AT_LIMIT
        return Decision(next, allowed, notes)
    }
}
