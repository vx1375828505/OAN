package com.ai.assistance.quro.core.novel.room

import com.ai.assistance.quro.core.novel.room.RoomModelChoice.Target
import com.ai.assistance.quro.ProductionSources
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-room-model] 群聊成员单独选模型：选择规则、存储、界面接线。 */
class RoomModelChoiceTest {

    @Test fun memberPickWinsWhileItStillExists() {
        assertEquals(Target.Entry("b"), RoomModelChoice.resolve("b", listOf("a", "b"), "g"))
    }

    @Test fun noPickFollowsDefaultGroupThenFirstModel() {
        assertEquals(Target.Group("g"), RoomModelChoice.resolve(null, listOf("a", "b"), "g"))
        assertEquals(Target.Entry("a"), RoomModelChoice.resolve(null, listOf("a", "b"), null))
        assertEquals(Target.None, RoomModelChoice.resolve(null, emptyList(), null))
    }

    @Test fun removedPickFallsBackToDefault() {
        assertEquals(Target.Entry("a"), RoomModelChoice.resolve("gone", listOf("a"), null))
        assertTrue(RoomModelChoice.isMissing("gone", listOf("a")))
        assertFalse(RoomModelChoice.isMissing(null, listOf("a")))
        assertFalse(RoomModelChoice.isMissing("a", listOf("a")))
    }

    @Test fun setMemberModelPersistsWithoutResendingRoster() {
        val dir = Files.createTempDirectory("rooms").toFile()
        var t = 1_000L
        val engine = RoomEngine(RoomStore(dir)) { t++ }
        engine.createRoom("t", "anchor", id = "r")
        val withMember = engine.addMember("r", "写手", "s1", id = "m")
        val roster = withMember.rosterVersion

        val picked = engine.setMemberModel("r", "m", "entry-1")
        assertEquals("entry-1", picked.member("m")?.modelEntryId)
        assertEquals(roster, picked.rosterVersion)
        // 重新读存储也在。
        assertEquals("entry-1", RoomEngine(RoomStore(dir)).room("r")?.member("m")?.modelEntryId)

        val back = engine.setMemberModel("r", "m", null)
        assertNull(back.member("m")?.modelEntryId)
    }

    @Test fun membersSheetOffersModelPickerAndRuntimeSyncsBeforeEachTurn() {
        val sheet = ProductionSources.read("ui/novel/room/RoomSheets.kt")
        assertTrue(sheet.contains("R.string.room_pick_model"))
        assertTrue(sheet.contains("ModelChoiceDialog("))
        assertTrue(sheet.contains("RoomRuntime.setMemberModel(context, room.id, m.id, entryId)"))
        val runtime = ProductionSources.read("core/novel/room/RoomRuntime.kt")
        assertTrue(runtime.contains("runCatching { syncModel(app as MinisApp, sessionId) }"))
        // 群聊里换模型不能改掉「上次用的模型」（新对话的默认）。
        assertTrue(runtime.contains("repo.lastUsedEntryId = prev"))
    }
}
