package com.ai.assistance.quro.core.novel.graph

import android.content.Context
import android.util.Log
import com.ai.assistance.quro.core.novel.graph.hook.NovelHook
import com.ai.assistance.quro.core.novel.graph.memory.NovelMemoryStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * PenAi 图谱域数据层（Phase 3c）：人物关系 + 写作记忆的 JSON 文件持久化。
 *
 * ## 目录布局（`filesDir/novel/graph/`，与 Phase 1/3b 同风格）
 * ```
 * filesDir/novel/graph/
 * └── {workId}/
 *     ├── relationships.json   # {"version":1,"items":[NovelRelationship...]}
 *     └── memories.json        # {"version":1,"items":[NovelMemory...]}
 * ```
 *
 * ## 设计约定
 * - 图谱域条目是**轻量小对象**（单条 < 1KB），量级为全书几十~几百条，与资料域
 *   「一记录一文件」不同，采用**每作品单文件**（同 quro_conversations.json 风格），
 *   读改写全量重落盘即可，原子写防半截文件。
 * - 关系以**人物名**为键（不是 id）：人物名在小说语境里是天然主键（改名 = 剧情事件），
 *   且允许引用尚未建档的人物（一致性检查会提示 info）。
 * - 所有公开方法线程安全（内部同一把锁）。
 * - 伏笔（NovelHook）同落本仓（`hooks.json`）：Phase 3c 早期已交付模型（graph/hook/NovelHook.kt），
 *   持久化与台账管理统一走本仓，`novel_hooks_status` 的状态报表与生命周期操作共用。
 */
class GraphStore(private val rootDir: File) {

    private val lock = Any()

    // ─────────────────────────── 伏笔表 ───────────────────────────

    fun listHooks(workId: String): List<NovelHook> = synchronized(lock) {
        readItems(hookFile(workId)) { NovelHook.fromJson(it) }
    }

    fun addHook(hook: NovelHook): NovelHook = synchronized(lock) {
        val items = readItems(hookFile(hook.workId)) { NovelHook.fromJson(it) }.toMutableList()
        val now = System.currentTimeMillis()
        val stored = hook.copy(
            id = if (hook.id.isBlank()) UUID.randomUUID().toString() else hook.id,
            createdAt = if (hook.createdAt == 0L) now else hook.createdAt,
            updatedAt = now,
        )
        items.add(stored)
        writeItems(hookFile(hook.workId), items) { it.toJson() }
        stored
    }

    fun updateHook(workId: String, hookId: String, transform: (NovelHook) -> NovelHook): NovelHook? =
        synchronized(lock) {
            val items = readItems(hookFile(workId)) { NovelHook.fromJson(it) }.toMutableList()
            val idx = items.indexOfFirst { it.id == hookId }
            if (idx < 0) return null
            val now = System.currentTimeMillis()
            val updated = transform(items[idx]).copy(id = hookId, workId = workId, updatedAt = now)
            items[idx] = updated
            writeItems(hookFile(workId), items) { it.toJson() }
            updated
        }

    fun deleteHook(workId: String, hookId: String): Boolean = synchronized(lock) {
        val items = readItems(hookFile(workId)) { NovelHook.fromJson(it) }.toMutableList()
        val removed = items.removeIf { it.id == hookId }
        if (removed) writeItems(hookFile(workId), items) { it.toJson() }
        removed
    }

    // ─────────────────────────── 关系表 ───────────────────────────

    fun listRelationships(workId: String): List<NovelRelationship> = synchronized(lock) {
        readItems(relFile(workId)) { NovelRelationship.fromJson(it) }
    }

    fun addRelationship(rel: NovelRelationship): NovelRelationship = synchronized(lock) {
        val items = readItems(relFile(rel.workId)) { NovelRelationship.fromJson(it) }.toMutableList()
        val now = System.currentTimeMillis()
        val stored = rel.copy(id = if (rel.id.isBlank()) UUID.randomUUID().toString() else rel.id, createdAt = now, updatedAt = now)
        items.add(stored)
        writeItems(relFile(rel.workId), items) { it.toJson() }
        stored
    }

    fun updateRelationship(workId: String, relId: String, transform: (NovelRelationship) -> NovelRelationship): NovelRelationship? =
        synchronized(lock) {
            val items = readItems(relFile(workId)) { NovelRelationship.fromJson(it) }.toMutableList()
            val idx = items.indexOfFirst { it.id == relId }
            if (idx < 0) return null
            val now = System.currentTimeMillis()
            val updated = transform(items[idx]).copy(id = relId, workId = workId, updatedAt = now)
            items[idx] = updated
            writeItems(relFile(workId), items) { it.toJson() }
            updated
        }

    fun deleteRelationship(workId: String, relId: String): Boolean = synchronized(lock) {
        val items = readItems(relFile(workId)) { NovelRelationship.fromJson(it) }.toMutableList()
        val removed = items.removeIf { it.id == relId }
        if (removed) writeItems(relFile(workId), items) { it.toJson() }
        removed
    }

    // ─────────────────── 人物表 + 整图读写（T-novel-graph-ai） ───────────────────

    /** 关系图里的人物（分量、阵营、别名）。没有这份文件的老书返回空表。 */
    fun listPeople(workId: String): List<GraphPerson> = synchronized(lock) {
        readItems(peopleFile(workId)) { GraphPerson.fromJson(it) }
    }

    /** 一次读出整张图（同一把锁里读两份文件，不会读到一半被别人改）。 */
    fun readGraph(workId: String): Pair<List<NovelRelationship>, List<GraphPerson>> = synchronized(lock) {
        readItems(relFile(workId)) { NovelRelationship.fromJson(it) } to
            readItems(peopleFile(workId)) { GraphPerson.fromJson(it) }
    }

    /**
     * 读-改-写整张图：[transform] 拿到当前的关系和人物，返回新的。全程持锁，
     * 两个对话同时更新同一本书也不会互相覆盖。返回 transform 的附带结果。
     */
    fun <R> mutateGraph(
        workId: String,
        transform: (List<NovelRelationship>, List<GraphPerson>) -> Triple<List<NovelRelationship>, List<GraphPerson>, R>,
    ): R = synchronized(lock) {
        val rels = readItems(relFile(workId)) { NovelRelationship.fromJson(it) }
        val people = readItems(peopleFile(workId)) { GraphPerson.fromJson(it) }
        val (newRels, newPeople, result) = transform(rels, people)
        if (newRels != rels) writeItems(relFile(workId), newRels) { it.toJson() }
        if (newPeople != people) writeItems(peopleFile(workId), newPeople) { it.toJson() }
        result
    }

    /** 关系图文件最近一次改动的时间（界面在 AI 生成时据此刷新；没有文件返回 0）。 */
    fun graphStamp(workId: String): Long = synchronized(lock) {
        // 有的文件系统 mtime 只精确到秒，同一秒里写两次会看不出来，所以把长度也算进去。
        val r = relFile(workId)
        val p = peopleFile(workId)
        r.lastModified() * 31 + r.length() * 7 + p.lastModified() * 3 + p.length()
    }

    // ─────────────────────────── 记忆表（P1-4：五表图谱） ───────────────────────────

    /** 五表记忆存储（memories / memory_tags / memory_tag_relations / memory_links / memory_properties）。 */
    val memoryStore: NovelMemoryStore = NovelMemoryStore(rootDir)

    fun listMemories(workId: String): List<NovelMemory> = memoryStore.listMemories(workId)

    fun addMemory(memory: NovelMemory): NovelMemory = memoryStore.addMemory(memory)

    fun deleteMemory(workId: String, memoryId: String): Boolean = memoryStore.deleteMemory(workId, memoryId)

    // ─────────────────────────── 内部 ───────────────────────────

    private fun relFile(workId: String): File = rootDir.resolve(workId).resolve("relationships.json")
    private fun hookFile(workId: String): File = rootDir.resolve(workId).resolve("hooks.json")
    private fun peopleFile(workId: String): File = rootDir.resolve(workId).resolve("people.json")

    /** 读条目数组；文件缺失/损坏返回空列表（记日志，不假数据兜底——图谱可重建，用户资产在章节正文里）。 */
    private fun <T> readItems(file: File, parse: (JSONObject) -> T): List<T> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONObject(file.readText(Charsets.UTF_8)).optJSONArray("items") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                runCatching { parse(arr.getJSONObject(i)) }.getOrNull()
            }
        }.getOrElse { e ->
            Log.w(TAG, "readItems: ${file.name} 损坏，返回空列表", e)
            emptyList()
        }
    }

    private fun <T> writeItems(file: File, items: List<T>, toJson: (T) -> JSONObject) {
        val arr = JSONArray()
        items.forEach { arr.put(toJson(it)) }
        val root = JSONObject().apply {
            put("version", VERSION)
            put("items", arr)
        }
        file.parentFile?.mkdirs()
        atomicWrite(file, root.toString())
    }

    /** 原子写：先写临时文件再 rename（同 Phase 1「崩溃不留半截文件」）。 */
    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        private const val TAG = "GraphStore"
        private const val VERSION = 1

        /** 基座约定：图谱域数据落 `filesDir/novel/graph/`。 */
        fun fromContext(context: Context): GraphStore =
            GraphStore(File(context.filesDir, "novel/graph"))
    }
}

/**
 * 人物关系（Phase 3c）：规划的「关系三表」在工具层的落地取最小闭环——
 * 关系表（方向：from→to，人物名为键）+ 参与者隐含在端点里；事件表待 Phase 6 图谱 UI 落地时再加。
 *
 * @param strength 强度 1-5（1=点头之交 … 5=生死羁绊），映射 Phase 6 关系图的边宽
 * @param color 自定义颜色（#RRGGBB，可空串=用默认主题色），映射 Phase 6 关系图的边色
 */
data class NovelRelationship(
    val id: String,
    val workId: String,
    val fromName: String,
    val toName: String,
    /** 关系类型：亲人/恋人/师徒/盟友/竞争/仇敌/上下级/其他（自由文本，预设写在工具 schema 描述里）。 */
    val type: String,
    val strength: Int = 3,
    val color: String = "",
    val description: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /**
     * [T-novel-graph-ai] 关系大类键（[RelationKind.key]）。老数据没有这个字段 = 空串，
     * 读的时候按 [type] 推断（见 [relationKind]）。
     */
    val kind: String = "",
    /** 依据：在哪一章、因为什么（AI 识别时填，详情卡里显示）。 */
    val evidence: String = "",
    /** 谁写的：ai = AI 识别；空 = 老数据。 */
    val source: String = "",
) {
    /** 这条关系的大类：显式的 [kind] 优先，没有就按 [type] 推断。 */
    val relationKind: RelationKind get() = RelationKind.resolve(kind, type)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("workId", workId)
        put("fromName", fromName)
        put("toName", toName)
        put("type", type)
        put("strength", strength)
        put("color", color)
        put("description", description)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        // 新字段只在有值时写：老版本读到也只是多几个不认识的键，覆盖安装来回都不丢数据。
        if (kind.isNotEmpty()) put("kind", kind)
        if (evidence.isNotEmpty()) put("evidence", evidence)
        if (source.isNotEmpty()) put("source", source)
    }

    companion object {
        fun fromJson(o: JSONObject): NovelRelationship = NovelRelationship(
            id = o.optString("id", ""),
            workId = o.optString("workId", ""),
            fromName = o.optString("fromName", ""),
            toName = o.optString("toName", ""),
            type = o.optString("type", "其他"),
            strength = o.optInt("strength", 3).coerceIn(1, 5),
            color = o.optString("color", ""),
            description = o.optString("description", ""),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
            kind = o.optString("kind", ""),
            evidence = o.optString("evidence", ""),
            source = o.optString("source", ""),
        )
    }
}

/**
 * [T-novel-graph-ai] 关系图里的一个人物：分量（主角/配角…）、阵营、别名、一句话简介。
 * 人名仍是主键（与关系表同一约定）；[aliases] 让「林舟」「小舟」「林师兄」落到同一个节点。
 */
data class GraphPerson(
    val name: String,
    val aliases: List<String> = emptyList(),
    /** [PersonRole.key]；空 = 没说。 */
    val role: String = "",
    val faction: String = "",
    val summary: String = "",
    val updatedAt: Long = 0L,
) {
    val personRole: PersonRole? get() = PersonRole.fromKey(role)

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("aliases", JSONArray().also { arr -> aliases.forEach { arr.put(it) } })
        put("role", role)
        put("faction", faction)
        put("summary", summary)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): GraphPerson = GraphPerson(
            name = o.optString("name", ""),
            aliases = o.optJSONArray("aliases")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotBlank() }
            } ?: emptyList(),
            role = o.optString("role", ""),
            faction = o.optString("faction", ""),
            summary = o.optString("summary", ""),
            updatedAt = o.optLong("updatedAt", 0L),
        )
    }
}

/**
 * 写作记忆（Phase 3c）：跨章节需要记住的事实/决定/时间线事件，供写章时回灌上下文。
 * 规划的「双轨记忆」在数据层的最小闭环 = 单表 + 标签 + 章节锚点快照（ChapterRef）；
 * 「近期章节快照」文本轨由 [novel_query_previous] 按需即时检索正文承担，不重复存储。
 *
 * @param kind fact=事实 / decision=决定 / timeline=时间线 / setting=设定补充（自由文本）
 * @param chapterRef 锚定章节快照（可空：全书级记忆无锚点）
 */
data class NovelMemory(
    val id: String,
    val workId: String,
    val content: String,
    val kind: String = "fact",
    val tags: List<String> = emptyList(),
    val chapterRef: ChapterRef? = null,
    /** 标题（P1-4 图谱轨新增）：一句话标签，检索时标题命中权重高于正文（RRF 先按标题排名）。 */
    val title: String = "",
    /** 内容类型（对齐 SQLite `memories.content_type`）。 */
    val contentType: String = "text/plain",
    /** 来源（user=用户口述 / ai=AI 自动提炼 / auto_generated=资料分析等批处理）。 */
    val source: String = "user",
    /** 可信度 0.0~1.0（对齐 SQLite `memories.credibility`）。 */
    val credibility: Double = 0.5,
    /** 重要度 0.0~1.0（对齐 SQLite `memories.importance`；界面按此降序取前若干条）。 */
    val importance: Double = 0.5,
    /** 归档路径（对齐 SQLite `memories.folder_path`；空 = 未归档）。 */
    val folderPath: String = "",
    /** 语义向量（P1-4 语义路；空 = 该条不参与语义召回，端侧无向量服务时的常态）。 */
    val embedding: List<Double> = emptyList(),
    /** 最后访问时间（检索命中后由存储层回写）。 */
    val lastAccessedAt: Long = 0L,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("workId", workId)
        put("content", content)
        put("kind", kind)
        put("tags", JSONArray().also { arr -> tags.forEach { arr.put(it) } })
        chapterRef?.let { put("chapterRef", it.toJson()) }
        put("title", title)
        put("contentType", contentType)
        put("source", source)
        put("credibility", credibility)
        put("importance", importance)
        put("folderPath", folderPath)
        if (embedding.isNotEmpty()) {
            put("embedding", JSONArray().also { arr -> embedding.forEach { arr.put(it) } })
        }
        put("lastAccessedAt", lastAccessedAt)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): NovelMemory = NovelMemory(
            id = o.optString("id", ""),
            workId = o.optString("workId", ""),
            content = o.optString("content", ""),
            kind = o.optString("kind", "fact"),
            tags = o.optJSONArray("tags")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotBlank() }
            } ?: emptyList(),
            chapterRef = o.optJSONObject("chapterRef")?.let { ChapterRef.fromJson(it) },
            title = o.optString("title", ""),
            contentType = o.optString("contentType", "text/plain"),
            source = o.optString("source", "user"),
            credibility = o.optDouble("credibility", 0.5).let { if (it.isNaN()) 0.5 else it },
            importance = o.optDouble("importance", 0.5).let { if (it.isNaN()) 0.5 else it },
            folderPath = o.optString("folderPath", ""),
            embedding = o.optJSONArray("embedding")?.let { arr ->
                (0 until arr.length()).map { arr.optDouble(it, 0.0) }
            } ?: emptyList(),
            lastAccessedAt = o.optLong("lastAccessedAt", 0L),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
        )
    }
}
