package com.ai.assistance.quro.core.novel.graph

/**
 * [T-novel-graph-ai] 关系图的合并规则（纯函数，单测钉死）。
 *
 * 主人 2026-12-17：关系图不是让人手填的，是 AI 从正文和人物卡里认出来、通过工具写进去的。
 * AI 会反复调用（每写完一章、每次重新生成），所以写入必须**幂等**：
 *
 * 1. **一对人只有一条关系**（不分方向）。同一对再写一次 = 更新那条，不是再加一条。
 *    关系变了（盟友 → 反目）就覆盖成新的，旧叫法记进说明里，详情卡能看到演变。
 * 2. **别名归一**：人物表里登记了别名，关系里用别名写的端点自动换成正名；
 *    新登记的别名如果已经是图里的一个节点，那个节点并进正名（关系一起搬过去再去重）。
 * 3. **老数据照读**：没有 kind / evidence / source 字段的 relationships.json 不动也能用；
 *    老数据里同一对人登记了两次的，下次写入时顺手合成一条（保留最近改的那条）。
 * 4. 自己连自己、空名字的记录丢弃。
 */
object RelationGraphOps {

    const val MAX_NAME = 24
    const val MAX_TYPE = 16
    const val MAX_NOTE = 200
    const val MAX_EVIDENCE = 120
    const val MAX_SUMMARY = 160
    const val MAX_ALIASES = 8

    /** AI 传进来的一条关系（工具参数解析后的样子）。 */
    data class RelationInput(
        val from: String,
        val to: String,
        val type: String = "",
        val kind: String = "",
        val strength: Int? = null,
        val note: String = "",
        val evidence: String = "",
    )

    /** AI 传进来的一个人物。 */
    data class PersonInput(
        val name: String,
        val aliases: List<String> = emptyList(),
        val role: String = "",
        val faction: String = "",
        val summary: String = "",
    )

    data class Outcome(
        val relations: List<NovelRelationship>,
        val people: List<GraphPerson>,
        val added: Int = 0,
        val updated: Int = 0,
        val unchanged: Int = 0,
        val peopleAdded: Int = 0,
        val peopleUpdated: Int = 0,
        val removed: Int = 0,
        val skipped: List<String> = emptyList(),
    )

    fun cleanName(raw: String): String =
        raw.trim().trim('「', '」', '《', '》', '"', '\'', '“', '”').trim().take(MAX_NAME)

    /** 不分方向的一对人的键。 */
    fun pairKey(a: String, b: String): String = if (a <= b) "$a\u0000$b" else "$b\u0000$a"

    /** 别名 → 正名（正名自己也映射到自己）。同一个别名被两人登记时，先登记的那个算数。 */
    fun aliasMap(people: List<GraphPerson>): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        people.forEach { p -> if (p.name.isNotBlank()) m[p.name] = p.name }
        people.forEach { p ->
            p.aliases.forEach { a ->
                val k = cleanName(a)
                if (k.isNotEmpty() && !m.containsKey(k)) m[k] = p.name
            }
        }
        return m
    }

    private fun canonical(name: String, aliases: Map<String, String>): String {
        val n = cleanName(name)
        return aliases[n] ?: n
    }

    /**
     * 把一份关系表理顺：别名换正名、丢自环和空名、同一对人只留一条（保留最近更新的，
     * 说明和依据为空时从被并掉的那条补上）。顺序按第一次出现的位置保持稳定。
     */
    fun normalize(relations: List<NovelRelationship>, people: List<GraphPerson>): List<NovelRelationship> {
        val aliases = aliasMap(people)
        val order = ArrayList<String>()
        val byPair = HashMap<String, NovelRelationship>()
        relations.forEach { raw ->
            val from = canonical(raw.fromName, aliases)
            val to = canonical(raw.toName, aliases)
            if (from.isEmpty() || to.isEmpty() || from == to) return@forEach
            val r = if (from == raw.fromName && to == raw.toName) raw else raw.copy(fromName = from, toName = to)
            val key = pairKey(from, to)
            val prev = byPair[key]
            if (prev == null) {
                order.add(key)
                byPair[key] = r
            } else {
                val (keep, other) = if (r.updatedAt >= prev.updatedAt) r to prev else prev to r
                byPair[key] = keep.copy(
                    id = prev.id.ifBlank { keep.id },
                    createdAt = minNonZero(prev.createdAt, r.createdAt),
                    description = keep.description.ifBlank { other.description },
                    evidence = keep.evidence.ifBlank { other.evidence },
                )
            }
        }
        return order.map { byPair.getValue(it) }
    }

    private fun minNonZero(a: Long, b: Long): Long = when {
        a == 0L -> b
        b == 0L -> a
        else -> minOf(a, b)
    }

    /**
     * 写入一批人物和关系。
     *
     * @param replace true = 先清空再写（「让 AI 重新生成」的第一批用）；false = 合并
     * @param newId 生成新关系 id（测试里传固定序列）
     */
    fun upsert(
        workId: String,
        existingRelations: List<NovelRelationship>,
        existingPeople: List<GraphPerson>,
        relations: List<RelationInput>,
        people: List<PersonInput>,
        now: Long,
        newId: () -> String,
        replace: Boolean = false,
    ): Outcome {
        val skipped = ArrayList<String>()

        // ── 1. 人物 ──
        val peopleList = if (replace) ArrayList() else existingPeople.filter { it.name.isNotBlank() }.toMutableList()
        var peopleAdded = 0
        var peopleUpdated = 0
        people.forEach { input ->
            val name = cleanName(input.name)
            if (name.isEmpty()) {
                skipped.add("人物名字为空")
                return@forEach
            }
            val incomingAliases = input.aliases.map(::cleanName).filter { it.isNotEmpty() && it != name }
            // 这个名字已经是某人的别名 → 更新那个人（AI 有时用别名登记）。
            val idx = peopleList.indexOfFirst { it.name == name }
                .takeIf { it >= 0 }
                ?: peopleList.indexOfFirst { p -> p.aliases.any { cleanName(it) == name } }
            val roleKey = PersonRole.fromKey(input.role)?.key ?: ""
            if (idx < 0) {
                peopleList.add(
                    GraphPerson(
                        name = name,
                        aliases = incomingAliases.distinct().take(MAX_ALIASES),
                        role = roleKey,
                        faction = input.faction.trim().take(MAX_NAME),
                        summary = input.summary.trim().take(MAX_SUMMARY),
                        updatedAt = now,
                    ),
                )
                peopleAdded++
            } else {
                val old = peopleList[idx]
                val merged = old.copy(
                    aliases = (old.aliases + incomingAliases + (if (old.name != name) listOf(name) else emptyList()))
                        .map(::cleanName).filter { it.isNotEmpty() && it != old.name }.distinct().take(MAX_ALIASES),
                    role = roleKey.ifEmpty { old.role },
                    faction = input.faction.trim().take(MAX_NAME).ifEmpty { old.faction },
                    summary = input.summary.trim().take(MAX_SUMMARY).ifEmpty { old.summary },
                )
                if (merged != old) {
                    peopleList[idx] = merged.copy(updatedAt = now)
                    peopleUpdated++
                }
            }
        }
        // 一个人登记成了另一个人的别名（「小舟」本来单独是一个节点，现在说它是林舟的别名）：
        // 把那个人并进正名，别留两个节点。
        // 按顺序判：两个人互相登记成对方别名时，先出现的那个被并，后一个留下，不会两个都没了。
        val absorbedNames = HashSet<String>()
        for (p in peopleList) {
            val owner = peopleList.firstOrNull { q ->
                q.name != p.name && q.name !in absorbedNames && q.aliases.any { cleanName(it) == p.name }
            }
            if (owner != null) absorbedNames.add(p.name)
        }
        if (absorbedNames.isNotEmpty()) {
            val absorbed = peopleList.filter { it.name in absorbedNames }
            peopleList.removeAll { it.name in absorbedNames }
            // 被并掉的人身上的分量、阵营、简介，正名那边没有就补上。
            absorbed.forEach { p ->
                val i = peopleList.indexOfFirst { q -> q.aliases.any { cleanName(it) == p.name } }
                if (i >= 0) {
                    val q = peopleList[i]
                    peopleList[i] = q.copy(
                        role = q.role.ifEmpty { p.role },
                        faction = q.faction.ifEmpty { p.faction },
                        summary = q.summary.ifEmpty { p.summary },
                    )
                }
            }
        }
        val aliases = aliasMap(peopleList)

        // ── 2. 关系 ──
        val base = if (replace) emptyList() else normalize(existingRelations, peopleList)
        val order = ArrayList<String>()
        val byPair = HashMap<String, NovelRelationship>()
        base.forEach { r ->
            val k = pairKey(r.fromName, r.toName)
            order.add(k)
            byPair[k] = r
        }
        var added = 0
        var updated = 0
        var unchanged = 0
        relations.forEach { input ->
            val from = canonical(input.from, aliases)
            val to = canonical(input.to, aliases)
            if (from.isEmpty() || to.isEmpty()) {
                skipped.add("关系少了一端：${input.from}—${input.to}")
                return@forEach
            }
            if (from == to) {
                skipped.add("自己和自己：$from")
                return@forEach
            }
            val type = input.type.trim().take(MAX_TYPE)
            val kind = RelationKind.fromKey(input.kind)?.key ?: ""
            val key = pairKey(from, to)
            val prev = byPair[key]
            if (prev == null) {
                order.add(key)
                byPair[key] = NovelRelationship(
                    id = newId(),
                    workId = workId,
                    fromName = from,
                    toName = to,
                    type = type.ifEmpty { RelationKind.fromKey(kind)?.zh ?: RelationKind.OTHER.zh },
                    strength = (input.strength ?: 3).coerceIn(1, 5),
                    description = input.note.trim().take(MAX_NOTE),
                    createdAt = now,
                    updatedAt = now,
                    kind = kind,
                    evidence = input.evidence.trim().take(MAX_EVIDENCE),
                    source = "ai",
                )
                added++
            } else {
                val newType = type.ifEmpty { prev.type }
                // 关系变了（叫法换了）：把旧叫法记进说明，详情卡能看出演变。
                val history = if (type.isNotEmpty() && prev.type.isNotBlank() && prev.type != type) "曾为${prev.type}" else ""
                val note = input.note.trim().take(MAX_NOTE).ifEmpty { prev.description }
                val description = when {
                    history.isEmpty() -> note
                    note.contains(history) -> note
                    note.isEmpty() -> history
                    else -> "$note（$history）".take(MAX_NOTE)
                }
                val next = prev.copy(
                    // 有方向的关系按最新一次的写法定方向（师→徒）；无向的保持原来的端点顺序，免得来回翻。
                    fromName = if (RelationKind.resolve(kind.ifEmpty { prev.kind }, newType).directed) from else prev.fromName,
                    toName = if (RelationKind.resolve(kind.ifEmpty { prev.kind }, newType).directed) to else prev.toName,
                    type = newType,
                    kind = kind.ifEmpty { if (type.isNotEmpty() && type != prev.type) "" else prev.kind },
                    strength = input.strength?.coerceIn(1, 5) ?: prev.strength,
                    description = description,
                    evidence = input.evidence.trim().take(MAX_EVIDENCE).ifEmpty { prev.evidence },
                    source = prev.source.ifEmpty { "ai" },
                )
                if (next == prev) {
                    unchanged++
                } else {
                    byPair[key] = next.copy(updatedAt = now)
                    updated++
                }
            }
        }
        return Outcome(
            relations = order.map { byPair.getValue(it) },
            people = peopleList,
            added = added,
            updated = updated,
            unchanged = unchanged,
            peopleAdded = peopleAdded,
            peopleUpdated = peopleUpdated,
            skipped = skipped,
        )
    }

    /** 删掉若干对人之间的关系（不分方向）。 */
    fun deletePairs(
        relations: List<NovelRelationship>,
        people: List<GraphPerson>,
        pairs: List<Pair<String, String>>,
    ): Outcome {
        val aliases = aliasMap(people)
        val keys = pairs.map { (a, b) -> pairKey(canonical(a, aliases), canonical(b, aliases)) }.toSet()
        val kept = relations.filter { pairKey(canonical(it.fromName, aliases), canonical(it.toName, aliases)) !in keys }
        return Outcome(relations = kept, people = people, removed = relations.size - kept.size)
    }

    /** 删掉人物：人物表里的那一行，加上他参与的全部关系。 */
    fun removePeople(
        relations: List<NovelRelationship>,
        people: List<GraphPerson>,
        names: List<String>,
    ): Outcome {
        val aliases = aliasMap(people)
        val targets = names.map { canonical(it, aliases) }.filter { it.isNotEmpty() }.toSet()
        val keptRels = relations.filter {
            canonical(it.fromName, aliases) !in targets && canonical(it.toName, aliases) !in targets
        }
        val keptPeople = people.filter { it.name !in targets }
        return Outcome(
            relations = keptRels,
            people = keptPeople,
            removed = (relations.size - keptRels.size) + (people.size - keptPeople.size),
        )
    }

    /**
     * 把 [from] 并进 [into]（AI 发现两个名字是同一个人）：[from] 变成 [into] 的别名，
     * 关系端点改名后再去重。
     */
    fun mergePerson(
        relations: List<NovelRelationship>,
        people: List<GraphPerson>,
        from: String,
        into: String,
        now: Long,
    ): Outcome {
        val a = cleanName(from)
        val b = cleanName(into)
        if (a.isEmpty() || b.isEmpty() || a == b) {
            return Outcome(relations, people, skipped = listOf("要合并的两个名字不能为空、也不能相同"))
        }
        val fromPerson = people.firstOrNull { it.name == a }
        val intoPerson = people.firstOrNull { it.name == b } ?: GraphPerson(name = b, updatedAt = now)
        val merged = intoPerson.copy(
            aliases = (intoPerson.aliases + a + (fromPerson?.aliases ?: emptyList()))
                .map(::cleanName).filter { it.isNotEmpty() && it != b }.distinct().take(MAX_ALIASES),
            role = intoPerson.role.ifEmpty { fromPerson?.role.orEmpty() },
            faction = intoPerson.faction.ifEmpty { fromPerson?.faction.orEmpty() },
            summary = intoPerson.summary.ifEmpty { fromPerson?.summary.orEmpty() },
            updatedAt = now,
        )
        val newPeople = people.filter { it.name != a && it.name != b } + merged
        val renamed = relations.map {
            it.copy(
                fromName = if (cleanName(it.fromName) == a) b else it.fromName,
                toName = if (cleanName(it.toName) == a) b else it.toName,
            )
        }
        val normalized = normalize(renamed, newPeople)
        return Outcome(relations = normalized, people = newPeople, removed = relations.size - normalized.size)
    }
}
