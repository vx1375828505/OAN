package com.ai.assistance.quro.core.novel.room

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * [T-novel-room] 写作群聊房间的数据模型（设计参考 Codex Host 多 agent 群聊，Kotlin 重写）。
 *
 * 一个房间 = 一个隐藏的「锚点」会话 + 若干成员；每个成员绑定自己独立的子会话（角色），
 * 只有被 @ 的成员才会被唤醒，没被叫到的一个 token 都不花。
 * 存储全部是文件（App 私有目录 `novel_rooms/`），不动数据库，覆盖安装不丢。
 */
@Serializable
data class Room(
    val id: String,
    val title: String,
    /** 房间自己的隐藏会话：成员会话挂在它下面（侧边栏会话树、级联删除都靠它）。 */
    val anchorSessionId: String,
    val members: List<RoomMember> = emptyList(),
    /** 组长：没 @ 任何人的人话交给组长；组长模式下其它成员只能 @ 组长。 */
    val leaderMemberId: String? = null,
    /** 角色之间互相 @ 的接力上限（含一对多），到线暂停，等人说话。 */
    val relayLimit: Int = DEFAULT_RELAY_LIMIT,
    /** 自上次人说话以来，角色接力了几跳。 */
    val relayCount: Int = 0,
    /** 到线后暂停：角色的 @ 不再唤醒任何人，人一说话就恢复。 */
    val paused: Boolean = false,
    /** 成员名单或组长变了就 +1；成员下次被叫醒时会重新收到名单。 */
    val rosterVersion: Int = 1,
    /** 共享备忘的版本，备忘每改一次 +1。 */
    val memoryVersion: Int = 0,
    /** 下一条消息的序号（从 1 开始）。 */
    val nextSeq: Long = 1,
    /** 绑定的书（可选），角色的小说工具默认用这本。 */
    val workId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val activeMembers: List<RoomMember> get() = members.filter { it.status == MemberStatus.ACTIVE }
    fun member(id: String?): RoomMember? = members.firstOrNull { it.id == id }
    val leader: RoomMember? get() = member(leaderMemberId)?.takeIf { it.status == MemberStatus.ACTIVE }

    companion object {
        const val DEFAULT_RELAY_LIMIT = 10
        const val MAX_RELAY_LIMIT = 50
    }
}

@Serializable
enum class MemberStatus {
    @SerialName("active") ACTIVE,
    /** 静音：留在名单里，不会被唤醒，会话不删。 */
    @SerialName("muted") MUTED,
    /** 移出：不在名单里，会话不删。 */
    @SerialName("removed") REMOVED,
}

@Serializable
data class RoomMember(
    val id: String,
    /** 群里叫它的名字，@ 用这个。 */
    val displayName: String,
    /** 角色说明（写进它的名单和提示里），比如「负责对白」。 */
    val note: String = "",
    /** 它自己的子会话。 */
    val sessionId: String,
    val status: MemberStatus = MemberStatus.ACTIVE,
    /** 指定的模型条目（可选）。 */
    val modelEntryId: String? = null,
    /** 已读到第几条（含）。 */
    val lastReadSeq: Long = 0,
    /** 上次给它发名单时的版本；不等于房间的就重发。 */
    val seenRosterVersion: Int = 0,
    /** 上次给它发备忘时的版本。 */
    val seenMemoryVersion: Int = -1,
)

@Serializable
enum class AuthorKind {
    @SerialName("human") HUMAN,
    @SerialName("agent") AGENT,
    @SerialName("system") SYSTEM,
}

@Serializable
data class RoomMessage(
    val seq: Long,
    val id: String,
    val kind: AuthorKind,
    /** 角色发言时是成员 id；人和系统为空。 */
    val memberId: String? = null,
    val text: String,
    /** 被 @ 到的成员 id（解析结果，存下来方便界面高亮）。 */
    val mentions: List<String> = emptyList(),
    val mentionsAll: Boolean = false,
    val createdAt: Long,
)

/** 角色不想说话时回这个，不进群。 */
const val NO_REPLY_TOKEN = "[[NO_REPLY]]"

fun isNoReply(text: String): Boolean = text.trim().let { it.isEmpty() || it == NO_REPLY_TOKEN }
