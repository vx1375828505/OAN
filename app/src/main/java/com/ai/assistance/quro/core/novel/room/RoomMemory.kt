package com.ai.assistance.quro.core.novel.room

/**
 * [T-novel-room] 房间共享备忘（Markdown，默认上限 4 KiB，规则照 Codex Host 重写）。
 *
 * 人和角色都能改；每改一次房间的 memoryVersion +1，成员下次被叫醒时才重新收到全文，
 * 没变就不重复塞进提示，省 token。超过上限直接拒绝（不悄悄截断，免得丢设定）。
 */
object RoomMemory {
    const val MAX_BYTES = 4 * 1024

    sealed interface Update {
        data class Ok(val room: Room, val text: String) : Update
        data class TooLong(val bytes: Int, val limit: Int) : Update
        /** 内容没变，版本不动。 */
        data object Unchanged : Update
    }

    fun update(room: Room, current: String, next: String, now: Long, limit: Int = MAX_BYTES): Update {
        val normalized = next.replace("\r\n", "\n").trimEnd()
        if (normalized == current.replace("\r\n", "\n").trimEnd()) return Update.Unchanged
        val bytes = RoomUnread.utf8Len(normalized)
        if (bytes > limit) return Update.TooLong(bytes, limit)
        return Update.Ok(room.copy(memoryVersion = room.memoryVersion + 1, updatedAt = now), normalized)
    }
}
