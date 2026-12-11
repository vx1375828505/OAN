package com.ai.assistance.quro.ui.novel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NovelScrollUnrollSeenTest {

    @Before
    fun setUp() {
        NovelScrollUnrollSeen.reset()
    }

    @Test
    fun firstCallPlaysAndSecondSkips() {
        assertTrue(NovelScrollUnrollSeen.consumePlay("works"))
        assertFalse(NovelScrollUnrollSeen.consumePlay("works"))
    }

    @Test
    fun distinctKeysPlayIndependently() {
        assertTrue(NovelScrollUnrollSeen.consumePlay("catalog:book1:vol1"))
        assertTrue(NovelScrollUnrollSeen.consumePlay("catalog:book1:vol2"))
        assertFalse(NovelScrollUnrollSeen.consumePlay("catalog:book1:vol1"))
    }

    @Test
    fun resetAllowsReplayOnNextEntry() {
        assertTrue(NovelScrollUnrollSeen.consumePlay("works"))
        assertFalse(NovelScrollUnrollSeen.consumePlay("works"))

        NovelScrollUnrollSeen.reset()

        assertTrue(NovelScrollUnrollSeen.consumePlay("works"))
    }
}
