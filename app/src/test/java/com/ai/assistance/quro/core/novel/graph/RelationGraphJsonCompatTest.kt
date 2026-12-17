package com.ai.assistance.quro.core.novel.graph

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [T-novel-graph-ai] 老的 relationships.json（没有 kind / evidence / source、没有 people.json）
 * 升级后照样能读；新字段写进去再读回来不丢。覆盖安装不能把用户已有的图弄坏。
 */
class RelationGraphJsonCompatTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val oldFile = """
        {"version":1,"items":[
          {"id":"a1","workId":"w","fromName":"林舟","toName":"沈白","type":"师徒","strength":4,
           "color":"","description":"同门","createdAt":10,"updatedAt":20},
          {"id":"a2","workId":"w","fromName":"林舟","toName":"魔尊","type":"仇敌","strength":5}
        ]}
    """.trimIndent()

    @Test
    fun `an old relationships file still reads`() {
        val root = tmp.newFolder("graph")
        root.resolve("w").mkdirs()
        root.resolve("w/relationships.json").writeText(oldFile)
        val store = GraphStore(root)
        val (rels, people) = store.readGraph("w")
        assertEquals(2, rels.size)
        assertTrue(people.isEmpty())
        val first = rels.first { it.id == "a1" }
        assertEquals("", first.kind)
        assertEquals(RelationKind.MENTOR, first.relationKind)
        assertEquals(RelationKind.ENEMY, rels.first { it.id == "a2" }.relationKind)
        assertEquals(store.listRelationships("w"), rels)
    }

    @Test
    fun `old fields are not touched and new fields round trip`() {
        val r = NovelRelationship(
            id = "x", workId = "w", fromName = "甲", toName = "乙", type = "反目", strength = 2,
            description = "旧怨", createdAt = 1, updatedAt = 2, kind = "enemy", evidence = "第3章 夜袭", source = "ai",
        )
        val back = NovelRelationship.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(r, back)

        // 没有新字段的关系，写出来的 JSON 里也不带它们（老版本读回去不会多出怪字段）。
        val plain = NovelRelationship(id = "y", workId = "w", fromName = "甲", toName = "丙", type = "朋友")
        val json = plain.toJson()
        assertFalse(json.has("kind"))
        assertFalse(json.has("evidence"))
    }

    @Test
    fun `people round trip`() {
        val p = GraphPerson(name = "林舟", aliases = listOf("小舟"), role = "protagonist", faction = "青云门", summary = "少年剑客", updatedAt = 3)
        assertEquals(p, GraphPerson.fromJson(JSONObject(p.toJson().toString())))
        assertEquals(PersonRole.PROTAGONIST, p.personRole)
    }

    @Test
    fun `mutate writes both files and the stamp moves`() {
        val root = tmp.newFolder("graph2")
        val store = GraphStore(root)
        val before = store.graphStamp("w")
        store.mutateGraph("w") { rels, people ->
            val o = RelationGraphOps.upsert(
                "w", rels, people,
                listOf(RelationGraphOps.RelationInput("甲", "乙", "朋友")),
                listOf(RelationGraphOps.PersonInput("甲", role = "major")),
                now = 1L, newId = { "n1" },
            )
            Triple(o.relations, o.people, Unit)
        }
        val (rels, people) = store.readGraph("w")
        assertEquals(1, rels.size)
        assertEquals(1, people.size)
        assertNotEquals(before, store.graphStamp("w"))
    }
}
