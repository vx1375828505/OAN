package com.ai.assistance.quro.core.novel.room

import com.ai.assistance.quro.agent.runtime.TurnResult
import com.ai.assistance.quro.agent.runtime.TurnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * [T-novel-room] 群聊的叫醒调度（流程照 Codex Host 群聊重写）。不碰 Android，单测直接跑。
 *
 * - 被叫醒的成员各跑各的，可以同时；同一个成员一次只跑一轮，跑着的时候又被叫，
 *   就记一笔，跑完这轮马上再跑一轮（新消息一起看）。
 * - 一轮 = 拼提示（[RoomEngine.promptFor]）→ 发进它自己的会话 → 拿回复 →
 *   [RoomEngine.postAgent]（回 [[NO_REPLY]] 不进群）→ 叫醒它 @ 到的人。
 * - 没回上（出错、超时、被拒）就在群里留一条系统消息，不重试，不卡住别人。
 * - 到接力上限：群里留一条系统消息，等人说话。
 * - 对引擎的调用都在同一把锁里，几个成员同时回话也不会互相覆盖房间状态。
 */
class RoomScheduler(
    private val engine: RoomEngine,
    private val scope: CoroutineScope,
    /** 在成员会话 [sessionId] 里跑一轮，返回它的回复。 */
    private val runTurn: suspend (sessionId: String, prompt: String) -> TurnResult,
    /** 群里每进一条消息调一次（锚点会话的预览用），参数是房间和「谁: 说了什么」。 */
    private val onMessage: (room: Room, preview: String) -> Unit = { _, _ -> },
) {
    private val lock = Any()

    private val _busy = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    /** 房间 id → 正在想的成员 id。 */
    val busy: StateFlow<Map<String, Set<String>>> = _busy.asStateFlow()

    private val _revision = MutableStateFlow(0L)
    /** 群里有新消息或房间变了就 +1，界面据此刷新。 */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** 跑着的时候又被叫醒的成员（房间:成员）。 */
    private val again = HashSet<String>()

    /** 改房间（建群、加人、静音……），改完通知界面刷新。 */
    fun <T> withEngine(block: RoomEngine.() -> T): T = synchronized(lock) { engine.block() }.also { bump() }

    /** 只读，不通知界面（界面自己读的时候用，不然会自己叫醒自己）。 */
    fun <T> withEngineQuiet(block: RoomEngine.() -> T): T = synchronized(lock) { engine.block() }

    /** 人在群里说话。 */
    fun send(roomId: String, text: String): RoomEngine.Posted {
        val posted = synchronized(lock) { engine.postHuman(roomId, text) }
        bump()
        announce(posted.room, posted.message)
        wake(roomId, posted.wake)
        return posted
    }

    fun wake(roomId: String, memberIds: List<String>) {
        for (id in memberIds) {
            val key = "$roomId:$id"
            val start = synchronized(lock) {
                if (_busy.value[roomId]?.contains(id) == true) {
                    again += key
                    false
                } else {
                    setBusy(roomId, id, true)
                    true
                }
            }
            if (start) scope.launch { runLoop(roomId, id) }
        }
    }

    private suspend fun runLoop(roomId: String, memberId: String) {
        val key = "$roomId:$memberId"
        try {
            while (true) {
                runOnce(roomId, memberId)
                val more = synchronized(lock) { again.remove(key) }
                if (!more) break
            }
        } finally {
            synchronized(lock) {
                again.remove(key)
                setBusy(roomId, memberId, false)
            }
        }
    }

    private suspend fun runOnce(roomId: String, memberId: String) {
        val prep = synchronized(lock) {
            val room = engine.room(roomId) ?: return
            val member = room.member(memberId)?.takeIf { it.status == MemberStatus.ACTIVE } ?: return
            member to engine.promptFor(roomId, memberId)
        }
        val (member, prompt) = prep
        val result = try {
            runTurn(member.sessionId, prompt)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            TurnResult(TurnStatus.ERROR, error = e.message ?: e.javaClass.simpleName)
        }
        val text = result.text
        if (result.status != TurnStatus.COMPLETED || text == null) {
            val sys = synchronized(lock) {
                engine.postSystem(roomId, failureNote(member.displayName, result)) to engine.room(roomId)
            }
            bump()
            sys.second?.let { announce(it, sys.first) }
            return
        }
        val posted = synchronized(lock) {
            val p = engine.postAgent(roomId, memberId, text)
            val sys = if (RoomRouter.Note.PAUSED_AT_LIMIT in p.notes) {
                engine.postSystem(roomId, pausedNote(p.room.relayLimit))
            } else {
                null
            }
            Triple(p, sys, engine.room(roomId) ?: p.room)
        }.let { (p, sys, room) ->
            announce(room, p.message)
            if (sys != null) announce(room, sys)
            p
        }
        bump()
        wake(roomId, posted.wake)
    }

    private fun setBusy(roomId: String, memberId: String, on: Boolean) {
        _busy.update { m ->
            val set = m[roomId].orEmpty().let { if (on) it + memberId else it - memberId }
            if (set.isEmpty()) m - roomId else m + (roomId to set)
        }
    }

    private fun bump() = _revision.update { it + 1 }

    private fun announce(room: Room, m: RoomMessage?) {
        if (m == null) return
        val who = if (m.kind == AuthorKind.SYSTEM) "" else engine.nameOf(room, m) + ": "
        runCatching { onMessage(room, previewOf(who + m.text)) }
    }

    companion object {
        fun failureNote(name: String, r: TurnResult): String = when {
            r.status == TurnStatus.TIMEOUT || r.timedOut -> "「$name」这一轮太久没回完，先停下了。"
            r.status == TurnStatus.COMPLETED -> "「$name」这一轮没有回话。"
            else -> "「$name」没回上：${(r.error ?: r.text ?: r.status.name).take(200)}"
        }

        fun previewOf(text: String): String =
            text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 80) it.take(80) + "…" else it }

        fun pausedNote(limit: Int): String =
            "角色之间已经接力 $limit 次，先停一下；你说句话就继续。"
    }
}
