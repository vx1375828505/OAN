package com.ai.assistance.quro.config.plan

/**
 * [T-config-apply-atomic] One write of a confirmed change set.
 *
 * [apply] performs the write and returns how to take it back. A step whose
 * previous state cannot be restored (a write-only credential, a collection
 * removal whose snapshot may not replay exactly) sets [undoable] = false and
 * returns an undo that throws; [AtomicConfigApply.order] runs those last.
 */
class ConfigApplyStep(
    val label: String,
    val undoable: Boolean = true,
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
        ) : Outcome() {
            val rollbackComplete: Boolean get() = undoFailures.isEmpty()
        }
    }

    /** Undoable steps first, in their original order; the rest after, also in order. */
    fun order(steps: List<ConfigApplyStep>): List<ConfigApplyStep> =
        steps.filter { it.undoable } + steps.filterNot { it.undoable }

    fun run(steps: List<ConfigApplyStep>): Outcome {
        val landed = ArrayList<Pair<String, () -> Unit>>(steps.size)
        for (step in order(steps)) {
            val undo = try {
                step.apply()
            } catch (t: Throwable) {
                var undone = 0
                val failures = ArrayList<String>()
                for ((label, u) in landed.asReversed()) {
                    try {
                        u()
                        undone++
                    } catch (_: Throwable) {
                        failures.add(label)
                    }
                }
                return Outcome.RolledBack(step.label, t, undone, failures)
            }
            landed.add(step.label to undo)
        }
        return Outcome.Applied(landed.size)
    }
}
