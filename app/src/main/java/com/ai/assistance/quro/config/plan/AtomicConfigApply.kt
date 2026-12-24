package com.ai.assistance.quro.config.plan

/**
 * [T-config-apply-atomic] One write of a confirmed change set.
 *
 * [apply] performs the write and returns how to take it back. A step whose
 * previous state cannot be restored (a write-only credential, a collection
 * removal whose snapshot may not replay exactly) sets [undoable] = false and
 * returns an undo that throws; [AtomicConfigApply.order] runs those as late
 * as it safely can.
 *
 * [group] names the steps that must keep their approved relative order
 * (e.g. every op on the same collection, so "remove then add the same id"
 * still removes first). Steps in different groups may be reordered so an
 * irreversible step lands only after every independent undoable step has
 * already succeeded.
 *
 * [partialRecovery] is consulted when [apply] throws: a step can fail after
 * part of its write already landed (an instance created, then its key save
 * throws). It returns an undo for whatever actually landed — which then
 * joins the rollback accounting like any other landed step — or null when
 * nothing landed.
 */
class ConfigApplyStep(
    val label: String,
    val undoable: Boolean = true,
    val group: String? = null,
    val partialRecovery: (() -> (() -> Unit)?)? = null,
    val apply: () -> (() -> Unit),
)

/**
 * [T-config-apply-atomic] Applies a confirmed change set all-or-nothing.
 *
 * The user approved the set as one unit, so a failure part-way must not leave
 * the first half saved. On the first failing step every step that already
 * landed is undone in reverse order; steps whose undo fails are reported by
 * label so the caller can tell the user exactly what is still changed.
 */
object AtomicConfigApply {

    sealed class Outcome {
        data class Applied(val count: Int) : Outcome()

        data class RolledBack(
            val failedLabel: String,
            val cause: Throwable,
            val undone: Int,
            val undoFailures: List<String>,
            val undoFailureIndices: List<Int> = emptyList(),
        ) : Outcome() {
            val rollbackComplete: Boolean get() = undoFailures.isEmpty()
        }
    }

    /**
     * Undoable steps first, irreversible steps last — except that steps
     * sharing a [ConfigApplyStep.group] keep their approved relative order,
     * so a dependent sequence (remove a collection entry, then re-add the
     * same id) is never inverted into a collision. Among steps that are
     * free to run, the earliest approved undoable step goes first, then the
     * earliest approved irreversible one.
     */
    fun order(steps: List<ConfigApplyStep>): List<ConfigApplyStep> =
        orderIndices(steps).map { steps[it] }

    /** [order] as indices into [steps], so callers keep their own numbering. */
    private fun orderIndices(steps: List<ConfigApplyStep>): List<Int> {
        val remaining = steps.indices.toMutableList()
        val out = ArrayList<Int>(steps.size)
        fun blocked(index: Int): Boolean {
            val group = steps[index].group ?: return false
            // Blocked while an earlier same-group step has not run yet.
            return remaining.any { it < index && steps[it].group == group }
        }
        while (remaining.isNotEmpty()) {
            val available = remaining.filter { !blocked(it) }
            // `available` is never empty: the earliest remaining step of
            // each group is unblocked by construction.
            val next = available.firstOrNull { steps[it].undoable } ?: available.first()
            remaining.remove(next)
            out.add(next)
        }
        return out
    }

    fun run(steps: List<ConfigApplyStep>): Outcome {
        // Irreversible steps run last wherever reordering is safe (see
        // [order]): a failure in an independent undoable step then aborts
        // the set before anything that cannot be taken back has landed.
        // Indices in the outcome always refer to positions in [steps],
        // not to execution order.
        val landed = ArrayList<Triple<Int, String, () -> Unit>>(steps.size)
        for (index in orderIndices(steps)) {
            val step = steps[index]
            val undo = try {
                step.apply()
            } catch (t: Throwable) {
                // A step that throws may still have partially landed.
                // Ask it what landed so that part joins the rollback
                // accounting instead of silently staying changed.
                val partialUndo = try {
                    step.partialRecovery?.invoke()
                } catch (_: Throwable) {
                    null
                }
                if (partialUndo != null) {
                    landed.add(Triple(index, step.label, partialUndo))
                }
                var undone = 0
                val failures = ArrayList<String>()
                val failureIndices = ArrayList<Int>()
                for ((landedIndex, label, u) in landed.asReversed()) {
                    try {
                        u()
                        undone++
                    } catch (_: Throwable) {
                        failures.add(label)
                        failureIndices.add(landedIndex)
                    }
                }
                return Outcome.RolledBack(step.label, t, undone, failures, failureIndices)
            }
            landed.add(Triple(index, step.label, undo))
        }
        return Outcome.Applied(landed.size)
    }
}
