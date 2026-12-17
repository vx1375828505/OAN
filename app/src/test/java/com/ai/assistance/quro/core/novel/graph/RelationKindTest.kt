package com.ai.assistance.quro.core.novel.graph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-novel-graph-ai] 关系大类：AI 给了 kind 用 kind，没给就按类型文字推。 */
class RelationKindTest {

    @Test
    fun `free text types fall into the right kind`() {
        assertEquals(RelationKind.FAMILY, RelationKind.classify("父子"))
        assertEquals(RelationKind.LOVE, RelationKind.classify("恋人"))
        assertEquals(RelationKind.MENTOR, RelationKind.classify("师徒"))
        assertEquals(RelationKind.ENEMY, RelationKind.classify("杀父之仇"))
        assertEquals(RelationKind.RIVAL, RelationKind.classify("竞争对手"))
        assertEquals(RelationKind.OTHER, RelationKind.classify("萍水相逢"))
    }

    @Test
    fun `an explicit kind wins over the text`() {
        assertEquals(RelationKind.ENEMY, RelationKind.resolve("enemy", "师兄弟"))
        assertEquals(RelationKind.MENTOR, RelationKind.resolve("", "师徒"))
        assertEquals(RelationKind.MENTOR, RelationKind.resolve("nonsense", "师徒"))
    }

    @Test
    fun `every kind key round trips`() {
        RelationKind.entries.forEach { assertEquals(it, RelationKind.fromKey(it.key)) }
        assertNull(RelationKind.fromKey("nope"))
        assertTrue(RelationKind.MENTOR.directed)
    }

    @Test
    fun `roles read loosely`() {
        assertEquals(PersonRole.PROTAGONIST, PersonRole.fromKey("protagonist"))
        assertEquals(PersonRole.PROTAGONIST, PersonRole.fromKey("主角"))
        assertEquals(PersonRole.MINOR, PersonRole.fromKey("minor"))
        assertNull(PersonRole.fromKey(""))
    }
}
