package com.ai.assistance.quro.core.novel.room

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * [T-novel-room] 写作群聊的文件存储（布局照 Codex Host 群聊重写）。
 *
 * ```
 * filesDir/novel/rooms/
 * ├── <roomId>.room.json       # Room（成员、组长、接力计数、版本号）
 * ├── <roomId>.messages.jsonl  # 一行一条 RoomMessage，只追加
 * └── <roomId>.memory.md       # 共享备忘
 * ```
 * - 房间和备忘用「先写临时文件再改名」，写一半断电不会留半截。
 * - 消息只追加。唯一放过的坏数据是**最后一行没写完**（没换行结尾，追加时断电留下的）：
 *   那一条当时就没写成功，读的时候跳过；中间哪行坏了一律抛错，不悄悄吞。
 * - 不动数据库，覆盖安装不丢；删除房间只删这三个文件，成员会话不删。
 * - 所有公开方法线程安全（同一把锁）。
 */
class RoomStore(private val rootDir: File) {

    private val lock = Any()

    fun listRooms(): List<Room> = synchronized(lock) {
        val files = rootDir.listFiles { f -> f.isFile && f.name.endsWith(ROOM_SUFFIX) } ?: return emptyList()
        files.map { decodeRoom(it) }.sortedByDescending { it.updatedAt }
    }

    fun getRoom(roomId: String): Room? = synchronized(lock) {
        val f = roomFile(roomId)
        if (f.isFile) decodeRoom(f) else null
    }

    fun saveRoom(room: Room) = synchronized(lock) {
        rootDir.mkdirs()
        atomicWrite(roomFile(room.id), JSON.encodeToString(room))
    }

    /** 删房间：只删房间自己的三个文件。 */
    fun deleteRoom(roomId: String) = synchronized(lock) {
        listOf(roomFile(roomId), messagesFile(roomId), memoryFile(roomId)).forEach { it.delete() }
    }

    /**
     * 追加一条消息：序号取房间的 nextSeq，房间的 nextSeq +1 一起存回。
     * 返回存好的消息和更新后的房间。
     */
    fun appendMessage(roomId: String, make: (seq: Long) -> RoomMessage): Pair<RoomMessage, Room> = synchronized(lock) {
        val room = getRoom(roomId) ?: error("room not found: $roomId")
        val msg = make(room.nextSeq)
        require(msg.seq == room.nextSeq) { "seq ${msg.seq} != nextSeq ${room.nextSeq}" }
        val f = messagesFile(roomId)
        repairTornTail(f)
        f.appendText(JSON.encodeToString(msg) + "\n", Charsets.UTF_8)
        val next = room.copy(nextSeq = room.nextSeq + 1, updatedAt = maxOf(room.updatedAt, msg.createdAt))
        atomicWrite(roomFile(roomId), JSON.encodeToString(next))
        msg to next
    }

    /** 序号大于 [afterSeq] 的消息，升序。 */
    fun messagesAfter(roomId: String, afterSeq: Long): List<RoomMessage> = synchronized(lock) {
        readMessages(roomId).filter { it.seq > afterSeq }
    }

    fun message(roomId: String, seq: Long): RoomMessage? = synchronized(lock) {
        readMessages(roomId).firstOrNull { it.seq == seq }
    }

    /** 最近 [limit] 条，升序（界面翻页用）。 */
    fun recentMessages(roomId: String, limit: Int): List<RoomMessage> = synchronized(lock) {
        readMessages(roomId).takeLast(limit.coerceAtLeast(0))
    }

    fun readMemory(roomId: String): String = synchronized(lock) {
        val f = memoryFile(roomId)
        if (f.isFile) f.readText(Charsets.UTF_8) else ""
    }

    fun writeMemory(roomId: String, text: String) = synchronized(lock) {
        rootDir.mkdirs()
        atomicWrite(memoryFile(roomId), text)
    }

    private fun readMessages(roomId: String): List<RoomMessage> {
        val f = messagesFile(roomId)
        if (!f.isFile) return emptyList()
        val raw = f.readText(Charsets.UTF_8)
        if (raw.isEmpty()) return emptyList()
        val complete = if (raw.endsWith("\n")) raw else raw.substring(0, raw.lastIndexOf('\n') + 1)
        return complete.lineSequence().filter { it.isNotEmpty() }.map { line ->
            JSON.decodeFromString<RoomMessage>(line)
        }.toList()
    }

    /** 上次追加断在半行：先把半行去掉，免得新消息接在它后面变成一行坏数据。 */
    private fun repairTornTail(f: File) {
        if (!f.isFile || f.length() == 0L) return
        val raw = f.readText(Charsets.UTF_8)
        if (raw.endsWith("\n")) return
        atomicWrite(f, raw.substring(0, raw.lastIndexOf('\n') + 1))
    }

    private fun decodeRoom(f: File): Room = JSON.decodeFromString(f.readText(Charsets.UTF_8))

    private fun roomFile(id: String) = File(rootDir, safeId(id) + ROOM_SUFFIX)
    private fun messagesFile(id: String) = File(rootDir, safeId(id) + ".messages.jsonl")
    private fun memoryFile(id: String) = File(rootDir, safeId(id) + ".memory.md")

    private fun safeId(id: String): String {
        require(id.isNotBlank() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) { "bad room id: $id" }
        return id
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        private const val ROOM_SUFFIX = ".room.json"
        internal val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun fromContext(context: android.content.Context): RoomStore =
            RoomStore(File(context.filesDir, "novel/rooms"))
    }
}
