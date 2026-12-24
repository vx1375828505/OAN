package com.ai.assistance.quro.mcp.local

import android.content.Context
import com.ai.assistance.quro.data.repository.MCPRepository
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 本机 MCP `oan` 的开关语义：关掉就关端口，删掉就关端口且下次启动不恢复，
 * 重新打开或重新添加才重新监听。首次启动（从没登记过）仍自动登记并开启。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OanLocalMcpServerTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    private var repo: MCPRepository? = null
    private var server: OanLocalMcpServer? = null

    @Before
    fun setUp() {
        // 每个用例都从「从没登记过」开始：清掉 seeded 标记与 servers.json。
        context.getSharedPreferences("oan_local_mcp", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "minis-global/mcp-servers/servers.json").delete()
    }

    @After
    fun tearDown() {
        // 关掉端口，别把监听留给下一个用例。
        val r = repo
        val s = server
        if (r != null && s != null) {
            r.delete(OanLocalMcpServer.SERVER_ID)
            s.reconcile(r, r.servers.value)
        }
        repo = null
        server = null
    }

    private fun newRepo(): MCPRepository = MCPRepository(context).also { repo = it }

    private fun newServer(): OanLocalMcpServer = OanLocalMcpServer(context).also { server = it }

    private fun entry(r: MCPRepository) =
        r.servers.value.firstOrNull { it.id == OanLocalMcpServer.SERVER_ID }

    /** 模拟观察线程收到一次列表变化。 */
    private fun reconcile(s: OanLocalMcpServer, r: MCPRepository) = s.reconcile(r, r.servers.value)

    @Test
    fun `desired state matrix`() {
        val d = OanLocalMcpServer::desiredState
        assertEquals(OanLocalMcpServer.Companion.DesiredState.SEED_AND_LISTEN, d(null, false))
        assertEquals(OanLocalMcpServer.Companion.DesiredState.STOP, d(null, true))
        assertEquals(OanLocalMcpServer.Companion.DesiredState.STOP, d(false, true))
        assertEquals(OanLocalMcpServer.Companion.DesiredState.STOP, d(false, false))
        assertEquals(OanLocalMcpServer.Companion.DesiredState.LISTEN, d(true, true))
        assertEquals(OanLocalMcpServer.Companion.DesiredState.LISTEN, d(true, false))
    }

    @Test
    fun `first launch seeds an enabled entry and listens`() {
        val r = newRepo()
        val s = newServer()
        assertNull(entry(r))

        reconcile(s, r)

        val e = entry(r)
        assertNotNull(e)
        assertTrue(e!!.enabled)
        assertTrue(s.isListening)
        assertEquals("http://127.0.0.1:${s.listeningPort}/mcp", e.url)
        val auth = e.headers["Authorization"].orEmpty()
        assertTrue(auth.startsWith("Bearer "))
        assertTrue(auth.removePrefix("Bearer ").length >= 32)
    }

    @Test
    fun `disabling closes the port and stays off across restarts until re-enabled`() {
        val r = newRepo()
        val s = newServer()
        reconcile(s, r)
        assertTrue(s.isListening)

        r.setEnabled(OanLocalMcpServer.SERVER_ID, false)
        reconcile(s, r)
        assertFalse(s.isListening)
        assertFalse(entry(r)!!.enabled)

        // 下次启动：新实例面对同一份列表，仍不开端口，也不改条目。
        val restarted = newServer()
        reconcile(restarted, r)
        assertFalse(restarted.isListening)
        assertFalse(entry(r)!!.enabled)

        // 重新打开：端口回来，条目地址对齐到实际端口。
        r.setEnabled(OanLocalMcpServer.SERVER_ID, true)
        reconcile(restarted, r)
        assertTrue(restarted.isListening)
        assertEquals("http://127.0.0.1:${restarted.listeningPort}/mcp", entry(r)!!.url)
    }

    @Test
    fun `deleting closes the port and the entry is not restored on next start`() {
        val r = newRepo()
        val s = newServer()
        reconcile(s, r)
        assertTrue(s.isListening)

        r.delete(OanLocalMcpServer.SERVER_ID)
        reconcile(s, r)
        assertFalse(s.isListening)
        assertNull(entry(r))

        // 下次启动：不恢复条目，不开端口。
        val restarted = newServer()
        reconcile(restarted, r)
        assertFalse(restarted.isListening)
        assertNull(entry(r))

        // 用户自己重新添加 oan（开启）：重新监听，地址与 token 写回那一条。
        r.add(
            MCPRepository.MCPServerConfig(
                id = OanLocalMcpServer.SERVER_ID,
                enabled = true,
                url = "http://127.0.0.1:1/mcp",
            ),
        )
        reconcile(restarted, r)
        assertTrue(restarted.isListening)
        assertEquals("http://127.0.0.1:${restarted.listeningPort}/mcp", entry(r)!!.url)
        assertTrue(entry(r)!!.headers["Authorization"].orEmpty().startsWith("Bearer "))
    }

    @Test
    fun `watch reacts to toggle without restart`() {
        val r = newRepo()
        val s = newServer()
        val t = Thread({ s.watch(r) }, "oan-mcp-test-watch").apply { isDaemon = true }
        t.start()

        awaitTrue("seeded and listening") { s.isListening && entry(r)?.enabled == true }

        r.setEnabled(OanLocalMcpServer.SERVER_ID, false)
        awaitTrue("port closed after disable") { !s.isListening }

        r.setEnabled(OanLocalMcpServer.SERVER_ID, true)
        awaitTrue("port reopened after re-enable") { s.isListening }
    }

    private fun awaitTrue(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(25)
        }
        throw AssertionError("timed out waiting for: $what")
    }
}
