package com.ai.assistance.quro.agent.runtime

/**
 * [T-mcp-subagent-gate] 让"会话里关掉 MCP"真正拦住子代理的命令行调用。
 *
 * 背景：子代理调 MCP 是跑 `minis-mcp-cli`（Python 进程），它直接读
 * `/var/minis/mcp-servers/servers.json`，不经过 App 的会话开关——所以就算用户
 * 在会话里关了某个 MCP，子代理在命令行里照样能调。
 *
 * 这道门补在进程环境变量上：受管的子会话进程带一个 `MINIS_MCP_ALLOWED`
 * （逗号分隔的允许名单），`main.py` 据此放行 / 拒绝。名单每次现查会话开关，
 * 不是快照——开 / 关工具的钩子不用动。
 *
 * 边界（照实写）：子代理手里有命令行和 Python，存心绕（自己 unset 变量、自己写
 * 程序硬读 servers.json）是挡不住的。这道门拦的是正常调用，以及网页 / 提示词诱导
 * 出来的恶意命令。另外 `minis-mcp-cli` 的 lib 目录在 guest 里只读，脚本本身改不了。
 */
object McpSessionGate {

    /** 当前受管子会话 id。内存集合：进程活着的会话才需要这条环境变量。 */
    private val managed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** (sessionId) -> 允许的 MCP 服务器 id 列表，在 MCPRepository 初始化时设。 */
    @Volatile var resolver: ((String) -> List<String>)? = null

    /** 新派活 / 续跑、给子代理授了 MCP 工具时登记。 */
    fun manage(sessionId: String) {
        if (sessionId.isNotBlank()) managed.add(sessionId)
    }

    fun unmanage(sessionId: String) {
        managed.remove(sessionId)
    }

    /**
     * 受管子会话的额外环境变量；主对话或未受管会话返回 null（行为不变）。
     * 空名单也返回 `MINIS_MCP_ALLOWED=""`——"一个都不许"必须明确，不能等于"没这道门"。
     */
    fun envFor(sessionId: String): Pair<String, String>? {
        if (sessionId !in managed) return null
        val allowed = resolver?.invoke(sessionId)?.joinToString(",") ?: ""
        return "MINIS_MCP_ALLOWED" to allowed
    }
}
