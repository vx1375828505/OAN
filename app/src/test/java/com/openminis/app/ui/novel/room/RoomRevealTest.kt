package com.ai.assistance.quro.ui.novel.room

import com.ai.assistance.quro.ProductionSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-motion-polish] 群聊新消息浮入：只给打开房间之后来的消息，每条只浮一次。 */
class RoomRevealTest {
    @Test
    fun baselineWaitsForTheRoomToLoad() {
        assertNull(RoomReveal.baseline(loaded = false, lastSeq = 7L))
        assertEquals(7L, RoomReveal.baseline(loaded = true, lastSeq = 7L))
        assertEquals(0L, RoomReveal.baseline(loaded = true, lastSeq = null))
    }

    @Test
    fun onlyMessagesAfterTheBaselineAnimate() {
        assertFalse(RoomReveal.shouldAnimate(seq = 5L, baseline = null, alreadyShown = false))
        assertFalse(RoomReveal.shouldAnimate(seq = 5L, baseline = 7L, alreadyShown = false))
        assertFalse(RoomReveal.shouldAnimate(seq = 7L, baseline = 7L, alreadyShown = false))
        assertTrue(RoomReveal.shouldAnimate(seq = 8L, baseline = 7L, alreadyShown = false))
        assertFalse(RoomReveal.shouldAnimate(seq = 8L, baseline = 7L, alreadyShown = true))
    }

    @Test
    fun revealMatchesCodexHostRunningReveal() {
        assertEquals(3f, RoomReveal.RISE_DP)
        assertTrue(RoomReveal.DURATION_MS in 180..260)
    }

    @Test
    fun roomScreenWiresRevealAndTopBarBlur() {
        val src = ProductionSources.read("ui/novel/room/RoomScreen.kt")
        assertTrue(src.contains("RoomReveal.shouldAnimate("))
        assertTrue(src.contains("animateItem(fadeInSpec = null, fadeOutSpec = null)"))
        assertTrue(src.contains("rememberGlassBlurEnabled()"))
        assertTrue(src.contains("hazeSource(haze)"))
        assertTrue(src.contains("GlassHazeStyles.fade(dark)"))
    }
}
