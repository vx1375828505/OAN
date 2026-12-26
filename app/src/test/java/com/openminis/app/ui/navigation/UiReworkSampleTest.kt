package com.ai.assistance.quro.ui.navigation

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-ui-rework] Phone sample: chat header, session rows, drawer, and project tree
 * follow the Codex Host phone layout. Functions stay: drawer toggle, model picker,
 * session tabs, project open.
 */
class UiReworkSampleTest {

    @Test
    fun `phone chat header is a single title row and keeps model picker`() {
        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("expandedHeight = if (phoneHomeChrome) {"))
        assertTrue(chat.contains("CodexHostChrome.TopBarHeight"))
        assertTrue(chat.contains("if (!phoneHomeChrome) {"))
        assertTrue(chat.contains("if (phoneHomeChrome) {"))
        assertTrue(chat.contains("private fun ChatTopBarModelPicker("))
        assertTrue(chat.contains("onOpenModelPicker = { showModelPicker = true }"))
        assertTrue(chat.contains("onClick = { phoneDrawer.toggle() },"))
        assertTrue(chat.contains("val composerCorner = if (phoneHomeChrome)"))
        assertTrue(chat.contains("CodexHostRadii.Panel"))
        assertTrue(chat.contains("if (phoneHomeChrome) {\n                                Modifier\n                            } else {\n                                Modifier.drawBehind {"))
        assertTrue(chat.contains("Modifier.drawBehind {"))
        assertTrue(chat.contains("flat = phoneHomeChrome,"))
        assertFalse(chat.contains("expandedHeight = 68.dp,"))
        val assistant = ProductionSources.read("ui/chat/ChatAssistantMessageUI.kt")
        assertTrue(assistant.contains("fontSize = if (phoneChrome) 13.sp else 16.sp,"))
        assertTrue(assistant.contains("SoulIconGlyph("))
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
    fun `phone drawer session rows are single line`() {
        val drawer = ProductionSources.read("ui/sessions/DrawerSidebar.kt")
        assertTrue(drawer.contains("fontSize = 18.sp,"))
        assertTrue(drawer.contains(".height(44.dp)"))
        assertTrue(drawer.contains("DrawerSidebarSpec.topOrder.forEach"))
        assertEqualsOrder(drawer)
        val list = ProductionSources.read("ui/sessions/SessionListScreen.kt")
        assertTrue(list.contains("val avatarSize = if (phoneDrawerChrome) 22.dp else 44.dp"))
        assertTrue(list.contains("fontSize = if (phoneDrawerChrome) 14.sp else 16.sp,"))
        assertTrue(list.contains("} else if (!phoneDrawerChrome) {"))
        assertTrue(list.contains("session.lastMessage ?: \"No messages yet\""))
        assertTrue(list.contains("[T-ui-rework] Phone drawer folders are indented rows, not welded iOS cards."))
        val composer = ProductionSources.read("ui/chat/ChatComposerWidgets.kt")
        assertTrue(composer.contains("[T-ui-rework] Phone home drops the filled iOS circle"))
    }

    @Test
    fun `project list and workspace tree drop the card panel chrome`() {
        val projects = ProductionSources.read("ui/novel/NovelProjectsScreen.kt")
        assertTrue(projects.contains("[T-ui-rework] Flat project row, not a spaced card."))
        assertTrue(projects.contains("[T-ui-rework] Flat workspace tree, not a card panel."))
        assertTrue(projects.contains(".heightIn(min = 44.dp)"))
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
