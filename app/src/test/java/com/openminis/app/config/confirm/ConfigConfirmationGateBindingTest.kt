package com.ai.assistance.quro.config.confirm

import com.ai.assistance.quro.config.ConfigRisk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the config confirmation gate's queue/timeout and
 * dialog-binding rules:
 *
 * - a queued request's timeout window starts when it is shown, so it can
 *   never time out unseen and then surface as a zombie dialog;
 * - Apply/Cancel are bound to the exact change id (and, for Apply, the
 *   exact item ids/paths) that was shown, so stale dialog events and late
 *   double-clicks cannot resolve a different, later request.
 *
 * The gate is a global object; each test drains it in tearDown so runs stay
 * independent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfigConfirmationGateBindingTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        ConfigConfirmationGate.backgroundNotifier = null
        ConfigConfirmationGate.cancelNotification = null
        ConfigConfirmationGate.timeoutMsForTest = 60_000L
    }

    @After
    fun tearDown() {
        var guard = 0
        while (ConfigConfirmationGate.pending.value != null && guard++ < 10) {
            ConfigConfirmationGate.userReject()
            dispatcher.scheduler.advanceUntilIdle()
        }
        ConfigConfirmationGate.timeoutMsForTest = null
        ConfigConfirmationGate.backgroundNotifier = null
        ConfigConfirmationGate.cancelNotification = null
        Dispatchers.resetMain()
    }

    private fun change(vararg paths: String) = PendingConfigChange(
        items = paths.map { path ->
            PendingConfigChangeItem(
                displayName = "Field $path",
                path = path,
                oldDisplay = "1",
                newDisplay = "2",
                verb = "set",
                risk = ConfigRisk.NORMAL,
            )
        },
        caption = paths.joinToString(","),
    )

    @Test
    fun `queued request gets a full timeout window once shown`() = runTest(dispatcher) {
        ConfigConfirmationGate.timeoutMsForTest = 1_000L
        val first = change("a.b")
        val second = change("c.d")
        val firstResult = async { ConfigConfirmationGate.requestConfirmation(first) }
        val secondResult = async { ConfigConfirmationGate.requestConfirmation(second) }
        runCurrent()
        assertEquals(first.id, ConfigConfirmationGate.pending.value?.id)

        // Almost the whole first window passes with second still queued:
        // queue wait must not consume second's window or time it out unseen.
        advanceTimeBy(999L)
        runCurrent()
        assertFalse(firstResult.isCompleted)
        assertFalse(secondResult.isCompleted)
        assertEquals(first.id, ConfigConfirmationGate.pending.value?.id)

        ConfigConfirmationGate.userApprove(first.id, first.items)
        runCurrent()
        assertEquals(ConfirmOutcome.Approved(first.items), firstResult.await())
        assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)

        // Second is shown now, so it gets its own full window from here.
        advanceTimeBy(999L)
        runCurrent()
        assertFalse(secondResult.isCompleted)
        assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)

        advanceTimeBy(2L)
        runCurrent()
        assertEquals(ConfirmOutcome.TimedOut, secondResult.await())
        assertNull(ConfigConfirmationGate.pending.value)
    }

    @Test
    fun `stale approve and reject cannot resolve a later request`() = runTest(dispatcher) {
        val first = change("a.b")
        val second = change("c.d")
        val firstResult = async { ConfigConfirmationGate.requestConfirmation(first) }
        val secondResult = async { ConfigConfirmationGate.requestConfirmation(second) }
        runCurrent()

        // Late double-clicks queued before the first resolution runs.
        ConfigConfirmationGate.userApprove(first.id, first.items)
        ConfigConfirmationGate.userApprove(first.id, first.items)
        ConfigConfirmationGate.userReject(first.id)
        runCurrent()
        assertEquals(ConfirmOutcome.Approved(first.items), firstResult.await())
        assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)
        assertFalse(secondResult.isCompleted)

        // Stale events from the first dialog after the second is shown,
        // including the legacy items-only approval.
        ConfigConfirmationGate.userApprove(first.id, first.items)
        ConfigConfirmationGate.userReject(first.id)
        ConfigConfirmationGate.userApprove(first.items)
        runCurrent()
        assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)
        assertFalse(secondResult.isCompleted)

        ConfigConfirmationGate.userReject(second.id)
        runCurrent()
        assertEquals(ConfirmOutcome.Rejected, secondResult.await())
        assertNull(ConfigConfirmationGate.pending.value)
    }

    @Test
    fun `approval with mismatched items is a no-op`() = runTest(dispatcher) {
        val only = change("a.b", "c.d")
        val result = async { ConfigConfirmationGate.requestConfirmation(only) }
        runCurrent()

        // Subset, retargeted path, foreign item id, and reordered rows all
        // fail the identity check and leave the request pending.
        ConfigConfirmationGate.userApprove(only.id, only.items.drop(1))
        runCurrent()
        ConfigConfirmationGate.userApprove(
            only.id,
            listOf(only.items[0].copy(path = "x.y"), only.items[1]),
        )
        runCurrent()
        ConfigConfirmationGate.userApprove(
            only.id,
            listOf(only.items[0].copy(id = "not-the-shown-item"), only.items[1]),
        )
        runCurrent()
        ConfigConfirmationGate.userApprove(only.id, only.items.reversed())
        runCurrent()
        assertEquals(only.id, ConfigConfirmationGate.pending.value?.id)
        assertFalse(result.isCompleted)

        // Matching ids/paths approve, but the outcome carries the shown
        // items: only the per-row toggle comes from the supplied list.
        ConfigConfirmationGate.userApprove(
            only.id,
            listOf(
                only.items[0].copy(isApproved = false, newDisplay = "tampered"),
                only.items[1].copy(isApproved = true),
            ),
        )
        runCurrent()
        val outcome = result.await() as ConfirmOutcome.Approved
        assertEquals(only.items.map { it.id }, outcome.items.map { it.id })
        assertEquals(listOf(false, true), outcome.items.map { it.isApproved })
        assertEquals("2", outcome.items[0].newDisplay)
        assertNull(ConfigConfirmationGate.pending.value)
    }

    @Test
    fun `timeout advances the queue and late events for it are no-ops`() =
        runTest(dispatcher) {
            ConfigConfirmationGate.timeoutMsForTest = 1_000L
            val first = change("a.b")
            val second = change("c.d")
            val firstResult = async { ConfigConfirmationGate.requestConfirmation(first) }
            val secondResult = async { ConfigConfirmationGate.requestConfirmation(second) }
            runCurrent()

            advanceTimeBy(1_001L)
            runCurrent()
            assertEquals(ConfirmOutcome.TimedOut, firstResult.await())
            assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)
            assertFalse(secondResult.isCompleted)

            // The timed-out dialog's late Apply/Cancel must not touch second.
            ConfigConfirmationGate.userApprove(first.id, first.items)
            ConfigConfirmationGate.userReject(first.id)
            runCurrent()
            assertEquals(second.id, ConfigConfirmationGate.pending.value?.id)
            assertFalse(secondResult.isCompleted)

            ConfigConfirmationGate.userApprove(second.id, second.items)
            runCurrent()
            assertEquals(ConfirmOutcome.Approved(second.items), secondResult.await())
            assertNull(ConfigConfirmationGate.pending.value)

            // Resolved timers stay resolved: nothing resurfaces later.
            advanceTimeBy(10_000L)
            runCurrent()
            assertNull(ConfigConfirmationGate.pending.value)
        }

    @Test
    fun `legacy unbound callbacks still resolve the matching pending request`() =
        runTest(dispatcher) {
            val first = change("a.b")
            val firstResult = async { ConfigConfirmationGate.requestConfirmation(first) }
            runCurrent()
            ConfigConfirmationGate.userApprove(first.items)
            runCurrent()
            assertEquals(ConfirmOutcome.Approved(first.items), firstResult.await())
            assertNull(ConfigConfirmationGate.pending.value)

            val second = change("c.d")
            val secondResult = async { ConfigConfirmationGate.requestConfirmation(second) }
            runCurrent()
            ConfigConfirmationGate.userReject()
            runCurrent()
            assertEquals(ConfirmOutcome.Rejected, secondResult.await())
            assertNull(ConfigConfirmationGate.pending.value)
        }
}
