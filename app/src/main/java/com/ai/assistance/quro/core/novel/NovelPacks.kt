package com.ai.assistance.quro.core.novel

import android.content.Context
import com.ai.assistance.quro.tools.NovelTools
import java.io.File
import java.io.IOException

/**
 * [T-novel-packs] 写作插件包：按题材一键装好「流派技能 + 写作快捷指令」。
 *
 * ## 装了什么、装到哪
 * - **快捷指令**：写进这本书规则目录下的 `快捷指令/`（和用户自己加的放一起，输入框打 `/` 就能用）。
 *   同名文件已存在就跳过，**绝不覆盖用户的文件**。
 * - **流派技能**：内置的 genre-* 技能（默认关）。书绑了对话时，立刻在那段对话里打开；
 *   以后再绑别的对话，绑定时也会按书里装过的包自动打开（[applyToSession]）。
 * - **清单**：规则目录下 `插件包/<包名>.md`，记着这个包装了哪些技能、写了哪些文件。
 *   清单放在书里而不是软件偏好里：换手机、重装软件，书里的记录还在（断点续跑）。
 *
 * ## 卸载
 * 按清单收回：快捷指令文件内容和装的时候一模一样才挪走（用户改过的留着，并在结果里说明），
 * 挪到书的 `99_历史归档/插件包/<包名>/`，不直接删；清单本身也挪过去。
 * 已绑对话里打开的技能不自动关：可能是用户自己也想要的，关不关由用户在会话技能里决定。
 */
object NovelPacks {

    const val DIR = "插件包"
    private const val ARCHIVE_DIR = "99_历史归档"
    private const val SKILL_HEAD = "## 技能"
    private const val FILE_HEAD = "## 写入的文件"

    data class Pack(
        val id: String,
        val name: String,
        val summary: String,
        val skillIds: List<String>,
        /** 快捷指令：文件名（不含 .md）→ 全文。全文第一行是菜单里的说明。 */
        val shortcuts: Map<String, String>,
    )

    data class Result(val written: List<String>, val skipped: List<String>, val message: String)

    private val IN = NovelShortcuts.INPUT

    val ALL: List<Pack> = listOf(
        Pack(
            id = "xuanyi",
            name = "悬疑",
            summary = "盗墓、灵异、规则怪谈、女性刑侦四个流派 + 线索检查、反转复盘两条快捷指令",
            skillIds = listOf("genre-xuanyi_daomu", "genre-xuanyi_lingyi", "genre-guize_guaitan", "genre-nvxing_xingzhen"),
            shortcuts = linkedMapOf(
                "查线索" to "检查这一章的线索埋设：$IN\n" +
                    "（没写章节就用最新一章。）先读本章和伏笔表，列出：本章新埋了哪些线索、哪些旧线索被推进或回收、" +
                    "有没有读者拿不到就解不开的「作者偷藏」线索、有没有提前泄底的句子。只出清单，不改正文。",
                "反转复盘" to "复盘这一段的反转是否成立：$IN\n" +
                    "按「读者此前看到的信息 → 反转揭示 → 回头看是否有铺垫」三栏列表，" +
                    "标出铺垫不足或前后矛盾的地方，各给一条补铺垫的建议（写清放在第几章哪个场景）。只出报告，不改正文。",
            ),
        ),
        Pack(
            id = "xuanhuan",
            name = "玄幻",
            summary = "签到、系统、无敌、修仙职场、洪荒五个流派 + 爽点节奏、境界核对两条快捷指令",
            skillIds = listOf(
                "genre-fantasy_qiandao", "genre-fantasy_renwu", "genre-fantasy_wudi",
                "genre-xiuxian_zc", "genre-honghuang_bianji",
            ),
            shortcuts = linkedMapOf(
                "爽点节奏" to "检查爽点节奏：$IN\n" +
                    "（没写章节就看最近三章。）逐章列出：压抑/铺垫在哪、爽点在哪、爽点前的蓄力够不够、" +
                    "章尾有没有勾住下一章。连续两章没有爽点或没有钩子的要标红。只出报告，不改正文。",
                "境界核对" to "核对境界和战力有没有前后打架：$IN\n" +
                    "先读世界观里的境界/体系设定和人物状态表，再查本章出场人物的境界、招式、战绩，" +
                    "列出与设定或前文不一致的地方（原句 + 应该是什么）。只出清单，确认后再改。",
            ),
        ),
        Pack(
            id = "nvpin",
            name = "言情女频",
            summary = "大女主搞钱、恶毒女配、情绪发疯三个流派 + 情绪拉扯、人设检查两条快捷指令",
            skillIds = listOf("genre-female_gaojian", "genre-edu_nvpei", "genre-qingxu_fafeng"),
            shortcuts = linkedMapOf(
                "情绪拉扯" to "检查这一章的情绪线：$IN\n" +
                    "（没写章节就用最新一章。）画出主角本章的情绪起伏（起点 → 转折 → 落点），" +
                    "指出情绪转得太快、没有铺垫、或者全章平着走的段落，各给一条怎么加拉扯的建议。只出报告，不改正文。",
                "人设检查" to "检查女主和主要角色的人设有没有崩：$IN\n" +
                    "先读人物卡和人物状态表，再看本章每个主要角色的言行，列出和人设不符的地方（原句 + 为什么不像他/她）。" +
                    "只出清单，确认后再改。",
            ),
        ),
        Pack(
            id = "dushi",
            name = "都市",
            summary = "赘婿、神医、战神、守夜人、直播逆袭五个流派 + 打脸节奏、身份揭露两条快捷指令",
            skillIds = listOf(
                "genre-urban_zhuixu", "genre-urban_shenyi", "genre-urban_zhanshen",
                "genre-dushi_shouye", "genre-zhibo_nixi",
            ),
            shortcuts = linkedMapOf(
                "打脸节奏" to "检查打脸桥段：$IN\n" +
                    "（没写章节就看最近三章。）按「谁看不起主角 → 怎么看不起 → 主角怎么反转 → 围观者什么反应」列出每一次打脸，" +
                    "标出反派太蠢、反转太快、缺围观反应的地方。只出报告，不改正文。",
                "身份揭露" to "规划主角身份的揭露节奏：$IN\n" +
                    "先读全书大纲和当前卷，列出主角目前有几层隐藏身份、各在第几章被谁知道了、下一层建议在哪一章、" +
                    "用什么场景揭露。出方案等我拍板，不改文件。",
            ),
        ),
        Pack(
            id = "niandai",
            name = "年代",
            summary = "年代重生、改革开放、穿越种田、县城振兴四个流派 + 年代考据、家长里短两条快捷指令",
            skillIds = listOf(
                "genre-niandai_qinqing", "genre-chuanyue_niandai", "genre-chuanyue_zhongtian", "genre-xiancheng_zhenxing",
            ),
            shortcuts = linkedMapOf(
                "年代考据" to "检查这一章的年代细节：$IN\n" +
                    "（没写章节就用最新一章。）找出物价、票证、物件、说法、政策里可能和故事年份对不上的地方，" +
                    "每条写原句、可能的问题、建议怎么改；拿不准的标「待查」，不要编。只出清单，不改正文。",
                "家长里短" to "给这一段补生活气：$IN\n" +
                    "列出可以加进去的日常细节（吃穿、邻里、农活或工作、家里的小摩擦），每条说明放在哪个场景、" +
                    "起什么作用（立人设 / 埋冲突 / 缓节奏）。出方案等我挑，不改正文。",
            ),
        ),
    )

    fun find(id: String): Pack? = ALL.firstOrNull { it.id == id }

    private fun hub(projectDir: File): File = NovelTools.resolveDir(projectDir, NovelTools.RULE_DIR)

    private fun manifestFile(projectDir: File, pack: Pack): File = File(File(hub(projectDir), DIR), "${pack.name}.md")

    /** 这本书装过的包（以清单文件为准）。 */
    fun installed(projectDir: File): List<Pack> = ALL.filter { manifestFile(projectDir, it).isFile }

    /** 装包：写快捷指令（不覆盖）和清单。失败抛 IOException，已写的文件保留并记在清单里。 */
    fun install(projectDir: File, pack: Pack): Result {
        val hub = hub(projectDir)
        val shortcutDir = File(hub, NovelShortcuts.DIR)
        val written = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        try {
            for ((name, body) in pack.shortcuts) {
                val f = File(shortcutDir, "$name.md")
                if (f.exists()) {
                    skipped += relPath(projectDir, f)
                    continue
                }
                NovelFileSafety.replaceText(f, body + "\n")
                written += relPath(projectDir, f)
            }
        } finally {
            // 半路失败也要把写成的文件记进清单，卸载时才收得回来。
            val manifest = manifestFile(projectDir, pack)
            val previous = if (manifest.isFile) parseFiles(manifest.readText(Charsets.UTF_8)) else emptyList()
            NovelFileSafety.replaceText(manifest, manifestText(pack, (previous + written).distinct()))
        }
        val msg = buildString {
            append("已装「${pack.name}」包：快捷指令 ${written.size} 条")
            if (skipped.isNotEmpty()) append("（${skipped.size} 条同名文件已存在，没覆盖）")
            append("，流派技能 ${pack.skillIds.size} 个。")
        }
        return Result(written, skipped, msg)
    }

    /** 卸载：内容没被改过的快捷指令和清单挪进 `99_历史归档/插件包/<包名>/`；改过的留着。 */
    fun uninstall(projectDir: File, pack: Pack): Result {
        val manifest = manifestFile(projectDir, pack)
        if (!manifest.isFile) return Result(emptyList(), emptyList(), "这本书没装「${pack.name}」包。")
        val archive = File(projectDir, "$ARCHIVE_DIR/$DIR/${pack.name}")
        if (!archive.isDirectory && !archive.mkdirs() && !archive.isDirectory) {
            throw IOException("无法创建归档目录：${archive.path}")
        }
        val moved = mutableListOf<String>()
        val kept = mutableListOf<String>()
        for (rel in parseFiles(manifest.readText(Charsets.UTF_8))) {
            val f = File(projectDir, rel)
            if (!NovelFileSafety.isInside(projectDir, f) || !f.isFile) continue
            val original = pack.shortcuts[f.nameWithoutExtension]?.let { it + "\n" }
            if (original == null || f.readText(Charsets.UTF_8) != original) {
                kept += rel
                continue
            }
            moveInto(f, archive)
            moved += rel
        }
        moveInto(manifest, archive)
        val msg = buildString {
            append("已卸「${pack.name}」包：${moved.size} 条快捷指令挪进 $ARCHIVE_DIR/$DIR/${pack.name}/")
            if (kept.isNotEmpty()) append("；${kept.size} 条你改过，留在原处")
            append("。已绑对话里打开的流派技能没有自动关，需要的话在会话技能里关掉。")
        }
        return Result(moved, kept, msg)
    }

    /** 把这本书装过的包的流派技能，在 [sessionId] 这段对话里打开。返回打开的技能数。 */
    fun applyToSession(context: Context, projectDir: File, sessionId: String, packs: List<Pack> = installed(projectDir)): Int {
        val app = context.applicationContext as? com.ai.assistance.quro.MinisApp ?: return 0
        var n = 0
        for (id in packs.flatMap { it.skillIds }.distinct()) {
            app.skillRepository.setSessionOverride(sessionId, id, true)
            n++
        }
        return n
    }

    internal fun manifestText(pack: Pack, files: List<String>): String = buildString {
        append("# 写作插件包：${pack.name}\n\n")
        append("> 由软件安装（${pack.summary}）。卸载时按下面两节收回，请别手改这两节。\n\n")
        append("$SKILL_HEAD\n")
        pack.skillIds.forEach { append("- $it\n") }
        append("\n$FILE_HEAD\n")
        files.forEach { append("- $it\n") }
    }

    internal fun parseFiles(text: String): List<String> {
        val out = mutableListOf<String>()
        var inFiles = false
        for (line in text.lines()) {
            val t = line.trim()
            if (t.startsWith("## ")) {
                inFiles = t == FILE_HEAD
                continue
            }
            if (inFiles && t.startsWith("- ")) out += t.removePrefix("- ").trim()
        }
        return out
    }

    private fun moveInto(file: File, dir: File) {
        val dest = NovelFileSafety.uniqueFile(dir, file.nameWithoutExtension, file.extension.ifEmpty { "md" })
        if (!file.renameTo(dest)) {
            NovelFileSafety.replaceText(dest, file.readText(Charsets.UTF_8))
            if (!file.delete()) throw IOException("归档后没能删除原文件：${file.path}")
        }
    }

    private fun relPath(projectDir: File, f: File): String =
        f.canonicalFile.relativeTo(projectDir.canonicalFile).path.replace(File.separatorChar, '/')
}
