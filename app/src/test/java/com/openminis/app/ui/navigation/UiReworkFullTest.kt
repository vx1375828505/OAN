package com.ai.assistance.quro.ui.navigation

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ui-rework] Remaining phone pages follow the same Codex Host structure as
 * the chat sample: full-width rows, quiet icons, no glass pills or inset cards.
 * Functions stay: room send/@, collab cards, More entries, Settings routes.
 */
class UiReworkFullTest {

    @Test
    fun `writing group uses flat icons and body text`() {
        val room = ProductionSources.read("ui/novel/room/RoomScreen.kt")
        assertTrue(room.contains("[T-ui-rework] Writing-group member turns are body text, not tinted cards."))
        assertTrue(room.contains("IconButton("))
        assertTrue(room.contains("onClick = { drawer.toggle() }"))
        assertTrue(room.contains("CodexHostRadii.Panel"))
        assertTrue(room.contains("ChatColors.inputBg"))
        assertTrue(room.contains("scheduler.send(roomId, t)"))
        assertTrue(room.contains("Icons.Outlined.AlternateEmail"))
        assertFalse(room.contains("GlassIconButton("))
        assertFalse(room.contains("glassDroplet("))
    }

    @Test
    fun `settings and more drop inset cards and tinted icon chips`() {
        val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertTrue(settings.contains("[T-ui-rework] Settings home uses full-width rows, not inset cards."))
        assertTrue(settings.contains("[T-ui-rework] Settings home icons are quiet glyphs, not iOS color circles."))
        assertTrue(settings.contains("onProvidersClick"))
        assertTrue(settings.contains("onPluginsClick"))
        assertFalse(settings.contains("CircleShape"))

        val components = ProductionSources.read("ui/settings/SettingsComponents.kt")
        assertTrue(components.contains("[T-ui-rework] Settings sections are full-width rows, not inset cards."))
        assertTrue(components.contains("[T-ui-rework] Settings icons are quiet glyphs, not tinted chips."))
        assertTrue(components.contains("CodexHostTopBar("))

        val more = ProductionSources.read("ui/more/MoreToolsScreen.kt")
        assertTrue(more.contains("[T-ui-rework] More page rows are full-width, not storage cards."))
        assertTrue(more.contains("MoreToolEntry.NOVEL_WRITING"))
        assertTrue(more.contains("MoreToolEntry.RELATION_GRAPH"))
        assertFalse(more.contains("MoreToolCard("))

        val shared = ProductionSources.read("ui/components/SettingsSection.kt")
        assertTrue(shared.contains("[T-ui-rework] Shared settings sections are full-width rows, not inset cards."))
        val sectionCard = ProductionSources.read("ui/components/SectionDesign.kt")
        assertTrue(sectionCard.contains("[T-ui-rework] Section cards become full-width rows."))
        val background = ProductionSources.read("ui/settings/BackgroundSettingsScreen.kt")
        assertTrue(background.contains("[T-ui-rework] Background settings rows are full-width with quiet glyphs."))
        val scheduled = ProductionSources.read("ui/scheduled/ScheduledTasksScreen.kt")
        assertTrue(scheduled.contains("[T-ui-rework] Scheduled-task icons are quiet glyphs, not tinted circles."))
    }

    @Test
    fun `novel sections and collab feed stay wired after flattening`() {
        val glass = ProductionSources.read("ui/novel/NovelGlass.kt")
        assertTrue(glass.contains("[T-ui-rework] Novel sections are full-width rows, not glass cards."))
        assertTrue(glass.contains("[T-ui-rework] Bookshelf and leftover glass cards become full-width rows."))

        val board = ProductionSources.read("ui/novel/NovelTaskBoardScreen.kt")
        assertTrue(board.contains("onOpenCard(card.taskId)"))
        assertTrue(board.contains("NovelGlassSection("))

        val detail = ProductionSources.read("ui/novel/NovelCollabDetailScreen.kt")
        assertTrue(detail.contains("onOpenTranscript"))
        assertTrue(detail.contains("onOpenSession"))
    }
}
