package com.ai.assistance.quro.agent.runtime

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * S2: the supervisor's timing contract, driven by a fake clock.
 *
 * These assertions are the spec: three 30 s cycles before DEGRADED, then
 * 5 s / 30 s / 2 min / 10 min between restarts, five attempts, then FAILED.
 */
class AgentLifecyclePolicyTest {

    private val policy = AgentLifecyclePolicy()

    private fun resident(
        state: String = AgentState.RUNNING.wire,
        heartbeatAt: Long? = 0L,
        restartCount: Int = 0,
    ) = AgentRuntimeSnapshot(
        id = "a1",
        state = state,
        heartbeatAt = heartbeatAt,
        restartCount = restartCount,
        resident = true,
        homeSessionId = "s1",
    )

    @Test
    fun `processing home session refreshes the heartbeat`() {
        assertEquals(
            AgentDecision.Heartbeat(30_000L),
            policy.evaluate(resident(), now = 30_000L, homeSessionProcessing = true),
        )
    }

    @Test
    fun `degraded only after three stale cycles`() {
        // staleMs = 3 × 30 s = 90 s
        assertEquals(AgentDecision.None, policy.evaluate(resident(), 89_999L, false))
        assertEquals(
            AgentDecision.Degraded(90_000L),
            policy.evaluate(resident(), 90_000L, false),
        )
    }

    @Test
    fun `a degraded resident never restarts itself`() {
        // [T-assistant-owns-children] 掉线只标记 degraded，续不续由主代理
        // （subagent_task 的 resume / cancel）决定，巡检不许替它做决定。
        for (attempt in 0..5) {
            val degraded = resident(
                state = AgentState.DEGRADED.wire, heartbeatAt = 0L, restartCount = attempt,
            )
            assertEquals(
                "attempt $attempt 不该自动重启",
                AgentDecision.None,
                policy.evaluate(degraded, Long.MAX_VALUE / 2, false),
            )
        }
    }

    @Test
    fun `a degraded resident is not failed by the supervisor either`() {
        // 预算耗尽也不判死：会话还在，主代理可以选择继续或收掉。
        val exhausted = resident(state = AgentState.DEGRADED.wire, restartCount = 5)
        assertEquals(AgentDecision.None, policy.evaluate(exhausted, Long.MAX_VALUE / 2, false))
    }

    @Test
    fun `failed is terminal`() {
        assertEquals(
            AgentDecision.None,
            policy.evaluate(resident(state = AgentState.FAILED.wire), Long.MAX_VALUE / 2, false),
        )
    }

    @Test
    fun `non-resident idle for thirty minutes stops but resident does not`() {
        val idle = AgentRuntimeSnapshot(
            id = "b1",
            state = AgentState.IDLE.wire,
            heartbeatAt = 0L,
            restartCount = 0,
            resident = false,
            homeSessionId = "s2",
        )
        assertEquals(AgentDecision.None, policy.evaluate(idle, 29 * 60_000L, false))
        assertEquals(
            AgentDecision.StopIdle(30 * 60_000L),
            policy.evaluate(idle, 30 * 60_000L, false),
        )
        assertEquals(
            AgentDecision.None,
            policy.evaluate(idle.copy(resident = true), 30 * 60_000L, false),
        )
    }

    @Test
    fun `resident without a heartbeat is adopted instead of degraded`() {
        assertEquals(
            AgentDecision.Heartbeat(30_000L),
            policy.evaluate(resident(heartbeatAt = null), 30_000L, false),
        )
    }
}
