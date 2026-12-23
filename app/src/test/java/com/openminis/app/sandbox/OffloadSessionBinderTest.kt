package com.ai.assistance.quro.sandbox

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OffloadSessionBinderTest {

    @After
    fun tearDown() = OffloadSessionBinder.clearForTest()

    @Test
    fun `a bound proot pid keeps its session even if the guest env is gone`() {
        OffloadSessionBinder.bindSession(42, "child-1")
        val bound = OffloadSessionBinder.resolve(42)
        assertTrue(bound is OffloadSessionBinder.Bound.Session)
        assertEquals("child-1", (bound as OffloadSessionBinder.Bound.Session).sessionId)
    }

    @Test
    fun `an unbound pid is unknown`() {
        assertEquals(OffloadSessionBinder.Bound.Unknown, OffloadSessionBinder.resolve(7))
    }

    @Test
    fun `terminal pids are distinct from chat sessions`() {
        OffloadSessionBinder.bindTerminal(9)
        assertEquals(OffloadSessionBinder.Bound.Terminal, OffloadSessionBinder.resolve(9))
        OffloadSessionBinder.unbind(9)
        assertEquals(OffloadSessionBinder.Bound.Unknown, OffloadSessionBinder.resolve(9))
    }
}
