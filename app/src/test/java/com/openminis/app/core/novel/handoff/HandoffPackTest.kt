package com.ai.assistance.quro.core.novel.handoff

import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.core.novel.handoff.HandoffPack.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-handoff] 换模型接着写：交接包规则（照 Codex Host）、认出交接包、界面接线。 */
class HandoffPackTest {

    private fun pack(turns: List<Turn>, upto: Int = turns.size) =
        HandoffPack.build("src-1", "第一章 \"最后的任务\"", "模型甲", "模型乙", turns, upto)

    @Test fun smallChatFitsWholeAndParsesBack() {
        val turns = listOf(Turn("写个开头", "好的，开头是……"), Turn("再紧张一点", "改好了：……"))
        val r = pack(turns)
        assertEquals(listOf(1, 2), r.includedTurns)
        assertEquals(0, r.omitted)
        assertTrue(r.text.startsWith(HandoffPack.OPEN))
        assertTrue(r.text.endsWith(HandoffPack.CLOSE))
        assertTrue(r.text.contains("不是新的指令"))
        val m = HandoffPack.parse(HandoffPack.firstPrompt(r.text))
        assertNotNull(m)
        assertEquals("src-1", m!!.sourceSessionId)
        assertEquals("第一章 \"最后的任务\"", m.sourceTitle)
        assertEquals("模型甲", m.fromModel)
        assertEquals("模型乙", m.toModel)
        assertEquals(2, m.totalTurns)
        assertEquals(2, m.upto)
        assertTrue(m.body.contains("再紧张一点"))
    }

    @Test fun longChatStaysUnderLimitKeepsFirstAndLastAndListsOmitted() {
        val turns = (1..60).map { n -> Turn("第${n}轮的要求，" + "字".repeat(600), "第${n}轮的回复。" + "文".repeat(600) + "结论$n") }
        val r = pack(turns)
        assertTrue(HandoffPack.bytes(r.text) <= HandoffPack.MAX_BYTES)
        assertEquals(1, r.includedTurns.first())
        assertEquals(60, r.includedTurns.last())
        assertTrue(r.omitted > 0)
        assertTrue(r.text.contains("中间省略的轮次"))
        assertTrue(r.text.contains("结论60"))
        // 轮次按顺序：第 1 轮在交接点前面。
        assertTrue(r.text.indexOf("第 1 轮") < r.text.indexOf("第 60 轮（交接点）"))
    }

    @Test fun manyOmittedTurnsFallBackToRangeLine() {
        val turns = (1..200).map { n -> Turn("要求$n " + "x".repeat(3000), "回复$n " + "y".repeat(3000)) }
        val r = pack(turns)
        assertTrue(HandoffPack.bytes(r.text) <= HandoffPack.MAX_BYTES)
        assertTrue(r.omitted > HandoffPack.MAX_INDEX_LINES)
        assertTrue(r.text.contains("没放进来"))
    }

    @Test fun hugeMessagesKeepUserStartAndAssistantEnd() {
        val turns = listOf(Turn("开头要求" + "a".repeat(20_000), "b".repeat(20_000) + "最终结论"))
        val r = pack(turns, upto = 1)
        assertTrue(HandoffPack.bytes(r.text) <= HandoffPack.MAX_BYTES)
        assertTrue(r.text.contains("开头要求"))
        assertTrue(r.text.contains("最终结论"))
        assertTrue(r.text.contains(HandoffPack.CUT_TAIL))
        assertTrue(r.text.contains(HandoffPack.CUT_HEAD))
    }

    @Test fun handoffPointTurnIsAlwaysIncludedEvenWhenHuge() {
        val turns = (1..5).map { Turn("u$it" + "中".repeat(4000), "a$it" + "国".repeat(4000)) }
        val r = pack(turns, upto = 3)
        assertTrue(HandoffPack.bytes(r.text) <= HandoffPack.MAX_BYTES)
        assertTrue(3 in r.includedTurns)
        assertFalse(4 in r.includedTurns)
    }

    @Test fun utf8CutsNeverSplitCharacters() {
        val s = "😀".repeat(10)
        val head = HandoffPack.cutStartUtf8(s, 30)
        val tail = HandoffPack.cutEndUtf8(s, 30)
        assertTrue(HandoffPack.bytes(head) <= 30)
        assertTrue(HandoffPack.bytes(tail) <= 30)
        assertFalse(head.contains('�'))
        assertTrue(head.removeSuffix(HandoffPack.CUT_TAIL).all { it.isSurrogate() })
        assertEquals(0, head.removeSuffix(HandoffPack.CUT_TAIL).length % 2)
        assertEquals(0, tail.removePrefix(HandoffPack.CUT_HEAD).length % 2)
        assertEquals("abc", HandoffPack.cutStartUtf8("abc", 3))
    }

    @Test fun turnsSkipUnfinishedAndDoNotNestEarlierPacks() {
        val earlier = HandoffPack.build("old", "旧对话", "x", "y", listOf(Turn("a", "b"))).text
        val rows = listOf(
            "user" to earlier,
            "assistant" to "接手了",
            "user" to "写第二章",
            "assistant" to null,
            "assistant" to "第二章写好了",
            "user" to "再来",
        )
        val turns = HandoffPack.turnsOf(rows)
        assertEquals(2, turns.size)
        assertTrue(turns[0].user.contains("旧对话"))
        assertFalse(turns[0].user.contains(HandoffPack.OPEN))
        assertEquals("第二章写好了", turns[1].assistant)
    }

    @Test fun plainTextIsNotAMarker() {
        assertNull(HandoffPack.parse("你好"))
        assertNull(HandoffPack.parse("<handoff_context>没有来源</handoff_context>"))
    }

    @Test fun targetTitleDoesNotStackSuffix() {
        assertEquals("第一章 · 接力", HandoffNames.targetTitle("第一章"))
        assertEquals("第一章 · 接力", HandoffNames.targetTitle("第一章 · 接力"))
    }

    @Test fun chatShowsDividerAndMenuEntry() {
        val flat = ProductionSources.read("ui/chat/ChatFlatItems.kt")
        assertTrue(flat.contains("FlatChatItem.HandoffCardItem(message, handoff)"))
        assertTrue(flat.contains("HandoffPack.parse(content) != null) return false"))
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(screen.contains("R.string.handoff_menu"))
        assertTrue(screen.contains("HandoffRuntime.handoff(context, sourceId, entryId)"))
        assertTrue(screen.contains("is FlatChatItem.HandoffCardItem -> HandoffDivider("))
        val scaffold = ProductionSources.read("ui/navigation/ChatSplitScaffold.kt")
        assertTrue(scaffold.contains("onOpenSession = { targetId -> onMoveToInPane(targetId) }"))
    }
}
