package com.ai.assistance.quro.core.novel.handoff

import android.content.Context
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.debug.HeadlessChatRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-novel-handoff] 换模型接着写（照 Codex Host 的交接流程）：
 * 新开一条对话、绑你选的模型，把源对话打成交接包（[HandoffPack]）作为第一条消息发给新模型；
 * 源对话一点不动。新对话里这条消息画成「交接分割线」，点它能回到源对话。
 */
object HandoffRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 交接给 [entryId] 对应的模型，返回新对话的 id。源对话没有已完成的轮次时报错。 */
    suspend fun handoff(context: Context, sourceSessionId: String, entryId: String): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext as MinisApp
        val repo = app.chatRepository
        val source = repo.dao.getSession(sourceSessionId) ?: error("找不到这段对话")
        val entry = app.providerRepository.allVisibleEntries().firstOrNull { it.id == entryId }
            ?: error("这个模型用不了了，换一个试试")
        val rows = repo.loadMessages(sourceSessionId)
        val turns = HandoffPack.turnsOf(rows.map { it.role to HeadlessChatRunner.extractText(it.partsJson) })
        require(turns.isNotEmpty()) { "这段对话还没有写完的一轮，没法交接" }
        val fromModel = rows.lastOrNull { it.role == "assistant" && !it.modelDisplayName.isNullOrBlank() }?.modelDisplayName
            ?: source.modelId
        val toModel = entry.model.displayName
        val title = source.title?.takeIf { it.isNotBlank() } ?: "未命名对话"
        val pack = HandoffPack.build(
            sourceSessionId = sourceSessionId,
            sourceTitle = title,
            fromModel = fromModel,
            toModel = toModel,
            turns = turns,
        )
        val target = repo.createSession(
            modelId = entry.baseModel.id,
            title = HandoffNames.targetTitle(title),
            memoryEnabled = source.memoryEnabled == 1,
        )
        HeadlessChatRunner.applyModelOverride(app, target.id, entry.id, null)
        // 发出去就返回，不等模型回完：新对话打开后能看到它在回。
        scope.launch {
            runCatching {
                HeadlessChatRunner.prompt(
                    context = app,
                    sessionId = target.id,
                    text = HandoffPack.firstPrompt(pack.text),
                    wait = false,
                    timeoutMs = 600_000L,
                )
            }
        }
        target.id
    }
}

object HandoffNames {
    /** 新对话的标题：原标题后面加「接力」，多次交接不重复叠加。 */
    fun targetTitle(sourceTitle: String): String {
        val base = sourceTitle.trim().removeSuffix(SUFFIX).trim().ifEmpty { "未命名对话" }
        return base + SUFFIX
    }

    const val SUFFIX = " · 接力"
}
