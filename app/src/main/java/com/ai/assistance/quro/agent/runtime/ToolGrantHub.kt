package com.ai.assistance.quro.agent.runtime

import java.util.concurrent.ConcurrentHashMap

/**
 * [T-subagent-tool-request] 子代理干活中途缺工具 / 缺写入权限时，向总管申请；总管批了再给它开。
 *
 * 主人 12-10 定：工具默认全关、总管派活时点名给；子代理中途发现缺了，跟总管说，总管给开，
 * 整个过程记进协作动态。风险大的（联网：浏览器、MCP 服务器；写入新目录：能改能删文件）
 * 总管要先在对话里问用户，用户点头才开——这一条由软件硬性把关（[unapproved]），
 * 和写前确认那道门同一个做法：本轮 `user_ask` 批准过的问题里点到了它，才算批准。
 *
 * 这里只管「谁在听」和纯判断；真正改开关、发消息在 ChatViewModel 里：
 * - 申请：子代理的 `request_tools` → [request] → 总管那段对话注册的处理函数（按子会话 id 找）；
 * - 批准：总管的 `subagent_task action=steer` 带 `tools` / `write_paths` → [grant] → 派活时注册的钩子（按任务 id 找）。
 */
object ToolGrantHub {

    const val EVENT_TOOL_REQUEST = "collab.tool_request"
    const val EVENT_TOOL_GRANT = "collab.tool_grant"

    /** 浏览器在「工具」名单里的名字（与 HelperRunner.BROWSER_TOOL_GRANT 一致）。 */
    const val BROWSER = "browser"

    /** 一次最多申请 / 批几样，和派活时一样。 */
    const val MAX_ITEMS = 8

    /** 一次申请写入的目录最多几个，和派活时的 write_paths 一样。 */
    const val MAX_WRITE_PATHS = 3

    data class Request(val tools: List<String>, val writePaths: List<String>, val reason: String)

    fun interface RequestHandler {
        /** 返回给子代理看的回执（送到了 / 为什么没送）。 */
        fun onRequest(request: Request): String
    }

    fun interface GrantHook {
        fun grant(tools: List<String>, writePaths: List<String>)
    }

    /** [T-collab-tool-edit] 用户在协作动态卡片上手动关掉几样工具。 */
    fun interface RevokeHook {
        fun revoke(tools: List<String>)
    }

    private val handlers = ConcurrentHashMap<String, RequestHandler>()
    private val hooks = ConcurrentHashMap<String, GrantHook>()
    private val revokeHooks = ConcurrentHashMap<String, RevokeHook>()

    fun registerRequestHandler(childSessionId: String, handler: RequestHandler) {
        handlers[childSessionId] = handler
    }

    fun registerGrantHook(jobId: String, hook: GrantHook) {
        hooks[jobId] = hook
    }

    fun registerRevokeHook(jobId: String, hook: RevokeHook) {
        revokeHooks[jobId] = hook
    }

    /** [T-collab-tool-edit] 关掉工具；子代理已经不在跑了返回 false。 */
    fun revoke(jobId: String, tools: List<String>): Boolean {
        val hook = revokeHooks[jobId] ?: return false
        hook.revoke(tools)
        return true
    }

    /** [T-collab-tool-edit] 这件活还能不能改工具（子代理在跑、两条线都接着）。 */
    fun canEdit(jobId: String): Boolean = hooks.containsKey(jobId) && revokeHooks.containsKey(jobId)

    /**
     * [T-collab-tool-edit] 用户在卡片上勾选后，和现有的比出「要开的」「要关的」。
     * 写入目录不在这里改（风险大，仍走总管 + 对话里问你）。
     */
    fun diff(current: List<String>, wanted: List<String>): Pair<List<String>, List<String>> {
        val now = current.toSet()
        val want = wanted.toSet()
        return wanted.filter { it !in now }.distinct() to current.filter { it !in want }.distinct()
    }

    /** [T-collab-tool-edit] 用户手动改了工具后，发给子代理的那句话（时间线上另有一行，不重复列）。 */
    fun userEditNotice(added: List<String>, removed: List<String>): String = buildString {
        append(USER_EDIT_NOTICE_PREFIX)
        if (added.isNotEmpty()) append(" added ").append(added.joinToString(", ")).append('.')
        if (removed.isNotEmpty()) append(" removed ").append(removed.joinToString(", ")).append('.')
        append(" Use only the tools you have now; if something you need is gone, say so in your result.")
    }

    const val USER_EDIT_NOTICE_PREFIX = "The user changed your tools on the Team activity board:"

    /** 子代理申请；没有总管在听（比如 App 重启后的残局）返回 null。 */
    fun request(childSessionId: String, request: Request): String? =
        handlers[childSessionId]?.onRequest(request)

    /** 总管批准；子代理已经不在跑了返回 false。 */
    fun grant(jobId: String, tools: List<String>, writePaths: List<String>): Boolean {
        val hook = hooks[jobId] ?: return false
        hook.grant(tools, writePaths)
        return true
    }

    /** 申请里的工具名：逗号 / 中文逗号 / 换行分隔，去空去重，最多 [MAX_ITEMS] 个。 */
    fun parseNames(raw: String): List<String> =
        raw.split(',', '\n', ';', '，', '、')
            .map { it.trim().trim('"', '\'', '[', ']', '`').trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_ITEMS)

    /** 申请写入的目录：只收挂载目录下的绝对路径（书都在这里），去掉末尾斜杠，最多 [MAX_WRITE_PATHS] 个。 */
    fun parseWritePaths(raw: String): List<String> =
        raw.split(',', '\n', ';', '，')
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("/var/minis/mounts/") && it.length > "/var/minis/mounts/".length && !it.contains("/../") && !it.endsWith("/..") }
            .distinct()
            .take(MAX_WRITE_PATHS)

    /** 风险大的工具：浏览器、任何 MCP 服务器（都会联网）。技能只是说明书，不算。 */
    fun riskyTools(tools: List<String>, mcpIds: Set<String>): List<String> =
        tools.filter { it == BROWSER || it in mcpIds }

    /**
     * 还没被用户批准的风险项。批准 = 本轮某条 `user_ask(confirm)` 被批准的问题里：
     * 工具名原样出现；目录则是问题里写的某个绝对路径就是它或它的上级（按路径分段比，`/书` 不算 `/书2` 的上级）。
     */
    fun unapproved(riskyTools: List<String>, writePaths: List<String>, approvals: Set<String>): List<String> {
        val tools = riskyTools.filter { t -> approvals.none { it.contains(t) } }
        val paths = writePaths.filter { p -> approvals.none { a -> isSameOrUnder(p, a.trimEnd('/')) } }
        return tools + paths
    }

    private fun isSameOrUnder(path: String, base: String): Boolean =
        base.startsWith("/") && (path == base || path.startsWith("$base/"))

    /** 送给总管的那段话（放在 agent_callback 里，模型读）。 */
    fun leadNotice(jobId: String, request: Request, risky: List<String>): String = buildString {
        append("TOOL REQUEST — this sub agent asks for more than you gave it.\n")
        if (request.tools.isNotEmpty()) append("Tools: ").append(request.tools.joinToString(", ")).append('\n')
        if (request.writePaths.isNotEmpty()) append("Write access to: ").append(request.writePaths.joinToString(", ")).append('\n')
        append("Reason: ").append(request.reason.ifBlank { "(none given)" }).append('\n')
        append("Decide now. To grant, call subagent_task action=steer job_id=").append(jobId.take(12))
            .append(" with `tools` and/or `write_paths` set to what you approve (a short `message` is optional). ")
        if (risky.isNotEmpty()) {
            append("These need the USER's OK first, because they reach the network or can change/delete files: ")
                .append(risky.joinToString(", "))
                .append(". Ask with user_ask (confirm), naming each of them in the question, then steer in the same turn — ")
                .append("the app refuses the grant otherwise. ")
        }
        append("Ordinary skills you may grant yourself if the task really needs them. ")
        append("To refuse, steer with a message saying so and what to do instead. ")
        append("Record the outcome with collab_note.")
    }
}
