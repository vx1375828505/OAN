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

/**
 * [T-novel-graph-ai] 软件自带的本机 MCP 服务（Streamable HTTP，只监听 127.0.0.1）。
 *
 * 为什么要有：主人要关系图「是工具，走 mcp，让 ai 能操作起来」。应用内的 AI 直接用原生工具
 * `novel_relation_graph`；沙箱里的 `minis-mcp-cli`、以及以后别的 MCP 客户端，走这里调同一个工具。
 *
 * - 只听回环地址，外部网络连不进来；另带一个随机 token（存在应用私有偏好里），
 *   同一台手机上的别的应用不带 token 也调不动。
 * - 启动时把自己登记进 MCP 列表（id = `oan`），地址或 token 变了就改那一条；用户关掉它，我们不去打开。
 * - 一次请求一条连接（Connection: close），不维持 SSE 流：MCP 规范允许服务端只回 application/json。
 */
class OanLocalMcpServer(private val context: Context) {

    companion object {
        private const val TAG = "OanLocalMcp"
        const val SERVER_ID = "oan"
        private const val PREFS = "oan_local_mcp"
        private const val KEY_TOKEN = "token"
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
                Thread({ s.start(mcpRepository) }, "oan-mcp-start").apply { isDaemon = true }.start()
            }
        }
    }

    private val tools: List<OanMcpProtocol.Tool> by lazy {
        listOf(
            OanMcpProtocol.Tool(RelationGraphTool.definition()) { args ->
                val r = RelationGraphTool.execute(args, null, context)
                r.output to r.success
            },
        )
    }

    private val workers = Executors.newFixedThreadPool(3) { r -> Thread(r, "oan-mcp").apply { isDaemon = true } }

    private val token: String by lazy {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_TOKEN, null)?.takeIf { it.length >= 32 } ?: run {
            val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
            val t = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_TOKEN, t).apply()
            t
        }
    }

    private fun start(mcpRepository: MCPRepository) {
        val socket = bind() ?: run {
            Log.w(TAG, "no loopback port available; local MCP off")
            return
        }
        val port = socket.localPort
        runCatching { register(mcpRepository, port) }.onFailure { Log.w(TAG, "register failed", it) }
        Log.i(TAG, "listening on 127.0.0.1:$port")
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: continue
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

    /** 登记 / 更新 MCP 列表里的 `oan` 一条；保留用户的开关状态。 */
    private fun register(repo: MCPRepository, port: Int) {
        val url = "http://127.0.0.1:$port/mcp"
        val headers = mapOf("Authorization" to "Bearer $token")
        val note = "OAN 自带：人物关系图工具 novel_relation_graph（读/写人物和关系，写入后关系图页面立即更新）。" +
            "应用内对话直接用同名原生工具即可，这里给沙箱和其他 MCP 客户端用。"
        val existing = repo.servers.value.firstOrNull { it.id == SERVER_ID }
        if (existing == null) {
            repo.add(MCPRepository.MCPServerConfig(id = SERVER_ID, note = note, enabled = true, url = url, headers = headers))
        } else if (existing.url != url || existing.headers != headers || existing.note != note || existing.command != null) {
            repo.update(existing.copy(url = url, headers = headers, note = note, command = null, args = emptyList()))
        }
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
