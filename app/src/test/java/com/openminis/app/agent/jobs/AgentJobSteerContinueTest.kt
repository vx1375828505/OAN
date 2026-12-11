package com.ai.assistance.quro.agent.jobs

import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [T-subagent-steer-continue] 收尾时还有没读到的插话，就把它当**下一轮的输入**再跑一次，
 * 而不是只告诉父代理"子代理没看到"。
 *
 * 父代理插话的意图是改道，不是收一条"没赶上"的通知。同时这条续派必须只发生一次：
 * 插话追插话会把子代理钉在循环里出不来。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentJobSteerContinueTest {

    @Before fun reset() = AgentJobRegistry.resetForTest()

    private fun child(): AgentJob = AgentJobRegistry.register(
        title = "t", origin = AgentJobOrigin.TOOL, trigger = AgentJobTrigger.Immediate,
        target = AgentJobTarget.ChildOfCurrent("P", "tu"), prompt = "do", then = AgentJobThen.None,
    )

    @Test
    fun `unread steers are handed to the continuation handler once`() {
        val job = child()
        val seen = mutableListOf<List<String>>()
        AgentJobRegistry.registerMissedSteerDrain(job.id) { listOf("lower the tone in chapter two", "stop researching") }
        AgentJobRegistry.registerMissedSteerContinue(job.id) { texts -> seen.add(texts) }

        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "ok")

        assertEquals("the continuation must fire exactly once", 1, seen.size)
        assertEquals(listOf("lower the tone in chapter two", "stop researching"), seen.first())
        assertTrue(
            "the missed steers are still recorded for the report",
            AgentJobRegistry.missedSteersFor(job.id).size == 2,
        )
    }

    @Test
    fun `a second finish does not re-run the continuation`() {
        val job = child()
        var fired = 0
        AgentJobRegistry.registerMissedSteerDrain(job.id) { listOf("revise the ending") }
        AgentJobRegistry.registerMissedSteerContinue(job.id) { fired++ }

        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "ok")
        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "ok")
        assertEquals("finish is idempotent, so is the continuation", 1, fired)
    }

    @Test
    fun `no continuation when the child actually read every steer`() {
        val job = child()
        var fired = 0
        AgentJobRegistry.registerMissedSteerDrain(job.id) { emptyList() }
        AgentJobRegistry.registerMissedSteerContinue(job.id) { fired++ }

        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "ok")
        assertEquals("nothing was missed, so nothing to continue", 0, fired)
    }

    @Test
    fun `behaviour is unchanged when no handler is registered`() {
        val job = child()
        AgentJobRegistry.registerMissedSteerDrain(job.id) { listOf("a late correction") }

        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "ok")

        assertEquals(
            "without a handler the steer is only reported, exactly as before",
            listOf("a late correction"),
            AgentJobRegistry.missedSteersFor(job.id),
        )
    }
}
