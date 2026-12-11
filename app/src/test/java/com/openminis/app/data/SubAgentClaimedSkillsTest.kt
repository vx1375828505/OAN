package com.ai.assistance.quro.data

import com.ai.assistance.quro.data.model.SubAgentDefinition
import com.ai.assistance.quro.data.model.SubAgentLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-subagent-claim] 认领清单的钳制规则。
 *
 * 只测纯模型逻辑——不碰 Room、不碰 SkillRepository，所以是普通 JVM 测试。
 * （会话 override 真正写进去的那一步在 ChatViewModel.applyClaimedSkills，
 * 它需要 Android Context；本轮按既有纪律不写页面级/容器级测试，见 7aaacc1 的 revert。）
 */
class SubAgentClaimedSkillsTest {

    private fun def(claimed: List<String>) = SubAgentDefinition(
        name = "polish",
        description = "去 AI 味润色",
        claimedSkillIds = claimed,
    )

    @Test
    fun `default claims nothing`() {
        assertEquals(emptyList<String>(), def(emptyList()).clamped().claimedSkillIds)
    }

    @Test
    fun `blank and duplicate ids are dropped`() {
        val clamped = def(listOf("novel-writing", "  ", "novel-writing", "genre-urban_zhuixu"))
            .clamped().claimedSkillIds
        // 顺序保留、去重、空白丢弃——同步来的手改数据不该把同一个技能开两遍
        assertEquals(listOf("novel-writing", "genre-urban_zhuixu"), clamped)
    }

    @Test
    fun `claimed list is bounded`() {
        val many = (1..20).map { "genre-slug-$it" }
        val clamped = def(many).clamped().claimedSkillIds
        assertEquals(SubAgentLimits.MAX_CLAIMED_SKILLS, clamped.size)
        // 裁的是尾部，前面的保留：用户填的顺序就是他想要的优先级
        assertEquals("genre-slug-1", clamped.first())
    }

    @Test
    fun `over-limit list reports itself`() {
        val many = (1..20).map { "genre-slug-$it" }
        assertTrue(def(many).exceedsLimits)
        assertFalse(def(listOf("novel-writing")).exceedsLimits)
        // 钳制之后不再算超限——load 时 clamp 一次，日志只该在真正需要提醒时报
        assertFalse(def(many).clamped().exceedsLimits)
    }
}
