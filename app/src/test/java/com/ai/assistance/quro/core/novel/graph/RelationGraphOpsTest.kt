package com.ai.assistance.quro.core.novel.graph

import com.ai.assistance.quro.core.novel.graph.RelationGraphOps.PersonInput
import com.ai.assistance.quro.core.novel.graph.RelationGraphOps.RelationInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-novel-graph-ai] AI 写关系图的合并规则：同一对人只留一条、别名归到正名、重新生成清空旧图、
 * 改关系时保留来历、删除和合并人物。
 */
class RelationGraphOpsTest {

    private var seq = 0
    private fun id() = "r${seq++}"

    private fun upsert(
        rels: List<NovelRelationship> = emptyList(),
        people: List<GraphPerson> = emptyList(),
        inRels: List<RelationInput> = emptyList(),
        inPeople: List<PersonInput> = emptyList(),
        now: Long = 1000L,
        replace: Boolean = false,
    ) = RelationGraphOps.upsert("w", rels, people, inRels, inPeople, now, ::id, replace)

    private fun pair(rels: List<NovelRelationship>, a: String, b: String) =
        rels.filter { RelationGraphOps.pairKey(it.fromName, it.toName) == RelationGraphOps.pairKey(a, b) }

    @Test
    fun `same pair in either direction is one relation`() {
        val o = upsert(
            inRels = listOf(
                RelationInput("林舟", "沈白", "师兄弟", strength = 3),
                RelationInput("沈白", "林舟", "师兄弟", strength = 4),
            ),
        )
        assertEquals(1, o.relations.size)
        assertEquals(1, o.added)
    }

    @Test
    fun `an alias lands on the canonical name`() {
        val o = upsert(
            inPeople = listOf(PersonInput("林舟", aliases = listOf("小舟"), role = "protagonist")),
            inRels = listOf(
                RelationInput("小舟", "苏晚", "青梅竹马", kind = "love"),
                RelationInput("林舟", "苏晚", "恋人", kind = "love", strength = 5),
            ),
        )
        assertEquals(1, o.relations.size)
        val r = o.relations.single()
        assertTrue(setOf(r.fromName, r.toName) == setOf("林舟", "苏晚"))
        assertEquals(RelationKind.LOVE, r.relationKind)
        assertEquals(5, r.strength)
    }

    @Test
    fun `changing a relation updates it in place and keeps where it came from`() {
        val first = upsert(inRels = listOf(RelationInput("林舟", "沈白", "师兄弟", note = "同门学剑")))
        val second = upsert(
            rels = first.relations,
            people = first.people,
            inRels = listOf(RelationInput("沈白", "林舟", "反目", kind = "enemy", note = "为夺剑谱翻脸")),
            now = 2000L,
        )
        assertEquals(0, second.added)
        assertEquals(1, second.updated)
        val r = pair(second.relations, "林舟", "沈白").single()
        assertEquals(RelationKind.ENEMY, r.relationKind)
        assertEquals(first.relations.single().id, r.id)
        assertEquals(2000L, r.updatedAt)
        assertTrue("old type is kept as history: ${r.description}", r.description.contains("曾为师兄弟"))
        assertTrue(r.description.contains("为夺剑谱翻脸"))
        assertTrue(r.description.contains("为夺剑谱翻脸"))
    }

    @Test
    fun `sending the same relation again changes nothing`() {
        val first = upsert(inRels = listOf(RelationInput("甲", "乙", "朋友", strength = 3)))
        val again = upsert(first.relations, first.people, listOf(RelationInput("甲", "乙", "朋友", strength = 3)), now = 5000L)
        assertEquals(0, again.added)
        assertEquals(0, again.updated)
        assertEquals(first.relations, again.relations)
    }

    @Test
    fun `replace starts the graph over`() {
        val first = upsert(
            inPeople = listOf(PersonInput("甲")),
            inRels = listOf(RelationInput("甲", "乙", "朋友"), RelationInput("丙", "丁", "仇敌")),
        )
        val fresh = upsert(first.relations, first.people, listOf(RelationInput("戊", "己", "师徒")), replace = true)
        assertEquals(1, fresh.relations.size)
        assertTrue(fresh.people.none { it.name == "甲" })
    }

    @Test
    fun `self loops and blank names are skipped with a reason`() {
        val o = upsert(
            inRels = listOf(
                RelationInput("甲", "甲", "自恋"),
                RelationInput("", "乙", "朋友"),
                RelationInput("丙", "丁", "朋友"),
            ),
        )
        assertEquals(1, o.relations.size)
        assertEquals(2, o.skipped.size)
    }

    @Test
    fun `people are added once and later details fill in`() {
        val a = upsert(inPeople = listOf(PersonInput("林舟", role = "major")))
        val b = upsert(a.relations, a.people, inPeople = listOf(PersonInput("林舟", role = "protagonist", faction = "青云门", summary = "少年剑客")))
        assertEquals(1, b.people.size)
        val p = b.people.single()
        assertEquals(PersonRole.PROTAGONIST, p.personRole)
        assertEquals("青云门", p.faction)
        assertEquals("少年剑客", p.summary)
        assertEquals(1, b.peopleUpdated)
    }

    @Test
    fun `deleting a pair removes it whichever way it is written`() {
        val o = upsert(inRels = listOf(RelationInput("甲", "乙", "朋友"), RelationInput("甲", "丙", "朋友")))
        val d = RelationGraphOps.deletePairs(o.relations, o.people, listOf("乙" to "甲"))
        assertEquals(1, d.removed)
        assertTrue(pair(d.relations, "甲", "乙").isEmpty())
        assertEquals(1, pair(d.relations, "甲", "丙").size)
    }

    @Test
    fun `removing a person removes their relations too`() {
        val o = upsert(
            inPeople = listOf(PersonInput("甲"), PersonInput("乙")),
            inRels = listOf(RelationInput("甲", "乙", "朋友"), RelationInput("乙", "丙", "朋友"), RelationInput("丙", "丁", "朋友")),
        )
        val d = RelationGraphOps.removePeople(o.relations, o.people, listOf("乙"))
        assertEquals(1, d.relations.size)
        assertNull(d.people.firstOrNull { it.name == "乙" })
    }

    @Test
    fun `merging two names folds the relations into one person`() {
        val o = upsert(
            inPeople = listOf(PersonInput("林舟"), PersonInput("林少侠")),
            inRels = listOf(
                RelationInput("林舟", "苏晚", "恋人", kind = "love"),
                RelationInput("林少侠", "苏晚", "恋人", kind = "love"),
                RelationInput("林少侠", "魔尊", "仇敌"),
            ),
        )
        assertEquals(3, o.relations.size)
        val m = RelationGraphOps.mergePerson(o.relations, o.people, from = "林少侠", into = "林舟", now = 3000L)
        assertEquals(2, m.relations.size)
        assertTrue(m.relations.none { it.fromName == "林少侠" || it.toName == "林少侠" })
        val lin = m.people.firstOrNull { it.name == "林舟" }
        assertNotNull(lin)
        assertTrue(lin!!.aliases.contains("林少侠"))
        assertFalse(m.people.any { it.name == "林少侠" })
    }

    @Test
    fun `merging a name into itself is refused`() {
        val m = RelationGraphOps.mergePerson(emptyList(), emptyList(), "甲", "甲", 1L)
        assertTrue(m.skipped.isNotEmpty())
    }
}
