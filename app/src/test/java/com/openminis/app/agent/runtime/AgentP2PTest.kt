package com.openminis.app.agent.runtime

import com.ai.assistance.quro.agent.runtime.AgentP2P
import com.ai.assistance.quro.agent.runtime.PeerTaskBudget
import com.ai.assistance.quro.agent.runtime.AgentPeer
import com.ai.assistance.quro.agent.runtime.AgentRuntimeConfig
import com.ai.assistance.quro.tools.AgentSendTool
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentP2PTest {

    private var savedHops = AgentRuntimeConfig.maxHops

    @Before
    fun setUp() {
        AgentP2P.resetForTest()
        savedHops = AgentRuntimeConfig.maxHops
        AgentRuntimeConfig.maxHops = 2
    }

    @After
    fun tearDown() {
        AgentP2P.resetForTest()
        AgentRuntimeConfig.maxHops = savedHops
    }

    @Test
    fun `peer in the same work topic is allowed`() {
        val a = AgentPeer("a", "s1", "w1", setOf("prose"), hop = 0)
        val b = AgentPeer("b", "s2", "w1", setOf("review"), hop = 1)
        assertNull(AgentP2P.rejectionReason(a, b, "review"))
    }

    @Test
    fun `cross topic is rejected`() {
        val a = AgentPeer("a", "s1", "w1", hop = 0)
        val b = AgentPeer("b", "s2", "w2", hop = 1)
        assertEquals("cross_topic", AgentP2P.rejectionReason(a, b, null))
    }

    @Test
    fun `unknown target and missing capability are rejected`() {
        val a = AgentPeer("a", "s1", "w1", hop = 0)
        assertEquals("unknown_target", AgentP2P.rejectionReason(a, null, null))
        val b = AgentPeer("b", "s2", "w1", setOf("review"), hop = 1)
        assertEquals("capability_mismatch", AgentP2P.rejectionReason(a, b, "prose"))
    }

    @Test
    fun `hop budget blocks a chain past maxHops`() {
        val deep = AgentPeer("a", "s1", "w1", hop = 2)
        val b = AgentPeer("b", "s2", "w1", hop = 1)
        assertEquals("hop_limit", AgentP2P.rejectionReason(deep, b, null))
    }

    @Test
    fun `unbound session cannot send and reports not_bound`() {
        val out = JSONObject(AgentSendTool.execute("""{"to_agent":"b","message":"hi"}""", "unbound"))
        assertEquals(false, out.optBoolean("ok"))
        assertEquals("not_bound", out.optString("reason"))
    }

    @Test
    fun `binding is scoped per session and removed on unbind`() {
        AgentP2P.bind("s1", "a", "w1", setOf("prose"), hop = 0)
        assertEquals("novel/w1", AgentP2P.peer("s1")?.topic)
        AgentP2P.unbind("s1")
        assertNull(AgentP2P.peer("s1"))
        assertNull(AgentP2P.peerByAgent("a"))
    }

    // ── [T-peer-chat-budget] 互聊上限 10 条，跨回合不重置 ──────────────────

    @Test
    fun `peer chat is capped at ten per task and does not reset per turn`() {
        PeerTaskBudget.clearAll()
        val cap = AgentRuntimeConfig.maxPeerMessagesPerTask
        assertEquals("主人拍板的上限是 10 条", 10, cap)
        repeat(cap) { i ->
            assertTrue("第 ${i + 1} 条应放行", PeerTaskBudget.tryTake("task-A"))
        }
        assertTrue("第 ${cap + 1} 条必须被拒", !PeerTaskBudget.tryTake("task-A"))
        assertTrue("另一个任务是独立额度", PeerTaskBudget.tryTake("task-B"))
        PeerTaskBudget.clearAll()
    }

    @Test
    fun `a message that never left refunds its budget`() {
        PeerTaskBudget.clearAll()
        assertTrue(PeerTaskBudget.tryTake("task-C"))
        assertEquals(1, PeerTaskBudget.usedOf("task-C"))
        PeerTaskBudget.refund("task-C")
        assertEquals("没发出去不该占额度", 0, PeerTaskBudget.usedOf("task-C"))
        PeerTaskBudget.clearAll()
    }
}
