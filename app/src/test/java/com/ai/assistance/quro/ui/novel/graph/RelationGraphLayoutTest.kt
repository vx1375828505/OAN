package com.ai.assistance.quro.ui.novel.graph

import com.ai.assistance.quro.core.novel.graph.GraphPerson
import com.ai.assistance.quro.core.novel.graph.NovelRelationship
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** [T-novel-graph-ai] 画图数据和布局：分量、分簇、确定性、不重叠、续算不乱跳。 */
class RelationGraphLayoutTest {

    private fun rel(a: String, b: String, type: String = "朋友", strength: Int = 3) =
        NovelRelationship(id = "$a-$b", workId = "w", fromName = a, toName = b, type = type, strength = strength)

    private val people = listOf(
        GraphPerson(name = "林舟", aliases = listOf("小舟"), role = "protagonist", faction = "青云门"),
        GraphPerson(name = "沈白", role = "major", faction = "青云门"),
        GraphPerson(name = "苏晚", role = "major", faction = "苏家"),
        GraphPerson(name = "魔尊", role = "major", faction = "魔教"),
    )
    private val rels = listOf(
        rel("林舟", "沈白", "师兄弟", 4),
        rel("小舟", "苏晚", "恋人", 5),
        rel("林舟", "魔尊", "杀父之仇", 5),
    ) + (1..20).map { rel(listOf("林舟", "苏晚", "魔尊")[it % 3], "人物$it", if (it % 4 == 0) "仇敌" else "朋友", 1 + it % 5) }

    @Test
    fun `aliases collapse and the protagonist ranks first`() {
        val m = GraphModel.build(rels, people)
        assertTrue(m.nodes.none { it.id == "小舟" })
        assertEquals("林舟", m.nodes.first().id)
        assertEquals(3, m.nodes.first().rank)
        assertEquals(rels.size, m.edges.size)
    }

    @Test
    fun `factions become clusters`() {
        val m = GraphModel.build(rels, people)
        val names = m.clusters.map { it.name }.toSet()
        assertTrue(names.containsAll(setOf("青云门", "苏家", "魔教")))
        val lin = m.node("林舟")!!
        val shen = m.node("沈白")!!
        assertEquals(lin.cluster, shen.cluster)
    }

    @Test
    fun `without roles the busiest person is treated as the lead`() {
        val m = GraphModel.build(rels, emptyList())
        assertEquals(3, m.nodes.first().rank)
    }

    @Test
    fun `layout is deterministic and keeps nodes apart`() {
        val m = GraphModel.build(rels, people)
        val a = RelationGraphLayout.compute(m)
        val b = RelationGraphLayout.compute(m)
        assertEquals(a, b)
        assertEquals(m.nodes.size, a.size)
        a.values.forEach { assertTrue(it.x.isFinite() && it.y.isFinite()) }
        val ids = a.keys.toList()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val p = a.getValue(ids[i]); val q = a.getValue(ids[j])
            assertTrue("${ids[i]} and ${ids[j]} overlap", hypot(p.x - q.x, p.y - q.y) > GraphMetrics.NODE_GAP)
        }
    }

    @Test
    fun `adding one person barely moves the others`() {
        val m = GraphModel.build(rels, people)
        val before = RelationGraphLayout.compute(m)
        val m2 = GraphModel.build(rels + rel("苏晚", "新人"), people)
        val after = RelationGraphLayout.compute(m2, before)
        assertTrue("new person placed", after.containsKey("新人"))
        val drift = before.keys.map { k -> hypot(before.getValue(k).x - after.getValue(k).x, before.getValue(k).y - after.getValue(k).y) }
        assertTrue("average drift ${drift.average()}", drift.average() < GraphMetrics.IDEAL_EDGE)
    }

    @Test
    fun `tiny and empty graphs are fine`() {
        assertTrue(RelationGraphLayout.compute(GraphModel.EMPTY).isEmpty())
        val one = GraphModel.build(emptyList(), listOf(GraphPerson(name = "独行")))
        assertEquals(1, RelationGraphLayout.compute(one).size)
        val pos = RelationGraphLayout.compute(GraphModel.build(listOf(rel("甲", "乙")), emptyList()))
        assertEquals(2, pos.size)
        assertTrue(RelationGraphLayout.bounds(GraphModel.build(listOf(rel("甲", "乙")), emptyList()), pos) != null)
    }

    @Test
    fun `a big sparse graph stays usable`() {
        val big = (0 until 300).map { i -> rel("p${i % 120}", "p${(i * 7 + 3) % 120}") }
        val m = GraphModel.build(big, emptyList())
        val pos = RelationGraphLayout.compute(m)
        val b = RelationGraphLayout.bounds(m, pos)!!
        // 最小缩放下要能看到全貌：宽高都在 MIN_SCALE 下一屏多一点之内。
        assertTrue("too wide: ${b[2] - b[0]}", (b[2] - b[0]) * GraphMetrics.MIN_SCALE < 1400f)
        assertTrue("too tall: ${b[3] - b[1]}", (b[3] - b[1]) * GraphMetrics.MIN_SCALE < 1400f)
    }
}
