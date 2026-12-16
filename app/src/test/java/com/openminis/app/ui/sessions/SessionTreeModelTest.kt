package com.ai.assistance.quro.ui.sessions

import com.ai.assistance.quro.ProductionSources
import com.ai.assistance.quro.data.db.ChatSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-session-tree] Sidebar session tree (design reference: Codex Host): pure
 * tree logic, plus the wiring that keeps the list builder and the folder
 * header index count in lockstep.
 */
class SessionTreeModelTest {

    private fun s(id: String, parent: String? = null, updated: Long = 0) =
        ChatSessionEntity(id = id, modelId = "m", createdAt = 0, updatedAt = updated, parentSessionId = parent)

    private val rows = listOf(
        s("root", updated = 100),
        s("a", "root", updated = 10),
        s("b", "root", updated = 30),
        s("a1", "a", updated = 5),
        s("a1x", "a1", updated = 1),
        s("a1xy", "a1x", updated = 1),
        s("lonely", updated = 50),
    )
    private val index = SessionTreeModel.childrenIndex(rows)

    @Test
    fun `children are grouped by parent, newest first`() {
        assertEquals(listOf("b", "a"), index["root"]!!.map { it.id })
        assertNull(index["lonely"])
    }

    @Test
    fun `descendants are preorder with depth and last flags`() {
        val d = SessionTreeModel.descendants("root", index)
        assertEquals(listOf("b", "a", "a1", "a1x", "a1xy"), d.map { it.session.id })
        assertEquals(listOf(1, 1, 2, 3, 4), d.map { it.depth })
        assertEquals(listOf(false, true, true, true, true), d.map { it.isLast })
        assertEquals(listOf(true, true), d.first { it.session.id == "a1" }.lastFlags)
        assertEquals("indent stops at three levels", 3, d.last().indentLevels)
    }

    @Test
    fun `cycles and self parents never loop`() {
        val bad = listOf(s("x", "y"), s("y", "x"), s("z", "z"))
        val i = SessionTreeModel.childrenIndex(bad)
        assertEquals(listOf("y"), SessionTreeModel.descendants("x", i).map { it.session.id })
        assertTrue(SessionTreeModel.descendants("z", i).isEmpty())
        val parentOf = bad.associate { it.id to it.parentSessionId }
        SessionTreeModel.rootAncestorOf("x", parentOf)
        SessionTreeModel.rootAncestorOf("z", parentOf)
    }

    @Test
    fun `summary counts running and unread among descendants only`() {
        val sum = SessionTreeModel.summary("root", index, running = setOf("root", "a1"), unread = setOf("b", "a1xy"))
        assertEquals(SessionTreeModel.Summary(total = 5, running = 1, unread = 2), sum)
    }

    @Test
    fun `extra rows match what the list draws`() {
        assertEquals(0, SessionTreeModel.extraRowCount("lonely", index, expanded = true))
        assertEquals(1, SessionTreeModel.extraRowCount("root", index, expanded = false))
        assertEquals(6, SessionTreeModel.extraRowCount("root", index, expanded = true))
    }

    @Test
    fun `opening a child reveals only its top level chat`() {
        val parentOf = rows.associate { it.id to it.parentSessionId }
        assertEquals("root", SessionTreeModel.rootAncestorOf("a1xy", parentOf))
        assertEquals("root", SessionTreeModel.rootAncestorOf("b", parentOf))
        assertNull("a top level chat has nothing to reveal", SessionTreeModel.rootAncestorOf("root", parentOf))
    }

    @Test
    fun `the list renders tree rows and counts them for folder headers`() {
        val screen = ProductionSources.read("ui/sessions/SessionListScreen.kt")
        assertTrue(screen.contains("if (!inFolder && showTree) {\n                                sessionTreeRows("))
        assertTrue(screen.contains("SessionTreeModel.extraRowCount(it.id, treeIndex, it.id in expandedTreeParents)"))
        assertTrue(screen.contains("val showTree = !(isSearchActive && searchQuery.isNotBlank())"))
        val vm = ProductionSources.read("ui/sessions/SessionListViewModel.kt")
        assertTrue(vm.contains("childrenByParent.value = SessionTreeModel.childrenIndex(rows)"))
    }
}
