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
        assertTrue(chat.contains(".background(ChatColors.inputBg)"))
        assertTrue(chat.contains("Modifier.drawBehind {"))
        assertTrue(chat.contains("flat = phoneHomeChrome,"))
        assertTrue(chat.contains("[T-ui-rework] Phone model picker sits on the composer row."))
        assertTrue(chat.contains("[T-ui-rework] Phone header uses flat icons, not glass pills."))
        assertFalse(chat.contains("GlassIconButton("))
        assertTrue(chat.contains("[T-ui-rework] Phone chat uses a flat page."))
        assertTrue(chat.contains("[T-ui-rework] Phone input card keeps a flat fill under the hairline."))
        assertFalse(chat.contains("expandedHeight = 68.dp,"))
        val assistant = ProductionSources.read("ui/chat/ChatAssistantMessageUI.kt")
        assertTrue(assistant.contains("if (phoneChrome) {"))
        assertTrue(assistant.contains("Spacer(modifier = Modifier.height(12.dp))"))
        assertTrue(assistant.contains("SoulIconGlyph("))
        assertTrue(assistant.contains("val phoneToolRow = com.ai.assistance.quro.ui.navigation.LocalPhoneDrawer.current != null"))
        assertTrue(assistant.contains("[T-ui-rework] Phone thinking is a process row, not a tinted card."))
        assertTrue(assistant.contains("[T-ui-rework] Phone usage is a footnote line, not a capsule."))
        val markdown = ProductionSources.read("ui/chat/StreamingMarkdownText.kt")
        assertTrue(markdown.contains("LocalPhoneDrawer.current != null) 14.sp"))
        val user = ProductionSources.read("ui/chat/ChatUserMessageUI.kt")
        assertTrue(user.contains("lineHeight = if (com.ai.assistance.quro.ui.navigation.LocalPhoneDrawer.current != null) 23.sp"))
        assertTrue(user.contains("[T-ui-rework] Phone user bubbles use the 0.702 content cap."))
        assertTrue(chat.contains("compact = true,"))
        assertTrue(chat.contains("[T-ui-rework] Phone composer keeps thinking on the single model row."))
        assertTrue(chat.contains("[T-ui-rework] Phone composer text is 16sp / 26sp, matching Codex Host phone input."))
        assertTrue(chat.contains("[T-ui-rework] Phone composer drops the slash button; typing / still opens commands."))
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
        assertTrue(drawer.contains("fontSize = 15.sp,"))
        assertTrue(drawer.contains("fontWeight = FontWeight.Medium,"))
        assertFalse(drawer.contains("RoundedCornerShape(10.dp)"))
        assertTrue(drawer.contains(".height(44.dp)"))
        assertTrue(drawer.contains("DrawerSidebarSpec.topOrder.forEach"))
        assertEqualsOrder(drawer)
        val list = ProductionSources.read("ui/sessions/SessionListScreen.kt")
        assertTrue(list.contains("val avatarSize = if (phoneDrawerChrome) 22.dp else 44.dp"))
        assertTrue(list.contains("fontSize = if (phoneDrawerChrome) 14.sp else 16.sp,"))
        assertTrue(list.contains("} else if (!phoneDrawerChrome) {"))
        assertTrue(list.contains("session.lastMessage ?: \"No messages yet\""))
        assertTrue(list.contains("[T-ui-rework] Phone drawer folders are indented rows, not welded iOS cards."))
        assertTrue(list.contains("size = if (phoneFolder) 22.dp else 44.dp,"))
        assertTrue(list.contains("if (!phoneFolder || searchQuery != null) Text("))
        assertTrue(list.contains("[T-ui-rework] Phone drawer folder jump bar is a flat row, not a floating capsule."))
        assertTrue(list.contains("[T-ui-rework] Phone drawer section labels stay small and quiet."))
        assertTrue(list.contains("[T-ui-rework] Phone drawer session rows are title only."))
        val shell = ProductionSources.read("ui/navigation/PhoneDrawerShell.kt")
        assertTrue(shell.contains("[T-ui-rework] Phone drawer is a flat sidebar, not a glass sheet."))
        val composer = ProductionSources.read("ui/chat/ChatComposerWidgets.kt")
        assertTrue(composer.contains("[T-ui-rework] Phone home drops the filled iOS circle"))
        assertTrue(composer.contains("[T-ui-rework] Phone tool status is a full-width process row, not a floating card."))
        assertTrue(list.contains("[T-ui-rework] Phone drawer search is a flat field, not an iOS capsule."))
        assertTrue(list.contains("[T-ui-rework] Phone drawer list has no floating buttons, so it does not reserve FAB space."))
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
        assertTrue(projects.contains("[T-ui-rework] Project tree actions are full-width rows, not chips."))
        assertTrue(projects.contains("centerTitle = true,"))
        assertTrue(projects.contains("titleSize = 15.sp,"))
        assertTrue(projects.contains("[T-ui-rework] Project rows are a single title line, like Codex Host thread rows."))
        assertFalse(projects.contains("shape = RoundedCornerShape(10.dp)"))
        assertFalse(projects.contains("shape = RoundedCornerShape(16.dp)"))
    }

    private fun assertEqualsOrder(drawer: String) {
        val projects = drawer.indexOf("DrawerNavItem.PROJECTS")
        val search = drawer.indexOf("DrawerNavItem.SEARCH")
        assertTrue(projects in 0 until search)
    }
}
