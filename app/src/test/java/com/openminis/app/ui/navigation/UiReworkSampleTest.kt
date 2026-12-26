package com.ai.assistance.quro.ui.navigation

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ui-rework] First sample: phone chat header, session tabs, drawer brand,
 * and project tree stop using the old centered Minis stack and card chrome.
 * Functions stay: drawer toggle, model picker, session tabs, project open.
 */
class UiReworkSampleTest {

    @Test
    fun `phone chat header is left aligned and keeps model picker`() {
        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("contentAlignment = if (phoneHomeChrome) Alignment.CenterStart else Alignment.Center,"))
        assertTrue(chat.contains("horizontalAlignment = if (phoneHomeChrome) Alignment.Start else Alignment.CenterHorizontally,"))
        assertTrue(chat.contains("horizontal = if (phoneHomeChrome) 4.dp else 32.dp,"))
        assertTrue(chat.contains("showModelPicker = true"))
        assertTrue(chat.contains("onClick = { phoneDrawer.toggle() },"))
        assertTrue(chat.contains("val composerCorner = if (phoneHomeChrome)"))
        assertTrue(chat.contains("flat = phoneHomeChrome,"))
        val assistant = ProductionSources.read("ui/chat/ChatAssistantMessageUI.kt")
        assertTrue(assistant.contains("fontSize = if (phoneChrome) 13.sp else 16.sp,"))
        assertTrue(assistant.contains("SoulIconGlyph("))
        assertFalse(
            "phone header must not keep the old centered-only title comment as the only layout",
            chat.contains("// iOS-style centered layout: \"Minis\" + group row + provider·model row"),
        )
    }

    @Test
    fun `session tabs use an underline instead of bordered pills`() {
        val tabs = ProductionSources.read("ui/chat/SessionTabStrip.kt")
        assertTrue(tabs.contains("[T-ui-rework] Underline tabs, not bordered pills."))
        assertFalse(tabs.contains("BorderStroke("))
        assertTrue(tabs.contains("onSelectSession(tab.sessionId)"))
        assertTrue(tabs.contains("SessionTabModel.isGroupRoomRoot(rootId, bridge.isGroupRoomAnchor)"))
    }

    @Test
    fun `drawer brand is a compact work header and nav order stays`() {
        val drawer = ProductionSources.read("ui/sessions/DrawerSidebar.kt")
        assertTrue(drawer.contains("fontSize = 18.sp,"))
        assertFalse(drawer.contains("fontSize = 24.sp,"))
        assertTrue(drawer.contains("DrawerSidebarSpec.topOrder.forEach"))
        assertEqualsOrder(drawer)
        val list = ProductionSources.read("ui/sessions/SessionListScreen.kt")
        assertTrue(list.contains("[T-ui-rework] Phone drawer session rows drop the inset card chrome."))
        assertTrue(list.contains("phoneDrawerChrome && !inFolder"))
        assertTrue(list.contains("[T-ui-rework] Phone drawer rows use a compact glyph, not a 44dp iOS circle."))
        assertTrue(list.contains("[T-ui-rework] Phone drawer folders are indented rows, not welded iOS cards."))
        val composer = ProductionSources.read("ui/chat/ChatComposerWidgets.kt")
        assertTrue(composer.contains("[T-ui-rework] Phone home drops the filled iOS circle"))
    }

    @Test
    fun `project list and workspace tree drop the card panel chrome`() {
        val projects = ProductionSources.read("ui/novel/NovelProjectsScreen.kt")
        assertTrue(projects.contains("[T-ui-rework] Flat project row, not a spaced card."))
        assertTrue(projects.contains("[T-ui-rework] Flat workspace tree, not a card panel."))
        assertTrue(projects.contains("onOpenProjectTree(item.work.id)"))
        assertTrue(projects.contains("WorkspaceSectionTree.build"))
        assertTrue(projects.contains("showDraftReview = true"))
        assertFalse(projects.contains("shape = RoundedCornerShape(16.dp)"))
    }

    private fun assertEqualsOrder(drawer: String) {
        val projects = drawer.indexOf("DrawerNavItem.PROJECTS")
        val search = drawer.indexOf("DrawerNavItem.SEARCH")
        assertTrue(projects in 0 until search)
    }
}
