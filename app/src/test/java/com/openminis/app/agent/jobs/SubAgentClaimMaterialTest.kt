package com.ai.assistance.quro.agent.jobs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-claim] 资料认领：父代理给路径，子代理开工先读，读不到要明说。
 *
 * 为什么只认那四类根：沙箱只看得见 /var/minis 下的东西。APK assets 里的预设、
 * 应用私有目录里的技能库，子代理根本打不开——收下一个读不到的路径，等于让它
 * 对着一份不存在的资料编内容。宁可在解析时就丢掉。
 */
class SubAgentClaimMaterialTest {

    private fun claim(raw: String) =
        HelperRunner.parseArgs("""{"tool_title":"t","task":"d","claim":"$raw"}""").claimPaths

    @Test
    fun `no claim means no material`() {
        assertTrue(HelperRunner.parseArgs("""{"tool_title":"t","task":"d"}""").claimPaths.isEmpty())
    }

    @Test
    fun `the four sandbox roots are accepted`() {
        val got = claim(
            "/var/minis/mounts/小说/000_项目中枢/005_项目核心.md," +
                "/var/minis/skills/novel-rules/SKILL.md," +
                "/var/minis/workspace/a.md," +
                "/var/minis/shared/b.md",
        )
        assertEquals(4, got.size)
    }

    @Test
    fun `paths outside the sandbox are dropped`() {
        // APK assets 与应用私有目录读不到；/etc 之类更不该被认领
        val got = claim("/data/data/com.app/files/skills/x.md,/etc/passwd,assets/novel-preset/template/005.md,相对路径.md")
        assertTrue("读不到的路径一律丢掉，而不是让子代理去猜", got.isEmpty())
    }

    @Test
    fun `at most eight and no duplicates`() {
        val raw = (1..12).joinToString(",") { "/var/minis/mounts/小说/f$it.md" }
        val got = claim("$raw,/var/minis/mounts/小说/f1.md")
        assertEquals(HelperRunner.MAX_CLAIM_PATHS, got.size)
        assertEquals("/var/minis/mounts/小说/f1.md", got.first())
    }

    @Test
    fun `the child is told to read the claimed material first`() {
        val args = HelperRunner.parseArgs(
            """{"tool_title":"t","task":"写第12章","claim":"/var/minis/mounts/小说/000_项目中枢/005_项目核心.md"}""",
        )
        val prompt = HelperRunner.childPrompt(args)
        assertTrue(prompt.startsWith("--- Claimed material"))
        assertTrue(prompt.contains("/var/minis/mounts/小说/000_项目中枢/005_项目核心.md"))
        assertTrue("任务本身要留在后面", prompt.contains("写第12章"))
        assertTrue("读不到必须明说", prompt.contains("could not be read"))
    }

    @Test
    fun `without a claim the prompt is untouched`() {
        val args = HelperRunner.parseArgs("""{"tool_title":"t","task":"只做分析"}""")
        assertEquals("只做分析", HelperRunner.childPrompt(args))
    }

    @Test
    fun `the deliverable has three parts so the parent can judge it`() {
        val s = HelperRunner.deliverableSection()
        assertTrue(s.contains("CONCLUSION"))
        assertTrue(s.contains("EVIDENCE"))
        assertTrue(s.contains("OPEN"))
        assertTrue("证据要能落到行", s.contains("line number"))
    }
}