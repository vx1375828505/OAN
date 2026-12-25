package com.ai.assistance.quro.agent.runtime

import com.ai.assistance.quro.agent.jobs.AgentCallback
import com.ai.assistance.quro.agent.jobs.AgentJobRegistry
import com.ai.assistance.quro.logging.AppLogger
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * One durable bus envelope.
 *
 * `correlationId` is the thread that ties a parent task, every child it spawns,
 * and the child's result back to that parent: it is assigned when the parent
 * session first delegates, inherited by nested delegations through the child
 * session id, and copied onto every emitted bus row.
 */
data class BusEnvelope(
    val msgId: String,
    val correlationId: String,
    val fromAgent: String,
    val toAgent: String,
    val taskId: String?,
    val kind: String,
    val payloadJson: String,
    val createdAt: Long = System.currentTimeMillis(),
    /** S5: bus → turn → checkpoint correlation, defaults to [correlationId]. */
    val traceId: String = correlationId,
)

/**
 * S1 durable agent bus: the transport behind parent → child steering and
 * child → parent result delivery.
 *
 * ## Semantics
 *
 * - **At-least-once**: an envelope is persisted as `pending` before the first
 *   delivery attempt. A crash between attempts leaves it recoverable via
 *   [resumePending]; retries stop only on acceptance or [MAX_ATTEMPTS].
 * - **Queued / received / processed are distinct**: queue acceptance
 *   becomes `queued` (inbox claimed for dedup, no delivered stamp, no
 *   retry that would duplicate the prompt) — never displayed as received
 *   or processed. `delivered` means the parent actually consumed/started
 *   a turn with the callback (received); processed requires turn
 *   completion and is recorded on the termination record, not here.
 *   Failure retries, then dead-letters.
 * - **Idempotent consumers**: every successful delivery also writes
 *   (`msg_id`, consumer) into `agent_bus_inbox`. A redelivered envelope whose
 *   ledger row already exists is marked delivered without running the side
 *   effect again.
 * - **Dead letters**: past [MAX_ATTEMPTS] the row becomes `dead` with the last
 *   error, queryable through [deadLetters].
 *
 * ## Threading
 *
 * [publishChildResult] is called from the main thread inside
 * `AgentJobRegistry.finish`; it enqueues onto one dedicated thread, so all
 * bus rows are written and retried in order, and returns a [Deferred] that
 * completes `true` only once the outbox row is durable. The caller awaits it
 * off-thread and runs its direct fallback on `false`, so a failed persist is
 * never reported as published. Parent → child steering still answers
 * synchronously ([publishParentMessage]) because the `steer` tool contract
 * is "was this delivered now?"; a failed attempt is then retried off-thread.
 *
 * With no DAO installed (unit tests, or before app startup finishes) the bus
 * falls back to the direct dispatcher so behaviour is unchanged.
 */
object AgentBus {

    private const val TAG = "AgentBus"

    const val KIND_CHILD_RESULT = "child_result"
    const val KIND_PARENT_MESSAGE = "parent_message"
    const val KIND_PEER_MESSAGE = "peer_message"

    const val STATE_PENDING = "pending"
    const val STATE_QUEUED = "queued"
    const val STATE_DELIVERED = "delivered"
    const val STATE_DEAD = "dead"

    const val MAX_ATTEMPTS = 5

    @Volatile
    private var dao: AgentRuntimeDao? = null

    private val dispatcher = Executors
        .newSingleThreadExecutor { runnable -> Thread(runnable, "agent-bus") }
        .asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Installed by MinisApp after the v15 → v16 migration has completed. */
    fun install(dao: AgentRuntimeDao) {
        this.dao = dao
    }

    /** Test hook: install a fake DAO, or null to restore the no-bus path. */
    internal fun installForTest(dao: AgentRuntimeDao?) {
        this.dao = dao
    }

    val isInstalled: Boolean get() = dao != null

    /**
     * Child → parent completion.
     *
     * The returned [Deferred] completes `true` only AFTER the envelope is
     * durable in the outbox; delivery then proceeds on the bus thread whether
     * or not anyone is still awaiting. It completes `false` when the bus is
     * not installed or the persist fails — in both cases nothing was queued,
     * so the caller must run its direct-dispatch fallback instead of assuming
     * the callback is on its way. (Previously this returned `true` as soon as
     * the async write was launched, so a write failure or a process kill in
     * that window lost the callback with no fallback and no record.)
     */
    fun publishChildResult(
        parentSessionId: String,
        jobId: String,
        correlationId: String,
        callback: AgentCallback,
    ): Deferred<Boolean> {
        val target = dao ?: return CompletableDeferred(false)
        val envelope = BusEnvelope(
            msgId = UUID.randomUUID().toString(),
            correlationId = correlationId,
            fromAgent = callback.childSessionId ?: jobId,
            toAgent = parentSessionId,
            taskId = jobId,
            kind = KIND_CHILD_RESULT,
            payloadJson = childResultPayload(callback),
        )
        val persisted = CompletableDeferred<Boolean>()
        scope.launch {
            val ok = runCatching {
                target.upsertBusOutbox(envelope.toRow(STATE_PENDING, 0, null, envelope.createdAt, null))
            }.onFailure {
                AppLogger.warning(TAG, "child result ${jobId.take(8)} not persisted: ${it.message}")
            }.isSuccess
            persisted.complete(ok)
            if (ok) deliverWithRetry(target, envelope)
        }
        return persisted
    }

    /**
     * Parent → child steering.
     *
     * With the bus installed, `true` means "queued for the durable bus", not
     * "the child already saw it": the persist and delivery run on the bus
     * thread, retry on failure, and dead-letter after [MAX_ATTEMPTS]. Unlike
     * [publishChildResult] this contract is synchronous (the `steer` tool and
     * UI answer immediately), so `true` does not yet prove the row is durable
     * — a process kill before the bus thread writes it can still lose the
     * steer. Without a DAO (unit tests) the direct hook is used as before.
     */
    fun publishParentMessage(
        fromSessionId: String,
        toSessionId: String,
        jobId: String,
        correlationId: String,
        text: String,
        deliver: () -> Boolean,
    ): Boolean {
        val target = dao ?: return deliver()
        val envelope = BusEnvelope(
            msgId = UUID.randomUUID().toString(),
            correlationId = correlationId,
            fromAgent = fromSessionId,
            toAgent = toSessionId,
            taskId = jobId,
            kind = KIND_PARENT_MESSAGE,
            payloadJson = JSONObject().put("text", text).toString(),
        )
        scope.launch {
            runCatching {
                target.upsertBusOutbox(envelope.toRow(STATE_PENDING, 0, null, envelope.createdAt, null))
                deliverWithRetry(target, envelope)
            }.onFailure { AppLogger.warning(TAG, "parent message ${jobId.take(8)} not persisted: ${it.message}") }
        }
        return true
    }

    /**
     * S5 peer message on a work topic. Queued for persist + asynchronous
     * delivery with the same at-least-once / dedup semantics as the other two
     * kinds; like [publishParentMessage] the returned id does not yet prove
     * the row is durable. Null means the bus is not installed.
     */
    fun publishPeerMessage(
        fromAgent: String,
        toAgent: String,
        toSessionId: String,
        correlationId: String,
        traceId: String,
        topic: String,
        text: String,
        hop: Int,
    ): String? {
        val target = dao ?: return null
        val envelope = BusEnvelope(
            msgId = UUID.randomUUID().toString(),
            correlationId = correlationId,
            fromAgent = fromAgent,
            toAgent = toAgent,
            taskId = null,
            kind = KIND_PEER_MESSAGE,
            payloadJson = JSONObject()
                .put("text", text)
                .put("topic", topic)
                .put("hop", hop)
                .put("to_session", toSessionId)
                .toString(),
            traceId = traceId,
        )
        scope.launch {
            runCatching {
                target.upsertBusOutbox(envelope.toRow(STATE_PENDING, 0, null, envelope.createdAt, null))
                deliverWithRetry(target, envelope)
            }.onFailure { AppLogger.warning(TAG, "peer message ${envelope.msgId.take(8)} not persisted: ${it.message}") }
        }
        return envelope.msgId
    }

    /** Retry every row a previous process left pending. */
    fun resumePending() {
        val target = dao ?: return
        scope.launch {
            val rows = runCatching { target.pendingBusOutbox() }.getOrElse {
                AppLogger.warning(TAG, "pending scan failed: ${it.message}")
                return@launch
            }
            for (row in rows) {
                deliverWithRetry(target, row.toEnvelope(), startAttempts = row.attempts)
            }
        }
    }

    suspend fun deadLetters(limit: Int = 100): List<AgentBusOutboxEntity> =
        dao?.deadLetterBus(limit).orEmpty()

    // ── delivery ────────────────────────────────────────────────────────

    private suspend fun deliverWithRetry(
        target: AgentRuntimeDao,
        envelope: BusEnvelope,
        startAttempts: Int = 0,
    ) {
        var attempts = startAttempts
        if (attempts >= MAX_ATTEMPTS) {
            target.updateBusState(
                envelope.msgId, STATE_DEAD, attempts, "retry budget exhausted on restart",
                System.currentTimeMillis(), null,
            )
            return
        }
        while (attempts < MAX_ATTEMPTS) {
            val outcome = runCatching { deliver(envelope) }.getOrElse { e ->
                AppLogger.warning(TAG, "deliver ${envelope.msgId.take(8)} threw: ${e.message}")
                AgentJobRegistry.FollowUpOutcome.FAILED
            }
            attempts++
            val now = System.currentTimeMillis()
            if (outcome == AgentJobRegistry.FollowUpOutcome.QUEUED) {
                target.updateBusState(envelope.msgId, STATE_QUEUED, attempts, "queued in parent prompt queue; not received", now, null)
                AppLogger.info(TAG, "QUEUED ${envelope.kind} ${envelope.msgId.take(8)} -> ${envelope.toAgent.take(8)} attempt=$attempts")
                return
            }
            if (outcome == AgentJobRegistry.FollowUpOutcome.RECEIVED) {
                target.updateBusState(envelope.msgId, STATE_DELIVERED, attempts, null, now, now)
                AppLogger.info(TAG, "DELIVERED ${envelope.kind} ${envelope.msgId.take(8)} -> ${envelope.toAgent.take(8)} attempt=$attempts")
                return
            }
            if (attempts >= MAX_ATTEMPTS) {
                target.updateBusState(
                    envelope.msgId, STATE_DEAD, attempts, "delivery failed after $attempts attempts", now, null,
                )
                AppLogger.warning(TAG, "DEAD ${envelope.kind} ${envelope.msgId.take(8)} -> ${envelope.toAgent.take(8)}")
                return
            }
            target.updateBusState(envelope.msgId, STATE_PENDING, attempts, "attempt $attempts failed", now, null)
            delay(250L * attempts)
        }
    }

    /**
     * Runs the consumer side effect once per (envelope, consumer).
     *
     * The ledger row is written AFTER the side effect succeeds: if the process
     * dies between the two, the retry runs the effect again rather than
     * dropping it — at-least-once is the contract, and consumers are expected
     * to be idempotent. Once the row exists, every later retry is a pure ACK.
     */
    private suspend fun deliver(envelope: BusEnvelope): AgentJobRegistry.FollowUpOutcome {
        val target = dao ?: return AgentJobRegistry.FollowUpOutcome.FAILED
        val consumer = consumerOf(envelope)
        if (target.busInboxCount(envelope.msgId, consumer) > 0) return AgentJobRegistry.FollowUpOutcome.QUEUED // duplicate: already accepted once, do not re-run
        val ok = when (envelope.kind) {
            KIND_CHILD_RESULT -> {
                val xml = renderChildResult(envelope.payloadJson)
                // Await the parent session's real outcome: delivered only
                // when it accepted the callback, never on mere dispatch.
                if (xml == null) {
                    AgentJobRegistry.FollowUpOutcome.FAILED
                } else {
                    AgentJobRegistry.deliverFollowUp(envelope.toAgent, xml, envelope.taskId ?: envelope.msgId)
                }
            }
            KIND_PARENT_MESSAGE -> {
                val text = JSONObject(envelope.payloadJson).optString("text", "")
                if (text.isEmpty()) {
                    AgentJobRegistry.FollowUpOutcome.FAILED
                } else {
                    if (AgentJobRegistry.deliverSteerToChild(envelope.taskId ?: "", text)) {
                        AgentJobRegistry.FollowUpOutcome.RECEIVED
                    } else {
                        AgentJobRegistry.FollowUpOutcome.FAILED
                    }
                }
            }
            KIND_PEER_MESSAGE -> {
                val o = JSONObject(envelope.payloadJson)
                val text = o.optString("text", "")
                val toSession = o.optString("to_session", envelope.toAgent)
                if (text.isEmpty() || toSession.isEmpty()) {
                    AgentJobRegistry.FollowUpOutcome.FAILED
                } else {
                    val prefix = "[Peer message · ${o.optString("topic", "")}]"
                    AgentJobRegistry.deliverFollowUp(toSession, "$prefix\n$text", envelope.msgId)
                }
            }
            else -> AgentJobRegistry.FollowUpOutcome.FAILED
        }
        if (ok != AgentJobRegistry.FollowUpOutcome.FAILED) {
            target.claimBusInbox(
                AgentBusInboxEntity(envelope.msgId, consumer, System.currentTimeMillis()),
            )
        }
        return ok
    }

    private fun consumerOf(envelope: BusEnvelope): String =
        when (envelope.kind) {
            KIND_CHILD_RESULT -> "parent:${envelope.toAgent}"
            KIND_PEER_MESSAGE -> "peer:${envelope.toAgent}"
            else -> "child:${envelope.toAgent}"
        }

    // ── payload / rendering ─────────────────────────────────────────────

    /** `<agent_callback>` is one RENDERING of a child-result bus event. */
    fun renderChildResult(payloadJson: String): String? {
        val o = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return null
        fun opt(key: String): String? =
            if (o.has(key) && !o.isNull(key)) o.opt(key)?.toString() else null
        val kind = when (opt("kind")) {
            AgentCallback.Kind.PROGRESS.wire -> AgentCallback.Kind.PROGRESS
            AgentCallback.Kind.FINISHED.wire -> AgentCallback.Kind.FINISHED
            else -> return null
        }
        val jobId = opt("jobId") ?: return null
        return runCatching {
            AgentCallback(
                kind = kind,
                jobId = jobId,
                childSessionId = opt("childSessionId"),
                title = opt("title") ?: "",
                status = opt("status") ?: "done",
                tier = opt("tier"),
                elapsed = opt("elapsed"),
                tool = opt("tool"),
                activity = opt("activity"),
                turn = opt("turn")?.toIntOrNull(),
                agentName = opt("agentName"),
                summary = opt("summary"),
                siblings = opt("siblings"),
                body = opt("body") ?: "",
            ).xml
        }.getOrNull()
    }

    internal fun childResultPayload(cb: AgentCallback): String = JSONObject()
        .put("kind", cb.kind.wire)
        .put("jobId", cb.jobId)
        .put("childSessionId", cb.childSessionId)
        .put("title", cb.title)
        .put("status", cb.status)
        .put("tier", cb.tier)
        .put("elapsed", cb.elapsed)
        .put("tool", cb.tool)
        .put("activity", cb.activity)
        .put("turn", cb.turn)
        .put("agentName", cb.agentName)
        .put("summary", cb.summary)
        .put("siblings", cb.siblings)
        .put("body", cb.body)
        .toString()

    private fun BusEnvelope.toRow(
        state: String,
        attempts: Int,
        lastError: String?,
        updatedAt: Long,
        deliveredAt: Long?,
    ): AgentBusOutboxEntity = AgentBusOutboxEntity(
        msgId = msgId,
        correlationId = correlationId,
        fromAgent = fromAgent,
        toAgent = toAgent,
        taskId = taskId,
        kind = kind,
        payloadJson = payloadJson,
        state = state,
        attempts = attempts,
        maxAttempts = MAX_ATTEMPTS,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deliveredAt = deliveredAt,
        traceId = traceId,
    )

    private fun AgentBusOutboxEntity.toEnvelope(): BusEnvelope = BusEnvelope(
        msgId = msgId,
        correlationId = correlationId,
        fromAgent = fromAgent,
        toAgent = toAgent,
        taskId = taskId,
        kind = kind,
        payloadJson = payloadJson,
        createdAt = createdAt,
        traceId = traceId ?: correlationId,
    )
}
