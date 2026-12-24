package com.ai.assistance.quro.mcp.local

import android.content.Context
import android.util.Log
import com.ai.assistance.quro.core.tools.novel.RelationGraphTool
import com.ai.assistance.quro.data.repository.MCPRepository
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking

/**
 * [T-novel-graph-ai] 软件自带的本机 MCP 服务（Streamable HTTP，只监听 127.0.0.1）。
 *
 * 为什么要有：主人要关系图「是工具，走 mcp，让 ai 能操作起来」。应用内的 AI 直接用原生工具
 * `novel_relation_graph`；沙箱里的 `minis-mcp-cli`、以及以后别的 MCP 客户端，走这里调同一个工具。
 *
 * - 只听回环地址，外部网络连不进来；另带一个随机 token（存在应用私有偏好里），
 *   同一台手机上的别的应用不带 token 也调不动。
 * - 首次启动把自己登记进 MCP 列表（id = `oan`，默认开启）；之后以列表里那一条为准：
 *   用户在设置（或经配置确认）里关掉它，端口随即关闭；删掉它，端口关闭且下次启动不再恢复；
 *   重新打开（或重新添加 `oan`）才重新监听并把地址与 token 写回那一条。
 * - 一次请求一条连接（Connection: close），不维持 SSE 流：MCP 规范允许服务端只回 application/json。
 */
class OanLocalMcpServer(private val context: Context) {

    companion object {
        private const val TAG = "OanLocalMcp"
        const val SERVER_ID = "oan"
        private const val PREFS = "oan_local_mcp"
        private const val KEY_TOKEN = "token"
        // 条目曾经存在过（我们登记的或用户自己加的）。有了它，条目不见就只可能是
        // 用户删的，不再当成首次启动重新登记。条目还在时每次启动都会补记，所以
        // 老版本升级上来、条目还在的用户不受影响。
        private const val KEY_SEEDED = "seeded"
        private const val PREFERRED_PORT = 47321
        private const val PORT_TRIES = 10
        private const val MAX_BODY = 4 * 1024 * 1024
        private const val READ_TIMEOUT_MS = 30_000

        @Volatile
        private var instance: OanLocalMcpServer? = null

        /** 应用启动时调一次；重复调用不会起第二个。 */
        fun startOnce(context: Context, mcpRepository: MCPRepository) {
            if (instance != null) return
            synchronized(this) {
                if (instance != null) return
                val s = OanLocalMcpServer(context.applicationContext)
                instance = s
                Thread({ s.watch(mcpRepository) }, "oan-mcp-watch").apply { isDaemon = true }.start()
            }
        }

        /** 条目状态决定端口开不开。[entryEnabled] 为 null 表示列表里没有 `oan`。 */
        internal enum class DesiredState { SEED_AND_LISTEN, LISTEN, STOP }

        internal fun desiredState(entryEnabled: Boolean?, seeded: Boolean): DesiredState = when {
            entryEnabled == true -> DesiredState.LISTEN
            entryEnabled == false -> DesiredState.STOP
            // 没有条目：从没登记过才是首次启动；登记过又不见了就是用户删的。
            seeded -> DesiredState.STOP
            else -> DesiredState.SEED_AND_LISTEN
        }
    }

    private val lock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var watching = false

    internal val isListening: Boolean get() = serverSocket?.isClosed == false
    internal val listeningPort: Int? get() = serverSocket?.takeIf { !it.isClosed }?.localPort

    private val tools: List<OanMcpProtocol.Tool> by lazy {
        listOf(
            OanMcpProtocol.Tool(RelationGraphTool.definition()) { args ->
                val r = RelationGraphTool.execute(args, null, context)
                r.output to r.success
            },
        )
    }

    private val workers = Executors.newFixedThreadPool(3) { r -> Thread(r, "oan-mcp").apply { isDaemon = true } }

    private fun prefs() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isSeeded(): Boolean = prefs().getBoolean(KEY_SEEDED, false)

    private fun markSeeded() {
        if (!isSeeded()) prefs().edit().putBoolean(KEY_SEEDED, true).apply()
    }

    private val token: String by lazy {
        val prefs = prefs()
        prefs.getString(KEY_TOKEN, null)?.takeIf { it.length >= 32 } ?: run {
            val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
            val t = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_TOKEN, t).apply()
            t
        }
    }

    /**
     * 盯着 MCP 列表：设置页开关与删除、配置确认链路的写入、CLI 改文件后的
     * reloadFromDisk，最后都落到 [MCPRepository.servers]，所以只观察这一处就够。
     * 首次发射即当前状态，相当于启动时先按条目状态决定开不开端口。
     */
    internal fun watch(mcpRepository: MCPRepository) {
        if (watching) return
        watching = true
        runBlocking {
            mcpRepository.servers.collect { servers ->
                // 一次对齐失败不能把观察线程带走，否则之后开关就再也不生效了。
                runCatching { reconcile(mcpRepository, servers) }
                    .onFailure { Log.w(TAG, "reconcile failed", it) }
            }
        }
    }

    /** 按当前条目状态开或关端口。只在观察线程上调用，天然串行。 */
    internal fun reconcile(
        repo: MCPRepository,
        servers: List<MCPRepository.MCPServerConfig>,
    ) {
        val entry = servers.firstOrNull { it.id == SERVER_ID }
        if (entry != null) markSeeded()
        when (desiredState(entry?.enabled, isSeeded())) {
            DesiredState.STOP -> stopListening()
            DesiredState.LISTEN -> ensureListening(repo, seedIfMissing = false)
            DesiredState.SEED_AND_LISTEN -> ensureListening(repo, seedIfMissing = true)
        }
    }

    private fun ensureListening(repo: MCPRepository, seedIfMissing: Boolean) {
        synchronized(lock) {
            val current = serverSocket
            if (current != null && !current.isClosed) return
            val socket = bind() ?: run {
                Log.w(TAG, "no loopback port available; local MCP off")
                return
            }
            serverSocket = socket
            Thread({ acceptLoop(socket) }, "oan-mcp-accept").apply { isDaemon = true }.start()
            // 登记时再现查一次条目：绑定期间用户刚关掉或删掉，就把端口收回去，
            // 不留一个列表里看不见却还在听的服务。登记本身抛错则保留监听，
            // 与旧行为一致（条目下次启动会再对齐）。
            val keep = runCatching { register(repo, socket.localPort, seedIfMissing) }
                .onFailure { Log.w(TAG, "register failed", it) }
                .getOrDefault(true)
            if (!keep) {
                stopListeningLocked()
                return
            }
            Log.i(TAG, "listening on 127.0.0.1:${socket.localPort}")
        }
    }

    private fun stopListening() {
        synchronized(lock) { stopListeningLocked() }
    }

    private fun stopListeningLocked() {
        val socket = serverSocket ?: return
        serverSocket = null
        runCatching { socket.close() }
        Log.i(TAG, "stopped listening (oan disabled or removed)")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (socket.isClosed) break
                // 非关停的 accept 失败（例如文件描述符暂时耗尽）别空转。
                runCatching { Thread.sleep(100) }
                continue
            }
            workers.execute { serve(client) }
        }
    }

    private fun bind(): ServerSocket? {
        val loopback = InetAddress.getByName("127.0.0.1")
        for (i in 0 until PORT_TRIES) {
            runCatching { return ServerSocket(PREFERRED_PORT + i, 16, loopback) }
        }
        return runCatching { ServerSocket(0, 16, loopback) }.getOrNull()
    }

    /**
     * 登记 / 更新 MCP 列表里的 `oan` 一条，返回端口是否该继续开着。
     * 只在端口刚打开时调用：监听期间用户改那一条（例如经配置确认改 url）
     * 不会被立刻改回去，下次重新打开或重启时再对齐。保留用户的开关状态。
     */
    private fun register(repo: MCPRepository, port: Int, seedIfMissing: Boolean): Boolean {
        val url = "http://127.0.0.1:$port/mcp"
        val headers = mapOf("Authorization" to "Bearer $token")
        val note = "OAN 自带：人物关系图工具 novel_relation_graph（读/写人物和关系，写入后关系图页面立即更新）。" +
            "应用内对话直接用同名原生工具即可，这里给沙箱和其他 MCP 客户端用。"
        val existing = repo.servers.value.firstOrNull { it.id == SERVER_ID }
        if (existing == null) {
            // 只有首次登记才新建；之后条目不见就是用户删的，不恢复、关端口。
            if (!seedIfMissing) return false
            val added = repo.add(
                MCPRepository.MCPServerConfig(id = SERVER_ID, note = note, enabled = true, url = url, headers = headers),
            )
            if (added) markSeeded()
            return added
        }
        if (!existing.enabled) return false
        if (existing.url != url || existing.headers != headers || existing.note != note || existing.command != null) {
            repo.update(existing.copy(url = url, headers = headers, note = note, command = null, args = emptyList()))
        }
        return true
    }

    // ───────────────────────── 最小 HTTP ─────────────────────────

    private fun serve(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = READ_TIMEOUT_MS
                if (!s.inetAddress.isLoopbackAddress) return
                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return respond(s, 400, "text/plain", "bad request")
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore('?')
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val c = line.indexOf(':')
                    if (c > 0) headers[line.substring(0, c).trim().lowercase()] = line.substring(c + 1).trim()
                }
                if (path != "/mcp") return respond(s, 404, "text/plain", "not found")
                if (!OanMcpProtocol.tokenMatches(headers["authorization"], token)) {
                    return respond(s, 401, "text/plain", "unauthorized")
                }
                when (method) {
                    "POST" -> {
                        val len = headers["content-length"]?.toIntOrNull() ?: 0
                        if (len < 0 || len > MAX_BODY) return respond(s, 413, "text/plain", "too large")
                        val body = readBody(input, len)
                        val isInit = body.contains("\"initialize\"")
                        val reply = OanMcpProtocol.handle(body, tools)
                        val extra = if (isInit) mapOf("Mcp-Session-Id" to UUID.randomUUID().toString()) else emptyMap()
                        if (reply == null) respond(s, 202, null, "", extra) else respond(s, 200, "application/json", reply, extra)
                    }
                    "DELETE" -> respond(s, 200, "text/plain", "")
                    else -> respond(s, 405, "text/plain", "method not allowed", mapOf("Allow" to "POST, DELETE"))
                }
            }.onFailure { e -> if (e !is SocketTimeoutException) Log.w(TAG, "request failed: ${e.message}") }
        }
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 16 * 1024) return null
        }
        return buf.toString(Charsets.UTF_8.name())
    }

    private fun readBody(input: InputStream, len: Int): String {
        val bytes = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(bytes, off, len - off)
            if (n < 0) break
            off += n
        }
        return String(bytes, 0, off, Charsets.UTF_8)
    }

    private fun respond(s: Socket, code: Int, type: String?, body: String, extra: Map<String, String> = emptyMap()) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 413 -> "Payload Too Large"; else -> "Error"
        }
        val head = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            if (type != null) append("Content-Type: ").append(type).append("; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Connection: close\r\n")
            extra.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("\r\n")
        }
        val out = s.getOutputStream()
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }
}
