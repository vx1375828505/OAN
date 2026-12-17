package com.ai.assistance.quro.ui.novel.graph

import com.ai.assistance.quro.core.novel.graph.GraphPerson
import com.ai.assistance.quro.core.novel.graph.NovelRelationship
import com.ai.assistance.quro.core.novel.graph.PersonRole
import com.ai.assistance.quro.core.novel.graph.RelationGraphOps
import com.ai.assistance.quro.core.novel.graph.RelationKind

/**
 * [T-novel-graph-ai] 画图用的数据（纯 Kotlin，不碰 Compose，JVM 可单测）。
 *
 * 从存储里的关系 + 人物表算出：节点（分量、阵营、度数、所属簇）、边（大类、方向、强度）、簇。
 * 别名在这里就归一到正名，图上一个人只有一个点。
 */
data class GraphModel(
    val nodes: List<Node>,
    val edges: List<Edge>,
    val clusters: List<Cluster>,
) {
    data class Node(
        val id: String,
        val label: String,
        /** 分量 0..3（路人..主角）。人物表里没标时按关系多少推断。 */
        val rank: Int,
        /** 人物表里明确标了的分量（没标为 null，详情卡只显示标了的）。 */
        val role: PersonRole?,
        val faction: String,
        val summary: String,
        val aliases: List<String>,
        val degree: Int,
        val cluster: Int,
    )

    data class Edge(
        val from: String,
        val to: String,
        val kind: RelationKind,
        val type: String,
        val strength: Int,
        val directed: Boolean,
        val note: String,
        val evidence: String,
    ) {
        val key: String get() = RelationGraphOps.pairKey(from, to)
        fun other(id: String): String = if (from == id) to else from
        fun touches(id: String): Boolean = from == id || to == id
    }

    /** 一簇：阵营名（按关系推出来的簇没有名字），成员按分量从大到小。 */
    data class Cluster(val index: Int, val name: String, val members: List<String>)

    val isEmpty: Boolean get() = nodes.isEmpty()

    fun node(id: String): Node? = nodes.firstOrNull { it.id == id }

    fun edgesOf(id: String): List<Edge> = edges.filter { it.touches(id) }

    fun neighbors(id: String): Set<String> = edges.filter { it.touches(id) }.map { it.other(id) }.toSet()

    companion object {
        val EMPTY = GraphModel(emptyList(), emptyList(), emptyList())

        fun build(relations: List<NovelRelationship>, people: List<GraphPerson>): GraphModel {
            val rels = RelationGraphOps.normalize(relations, people)
            val alias = RelationGraphOps.aliasMap(people)
            val personByName = people.associateBy { it.name }

            // ── 边 ──
            val edges = rels.mapNotNull { r ->
                val a = alias[r.fromName] ?: r.fromName
                val b = alias[r.toName] ?: r.toName
                if (a.isBlank() || b.isBlank() || a == b) return@mapNotNull null
                val kind = r.relationKind
                Edge(
                    from = a,
                    to = b,
                    kind = kind,
                    type = r.type.ifBlank { kind.zh },
                    strength = r.strength.coerceIn(1, 5),
                    directed = kind.directed,
                    note = r.description,
                    evidence = r.evidence,
                )
            }

            // ── 节点：人物表里的人 + 关系里出现的人 ──
            val names = LinkedHashSet<String>()
            people.forEach { if (it.name.isNotBlank()) names.add(it.name) }
            edges.forEach { names.add(it.from); names.add(it.to) }
            val degree = HashMap<String, Int>()
            edges.forEach {
                degree[it.from] = (degree[it.from] ?: 0) + 1
                degree[it.to] = (degree[it.to] ?: 0) + 1
            }
            val anyRole = people.any { it.personRole != null }
            val maxDegree = degree.values.maxOrNull() ?: 0
            fun inferredRank(name: String): Int {
                val d = degree[name] ?: 0
                return when {
                    // 一个人都没标分量：关系最多的那个当主角看待，其余按关系多少分档。
                    !anyRole && d == maxDegree && d >= 3 -> 3
                    d >= 5 -> 2
                    d >= 2 -> 1
                    else -> 0
                }
            }
            val clusterOf = clusters(names.toList(), edges, personByName)
            val nodes = names.map { name ->
                val p = personByName[name]
                val role = p?.personRole
                Node(
                    id = name,
                    label = name,
                    rank = role?.rank ?: inferredRank(name),
                    role = role,
                    faction = p?.faction.orEmpty(),
                    summary = p?.summary.orEmpty(),
                    aliases = p?.aliases.orEmpty(),
                    degree = degree[name] ?: 0,
                    cluster = clusterOf.first[name] ?: 0,
                )
            }.sortedWith(compareByDescending<Node> { it.rank }.thenByDescending { it.degree }.thenBy { it.id })

            val clusterList = clusterOf.second.mapIndexed { i, label ->
                Cluster(
                    index = i,
                    name = label,
                    members = nodes.filter { it.cluster == i }.map { it.id },
                )
            }.filter { it.members.isNotEmpty() }
            return GraphModel(nodes, edges, clusterList)
        }

        /**
         * 分簇。返回 (人名 → 簇号, 簇名列表)。
         *
         * - 两个以上的人标了阵营：按阵营分；没标阵营的人跟着关系最多的那个阵营走，谁都不挨着的归「其他」。
         * - 都没标：按关系做标签传播（强关系拉得更紧），敌对和竞争不算「同一伙」。
         * 簇号按簇大小从大到小排，大簇放中间。
         */
        internal fun clusters(
            names: List<String>,
            edges: List<Edge>,
            people: Map<String, GraphPerson>,
        ): Pair<Map<String, Int>, List<String>> {
            if (names.isEmpty()) return emptyMap<String, Int>() to emptyList()
            val adjacency = HashMap<String, MutableList<Pair<String, Float>>>()
            edges.forEach { e ->
                val w = when (e.kind) {
                    RelationKind.ENEMY, RelationKind.RIVAL -> 0f
                    else -> e.strength.toFloat()
                }
                if (w > 0f) {
                    adjacency.getOrPut(e.from) { ArrayList() }.add(e.to to w)
                    adjacency.getOrPut(e.to) { ArrayList() }.add(e.from to w)
                }
            }
            val factions = names.associateWith { people[it]?.faction?.trim().orEmpty() }
            val labeled = factions.values.filter { it.isNotEmpty() }
            val label = HashMap<String, String>()
            if (labeled.size >= 2) {
                names.forEach { n -> factions[n]?.takeIf { it.isNotEmpty() }?.let { label[n] = it } }
                // 没标阵营的：看邻居里哪个阵营分量最重（两轮，让间接相连的也能跟上）。
                repeat(2) {
                    names.filter { it !in label }.forEach { n ->
                        val votes = HashMap<String, Float>()
                        adjacency[n].orEmpty().forEach { (m, w) -> label[m]?.let { votes[it] = (votes[it] ?: 0f) + w } }
                        votes.maxWithOrNull(compareBy<Map.Entry<String, Float>> { it.value }.thenByDescending { it.key })
                            ?.let { label[n] = it.key }
                    }
                }
                names.forEach { if (it !in label) label[it] = "" }
            } else {
                // 标签传播：确定性顺序，固定轮数。
                names.forEach { label[it] = it }
                repeat(12) {
                    names.forEach { n ->
                        val votes = HashMap<String, Float>()
                        adjacency[n].orEmpty().forEach { (m, w) -> votes[label[m]!!] = (votes[label[m]!!] ?: 0f) + w }
                        if (votes.isEmpty()) return@forEach
                        val best = votes.entries.maxWithOrNull(
                            compareBy<Map.Entry<String, Float>> { it.value }.thenByDescending { it.key },
                        )!!.key
                        if (best != label[n] && (votes[best] ?: 0f) > (votes[label[n]] ?: 0f)) label[n] = best
                    }
                }
                // 零散的一两个人各成一簇会把图撑散，归到一个「散点」簇里。
                val sizes = names.groupingBy { label[it]!! }.eachCount()
                if (sizes.size > 4) {
                    names.forEach { if ((sizes[label[it]!!] ?: 0) <= 2) label[it] = "" }
                }
            }
            // 簇号：按人数从多到少；同人数按名字；无名的散点簇放最后。传播出来的簇不带名字。
            val groups = names.groupBy { label[it]!! }
            val order = groups.entries.sortedWith(
                compareBy<Map.Entry<String, List<String>>> { it.key.isEmpty() }
                    .thenByDescending { it.value.size }
                    .thenBy { it.key },
            )
            val index = HashMap<String, Int>()
            val namesOut = ArrayList<String>()
            order.forEachIndexed { i, entry ->
                entry.value.forEach { index[it] = i }
                namesOut.add(if (labeled.size >= 2) entry.key else "")
            }
            return index to namesOut
        }
    }
}
