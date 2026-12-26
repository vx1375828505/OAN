package com.ai.assistance.quro.ui.navigation

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-phone-home] Phone home = the conversation, sessions in a left drawer (design reference: Codex Host). */
class PhoneHomeTest {

    @Test
    fun `drawer width is min of 320dp and 86 percent`() {
        assertEquals(320f, phoneDrawerWidthDp(411f), 0.01f)
        assertEquals(309.6f, phoneDrawerWidthDp(360f), 0.01f)
        assertEquals(275.2f, phoneDrawerWidthDp(320f), 0.01f)
    }

    @Test
    fun `release settles by fling first then by how far it is open`() {
        assertTrue(settleOpen(0.1f, 900f, 400f))
        assertFalse(settleOpen(0.9f, -900f, 400f))
        assertTrue(settleOpen(0.6f, 0f, 400f))
        assertFalse(settleOpen(0.4f, 100f, 400f))
    }

    @Test
    fun `launch route maps to a session id`() {
        assertEquals("abc", PhoneHome.sessionIdOfRoute(Routes.chat("abc")))
        assertEquals("__new__x", PhoneHome.sessionIdOfRoute(Routes.chat("__new__x")))
        assertNull(PhoneHome.sessionIdOfRoute(null))
        assertNull(PhoneHome.sessionIdOfRoute(Routes.SETTINGS))
    }

    @Test
    fun `each launch resolution is a new token and reset clears it`() {
        PhoneHome.reset()
        assertNull(PhoneHome.launch.value)
        PhoneHome.resolve("a", openDrawer = false)
        val first = PhoneHome.launch.value!!
        PhoneHome.resolve(null, openDrawer = true)
        val second = PhoneHome.launch.value!!
        assertTrue(second.token > first.token)
        assertNull(second.sessionId)
        assertTrue(second.openDrawer)
        PhoneHome.reset()
        assertNull(PhoneHome.launch.value)
    }

    @Test
    fun `wiring - phone goes through the drawer shell, tablet keeps the split`() {
        val scaffold = ProductionSources.read("ui/navigation/ChatSplitScaffold.kt")
        val phone = scaffold.indexOf("if (!twoPane) {")
        val shell = scaffold.indexOf("PhoneDrawerShell(")
        val split = scaffold.indexOf("NavigableListDetailPaneScaffold(")
        assertTrue(phone in 0 until shell)
        assertTrue(shell < split)
        val nav = ProductionSources.read("ui/navigation/AppNavigation.kt")
        assertTrue(nav.contains("PhoneHome.resolve(PhoneHome.sessionIdOfRoute(target), openDrawer = target == null)"))
        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("onClick = { phoneDrawer.toggle() }"))
        val list = ProductionSources.read("ui/sessions/SessionListScreen.kt")
        assertTrue(list.contains("DrawerSidebarHeader("))
        assertTrue(list.contains("DrawerSidebarFooter("))
        assertEquals("the shell menu exists once and is reused", 1, Regex("""IconButton\(onClick = \{ showOverflowMenu = true \}\)""").findAll(list).count())
    }

    @Test
    fun `glass droplet buttons use Codex Host sizes`() {
        val d = com.ai.assistance.quro.ui.components.GlassDroplet
        assertEquals(36f, d.Size.value, 0f)
        assertEquals(34f, d.ItemSize.value, 0f)
        assertEquals(17f, d.IconSize.value, 0f)
        assertEquals(140, d.PRESS_MS)
        assertEquals(0.84f, d.fill(false).alpha, 0.01f)
        assertEquals(0.78f, d.fill(true).alpha, 0.01f)
    }

    @Test
    fun `wiring - phone top bar is a flat 48dp row with a waiting mark`() {
        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("val phoneHomeChrome = com.ai.assistance.quro.ui.navigation.LocalPhoneDrawer.current != null"))
        assertTrue(chat.contains("[T-ui-rework] Phone chat uses a flat page."))
        assertTrue(chat.contains("[T-ui-rework] Phone home uses a flat 48dp bar."))
        assertTrue(chat.contains("CodexHostChrome.TopBarHeight"))
        assertTrue(chat.contains("[T-ui-rework] Phone header uses flat icons, not glass pills."))
        assertTrue(chat.contains("IconButton(onClick = { phoneDrawer.toggle() })"))
        assertTrue(chat.contains("if (otherWaiting)"))
        assertTrue(chat.contains("Color(0xFFF5A524)"))
        assertFalse(chat.contains("GlassIconButton("))
    }
}
