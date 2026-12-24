package com.ai.assistance.quro.config.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-config-apply-atomic] A confirmed change set lands whole or not at all.
 */
class AtomicConfigApplyTest {

    /** A fake settings store: each step sets one key and its undo puts the old value back. */
    private class Store {
        val values = linkedMapOf("a" to "0", "b" to "0", "c" to "0")
        val log = mutableListOf<String>()

        fun set(key: String, value: String, undoable: Boolean = true, failUndo: Boolean = false) =
            ConfigApplyStep(label = key, undoable = undoable) {
                val old = values.getValue(key)
                values[key] = value
                log += "set $key"
                val undo: () -> Unit = {
                    if (!undoable || failUndo) throw IllegalStateException("cannot undo $key")
                    values[key] = old
                    log += "undo $key"
                }
                undo
            }

        fun failing(key: String) = ConfigApplyStep(label = key) {
            log += "fail $key"
            throw IllegalArgumentException("bad $key")
        }
    }

    @Test
    fun `all steps succeed`() {
        val s = Store()
        val out = AtomicConfigApply.run(listOf(s.set("a", "1"), s.set("b", "2")))
        assertEquals(AtomicConfigApply.Outcome.Applied(2), out)
        assertEquals(mapOf("a" to "1", "b" to "2", "c" to "0"), s.values)
    }

    @Test
    fun `a failure undoes what already landed, newest first`() {
        val s = Store()
        val out = AtomicConfigApply.run(listOf(s.set("a", "1"), s.set("b", "2"), s.failing("c")))
        assertTrue(out is AtomicConfigApply.Outcome.RolledBack)
        out as AtomicConfigApply.Outcome.RolledBack
        assertEquals("c", out.failedLabel)
        assertEquals(2, out.undone)
        assertTrue(out.rollbackComplete)
        assertEquals("bad c", out.cause.message)
        assertEquals(mapOf("a" to "0", "b" to "0", "c" to "0"), s.values)
        assertEquals(listOf("set a", "set b", "fail c", "undo b", "undo a"), s.log)
    }

    @Test
    fun `a failure on the first step changes nothing`() {
        val s = Store()
        val out = AtomicConfigApply.run(listOf(s.failing("a"), s.set("b", "2")))
        out as AtomicConfigApply.Outcome.RolledBack
        assertEquals(0, out.undone)
        assertEquals(listOf("fail a"), s.log)
        assertEquals("0", s.values["b"])
    }

    @Test
    fun `steps that cannot be undone run last`() {
        val s = Store()
        val ordered = AtomicConfigApply.order(
            listOf(s.set("a", "1", undoable = false), s.set("b", "2"), s.set("c", "3")),
        )
        assertEquals(listOf("b", "c", "a"), ordered.map { it.label })
    }

    @Test
    fun `run defers an irreversible step behind independent undoable steps`() {
        val s = Store()
        val out = AtomicConfigApply.run(listOf(s.set("a", "1", undoable = false), s.failing("b")))
        out as AtomicConfigApply.Outcome.RolledBack
        // The failing undoable step runs first, so the irreversible step
        // never lands and nothing is left changed.
        assertTrue(out.rollbackComplete)
        assertEquals(emptyList<String>(), out.undoFailures)
        assertEquals("0", s.values["a"])
        assertFalse(s.log.contains("set a"))
    }

    @Test
    fun `same-group steps keep approved order even when irreversible`() {
        val s = Store()
        fun grouped(key: String, value: String, undoable: Boolean = true) =
            ConfigApplyStep(label = key, undoable = undoable, group = "mcp") {
                val old = s.values.getValue(key)
                s.values[key] = value
                s.log += "set $key"
                val undo: () -> Unit = {
                    if (!undoable) throw IllegalStateException("cannot undo $key")
                    s.values[key] = old
                    s.log += "undo $key"
                }
                undo
            }
        // Remove-then-re-add in one group must not invert, while the
        // independent theme step still runs before the irreversible one.
        val ordered = AtomicConfigApply.order(
            listOf(
                grouped("a", "1", undoable = false),
                grouped("b", "2"),
                s.set("c", "3"),
            ),
        )
        assertEquals(listOf("c", "a", "b"), ordered.map { it.label })
    }

    @Test
    fun `a step that partially lands before throwing joins rollback accounting`() {
        val s = Store()
        val partial = ConfigApplyStep(
            label = "b",
            partialRecovery = {
                // b was written before the step threw; report its undo.
                if (s.values["b"] == "2") {
                    val undo: () -> Unit = {
                        s.values["b"] = "0"
                        s.log += "undo b"
                    }
                    undo
                } else {
                    null
                }
            },
        ) {
            s.values["b"] = "2"
            s.log += "set b"
            throw IllegalStateException("half-written")
        }
        val out = AtomicConfigApply.run(listOf(s.set("a", "1"), partial))
        out as AtomicConfigApply.Outcome.RolledBack
        assertTrue(out.rollbackComplete)
        assertEquals(2, out.undone)
        assertEquals(mapOf("a" to "0", "b" to "0", "c" to "0"), s.values)
    }

    @Test
    fun `a partial write that cannot be undone is reported still changed`() {
        val s = Store()
        val partial = ConfigApplyStep(
            label = "b",
            undoable = false,
            partialRecovery = {
                if (s.values["b"] == "2") {
                    val undo: () -> Unit = { throw IllegalStateException("cannot undo b") }
                    undo
                } else {
                    null
                }
            },
        ) {
            s.values["b"] = "2"
            throw IllegalStateException("half-written")
        }
        val out = AtomicConfigApply.run(listOf(partial))
        out as AtomicConfigApply.Outcome.RolledBack
        assertFalse(out.rollbackComplete)
        assertEquals(listOf("b"), out.undoFailures)
        assertEquals(listOf(0), out.undoFailureIndices)
        assertEquals("2", s.values["b"])
    }

    @Test
    fun `an undo that fails is reported and the rest are still undone`() {
        val s = Store()
        val out = AtomicConfigApply.run(
            listOf(s.set("a", "1"), s.set("b", "2", failUndo = true), s.failing("c")),
        )
        out as AtomicConfigApply.Outcome.RolledBack
        assertFalse(out.rollbackComplete)
        assertEquals(listOf("b"), out.undoFailures)
        assertEquals(1, out.undone)
        assertEquals("0", s.values["a"])
        assertEquals("2", s.values["b"])
    }

    @Test
    fun `an empty set applies nothing`() {
        assertEquals(AtomicConfigApply.Outcome.Applied(0), AtomicConfigApply.run(emptyList()))
    }
}
