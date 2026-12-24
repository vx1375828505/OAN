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
    fun `run keeps the approved order, including an irreversible step first`() {
        val s = Store()
        val out = AtomicConfigApply.run(listOf(s.set("a", "1", undoable = false), s.failing("b")))
        out as AtomicConfigApply.Outcome.RolledBack
        assertFalse(out.rollbackComplete)
        assertEquals(listOf("a"), out.undoFailures)
        assertEquals(listOf(0), out.undoFailureIndices)
        assertEquals("1", s.values["a"])
        assertTrue(s.log.contains("set a"))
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
