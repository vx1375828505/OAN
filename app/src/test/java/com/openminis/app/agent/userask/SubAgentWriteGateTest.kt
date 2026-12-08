package com.ai.assistance.quro.agent.userask

import com.ai.assistance.quro.agent.jobs.HelperRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-write-gate] 子代理默认只读；写入授权只能来自父代理划的目录。
 *
 * 为什么这道门必须存在：子代理的工具集里**没有 user_ask**（`userAskExposed && !isHelper`），
 * 所以它永远拿不到用户批准；而在此之前它完全绕开写前确认门，等于无授权动盘。
 * 现在执行层把"父代理授权的目录"当作它的批准集合：空 = 一律拒，非空 = 只在那几个目录之内。
 *
 * 这里复用 [WriteConfirmationGate] 本身做判据，不另写一套路径比较——
 * 两套口径迟早漂移，而漂移的那一侧就是后门。
 */
class SubAgentWriteGateTest {

    private fun writeArgs(path: String) = """{"path":"$path","content":"x"}"""

    private fun gate(path: String, grants: Set<String>) =
        WriteConfirmationGate.check("file_write", writeArgs(path), grants, userAskEnabled = true)

    @Test
    fun `no grant means the sub agent cannot write at all`() {
        assertNotNull("空授权必须拒绝写入", gate("/var/minis/mounts/小说/草稿/a.md", emptySet()))
    }

    @Test
    fun `a granted directory covers files inside it`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNull(gate("/var/minis/mounts/小说/草稿/第012章.md", grants))
        assertNull("更深的子目录同样在授权内", gate("/var/minis/mounts/小说/草稿/卷一/第012章.md", grants))
    }

    @Test
    fun `a sibling directory is not covered`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNotNull("草稿2 不是 草稿", gate("/var/minis/mounts/小说/草稿2/a.md", grants))
        assertNotNull("正文不在授权内", gate("/var/minis/mounts/小说/正文/第012章.txt", grants))
        assertNotNull("挂载根不在授权内", gate("/var/minis/mounts/小说/a.md", grants))
    }

    @Test
    fun `dot dot cannot escape the grant`() {
        val grants = setOf("/var/minis/mounts/小说/草稿")
        assertNotNull(gate("/var/minis/mounts/小说/草稿/../正文/第012章.txt", grants))
    }

    @Test
    fun `shell writes follow the same grant`() {
        val cmd = """{"command":"echo x > /var/minis/mounts/小说/草稿/a.md"}"""
        assertNotNull(
            "无授权时 shell 写盘同样拒",
            WriteConfirmationGate.check("shell_execute", cmd, emptySet(), userAskEnabled = true),
        )
        assertNull(
            WriteConfirmationGate.check(
                "shell_execute", cmd,
                setOf("/var/minis/mounts/小说/草稿"), userAskEnabled = true,
            ),
        )
    }

    @Test
    fun `reads are never gated`() {
        assertNull(WriteConfirmationGate.check("file_read", writeArgs("/anywhere/a.md"), emptySet()))
    }

    // ── 父代理怎么划地盘：write_paths 的解析口径 ────────────────────────────

    private fun parse(json: String) = HelperRunner.parseArgs(json).writePaths

    @Test
    fun `write_paths absent means read only`() {
        assertTrue(parse("""{"tool_title":"t","task":"do"}""").isEmpty())
    }

    @Test
    fun `write_paths splits on comma newline and semicolon`() {
        val got = parse(
            """{"tool_title":"t","task":"d","write_paths":"/a/草稿, /b/notes;\n/c/tmp"}""",
        )
        assertEquals(listOf("/a/草稿", "/b/notes", "/c/tmp"), got)
    }

    @Test
    fun `relative paths and root are dropped`() {
        // "." / "" / "/" 任何一个被收下，都等于给整台机器开了写权限
        val got = parse("""{"tool_title":"t","task":"d","write_paths":"., ,/,relative/dir,/a/草稿"}""")
        assertEquals(listOf("/a/草稿"), got)
    }

    @Test
    fun `at most three directories and no duplicates`() {
        val got = parse(
            """{"tool_title":"t","task":"d","write_paths":"/a,/a,/b,/c,/d,/e"}""",
        )
        assertEquals(listOf("/a", "/b", "/c"), got)
    }

    @Test
    fun `trailing slash is normalised so grants still match`() {
        assertEquals(listOf("/a/草稿"), parse("""{"tool_title":"t","task":"d","write_paths":"/a/草稿/"}"""))
    }
}