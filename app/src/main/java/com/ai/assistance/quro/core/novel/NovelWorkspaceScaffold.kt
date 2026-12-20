package com.ai.assistance.quro.core.novel

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [T-novel-workspace-scaffold] 把内置目录预设铺进刚绑定的工作区。
 *
 * ## 为什么要有这个类
 * 主人 2026-12-08 拍板第 2 条：**绑定工作区那一刻自动铺目录，不经 AI、不跑脚本。**
 * 此前"自动生成文件夹"其实是 AI 读 `novel-project` 技能后自己去跑
 * `assets/novel-preset/scripts/init_project.py`——那意味着没网、没模型、
 * 或者模型漏跑一步，用户拿到的就是一个空目录。这里把同一件事变成软件自己的动作。
 *
 * ## 与脚本的对应关系
 * - 骨架 = `assets/novel-preset/template/`（[T-novel-template-v2] 2026-12-10 起是主人确认的简化版：
 *   13 个文件，`00_项目铁律.md` + `01_项目中枢` + `02_核心资料库` + `03_正文` + `04_人物卡`，
 *   另补空的 `05_草稿` / `07_参考资料` / `99_历史归档`）
 * - 占位符 = 与 `init_project.py` 的 REPLACEABLE 同一套键；**只替换填了值的**，
 *   `{{此处填写}}` 这类保持原样留给用户（脚本原语义，别自作主张填东西）
 * - 非空拒绝 = 脚本里"目标目录非空默认拒绝，需 --force"；这里**不提供 force**，
 *   已有文件的目录一律不碰，宁可不铺也不覆盖用户数据
 *
 * ## assets 递归的坑（照抄 [com.ai.assistance.quro.sandbox.RootfsManager] 的做法）
 * `AssetManager.list()` 对**叶子文件**、**空目录**、**不存在的路径**三种情况都返回空数组。
 * 所以：先探根目录（空数组=预设缺失，直接放弃），递归时 list 为空就当作文件试 `open()`，
 * open 失败再退化成建空目录——三种情况都走得住。
 *
 * ## 幂等与半截问题
 * 每个文件写入前先看目标是否已存在且非空，存在就跳过，因此**中断后重跑能续上**，
 * 不会留下"铺了一半再也没法补齐"的状态。失败计数返回给 UI 显示，不静默吞掉。
 */
object NovelWorkspaceScaffold {

    private const val TAG = "NovelScaffold"

    /** 内置骨架所在资产目录。 */
    const val TEMPLATE_ASSET_DIR = "novel-preset/template"

    /**
     * 预设里允许被填掉的占位符。顺序与 `scripts/init_project.py` 的 REPLACEABLE 一致；
     * **不在此列的 `{{此处填写}}` 一类一律原样保留**——那是留给作者自己的思考位。
     */
    private val PLACEHOLDERS = listOf("{{书名}}", "{{流派}}", "{{平台}}", "{{男主名}}", "{{角色名}}", "{{日期}}", "{{章标题}}")

    /** 做占位符替换的文本扩展名；其余（含 .py 之外的脚本与图片）原样复制。 */
    private val TEXT_SUFFIXES = listOf(".md", ".txt")

    /**
     * 骨架里**没有文件但要有目录**的那几处。
     *
     * git 不跟踪空目录，assets 里也就不会有它；而「思维导图」正是主人要留的空位，
     * 所以铺完文件后由这里补建。路径相对工作区根，用 `/` 分隔。
     */
    private val EXTRA_EMPTY_DIRS = listOf(
        // [T-novel-template-v2] 主人 12-10 确认的新书简化版：没有文件但要留位置的三个文件夹。
        "05_草稿",
        "07_参考资料",
        "99_历史归档",
        // [草稿分支区] 新建工作区预设独立的草稿分支区（与 05_草稿 历史备份隔离）。
        NovelDraftBranchStore.DRAFT_BRANCH_DIR,
    )

    /**
     * 一次铺骨架的结果。
     *
     * @param written 新写入的文件数
     * @param skipped 已存在而跳过的文件数
     * @param failed  写失败的文件数（可重跑补齐）
     * @param refused 没铺的原因（人话）；为 null 表示真的动手铺了
     */
    data class Result(
        val written: Int,
        val skipped: Int,
        val failed: Int,
        val refused: String? = null,
    ) {
        /** 什么都没做（被拒或预设缺失）。 */
        val didNothing: Boolean get() = refused != null || (written == 0 && failed == 0)
    }

    /**
     * 纯函数占位符替换——不碰 Android，单测直接覆盖这一层。
     * 值为空白视为没填，保留原占位符（脚本原语义）。
     */
    fun fillPlaceholders(text: String, values: Map<String, String>): String {
        var out = text
        for (key in PLACEHOLDERS) {
            val value = values[key]?.trim().orEmpty()
            if (value.isNotEmpty()) out = out.replace(key, value)
        }
        return out
    }

    /**
     * 把骨架铺进 [target]。调用方负责确认这个目录真的是"用户想当作小说工作区"的那一个——
     * 挂相册、挂下载目录这类不该铺。
     *
     * 已存在的文件永不覆盖；目录里已经有文件时整个动作直接拒绝（见 [refused]）。
     */
    suspend fun scaffold(context: Context, target: File, values: Map<String, String> = emptyMap()): Result =
        withContext(Dispatchers.IO) {
            if (!target.isDirectory) return@withContext Result(0, 0, 0, "工作区目录不可用")
            // 非空拒绝：只认"有文件"，空目录不算——刚由 SAF 建出来的目录本来就有子目录
            val occupied = runCatching { target.walkTopDown().any { it.isFile } }.getOrDefault(true)
            if (occupied) return@withContext Result(0, 0, 0, "工作区已有文件，未覆盖任何内容")

            val relPaths = runCatching { listTemplateFiles(context) }
                .onFailure { Log.w(TAG, "scaffold: 列预设失败", it) }
                .getOrNull().orEmpty()
            if (relPaths.isEmpty()) return@withContext Result(0, 0, 0, "内置目录预设缺失")

            var written = 0
            var skipped = 0
            var failed = 0
            for (rel in relPaths) {
                val dest = File(target, rel)
                if (dest.isFile && dest.length() > 0L) {
                    skipped++
                    continue
                }
                runCatching {
                    dest.parentFile?.mkdirs()
                    context.assets.open("$TEMPLATE_ASSET_DIR/$rel").use { input ->
                        if (TEXT_SUFFIXES.any { rel.endsWith(it) }) {
                            // 文本走占位符替换；UTF-8 读写，不动行尾
                            dest.writeText(fillPlaceholders(input.readBytes().toString(Charsets.UTF_8), values), Charsets.UTF_8)
                        } else {
                            dest.outputStream().use { out -> input.copyTo(out) }
                        }
                    }
                    written++
                }.onFailure {
                    Log.w(TAG, "scaffold: 写入 $rel 失败", it)
                    failed++
                }
            }
            // 补建空目录：没有文件，但用户在树里应该看得见这个位置
            EXTRA_EMPTY_DIRS.forEach { rel -> runCatching { File(target, rel).mkdirs() } }

            Result(written, skipped, failed)
        }

    /**
     * 列出预设骨架里所有**文件**的相对路径。
     *
     * 空目录也要保得住，所以遇到 list 为空时先试 `open()`：打得开就是文件，
     * 打不开就是空目录——那种情况下没有内容可写，靠写入时 `mkdirs` 补出来即可。
     */
    private fun listTemplateFiles(context: Context, assetPath: String = TEMPLATE_ASSET_DIR, prefix: String = ""): List<String> {
        val entries = context.assets.list(assetPath) ?: return emptyList()
        if (entries.isEmpty()) {
            if (prefix.isEmpty()) return emptyList()
            val isFile = runCatching { context.assets.open(assetPath).close(); true }.getOrDefault(false)
            return if (isFile) listOf(prefix) else emptyList()
        }
        val out = mutableListOf<String>()
        for (name in entries) {
            out += listTemplateFiles(context, "$assetPath/$name", if (prefix.isEmpty()) name else "$prefix/$name")
        }
        return out
    }
}
