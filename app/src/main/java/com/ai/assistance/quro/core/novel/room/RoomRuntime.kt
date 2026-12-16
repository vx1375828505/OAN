package com.ai.assistance.quro.core.novel.room

import android.content.Context
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.agent.runtime.TurnContext
import com.ai.assistance.quro.debug.HeadlessChatRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-novel-room] 写作群聊在 App 里的入口：把引擎、调度接到真的会话上。
 *
 * - 一个房间 = 一个「锚点」会话（会话列表里叫「群聊 · 标题」）+ 每个成员一个子会话，
 *   子会话挂在锚点下面，侧边栏会话树里展开就能看到每个角色自己的对话。
 * - 点锚点会话打开的是群聊页，不是普通对话页（见 ChatSplitScaffoldRoute）。
 * - 成员回话走 [HeadlessChatRunner.runTurn]，跟子代理、定时任务同一条发送路径，
 *   用的是成员会话自己的模型和工具。
 */
object RoomRuntime {

    @Volatile private var scheduler: RoomScheduler? = null
    @Volatile private var anchors: Map<String, String> = emptyMap()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun scheduler(context: Context): RoomScheduler {
        scheduler?.let { return it }
        synchronized(this) {
            scheduler?.let { return it }
            val app = context.applicationContext
            val engine = RoomEngine(RoomStore.fromContext(app))
            val s = RoomScheduler(
                engine = engine,
                scope = scope,
                runTurn = { sessionId, prompt ->
                    runCatching { syncModel(app as MinisApp, sessionId) }
                    HeadlessChatRunner.runTurn(sessionId, prompt, TurnContext(context = app, sessionId = sessionId))
                },
                onMessage = { room, preview ->
                    // 锚点会话在会话列表里显示最新一条，并排到前面。
                    val repo = (app as? MinisApp)?.chatRepositoryOrNull
                    if (repo != null) {
                        scope.launch(Dispatchers.IO) {
                            runCatching { repo.dao.updateLastMessage(room.anchorSessionId, preview, System.currentTimeMillis()) }
                        }
                    }
                },
            )
            anchors = engine.rooms().associate { it.anchorSessionId to it.id }
            scheduler = s
            return s
        }
    }

    /** 这个会话是不是某个群聊的锚点；是就返回房间 id。 */
    fun roomIdForSession(context: Context, sessionId: String?): String? {
        if (sessionId == null) return null
        scheduler(context)
        return anchors[sessionId]
    }

    /**
     * 建群：先建锚点会话，再给每个成员建一个挂在它下面的子会话。
     * 返回房间（打开它用 [Room.anchorSessionId]）。
     */
    suspend fun createRoom(context: Context, title: String, members: List<Pair<String, String>>): Room =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext as MinisApp
            val s = scheduler(app)
            val cleanTitle = title.trim()
            require(cleanTitle.isNotEmpty()) { "room title is blank" }
            members.forEach { (name, _) -> RoomNames.requireValid(name) }
            require(members.map { it.first.trim().lowercase() }.toSet().size == members.size) { "成员名字重复了" }
            require(members.isNotEmpty()) { "至少要有一个成员" }
            val modelId = defaultModelId(app)
            val anchor = app.chatRepository.createSession(
                modelId = modelId,
                title = RoomNames.anchorTitle(cleanTitle),
                memoryEnabled = false,
            )
            var room = s.withEngine { createRoom(cleanTitle, anchor.id) }
            for ((name, note) in members) {
                room = addMemberInternal(app, s, room, name, note, modelId)
            }
            anchors = anchors + (anchor.id to room.id)
            room
        }

    suspend fun addMember(context: Context, roomId: String, name: String, note: String): Room =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext as MinisApp
            val s = scheduler(app)
            RoomNames.requireValid(name)
            val room = s.withEngineQuiet { room(roomId) } ?: error("room not found: $roomId")
            require(room.members.none { it.status != MemberStatus.REMOVED && it.displayName.equals(name.trim(), ignoreCase = true) }) {
                "已经有叫「${name.trim()}」的成员了"
            }
            addMemberInternal(app, s, room, name, note, defaultModelId(app))
        }

    private suspend fun addMemberInternal(
        app: MinisApp,
        s: RoomScheduler,
        room: Room,
        name: String,
        note: String,
        modelId: String,
    ): Room {
        val child = app.chatRepository.createSession(
            modelId = modelId,
            title = RoomNames.memberTitle(name.trim(), room.title),
            memoryEnabled = false,
            parentSessionId = room.anchorSessionId,
        )
        return s.withEngine { addMember(room.id, name, child.id, note) }
    }

    /** 群聊成员能选的模型（id → 名字），按设置里的顺序。 */
    data class ModelOption(val entryId: String, val name: String, val provider: String)

    fun modelOptions(context: Context): List<ModelOption> {
        val repo = (context.applicationContext as MinisApp).providerRepository
        return repo.allVisibleEntries().map { e ->
            ModelOption(e.id, e.model.displayName, repo.instance(e.providerInstanceId)?.label.orEmpty())
        }
    }

    /**
     * [T-novel-room-model] 给成员换模型（[entryId] 为空 = 跟随默认）。
     * 存进房间；它没在想的话马上切它的会话，在想就等这轮完、下一轮开跑前再切。
     */
    fun setMemberModel(context: Context, roomId: String, memberId: String, entryId: String?) {
        val app = context.applicationContext as MinisApp
        val s = scheduler(app)
        val room = s.withEngine { setMemberModel(roomId, memberId, entryId) }
        val member = room.member(memberId) ?: return
        if (s.busy.value[roomId]?.contains(memberId) == true) return
        scope.launch { runCatching { syncModel(app, member.sessionId) } }
    }

    /** 成员会话的模型对齐到它该用的那个（每轮开跑前都对一次）。 */
    private suspend fun syncModel(app: MinisApp, sessionId: String) {
        val member = scheduler(app).withEngineQuiet {
            rooms().firstNotNullOfOrNull { r -> r.members.firstOrNull { it.sessionId == sessionId } }
        } ?: return
        val repo = app.providerRepository
        val cfg = repo.config.value
        val defaultGroup = cfg.defaultPrimaryGroupId?.takeIf { gid -> cfg.modelGroups.any { it.id == gid } }
        val target = RoomModelChoice.resolve(member.modelEntryId, repo.allVisibleEntries().map { it.id }, defaultGroup)
        val vm = HeadlessChatRunner.existingViewModel(sessionId)
        if (vm == null) {
            // 会话还没在内存里：写进它的绑定，下次打开/开跑时按绑定恢复。
            when (target) {
                is RoomModelChoice.Target.Entry -> HeadlessChatRunner.applyModelOverride(app, sessionId, target.entryId, null)
                is RoomModelChoice.Target.Group -> HeadlessChatRunner.applyModelOverride(app, sessionId, null, target.groupId)
                RoomModelChoice.Target.None -> Unit
            }
            return
        }
        if (vm.isStreaming.value) return
        withContext(Dispatchers.Main) {
            when (target) {
                is RoomModelChoice.Target.Entry ->
                    if (vm.activeEntryId.value != target.entryId || vm.selectedGroupId.value != null) {
                        // selectEntry 会把它记成「上次用的模型」，新对话会默认用它；群聊里换模型不该影响那个。
                        val prev = repo.lastUsedEntryId
                        vm.selectEntry(target.entryId)
                        repo.lastUsedEntryId = prev
                    }
                is RoomModelChoice.Target.Group ->
                    if (vm.selectedGroupId.value != target.groupId) vm.selectGroup(target.groupId)
                RoomModelChoice.Target.None -> Unit
            }
        }
    }

    private fun defaultModelId(app: MinisApp): String =
        app.providerRepository.allVisibleEntries().firstOrNull()?.baseModel?.id
            ?: error("还没有可用的模型，先在设置里加一个")
}

/** 群聊的命名规则（纯函数，单测可测）。 */
object RoomNames {
    const val MAX_NAME = 16

    fun anchorTitle(title: String) = "群聊 · $title"

    fun memberTitle(name: String, roomTitle: String) = "$name · $roomTitle"

    /** 成员名：不能空、不能带 @ 和空白、最多 16 个字。 */
    fun problem(name: String): String? {
        val n = name.trim()
        return when {
            n.isEmpty() -> "名字不能空"
            n.length > MAX_NAME -> "名字最多 $MAX_NAME 个字"
            n.any { it == '@' || it == '＠' || it.isWhitespace() } -> "名字里不能有 @ 或空格"
            else -> null
        }
    }

    fun requireValid(name: String) {
        problem(name)?.let { throw IllegalArgumentException(it) }
    }
}
