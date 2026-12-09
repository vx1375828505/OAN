package com.openminis.app.agent

import com.ai.assistance.quro.agent.jobs.SubAgentContextPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-subagent-auto-compact] 子代理快满时一律自动压缩；用户自己的会话仍听全局开关。 */
class SubAgentContextPolicyTest {

    @Test
    fun `sub agent compacts even with the global switch off`() {
        assertTrue(SubAgentContextPolicy.autoCompactBeforeSend(autoCompactPref = false, isHelper = true))
    }

    @Test
    fun `user chat with switch off still asks the user`() {
        assertFalse(SubAgentContextPolicy.autoCompactBeforeSend(autoCompactPref = false, isHelper = false))
    }

    @Test
    fun `switch on compacts everywhere as before`() {
        assertTrue(SubAgentContextPolicy.autoCompactBeforeSend(autoCompactPref = true, isHelper = false))
        assertTrue(SubAgentContextPolicy.autoCompactBeforeSend(autoCompactPref = true, isHelper = true))
    }
}
