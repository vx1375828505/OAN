package com.ai.assistance.quro.core.novel.graph

import android.content.Context
import android.util.Log
import com.ai.assistance.quro.MinisApp
import com.ai.assistance.quro.agent.runtime.TurnContext
import com.ai.assistance.quro.agent.runtime.TurnStatus
import com.ai.assistance.quro.core.tools.novel.RelationGraphTool
import com.ai.assistance.quro.debug.HeadlessChatRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * [T-novel-graph-ai] 关系图页的「让 AI 重新生成」。
 *
 * 新开一段对话（标题「关系图 · 书名」，会话列表里看得到，点进去能看 AI 读到哪了），
 * 用用户的默认模型，让 AI 用 [RelationGraphTool] 按页读全书、边读边写。界面盯着图文件的改动时间刷新，
 * 所以人物和关系是一批批「长」出来的，不用等全部读完。
 *
 * 一本书同一时间只跑一个；App 被杀掉就停了，图里留着已经写进去的部分，再点一次接着重来。
 */
object RelationGraphGenerator {

    private const val TAG = "RelationGraphGen"

    /** 一本书全读完可能要很久：给到 40 分钟。 */
    private const val TIMEOUT_MS = 40 * 60_000L

    sealed class State {
        data class Running(val sessionId: String, val startedAt: Long) : State()
        data class Done(val at: Long, val summary: String) : State()
        data class Failed(val message: String) : State()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    fun isRunning(workId: String): Boolean = _states.value[workId] is State.Running

    /** 开始重新生成；已经在跑就返回 false。 */
    fun start(context: Context, workId: String, workTitle: String): Boolean {
        val app = context.applicationContext as? MinisApp ?: return false
        synchronized(this) {
            if (isRunning(workId)) return false
            _states.update { it + (workId to State.Running("", System.currentTimeMillis())) }
        }
        scope.launch {
            val result = runCatching {
                val modelId = app.providerRepository.allVisibleEntries().firstOrNull()?.baseModel?.id
                    ?: error("还没有可用的模型，先在设置里加一个")
                val session = app.chatRepository.createSession(
                    modelId = modelId,
                    title = "关系图 · ${workTitle.take(24)}",
                    memoryEnabled = false,
                )
                // 不指定模型 = 跟随用户的默认模型组（和新开对话一样）。
                runCatching { HeadlessChatRunner.applyModelOverride(app, session.id, null, null) }
                _states.update { it + (workId to State.Running(session.id, System.currentTimeMillis())) }
                HeadlessChatRunner.runTurn(
                    session.id,
                    prompt(workId, workTitle),
                    TurnContext(context = app, sessionId = session.id, timeoutMs = TIMEOUT_MS),
                )
            }
            val state = result.fold(
                onSuccess = { r ->
                    when (r.status) {
                        TurnStatus.COMPLETED -> State.Done(System.currentTimeMillis(), r.text.orEmpty().trim().take(400))
                        TurnStatus.TIMEOUT -> State.Failed("读得太久，先停下了；已经认出来的人物和关系都留在图里")
                        else -> State.Failed(r.error?.take(200) ?: "没有跑完（${r.status.wire}）")
                    }
                },
                onFailure = { e ->
                    Log.w(TAG, "generate failed", e)
                    State.Failed(e.message?.take(200) ?: e.javaClass.simpleName)
                },
            )
            _states.update { it + (workId to state) }
        }
        return true
    }

    /** 收起结果提示（界面关掉提示条时调）。 */
    fun dismiss(workId: String) {
        _states.update { m -> if (m[workId] is State.Running) m else m - workId }
    }

    internal fun prompt(workId: String, workTitle: String): String = """
        请从正文重新生成《$workTitle》的人物关系图（work_id=$workId），全程用 ${RelationGraphTool.NAME} 工具，每次调用都带 work_id=$workId。

        1. action=source page=0 读人物资料，再从 page=1 开始一页页往后读，直到工具说「这是最后一页」。
        2. 每读完一两页就 action=upsert 写一次，别攒到最后。第一次 upsert 带 replace=true 清掉旧图，之后都不要再带。
           - people：每个有名有姓、真正出场的人物。role 标分量（protagonist 主角 / major 重要配角 / supporting 配角 / minor 路人），写 faction（门派、家族、组织）、aliases（外号、称呼）、一句话 summary。
           - relations：只写有实际互动或明确交代的关系，同一对人只写一条最主要的。type 用 2–6 个字的具体说法（如「师徒」「青梅竹马」「杀父之仇」），kind 选大类，strength 1–5，evidence 写「第N章 什么事」。
           - 关系后来变了（朋友反目、仇人和解），按最新的状态再 upsert 一次，note 写清怎么变的。
        3. 全部读完后 action=read 看一遍：同一个人的两个名字用 merge_person 合并；只露过一次面、跟谁都没关系的路人可以删掉。
        4. 只动关系图，不改正文和任何文件，也不用问我问题。

        最后用一两句话说一下结果：多少人、多少条关系、主要有哪几个阵营。
    """.trimIndent()
}
