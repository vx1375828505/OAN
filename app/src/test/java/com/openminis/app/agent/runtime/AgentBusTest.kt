package com.ai.assistance.quro.agent.runtime

import com.ai.assistance.quro.agent.jobs.AgentCallback
import com.ai.assistance.quro.agent.jobs.AgentJobOrigin
import com.ai.assistance.quro.agent.jobs.AgentJobRegistry
import com.ai.assistance.quro.agent.jobs.AgentJobState
import com.ai.assistance.quro.agent.jobs.AgentJobTarget
import com.ai.assistance.quro.agent.jobs.SubAgentTermination
import com.ai.assistance.quro.agent.jobs.SubAgentTerminationStore
import com.ai.assistance.quro.agent.jobs.AgentJobThen
import com.ai.assistance.quro.agent.jobs.AgentJobTrigger
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * S1: `<agent_callback>` is one rendering of a child-result bus event. The
 * payload must round-trip losslessly, otherwise a result that survived a
 * process restart would reach the parent with fields dropped.
 */
class AgentBusTest {

    @Before fun resetBus() {
        AgentBus.installForTest(null)
        AgentJobRegistry.resetForTest()
        SubAgentTerminationStore.installForTest(SubAgentTerminationStore(null))
    }

    @After fun clearBus() {
        AgentBus.installForTest(null)
        AgentJobRegistry.resetForTest()
        SubAgentTerminationStore.installForTest(SubAgentTerminationStore(null))
    }

    @Test
    fun `finished child result renders the identical agent_callback`() {
        val cb = AgentCallback(
            kind = AgentCallback.Kind.FINISHED,
            jobId = "job-1",
            childSessionId = "child-1",
            title = "Fix the parser",
            status = "done",
            tier = "primary",
            elapsed = "1m02s",
            agentName = "helper",
            summary = "tools bash×2 · turns 3",
            siblings = "other = running",
            body = "line one\n<b>quoted & escaped</b>",
        )
        assertEquals(cb.xml, AgentBus.renderChildResult(AgentBus.childResultPayload(cb)))
    }

    @Test
    fun `progress child result keeps turn and last message`() {
        val cb = AgentCallback(
            kind = AgentCallback.Kind.PROGRESS,
            jobId = "job-2",
            childSessionId = "child-2",
            title = "Search",
            status = "running",
            tier = null,
            elapsed = "12s",
            tool = "browser_use",
            activity = "opening page",
            turn = 4,
            agentName = null,
            summary = null,
            siblings = null,
            body = "still working",
        )
        assertEquals(cb.xml, AgentBus.renderChildResult(AgentBus.childResultPayload(cb)))
    }

    // ── delivery receipts ───────────────────────────────────────────────

    /** In-memory outbox/inbox behind a dynamic proxy, like other DAO fakes. */
    private class FakeDao {
        val rows = CopyOnWriteArrayList<AgentBusOutboxEntity>()
        val inbox = CopyOnWriteArrayList<AgentBusInboxEntity>()
        @Volatile var failUpsert = false

        val dao: AgentRuntimeDao = Proxy.newProxyInstance(
            AgentRuntimeDao::class.java.classLoader, arrayOf(AgentRuntimeDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "upsertBusOutbox" -> {
                    if (failUpsert) throw IllegalStateException("disk full")
                    val row = args[0] as AgentBusOutboxEntity
                    rows.removeAll { it.msgId == row.msgId }
                    rows += row
                    Unit
                }
                "updateBusState" -> {
                    val msgId = args[0] as String
                    val i = rows.indexOfFirst { it.msgId == msgId }
                    if (i >= 0) {
                        rows[i] = rows[i].copy(
                            state = args[1] as String,
                            attempts = args[2] as Int,
                            lastError = args[3] as String?,
                            updatedAt = args[4] as Long,
                            deliveredAt = args[5] as Long?,
                        )
                    }
                    Unit
                }
                "claimBusInbox" -> {
                    val row = args[0] as AgentBusInboxEntity
                    if (inbox.any { it.msgId == row.msgId && it.consumer == row.consumer }) {
                        -1L
                    } else {
                        inbox += row
                        1L
                    }
                }
                "busInboxCount" -> inbox.count { it.msgId == args[0] && it.consumer == args[1] }
                "pendingBusOutbox" -> rows.filter { it.state == AgentBus.STATE_PENDING }
                "busOutbox" -> rows.firstOrNull { it.msgId == args[0] }
                "busOutboxByTask" -> rows.filter { it.taskId == args[0] && it.kind == args[1] }
                "unfinishedChildResults" -> rows.filter {
                    it.kind == AgentBus.KIND_CHILD_RESULT && it.state in setOf(
                        AgentBus.STATE_PENDING, AgentBus.STATE_QUEUED,
                        AgentBus.STATE_RECEIVED, AgentBus.STATE_DELIVERED,
                    )
                }
                "deleteBusInbox" -> { inbox.removeAll { it.msgId == args[0] && it.consumer == args[1] }; Unit }
                "deadLetterBus" -> rows.filter { it.state == AgentBus.STATE_DEAD }
                "toString" -> "FakeDao"
                "hashCode" -> 0
                "equals" -> false
                else -> throw AssertionError("unexpected DAO call ${method.name}")
            }
        } as AgentRuntimeDao
    }

    private fun callback(jobId: String = "job-1") = AgentCallback(
        kind = AgentCallback.Kind.FINISHED,
        jobId = jobId,
        childSessionId = "child-1",
        title = "Fix the parser",
        status = "done",
        body = "result body",
    )

    private fun awaitCondition(description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for: $description")
            Thread.sleep(10)
        }
    }

    @Test
    fun `publish reports failure when the outbox write fails`() = runBlocking {
        val fake = FakeDao().apply { failUpsert = true }
        AgentBus.installForTest(fake.dao)
        // The old contract returned true here and the caller skipped its
        // direct fallback, losing the callback silently.
        assertFalse(AgentBus.publishChildResult("parent", "job-1", "corr", callback()).await())
        assertTrue(fake.rows.isEmpty())
    }

    @Test
    fun `publish completes true with a durable row, delivered only after parent acceptance`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        val gate = CompletableDeferred<AgentJobRegistry.FollowUpOutcome>()
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> gate.await() }

        assertTrue(AgentBus.publishChildResult("parent", "job-1", "corr", callback()).await())
        // Persisted, but the parent has not accepted yet: still pending,
        // no inbox claim, no delivered stamp.
        assertEquals(1, fake.rows.size)
        assertEquals(AgentBus.STATE_PENDING, fake.rows[0].state)
        assertTrue(fake.inbox.isEmpty())
        assertNull(fake.rows[0].deliveredAt)

        gate.complete(AgentJobRegistry.FollowUpOutcome.RECEIVED)
        awaitCondition("row delivered") { fake.rows[0].state == AgentBus.STATE_RECEIVED }
        assertEquals(1, fake.inbox.size)
        assertNotNull(fake.rows[0].deliveredAt)
    }

    @Test
    fun `a parent that does not accept is not marked delivered and writes no inbox claim`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        val accept = java.util.concurrent.atomic.AtomicBoolean(false)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> if (accept.get()) AgentJobRegistry.FollowUpOutcome.RECEIVED else AgentJobRegistry.FollowUpOutcome.FAILED }

        assertTrue(AgentBus.publishChildResult("parent", "job-1", "corr", callback()).await())
        awaitCondition("first failed attempt recorded") {
            fake.rows[0].attempts >= 1 && fake.rows[0].state == AgentBus.STATE_PENDING
        }
        assertTrue("no claim without acceptance", fake.inbox.isEmpty())
        assertNull(fake.rows[0].deliveredAt)

        // The retry is a real second chance, not a formality: once the
        // parent accepts, the same row delivers and claims exactly once.
        accept.set(true)
        awaitCondition("row delivered on retry") { fake.rows[0].state == AgentBus.STATE_RECEIVED }
        assertEquals(1, fake.inbox.size)
    }

    @Test
    fun `registry falls back to direct dispatch when the bus persist fails`() {
        val fake = FakeDao().apply { failUpsert = true }
        AgentBus.installForTest(fake.dao)
        val dispatched = CopyOnWriteArrayList<Triple<String, String, String>>()
        AgentJobRegistry.followUpDispatcher = { p, t, id -> dispatched += Triple(p, t, id) }
        val job = AgentJobRegistry.register(
            title = "t", origin = AgentJobOrigin.TOOL, trigger = AgentJobTrigger.Immediate,
            target = AgentJobTarget.ChildOfCurrent("parent", "tu"), prompt = "do",
            then = AgentJobThen.FollowUpParent(null),
        )
        AgentJobRegistry.markRunning(job.id, "child-1")
        AgentJobRegistry.finish(job.id, AgentJobState.DONE, "result body")

        awaitCondition("direct fallback dispatch") { dispatched.size == 1 }
        assertEquals("parent", dispatched[0].first)
        assertEquals(job.id, dispatched[0].third)
        assertTrue(dispatched[0].second.contains("result body"))
    }

    @Test
    fun `deliverFollowUp reports the deliverer outcome and falls back to the legacy hook`() = runBlocking {
        assertEquals(AgentJobRegistry.FollowUpOutcome.FAILED, AgentJobRegistry.deliverFollowUp("parent", "text", "job-1"))

        var legacyCalls = 0
        AgentJobRegistry.followUpDispatcher = { _, _, _ -> legacyCalls++ }
        // Legacy hook cannot prove consumption: queued, never received.
        assertEquals(AgentJobRegistry.FollowUpOutcome.QUEUED, AgentJobRegistry.deliverFollowUp("parent", "text", "job-1"))
        assertEquals(1, legacyCalls)

        // The outcome-reporting deliverer wins over the legacy hook: its
        // refusal is the answer, not a dispatch that merely happened.
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.FAILED }
        assertEquals(AgentJobRegistry.FollowUpOutcome.FAILED, AgentJobRegistry.deliverFollowUp("parent", "text", "job-1"))
        assertEquals(1, legacyCalls)

        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.RECEIVED }
        assertEquals(AgentJobRegistry.FollowUpOutcome.RECEIVED, AgentJobRegistry.deliverFollowUp("parent", "text", "job-1"))
    }

    @Test
    fun `queued acceptance is not delivered and does not retry or duplicate`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        var calls = 0
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.QUEUED }
        assertTrue(AgentBus.publishChildResult("parent", "job-q", "corr", callback("job-q")).await())
        awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
        assertNull("queued has no delivered stamp", fake.rows[0].deliveredAt)
        assertEquals(1, fake.inbox.size)
        Thread.sleep(600)
        assertEquals("no retry duplicating the queued prompt", 1, calls)
        assertEquals(AgentBus.STATE_QUEUED, fake.rows[0].state)
    }

    @Test
    fun `queued row syncs received then processed on the same ledger row`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.QUEUED }
        assertTrue(AgentBus.publishChildResult("parent", "job-sync", "corr", callback("job-sync")).await())
        awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
        val msgId = fake.rows[0].msgId

        // Processed cannot jump the queue: no false processed.
        AgentBus.syncChildResultDelivery("job-sync", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.PROCESSED)
        Thread.sleep(200)
        assertEquals(AgentBus.STATE_QUEUED, fake.rows[0].state)

        AgentBus.syncChildResultDelivery("job-sync", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.RECEIVED)
        awaitCondition("row received") { fake.rows[0].state == AgentBus.STATE_RECEIVED }
        assertEquals(msgId, fake.rows[0].msgId)
        assertNotNull(fake.rows[0].deliveredAt)

        // Late queued report and duplicates never regress the row.
        AgentBus.syncChildResultDelivery("job-sync", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.QUEUED)
        AgentBus.syncChildResultDelivery("job-sync", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.PROCESSED)
        AgentBus.syncChildResultDelivery("job-sync", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.FAILED, "late")
        awaitCondition("row processed") { fake.rows[0].state == AgentBus.STATE_PROCESSED }
        Thread.sleep(200)
        assertEquals("processed is absorbing", AgentBus.STATE_PROCESSED, fake.rows[0].state)
        assertEquals(1, fake.rows.size)
    }

    @Test
    fun `queued then process exit redelivers once instead of staying queued`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        var calls = 0
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.QUEUED }
        assertTrue(AgentBus.publishChildResult("parent", "job-exit", "corr", callback("job-exit")).await())
        awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
        assertEquals(1, calls)

        // Simulate process restart: recovery flag resets, prompt queue gone.
        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.RECEIVED }
        AgentBus.resumePending()
        awaitCondition("recovered row received") { fake.rows[0].state == AgentBus.STATE_RECEIVED }
        assertEquals("redelivered exactly once", 2, calls)
        assertEquals(1, fake.inbox.size)

        // In-process replay must not duplicate a live queued prompt.
        AgentBus.resumePending()
        Thread.sleep(300)
        assertEquals(2, calls)
    }

    @Test
    fun `received then process exit fails and never claims processed`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.RECEIVED }
        assertTrue(AgentBus.publishChildResult("parent", "job-recv", "corr", callback("job-recv")).await())
        awaitCondition("row received") { fake.rows[0].state == AgentBus.STATE_RECEIVED }

        AgentBus.installForTest(fake.dao)
        var calls = 0
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.RECEIVED }
        AgentBus.resumePending()
        awaitCondition("interrupted row failed") { fake.rows[0].state == AgentBus.STATE_FAILED }
        assertEquals("no duplicate redelivery after received", 0, calls)
        assertTrue(fake.rows[0].lastError!!.contains("not processed"))
    }

    @Test
    fun `queued for a deleted parent dead-letters on recovery, not permanent queued`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.QUEUED }
        assertTrue(AgentBus.publishChildResult("gone", "job-gone", "corr", callback("job-gone")).await())
        awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }

        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.FAILED }
        AgentBus.resumePending()
        awaitCondition("row dead after retry budget", ) { fake.rows[0].state == AgentBus.STATE_DEAD }
    }

    /** Persist a termination receipt as a turn hook would have before
     *  the crash cut the async outbox sync. */
    private fun seedTermination(jobId: String, delivery: SubAgentTermination.Delivery) {
        SubAgentTerminationStore.shared.end(
            SubAgentTermination(
                sessionId = "child-$jobId",
                jobId = jobId,
                parentSessionId = "parent",
                reason = SubAgentTermination.Reason.COMPLETED,
                delivery = delivery,
                startedAtMs = 1L,
                endedAtMs = 2L,
            ),
        )
    }

    /**
     * Crash window (Dot seq717): termination PROCESSED persisted, row
     * still queued/pending. Recovery back-fills the same msgId to
     * processed and never redelivers. The live no-skip rule is covered
     * by `queued row syncs received then processed` above: a live
     * PROCESSED sync on a queued row is still refused.
     */
    @Test
    fun `crash after processed persisted reconciles queued and pending without redelivery`() = runBlocking {
        for ((jobId, crashedState) in listOf(
            "job-crash-q" to AgentBus.STATE_QUEUED,
            "job-crash-p" to AgentBus.STATE_PENDING,
        )) {
            val fake = FakeDao()
            AgentBus.installForTest(fake.dao)
            AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.QUEUED }
            assertTrue(AgentBus.publishChildResult("parent", jobId, "corr", callback(jobId)).await())
            awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
            val msgId = fake.rows[0].msgId
            // Turn consumed and completed; termination persisted, then
            // the process died before the async ledger sync ran.
            seedTermination(jobId, SubAgentTermination.Delivery.PROCESSED)
            fake.rows[0] = fake.rows[0].copy(state = crashedState, deliveredAt = null)

            AgentBus.installForTest(fake.dao)
            var calls = 0
            AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.RECEIVED }
            AgentBus.resumePending()
            awaitCondition("row reconciled processed from $crashedState") {
                fake.rows[0].state == AgentBus.STATE_PROCESSED
            }
            Thread.sleep(300)
            assertEquals("no redelivery of the same msgId", 0, calls)
            assertEquals(msgId, fake.rows[0].msgId)
            assertEquals(1, fake.rows.size)
            assertNotNull(fake.rows[0].deliveredAt)
        }
    }

    /**
     * Crash window, RECEIVED variant: the parent consumed the callback
     * but died before completion and before the ledger sync. Recovery
     * must not redeliver (duplicate prompt) and must not claim
     * processed: the row resolves to failed.
     */
    @Test
    fun `crash after received persisted fails queued and pending without redelivery`() = runBlocking {
        for ((jobId, crashedState) in listOf(
            "job-crash-rq" to AgentBus.STATE_QUEUED,
            "job-crash-rp" to AgentBus.STATE_PENDING,
        )) {
            val fake = FakeDao()
            AgentBus.installForTest(fake.dao)
            AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.QUEUED }
            assertTrue(AgentBus.publishChildResult("parent", jobId, "corr", callback(jobId)).await())
            awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
            val msgId = fake.rows[0].msgId
            seedTermination(jobId, SubAgentTermination.Delivery.RECEIVED)
            fake.rows[0] = fake.rows[0].copy(state = crashedState, deliveredAt = null)

            AgentBus.installForTest(fake.dao)
            var calls = 0
            AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.RECEIVED }
            AgentBus.resumePending()
            awaitCondition("row failed from $crashedState") {
                fake.rows[0].state == AgentBus.STATE_FAILED
            }
            Thread.sleep(300)
            assertEquals("no redelivery of the same msgId", 0, calls)
            assertEquals(msgId, fake.rows[0].msgId)
            assertTrue(fake.rows[0].lastError!!.contains("not processed"))
            assertEquals(
                SubAgentTermination.Delivery.FAILED,
                SubAgentTerminationStore.shared.deliveryForJob(jobId),
            )
        }
    }

    /** No receipt ahead of the row: a pending row whose termination
     *  only says QUEUED still redelivers through the pending scan —
     *  reconciliation must not swallow genuinely undelivered work. */
    @Test
    fun `pending row without persisted receipt still redelivers on recovery`() = runBlocking {
        val fake = FakeDao()
        AgentBus.installForTest(fake.dao)
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> AgentJobRegistry.FollowUpOutcome.QUEUED }
        assertTrue(AgentBus.publishChildResult("parent", "job-pend", "corr", callback("job-pend")).await())
        awaitCondition("row queued") { fake.rows[0].state == AgentBus.STATE_QUEUED }
        seedTermination("job-pend", SubAgentTermination.Delivery.QUEUED)
        // Crash before the inbox claim landed: row back to pending.
        fake.rows[0] = fake.rows[0].copy(state = AgentBus.STATE_PENDING, deliveredAt = null)
        fake.inbox.clear()

        AgentBus.installForTest(fake.dao)
        var calls = 0
        AgentJobRegistry.followUpDeliverer = { _, _, _ -> calls++; AgentJobRegistry.FollowUpOutcome.RECEIVED }
        AgentBus.resumePending()
        awaitCondition("pending row redelivered") { fake.rows[0].state == AgentBus.STATE_RECEIVED }
        assertEquals(1, calls)
    }

    @Test
    fun `queued received processed are distinct and legacy delivered means received`() {
        assertEquals(com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.QUEUED,
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.fromWire("queued"))
        assertEquals(com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.RECEIVED,
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.fromWire("received"))
        assertEquals(com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.PROCESSED,
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.fromWire("processed"))
        assertEquals("history compat", com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.RECEIVED,
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.fromWire("delivered"))
        assertTrue(com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.QUEUED !=
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.RECEIVED &&
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.RECEIVED !=
            com.ai.assistance.quro.agent.jobs.SubAgentTermination.Delivery.PROCESSED)
    }
}
