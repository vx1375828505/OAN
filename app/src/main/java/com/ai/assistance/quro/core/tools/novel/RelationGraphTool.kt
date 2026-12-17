package com.ai.assistance.quro.core.tools.novel

import android.content.Context
import com.ai.assistance.quro.core.novel.NovelRepository
import com.ai.assistance.quro.core.novel.NovelWork
import com.ai.assistance.quro.core.novel.WorkspaceMounts
import com.ai.assistance.quro.core.novel.WorkspaceNovelLibrary
import com.ai.assistance.quro.core.novel.asset.AssetType
import com.ai.assistance.quro.core.novel.asset.CharacterAsset
import com.ai.assistance.quro.core.novel.asset.NovelAssetRepository
import com.ai.assistance.quro.core.novel.graph.GraphStore
import com.ai.assistance.quro.core.novel.graph.PersonRole
import com.ai.assistance.quro.core.novel.graph.RelationGraphOps
import com.ai.assistance.quro.core.novel.graph.RelationGraphText
import com.ai.assistance.quro.core.novel.graph.RelationKind
import com.ai.assistance.quro.data.model.AgentSchemaNode
import com.ai.assistance.quro.data.model.AgentToolDefinition
import com.ai.assistance.quro.data.model.AgentToolParam
import com.ai.assistance.quro.sandbox.PRootKernel
import com.ai.assistance.quro.tools.NovelProjectLocator
import com.ai.assistance.quro.tools.ToolExecutionResult
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * [T-novel-graph-ai] 人物关系图工具 `novel_relation_graph`。
 *
 * 关系图不再让人手填：AI 读正文认出人物和关系，用这个工具写进去；界面只负责画。
 * 同一个工具既注册给应用内的 AI（含子代理），也通过本机 MCP 服务（[com.ai.assistance.quro.mcp.local.OanLocalMcpServer]）
 * 暴露给沙箱里的 `minis-mcp-cli` 和别的 MCP 客户端——两边调的是同一个 [execute]。
 *
 * 动作：
 * - read：读当前关系图（可按 names 只看某几个人）
 * - upsert：批量写人物和关系；同一对人只留一条，重复写 = 更新；replace=true 先清空（重新生成的第一批）
 * - delete：删关系（pairs）或删人物（names，连同他的关系）
 * - merge_person：两个名字是同一个人 → from_name 并进 into_name
 * - source：按页读全书（第 0 页人物资料，之后按章节装页），给「从正文重新生成」用
 *
 * 不走写入确认：关系图是从正文推出来的视图，不动正文和用户文件，随时可以重新生成。
 */
object RelationGraphTool {

    const val NAME = "novel_relation_graph"

    private val ACTIONS = listOf("read", "upsert", "delete", "merge_person", "source")

    fun definition(): AgentToolDefinition {
        val relationItem = AgentSchemaNode.Obj(
            description = "一条关系。同一对人不分先后只记一条，再写就是更新。",
            properties = listOf(
                "from" to AgentSchemaNode.Str("一方人物名（用正名，不用代称）"),
                "to" to AgentSchemaNode.Str("另一方人物名。师徒、上下级这类有方向的关系：from 是师父/上级"),
                "type" to AgentSchemaNode.Str("关系的具体说法，2–6 个字，如「师徒」「青梅竹马」「杀父之仇」「暗恋」"),
                "kind" to AgentSchemaNode.Str(
                    "关系大类，决定图上的颜色和线型：family 亲情，love 爱情，mentor 师徒，friend 友情，" +
                        "ally 同盟，superior 上下级，rival 竞争，enemy 敌对，other 其他。不填按 type 推断",
                    enumValues = RelationKind.KEYS,
                ),
                "strength" to AgentSchemaNode.Integer("关系有多深，1–5：1 点头之交，3 常有往来，5 生死羁绊"),
                "note" to AgentSchemaNode.Str("一句话说清这段关系现在怎样（可空）"),
                "evidence" to AgentSchemaNode.Str("依据：哪一章、什么事，如「第12章 雨夜救人」"),
            ),
            required = listOf("from", "to", "type"),
        )
        val personItem = AgentSchemaNode.Obj(
            description = "一个人物",
            properties = listOf(
                "name" to AgentSchemaNode.Str("正名"),
                "aliases" to AgentSchemaNode.Arr("别名、外号、称呼（同一个人的其他叫法）", AgentSchemaNode.Str()),
                "role" to AgentSchemaNode.Str(
                    "分量：protagonist 主角，major 重要配角，supporting 配角，minor 路人。决定图上节点大小",
                    enumValues = PersonRole.entries.map { it.key },
                ),
                "faction" to AgentSchemaNode.Str("阵营、门派、家族或组织（同阵营在图上聚在一起）"),
                "summary" to AgentSchemaNode.Str("一句话人物简介"),
            ),
            required = listOf("name"),
        )
        val pairItem = AgentSchemaNode.Obj(
            properties = listOf(
                "from" to AgentSchemaNode.Str("一方"),
                "to" to AgentSchemaNode.Str("另一方"),
            ),
            required = listOf("from", "to"),
        )
        return AgentToolDefinition(
            name = NAME,
            description = """
                人物关系图：读、写、删书里的人物和他们之间的关系。图由你从正文里认出来，用户不手填；样式软件固定。
                - 写完或改完章节后：如果出现了新人物、关系变了（结仇、和好、拜师、表白、反目……），用 action=upsert 写进来，只写变化的，带上 evidence（第几章、什么事）。
                - 用户要「生成/重新生成关系图」时：先 action=source page=0 读人物资料，再一页页读正文；第一批 upsert 带 replace=true 清掉旧图，之后每读一两页就 upsert 一次。
                - 主角、重要配角要在 people 里标 role；同门同族的写 faction。两个名字是同一个人用 merge_person。
                - 同一对人只记一条最主要的关系；关系变了就再 upsert 同一对，旧说法会留在历史里。
            """.trimIndent(),
            parameters = linkedMapOf(
                "tool_title" to AgentToolParam("string", "给用户看的一行标题，如「更新关系图：林舟与沈白结仇」"),
                "action" to AgentToolParam(
                    "string",
                    "read 读图，upsert 写入人物和关系，delete 删除，merge_person 合并同一人的两个名字，source 按页读全书原文",
                    enumValues = ACTIONS,
                ),
                "work_id" to AgentToolParam("string", "作品 id（可空：缺省用这段对话绑定的书，只有一本书时就用那本）"),
                "project_path" to AgentToolParam("string", "或者给书的项目目录，如 /var/minis/mounts/小说/某书（可空）"),
                "relations" to AgentToolParam(
                    "array",
                    "upsert 用：要写的关系",
                    schema = AgentSchemaNode.Arr(items = relationItem, maxItems = 80),
                ),
                "people" to AgentToolParam(
                    "array",
                    "upsert 用：要写的人物（分量、别名、阵营、简介）",
                    schema = AgentSchemaNode.Arr(items = personItem, maxItems = 80),
                ),
                "replace" to AgentToolParam("boolean", "upsert 用：true = 先清空整张图再写（只在重新生成的第一批用）"),
                "pairs" to AgentToolParam(
                    "array",
                    "delete 用：要删的关系（两个人名，不分先后）",
                    schema = AgentSchemaNode.Arr(items = pairItem, maxItems = 80),
                ),
                "names" to AgentToolParam(
                    "array",
                    "delete 用：要整个删掉的人物（连同他的关系）；read 用：只看这些人的关系",
                    schema = AgentSchemaNode.Arr(items = AgentSchemaNode.Str(), maxItems = 40),
                ),
                "from_name" to AgentToolParam("string", "merge_person 用：要并掉的名字（会变成别名）"),
                "into_name" to AgentToolParam("string", "merge_person 用：留下的正名"),
                "page" to AgentToolParam("integer", "source 用：第几页，0 是人物资料，1 起是正文"),
            ),
            required = listOf("action"),
            propertyOrdering = listOf(
                "tool_title", "action", "work_id", "project_path", "relations", "people", "replace",
                "pairs", "names", "from_name", "into_name", "page",
            ),
        )
    }

    fun execute(argsJson: String, sessionId: String?, context: Context): ToolExecutionResult {
        val args = runCatching { JSONObject(argsJson) }.getOrElse { JSONObject() }
        val title = args.optString("tool_title").ifBlank { "人物关系图" }
        fun fail(msg: String) = ToolExecutionResult(output = msg, success = false, toolTitle = title)

        val action = args.optString("action").trim().lowercase()
        if (action !in ACTIONS) return fail("action 只能是 ${ACTIONS.joinToString(" / ")}。")

        val repo = NovelRepository.fromContext(context)
        val work = resolveWork(context, repo, args, sessionId)
            ?: return fail("找不到要操作的书。" + availableWorksHint(repo))

        val store = GraphStore.fromContext(context)
        return runCatching {
            when (action) {
                "read" -> {
                    val (rels, people) = store.readGraph(work.id)
                    val names = stringList(args, "names").map(RelationGraphOps::cleanName).toSet()
                    val shownRels = if (names.isEmpty()) rels else {
                        val alias = RelationGraphOps.aliasMap(people)
                        val targets = names.map { alias[it] ?: it }.toSet()
                        rels.filter { (alias[it.fromName] ?: it.fromName) in targets || (alias[it.toName] ?: it.toName) in targets }
                    }
                    val shownPeople = if (names.isEmpty()) people else {
                        val involved = shownRels.flatMap { listOf(it.fromName, it.toName) }.toSet() + names
                        people.filter { it.name in involved || it.aliases.any { a -> a in names } }
                    }
                    ok(title, RelationGraphText.summary(work.title, shownRels, shownPeople))
                }
                "upsert" -> {
                    val relations = objectList(args, "relations").map { o ->
                        RelationGraphOps.RelationInput(
                            from = o.optString("from"),
                            to = o.optString("to"),
                            type = o.optString("type"),
                            kind = o.optString("kind"),
                            strength = if (o.has("strength")) o.optInt("strength", 3) else null,
                            note = o.optString("note"),
                            evidence = o.optString("evidence"),
                        )
                    }
                    val people = objectList(args, "people").map { o ->
                        RelationGraphOps.PersonInput(
                            name = o.optString("name"),
                            aliases = stringList(o, "aliases"),
                            role = o.optString("role"),
                            faction = o.optString("faction"),
                            summary = o.optString("summary"),
                        )
                    }
                    val replace = optFlag(args, "replace")
                    if (relations.isEmpty() && people.isEmpty() && !replace) {
                        return fail("upsert 要带 relations 或 people。")
                    }
                    val now = System.currentTimeMillis()
                    val outcome = store.mutateGraph(work.id) { rels, ppl ->
                        val o = RelationGraphOps.upsert(
                            workId = work.id,
                            existingRelations = rels,
                            existingPeople = ppl,
                            relations = relations,
                            people = people,
                            now = now,
                            newId = { "rel-" + UUID.randomUUID().toString().take(12) },
                            replace = replace,
                        )
                        Triple(o.relations, o.people, o)
                    }
                    ok(title, upsertReport(work.title, outcome, replace))
                }
                "delete" -> {
                    val pairs = objectList(args, "pairs").map { it.optString("from") to it.optString("to") }
                    val names = stringList(args, "names")
                    if (pairs.isEmpty() && names.isEmpty()) return fail("delete 要带 pairs（删关系）或 names（删人物）。")
                    val removed = store.mutateGraph(work.id) { rels, ppl ->
                        val a = RelationGraphOps.deletePairs(rels, ppl, pairs)
                        val b = RelationGraphOps.removePeople(a.relations, a.people, names)
                        Triple(b.relations, b.people, a.removed + b.removed)
                    }
                    val (rels, ppl) = store.readGraph(work.id)
                    ok(title, "删掉了 $removed 项。现在《${work.title}》关系图有 ${countPeople(rels, ppl)} 人、${rels.size} 条关系。")
                }
                "merge_person" -> {
                    val from = args.optString("from_name")
                    val into = args.optString("into_name")
                    val outcome = store.mutateGraph(work.id) { rels, ppl ->
                        val o = RelationGraphOps.mergePerson(rels, ppl, from, into, System.currentTimeMillis())
                        Triple(o.relations, o.people, o)
                    }
                    if (outcome.skipped.isNotEmpty()) return fail(outcome.skipped.joinToString("；"))
                    ok(
                        title,
                        "已把「${RelationGraphOps.cleanName(from)}」并进「${RelationGraphOps.cleanName(into)}」（记为别名）。" +
                            "现在 ${countPeople(outcome.relations, outcome.people)} 人、${outcome.relations.size} 条关系。",
                    )
                }
                else -> { // source
                    val pages = sourcePages(context, repo, work)
                    val page = args.optInt("page", 0)
                    if (page < 0 || page >= pages.size) {
                        return fail("page 超出范围：这本书共 ${pages.size} 页（0–${pages.size - 1}）。")
                    }
                    ok(title, RelationGraphText.renderPage(pages, page))
                }
            }
        }.getOrElse { e -> fail("关系图操作失败：${e.message ?: e.javaClass.simpleName}") }
    }

    // ───────────────────────── 结果文字 ─────────────────────────

    private fun upsertReport(bookTitle: String, o: RelationGraphOps.Outcome, replace: Boolean): String = buildString {
        if (replace) append("已清空旧图。")
        append("关系：新增 ${o.added}，更新 ${o.updated}")
        if (o.unchanged > 0) append("，没变 ${o.unchanged}")
        append("；人物：新增 ${o.peopleAdded}，更新 ${o.peopleUpdated}。")
        append("现在《").append(bookTitle).append("》关系图有 ")
            .append(countPeople(o.relations, o.people)).append(" 人、").append(o.relations.size).append(" 条关系。")
        if (o.skipped.isNotEmpty()) {
            append("\n跳过：").append(o.skipped.distinct().take(10).joinToString("；"))
        }
    }

    private fun countPeople(
        rels: List<com.ai.assistance.quro.core.novel.graph.NovelRelationship>,
        people: List<com.ai.assistance.quro.core.novel.graph.GraphPerson>,
    ): Int = (people.map { it.name } + rels.flatMap { listOf(it.fromName, it.toName) }).toSet().size

    private fun ok(title: String, text: String) = ToolExecutionResult(output = text, success = true, toolTitle = title)

    // ───────────────────────── 找书 ─────────────────────────

    /**
     * 顺序：work_id → project_path → 对话绑定的书 → 缺省项目目录 → 只有一本书就用它。
     */
    internal fun resolveWork(context: Context, repo: NovelRepository, args: JSONObject, sessionId: String?): NovelWork? {
        args.optString("work_id").trim().takeIf { it.isNotEmpty() }?.let { id ->
            return repo.findWorkAny(id)
        }
        args.optString("project_path").trim().takeIf { it.isNotEmpty() }?.let { path ->
            return workForPath(context, repo, path)
        }
        if (!sessionId.isNullOrBlank()) {
            runCatching { repo.findWorkBySession(sessionId) }.getOrNull()?.let { return it }
        }
        val fallback = runCatching { NovelProjectLocator.defaultProject(context, sessionId) }.getOrNull()
        if (fallback != null && fallback != NovelProjectLocator.FALLBACK_PROJECT) {
            workForPath(context, repo, fallback)?.let { return it }
        }
        val all = allWorks(repo)
        return all.singleOrNull()
    }

    private fun workForPath(context: Context, repo: NovelRepository, path: String): NovelWork? {
        val host = (if (path.startsWith("/var/") || path.startsWith("/root") || path.startsWith("/home")) {
            runCatching { PRootKernel.resolveHostPath(path) }.getOrNull()
        } else null) ?: File(path)
        val target = runCatching { host.canonicalFile }.getOrDefault(host)
        val roots = runCatching { WorkspaceMounts.roots(context) }.getOrDefault(emptyList())
        for (root in roots) {
            for (dir in WorkspaceNovelLibrary.findProjectDirs(root)) {
                val canon = runCatching { dir.canonicalFile }.getOrDefault(dir)
                // 给的路径是书目录本身，或书目录下面的某个文件/子目录都算
                var p: File? = target
                while (p != null) {
                    if (p == canon) return repo.findWorkAny(WorkspaceNovelLibrary.workIdFor(dir, root))
                    p = p.parentFile
                }
            }
        }
        return null
    }

    private fun allWorks(repo: NovelRepository): List<NovelWork> =
        (runCatching { repo.loadWorks() }.getOrDefault(emptyList()) +
            runCatching { repo.workspaceWorks() }.getOrDefault(emptyList())).distinctBy { it.id }

    private fun availableWorksHint(repo: NovelRepository): String {
        val all = allWorks(repo)
        if (all.isEmpty()) return "书架上还没有书。"
        return "请用 work_id 指定：" + all.take(20).joinToString("；") { "《${it.title}》${it.id}" }
    }

    // ───────────────────────── 全书原文 ─────────────────────────

    internal fun sourcePages(context: Context, repo: NovelRepository, work: NovelWork): List<RelationGraphText.Page> {
        val byId = work.chapters.associateBy { it.id }
        val chapters = repo.orderedChapterIds(work).mapNotNull { id ->
            val ch = byId[id] ?: return@mapNotNull null
            val text = runCatching { repo.readChapterContent(work.id, id) }.getOrDefault("")
            RelationGraphText.Chapter(ch.title.ifBlank { "第${ch.order + 1}章" }, text)
        }
        return RelationGraphText.pages(castMaterial(context, repo, work), chapters)
    }

    /** 人物资料：私有书读人物卡资产；工作区书读 人物卡/ 目录和人物状态表。 */
    private fun castMaterial(context: Context, repo: NovelRepository, work: NovelWork): String {
        val sb = StringBuilder()
        runCatching {
            NovelAssetRepository.fromContext(context).list(work.id, AssetType.CHARACTER)
                .filterIsInstance<CharacterAsset>()
                .forEach { c ->
                    sb.append("■ ").append(c.name)
                    if (c.role.isNotBlank()) sb.append("（").append(c.role).append("）")
                    sb.append('\n')
                    listOf(c.description, c.personality, c.background, c.goal)
                        .filter { it.isNotBlank() }
                        .forEach { sb.append(it.trim().take(300)).append('\n') }
                    if (c.relations.isNotEmpty()) {
                        sb.append("关系：").append(
                            c.relations.joinToString("；") { r -> "${r.name}（${r.relation}）" + if (r.note.isNotBlank()) r.note else "" },
                        ).append('\n')
                    }
                    sb.append('\n')
                }
        }
        val dir = runCatching { repo.workspaceProjectDir(work.id) }.getOrNull()
        if (dir != null) {
            castFiles(dir).forEach { f ->
                if (sb.length > RelationGraphText.PAGE_BUDGET * 2) return@forEach
                val text = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("").trim()
                if (text.isNotEmpty()) {
                    sb.append("■ ").append(f.nameWithoutExtension).append('\n').append(text.take(4000)).append("\n\n")
                }
            }
        }
        return sb.toString()
    }

    /** 工作区书里的人物材料文件：名字带「人物卡」的目录下的文本，和名字带「人物状态」「人物表」的文件。 */
    private fun castFiles(projectDir: File): List<File> {
        val out = ArrayList<File>()
        fun isText(f: File) = f.isFile && f.extension.lowercase() in setOf("md", "txt") && f.length() < 512 * 1024
        fun walk(d: File, depth: Int) {
            if (depth > 3 || out.size >= 40) return
            val children = d.listFiles()?.sortedBy { it.name } ?: return
            for (c in children) {
                if (c.name.startsWith(".")) continue
                if (c.isDirectory) {
                    if (c.name.contains("人物卡") || c.name.contains("角色卡")) {
                        c.walkTopDown().maxDepth(2).filter(::isText).sortedBy { it.path }.take(30).forEach(out::add)
                    } else if (WorkspaceNovelLibrary.textDirOf(projectDir)?.let { it == c } != true) {
                        walk(c, depth + 1)
                    }
                } else if (isText(c) && (c.name.contains("人物状态") || c.name.contains("人物表") || c.name.contains("人物关系"))) {
                    out.add(c)
                }
            }
        }
        walk(projectDir, 0)
        return out.distinct()
    }

    // ───────────────────────── 参数解析 ─────────────────────────

    /** 数组参数：正常是 JSON 数组；模型偶尔传成 JSON 字符串，也认。 */
    private fun arrayOf(o: JSONObject, key: String): JSONArray? {
        o.optJSONArray(key)?.let { return it }
        val s = o.optString(key).trim()
        if (s.startsWith("[")) return runCatching { JSONArray(s) }.getOrNull()
        return null
    }

    private fun objectList(o: JSONObject, key: String): List<JSONObject> {
        val arr = arrayOf(o, key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun stringList(o: JSONObject, key: String): List<String> {
        val arr = arrayOf(o, key)
        if (arr == null) {
            val s = o.optString(key).trim()
            return if (s.isEmpty()) emptyList() else s.split('、', ',', '，', '/').map { it.trim() }.filter { it.isNotEmpty() }
        }
        return (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotEmpty() }
    }

    private fun optFlag(o: JSONObject, key: String): Boolean = when (val v = o.opt(key)) {
        is Boolean -> v
        is String -> v.trim().lowercase() in setOf("true", "1", "yes", "是")
        is Number -> v.toInt() != 0
        else -> false
    }
}
