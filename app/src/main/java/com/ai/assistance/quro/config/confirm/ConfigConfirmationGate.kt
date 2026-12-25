package com.ai.assistance.quro.config.confirm

import com.ai.assistance.quro.logging.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Funnels every minis-config write through user confirmation. Mirrors
 * iOS `ConfigConfirmationGate`.
 *
 * The gate is a single global queue: at most one confirm dialog shows
 * at a time. Subsequent requests stack up so the agent can fire a
 * rapid sequence of writes and the user reviews them one by one in
 * arrival order. Each request carries a 120-second timeout that starts
 * when it becomes front-of-queue (i.e. when its dialog is shown), not
 * while it waits behind earlier requests — past that, the request
 * resolves as [ConfirmOutcome.TimedOut] and any future user
 * interaction with the (stale) dialog is a no-op. User actions are
 * bound to the exact change id (and, for approval, the exact item
 * ids/paths) that was shown, so a stale dialog event can never
 * resolve a different, later request.
 *
 * Bridge entry: [requestConfirmation]. The UI observes [pending] (a
 * StateFlow) to render the front-of-queue dialog.
 */
object ConfigConfirmationGate {
    private const val TAG = "ConfigConfirmGate"

    /**
     * [T-android-config-confirm-timeout] Wall-clock window per request. The
     * timer starts when the change becomes front-of-queue (its dialog is
     * shown) and then runs regardless of foreground/background — so when the
     * app is backgrounded the OLD 30s window elapsed before the user ever saw
     * the dialog (iOS reported three back-to-back timedOut with no chance to
     * approve). Widened to 2 minutes so a backgrounded user has time to react
     * to the [backgroundNotifier] nudge and return. Mirrors iOS 073fb9c5.
     * Queue wait behind earlier requests does not consume the window: a
     * queued request is never shown with part (or all) of its window already
     * spent, and never times out unseen only to surface later as a zombie
     * dialog blocking the queue.
     */
    const val TIMEOUT_MS: Long = 120_000

    /**
     * Test-only override of [TIMEOUT_MS]. Production leaves this null so the
     * two-minute window stays in force. A runtime test sets a short value so
     * the timeout branch of the real write path can be exercised.
     */
    @Volatile
    internal var timeoutMsForTest: Long? = null

    /**
     * [T-android-config-confirm-timeout] Posts a "config change awaiting
     * approval" notification when a change is pending and the app is
     * backgrounded. Injected by MinisApp.onCreate (kept out of this global
     * object so it stays Context-free and unit-testable). Returns true when a
     * notification was actually posted, so [notifiedIds] only records ids we
     * really notified.
     */
    @Volatile
    var backgroundNotifier: ((PendingConfigChange) -> Boolean)? = null

    /**
     * [T-android-config-confirm-timeout] Cancels a previously-posted
     * pending-approval notification once the change resolves. Injected
     * alongside [backgroundNotifier].
     */
    @Volatile
    var cancelNotification: ((String) -> Unit)? = null

    /** Ids we've already posted a background notification for, so a change that
     *  surfaces in the background AND later triggers a didEnterBackground pass
     *  isn't notified twice. Cleared per-id in [resolve]. */
    private val notifiedIds = HashSet<String>()

    /** Front-of-queue request, if any. UI binds to this. */
    private val _pending = MutableStateFlow<PendingConfigChange?>(null)
    val pending: StateFlow<PendingConfigChange?> = _pending.asStateFlow()

    /** Backlog of additional requests waiting their turn. */
    private val queue: ArrayDeque<QueuedRequest> = ArrayDeque()

    /** Continuation lookup keyed by request id, so timeout can resolve the right awaiter. */
    private val awaiters = HashMap<String, Continuation<ConfirmOutcome>>()
    private val timeouts = HashMap<String, Job>()

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private data class QueuedRequest(
        val change: PendingConfigChange,
        val cont: Continuation<ConfirmOutcome>,
    )

    /**
     * Suspend until the user resolves the request (approve / reject /
     * per-row reject) or the timeout fires.
     */
    suspend fun requestConfirmation(change: PendingConfigChange): ConfirmOutcome =
        suspendCoroutine { cont ->
            scope.launch {
                mutex.withLock {
                    awaiters[change.id] = cont
                    if (_pending.value == null) {
                        _pending.value = change
                        startTimeoutLocked(change.id)
                        // [T-android-config-confirm-timeout] If already
                        // backgrounded when this becomes front-of-queue, the
                        // user won't see the dialog — nudge them so they can
                        // return before the 120s timeout.
                        notifyIfBackgrounded(change)
                    } else {
                        // No timer yet: the window starts when this request
                        // becomes front-of-queue in resolve(), so queue wait
                        // cannot time it out unseen.
                        queue.addLast(QueuedRequest(change, cont))
                    }
                }
            }
        }

    /** Start the timeout for a change that just became front-of-queue.
     *  Caller must hold [mutex]. */
    private fun startTimeoutLocked(id: String) {
        timeouts[id] = scope.launch {
            delay(timeoutMsForTest ?: TIMEOUT_MS)
            timeout(id)
        }
    }

    /**
     * UI callback: user tapped "Apply" on the dialog for change [changeId],
     * with the post-toggle item state that dialog showed. The approval only
     * lands if [changeId] is still the pending request and [items] match its
     * items exactly (same count, same id and path per row, in order);
     * a stale dialog event, late double-click, or mismatched item set is a
     * no-op and never approves a different, later request.
     */
    fun userApprove(changeId: String, items: List<PendingConfigChangeItem>) {
        scope.launch {
            resolve(changeId, requirePending = true) { current ->
                current?.let { approvedOutcome(it, items) }
            }
        }
    }

    /**
     * Legacy unbound approval, kept for existing callers/tests. It is bound
     * by item identity instead: it only approves the currently pending
     * request when [items] match that request's items exactly, so items
     * captured by a stale dialog cannot approve a later request. The dialog
     * itself uses the change-id-bound [userApprove] overload.
     */
    fun userApprove(items: List<PendingConfigChangeItem>) {
        val current = _pending.value ?: return
        if (approvedOutcome(current, items) == null) return
        userApprove(current.id, items)
    }

    /**
     * UI callback: user tapped Cancel (or pressed back) on the dialog for
     * change [changeId]. Only rejects that exact request, and only while it
     * is still pending; a stale event never rejects a later request.
     */
    fun userReject(changeId: String) {
        scope.launch {
            resolve(changeId, requirePending = true) { ConfirmOutcome.Rejected }
        }
    }

    /**
     * Legacy unbound rejection, kept for existing callers/tests that drain
     * whatever is pending. It captures the pending id at call time and
     * re-validates it under the mutex, so a late double-click cannot reject
     * the next request. The dialog itself uses the change-id-bound
     * [userReject] overload.
     */
    fun userReject() {
        val current = _pending.value ?: return
        userReject(current.id)
    }

    /**
     * Build the approval outcome for [change] from the dialog-supplied
     * [items], or null when they do not match the shown items exactly
     * (count, per-row id and path, in order). The outcome carries the
     * pending request's own items — only the per-row `isApproved` toggle is
     * taken from [items] — so supplied display fields can never widen or
     * retarget what gets applied.
     */
    private fun approvedOutcome(
        change: PendingConfigChange,
        items: List<PendingConfigChangeItem>,
    ): ConfirmOutcome? {
        if (items.size != change.items.size) return null
        for ((shown, supplied) in change.items.zip(items)) {
            if (shown.id != supplied.id || shown.path != supplied.path) return null
        }
        return ConfirmOutcome.Approved(
            change.items.mapIndexed { index, shown ->
                shown.copy(isApproved = items[index].isApproved)
            },
        )
    }

    private suspend fun timeout(id: String) {
        if (resolve(id) { ConfirmOutcome.TimedOut }) {
            AppLogger.info(TAG, "timeout for change $id")
        }
    }

    /**
     * Resolve request [id] exactly once. Returns true when this call claimed
     * the request; repeat or stale resolutions (timeout racing a user action,
     * double-clicks, events from an already-resolved dialog) return false
     * with no side effects.
     *
     * The claim is atomic under [mutex]: when [requirePending] is set, [id]
     * must still be the front-of-queue request, and [outcomeFor] may veto by
     * returning null (approval item mismatch). A claimed request is removed
     * from the queue as well as from pending, so a request resolved while
     * queued can never surface later as a zombie dialog. When the pending
     * request resolves, the queue advances past any already-resolved entries
     * and the next live request becomes pending with a fresh timeout window.
     */
    private suspend fun resolve(
        id: String,
        requirePending: Boolean = false,
        outcomeFor: (PendingConfigChange?) -> ConfirmOutcome?,
    ): Boolean {
        var cont: Continuation<ConfirmOutcome>? = null
        var outcome: ConfirmOutcome? = null
        var advancedTo: PendingConfigChange? = null
        mutex.withLock {
            val current = _pending.value
            if (requirePending && current?.id != id) return false
            val resolvedOutcome = outcomeFor(current) ?: return false
            cont = awaiters.remove(id) ?: return false
            outcome = resolvedOutcome
            timeouts.remove(id)?.cancel()
            notifiedIds.remove(id)
            queue.removeAll { it.change.id == id }
            if (current?.id == id) {
                var next = queue.removeFirstOrNull()
                while (next != null && !awaiters.containsKey(next.change.id)) {
                    // Defensive: an already-resolved queued request must
                    // never become pending or block later requests.
                    timeouts.remove(next.change.id)?.cancel()
                    notifiedIds.remove(next.change.id)
                    next = queue.removeFirstOrNull()
                }
                _pending.value = next?.change
                advancedTo = next?.change
                if (next != null) startTimeoutLocked(next.change.id)
            }
        }
        // The change is done — clear any pending-approval notification for it.
        cancelNotification?.invoke(id)
        // [T-android-config-confirm-timeout] The newly-surfaced change also
        // needs a background nudge if the user is away.
        advancedTo?.let { notifyIfBackgrounded(it) }
        val awaiter = cont
        val resolved = outcome
        if (awaiter != null && resolved != null) awaiter.resume(resolved)
        return true
    }

    /**
     * [T-android-config-confirm-timeout] Notify for whatever is currently
     * front-of-queue. Called from the app's foreground → background transition
     * (MinisApp lifecycle callback): a dialog that was showing in the
     * foreground and is left behind when the user switches away should still
     * nudge them. Once-per-id via [notifiedIds]; the notifier itself no-ops
     * when the app is (still) foreground.
     */
    fun notifyPending() {
        _pending.value?.let { notifyIfBackgrounded(it) }
    }

    /**
     * Post the background notification for [change] at most once, recording the
     * id only when a notification was actually sent. The injected notifier
     * applies the foreground / setting / permission guards.
     */
    private fun notifyIfBackgrounded(change: PendingConfigChange) {
        val notifier = backgroundNotifier ?: return
        scope.launch {
            mutex.withLock {
                if (notifiedIds.contains(change.id)) return@launch
                // Still front-of-queue? (resolve could have advanced past it.)
                if (_pending.value?.id != change.id) return@launch
                if (notifier(change)) notifiedIds.add(change.id)
            }
        }
    }
}
