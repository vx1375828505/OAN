package com.ai.assistance.quro.core.novel

import com.ai.assistance.quro.core.novel.AuthorProfileGate.Evidence
import com.ai.assistance.quro.core.novel.AuthorProfileGate.Entry
import com.ai.assistance.quro.core.novel.AuthorProfileGate.Kind
import com.ai.assistance.quro.core.novel.AuthorProfileGate.Verdict
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-author-profile] 硬门的行为：**挡住算命，放行事实**。
 *
 * 这些测试守的是"画像会不会变成 AI 拿自己的猜测当用户的要求"这件事，
 * 不是功能能不能跑。
 */
class AuthorProfileGateTest {

    private fun entry(
        statement: String,
        kind: Kind = Kind.DELETION,
        evidence: List<Evidence> = listOf(Evidence("第003章", "他心里一暖，随即泛起涟漪")),
    ) = Entry(kind, statement, evidence)

    private fun rejected(v: Verdict): String? = (v as? Verdict.Rejected)?.reason

    @Test
    fun `factual statement with evidence passes`() {
        assertTrue(AuthorProfileGate.validate(entry("把解释情绪的旁白整段删掉，改成动作")) is Verdict.Ok)
    }

    @Test
    fun `no evidence is rejected`() {
        val reason = rejected(AuthorProfileGate.validate(entry("偏好快节奏", evidence = emptyList())))
        assertTrue("应该明确说没有证据不许写", reason != null && reason.contains("没有证据"))
    }

    @Test
    fun `personality labels are rejected even with evidence`() {
        // 配了证据也不行——这类句子本身就不该出现在画像里
        val reason = rejected(AuthorProfileGate.validate(entry("他脾气暴躁", evidence = listOf(Evidence("第002章", "他把杯子摔了")))))
        assertTrue("人格定性要拒绝", reason != null && reason.contains("人格定性"))
    }

    @Test
    fun `blank location or too-short quote is rejected`() {
        assertTrue(rejected(AuthorProfileGate.validate(entry("删掉解释句", evidence = listOf(Evidence(" ", "他心里一暖"))))) != null)
        assertTrue(rejected(AuthorProfileGate.validate(entry("删掉解释句", evidence = listOf(Evidence("第003章", "一暖"))))) != null)
    }

    @Test
    fun `too many evidence items is rejected`() {
        val many = (1..6).map { Evidence("第00${it}章", "一句足够长的原文$it") }
        assertTrue(rejected(AuthorProfileGate.validate(entry("删掉解释句", evidence = many))) != null)
    }

    @Test
    fun `overlong statement is rejected`() {
        assertTrue(rejected(AuthorProfileGate.validate(entry("删" + "字".repeat(200)))) != null)
    }

    @Test
    fun `batch validation refuses the whole batch when one entry fails`() {
        val ok = entry("删掉解释句")
        val bad = entry("他性格内向")
        assertTrue(AuthorProfileGate.validateAll(listOf(ok)) is Verdict.Ok)
        val reason = rejected(AuthorProfileGate.validateAll(listOf(ok, bad)))
        assertTrue("整批不写，并指出是第几条", reason != null && reason.startsWith("第 2 条"))
    }

    @Test
    fun `rendered markdown carries the evidence next to the claim`() {
        val md = AuthorProfileGate.renderMarkdown(listOf(entry("删掉解释情绪的旁白")))
        assertTrue("条目要在", md.contains("删掉解释情绪的旁白"))
        assertTrue("证据必须挨着条目写出来，用户点开就能复核", md.contains("依据：第003章"))
        assertFalse("不该出现没写位置的占位", md.contains("依据： —"))
    }
}
