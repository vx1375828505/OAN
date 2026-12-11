package com.ai.assistance.quro.agent.jobs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-acceptance] 验收点：总管派活时写「怎样算做完」，子代理交付时逐条对照，
 * 协作动态卡片上也看得到。
 */
class SubAgentAcceptanceTest {

    private fun parse(json: String) = HelperRunner.parseArgs(json)

    @Test
    fun `no acceptance means none, and the prompt is unchanged`() {
        val args = parse("""{"tool_title":"t","task":"写第12章"}""")
        assertTrue(args.acceptance.isEmpty())
        assertFalse(HelperRunner.childPrompt(args).contains("Acceptance criteria"))
    }

    @Test
    fun `one per line, bullets and numbers stripped, commas kept`() {
        val got = parse(
            """{"tool_title":"t","task":"d","acceptance":"1. 字数 2500-3500，不注水\n- 第12章玉佩伏笔回收\n③ 只写草稿目录；1.5倍行距不算"}""",
        ).acceptance
        assertEquals(listOf("字数 2500-3500，不注水", "第12章玉佩伏笔回收", "只写草稿目录", "1.5倍行距不算"), got)
    }

    @Test
    fun `json array is accepted, blanks and duplicates dropped, at most six`() {
        val items = (1..9).joinToString(",") { "\"标准$it\"" }
        val got = parse("""{"tool_title":"t","task":"d","acceptance":["", "标准1", $items]}""").acceptance
        assertEquals(HelperRunner.MAX_ACCEPTANCE, got.size)
        assertEquals("标准1", got.first())
    }

    @Test
    fun `an overlong criterion is cut`() {
        val long = "长".repeat(300)
        val got = parse("""{"tool_title":"t","task":"d","acceptance":"$long"}""").acceptance.single()
        assertEquals(HelperRunner.MAX_ACCEPTANCE_CHARS + 1, got.length)
        assertTrue(got.endsWith("…"))
    }

    @Test
    fun `the child is told to answer each criterion by number`() {
        val args = parse(
            """{"tool_title":"t","task":"写第12章","claim":"/var/minis/mounts/小说/大纲.md","acceptance":"字数 2500-3500\n伏笔回收"}""",
        )
        val prompt = HelperRunner.childPrompt(args)
        assertTrue("认领清单仍在最前面", prompt.startsWith("--- Claimed material"))
        assertTrue(prompt.contains("1. 字数 2500-3500"))
        assertTrue(prompt.contains("2. 伏笔回收"))
        assertTrue(prompt.contains("met or not met"))
        assertTrue("验收点跟在任务后面", prompt.indexOf("写第12章") < prompt.indexOf("Acceptance criteria"))
    }
}
