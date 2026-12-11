package com.ai.assistance.quro.core.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-novel-workspace-scaffold] 只测纯函数那一层：占位符替换。
 *
 * 铺目录本身要 Context 与 assets，跑在 JVM 单测里没意义（Robolectric 起不来的教训见 7aaacc1），
 * 所以这里守住最容易出错、也最容易被改坏的一件事：
 * **哪些占位符该被填、哪些必须原样留着**。
 */
class NovelWorkspaceScaffoldTest {

    @Test
    fun `filled values replace their placeholders everywhere`() {
        val text = "书名《{{书名}}》；另见《{{书名}}》附录"
        assertEquals(
            "书名《师尊别装了》；另见《师尊别装了》附录",
            NovelWorkspaceScaffold.fillPlaceholders(text, mapOf("{{书名}}" to "师尊别装了")),
        )
    }

    @Test
    fun `blank values leave the placeholder alone`() {
        // 脚本原语义：只替换有实际值的。空着就还它一个空着，别编内容进去
        val out = NovelWorkspaceScaffold.fillPlaceholders(
            "流派：{{流派}} / 男主：{{男主名}}",
            mapOf("{{流派}}" to "   ", "{{男主名}}" to ""),
        )
        assertTrue("流派占位符必须原样保留", out.contains("{{流派}}"))
        assertTrue("男主占位符必须原样保留", out.contains("{{男主名}}"))
    }

    @Test
    fun `unknown placeholders are never touched`() {
        // {{此处填写}} 一类是留给作者思考位的，不属于可替换清单
        val text = "{{此处填写：怎么算通过}} 和 {{第N章}}"
        val out = NovelWorkspaceScaffold.fillPlaceholders(text, mapOf("{{书名}}" to "随便"))
        assertEquals(text, out)
    }

    @Test
    fun `surrounding whitespace in a value is trimmed`() {
        val out = NovelWorkspaceScaffold.fillPlaceholders("平台：{{平台}}", mapOf("{{平台}}" to "  番茄  "))
        assertEquals("平台：番茄", out)
        assertFalse("不该留下多余空格", out.contains("  "))
    }

    @Test
    fun `skeleton asset dir points at the shipped template`() {
        // 这条改错了，绑定就铺不出任何东西——值得钉住
        assertEquals("novel-preset/template", NovelWorkspaceScaffold.TEMPLATE_ASSET_DIR)
    }
}
