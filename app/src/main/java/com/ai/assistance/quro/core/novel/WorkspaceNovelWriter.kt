package com.ai.assistance.quro.core.novel

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-novel-workspace-truth] 往工作区写章节的唯一入口。
 *
 * ## 为什么单独一个类，而不是塞进 [WorkspaceNovelLibrary]
 * 读是安全的，写会动用户的真实文件。分开放，是为了让"哪段代码会碰你的书"这件事
 * 在文件层面就一目了然——审计时只看这一个文件就够了。
 *
 * ## 四条硬规矩（都写在代码里，不靠调用方自觉）
 * 1. **只在正文目录里写**：目标必须是某个"含 `正文/` 的项目目录"下的正文目录。
 *    路径不对直接拒绝——不给软件把文件写到用户相册或系统目录的机会。
 * 2. **绝不覆盖**：目标文件名已存在就拒绝，让用户改名或先删。写长篇的人最怕的
 *    就是"第 12 章没了"，任何自动覆盖都是灾难。
 * 3. **删除必先备份**：删章节等于移动到项目的 `草稿/删除备份/`（旧库 `05_草稿/`）下，
 *    带时间戳，**永不物理删除**。这条对齐你项目自己的规矩（改章前先 backup）。
 * 4. **序号只增不回退**：新章序号 = 现有最大序号 + 1，不从 1 重新开始，
 *    否则写到第 200 章的书会立刻撞名。
 *
 * ## 命名沿用你库里的既有约定
 * `第NNN章：标题.txt`，三位补零，**全角冒号**——你现有 107 个文件就是这个样子，
 * AI 工具（`novel_write`）也按这个读写。这里不发明新格式。
 * 标题里出现 `/`、`\`、半角 `:`、控制字符或换行时会被清掉：这些字符做不了文件名。
 */
object WorkspaceNovelWriter {

    /** 一次写入的结果。[ok] 为假时 [message] 一定是给人看的一句话。 */
    data class WriteResult(
        val ok: Boolean,
        val file: File? = null,
        val message: String,
    ) {
        companion object {
            fun ok(file: File, message: String) = WriteResult(true, file, message)
            fun fail(message: String) = WriteResult(false, null, message)
        }
    }

    /** 备份子目录：新约定 `草稿/`，存量旧库 `05_草稿/`。 */
    private val BACKUP_DIRS = listOf("草稿", "05_草稿")
    private const val BACKUP_LEAF = "删除备份"

    /** 文件名里不能出现的字符（全角冒号是约定的一部分，不在禁止之列）。 */
    private val ILLEGAL = Regex("""[/\\:*?"<>|\r\n\t\u0000-\u001F]""")

    /**
     * 校验并返回可用的正文目录：必须存在、且它的父目录确实是"一本书"。
     * 这一关挡住的是"调用方传了个乱七八糟的路径进来"——那种情况下宁可不写。
     */
    fun usableTextDir(projectDir: File): File? =
        WorkspaceNovelLibrary.textDirOf(projectDir)?.takeIf { WorkspaceNovelLibrary.isProjectDir(projectDir) }

    /** 现有最大章节序号；空库返回 0。 */
    fun nextChapterNumber(textDir: File): Int =
        WorkspaceNovelLibrary.chaptersOf(textDir, "").maxOfOrNull { numberIn(it.title) }?.plus(1) ?: 1

    /**
     * 新建一章：`第NNN章：标题.txt`，内容为空或传入的初稿。
     *
     * 已存在同名文件时**拒绝**，不自动顺延序号去"避开"——顺延会让用户以为写进去了，
     * 实际上生成的是另一章，比报错更难查。
     */
    fun createChapter(
        projectDir: File,
        title: String,
        content: String = "",
        number: Int? = null,
    ): WriteResult {
        val textDir = usableTextDir(projectDir)
            ?: return WriteResult.fail("这个目录不是小说项目（找不到正文目录），没有往里写东西")
        val clean = sanitizeTitle(title)
        if (clean.isEmpty()) return WriteResult.fail("章节标题是空的，不能建")
        val n = number?.takeIf { it > 0 } ?: nextChapterNumber(textDir)
        val name = "第%03d章：%s.txt".format(n, clean)
        val target = File(textDir, name)
        if (target.exists()) {
            return WriteResult.fail("「$name」已经存在，不覆盖。请换个标题，或先处理已有那一章。")
        }
        return runCatching {
            target.createNewFile()
            if (content.isNotEmpty()) target.writeText(content, Charsets.UTF_8)
            WriteResult.ok(target, "已创建 $name")
        }.getOrElse { WriteResult.fail("创建「$name」失败：${it.message}") }
    }

    /**
     * 保存某一章的正文。
     *
     * 与 [createChapter] 的"绝不覆盖"不冲突：那条守的是**新建**别把已有文件吃掉，
     * 这里是用户自己编辑已有的某一章，覆盖它就是本意。
     * 仍然写 tmp 再 rename，避免写一半断电把原稿截断成半截。
     */
    fun saveChapter(projectDir: File, chapterFile: File, content: String): WriteResult {
        val textDir = usableTextDir(projectDir)
            ?: return WriteResult.fail("这个目录不是小说项目（找不到正文目录），没有保存")
        // [T-audit] 旧判断是裸字符串前缀：`正文2/x.txt`、`正文/../设定.md` 都能混过去。改按真实路径判断。
        if (!NovelFileSafety.isInside(textDir, chapterFile)) {
            return WriteResult.fail("这个文件不在该项目的正文目录里，不敢写")
        }
        if (!chapterFile.isFile) return WriteResult.fail("这一章的文件已经不在了")
        return runCatching {
            // [T-audit] 旧的退路是「换名失败就直接覆盖原文件」，写到一半出错会留下半截正文。
            NovelFileSafety.replaceText(chapterFile, content)
            WriteResult.ok(chapterFile, "已保存")
        }.getOrElse { WriteResult.fail("保存失败：${it.message}（原稿未被截断）") }
    }

    /**
     * 改标题 = 改文件名，序号保持不变。
     *
     * 目标名已存在时拒绝；改完把修改时间留给文件系统，不伪造。
     */
    fun renameChapter(chapterFile: File, newTitle: String): WriteResult {
        if (!chapterFile.isFile) return WriteResult.fail("找不到这一章的文件")
        val n = numberIn(chapterFile.nameWithoutExtension)
        // [T-novel-ui-polish] 改名框里默认填的是完整标题「第001章：旧名」，用户只改后半截时
        // 不能拼成「第001章：第001章：新名」：序号文件名自己会补，新标题里的「第N章」前缀去掉。
        val clean = sanitizeTitle(newTitle).let { if (n > 0) stripChapterPrefix(it) else it }
        if (clean.isEmpty()) return WriteResult.fail("新标题是空的，不能改")
        val name = if (n > 0) "第%03d章：%s.txt".format(n, clean) else "$clean.txt"
        val target = File(chapterFile.parentFile, name)
        if (target.exists() && target.absolutePath != chapterFile.absolutePath) {
            return WriteResult.fail("「$name」已经存在，不覆盖")
        }
        // [T-novel-chapter-reorder] 历史版本按章节文件名挂靠：改名前先记下它的旧版，改完跟着改名。
        val projectDir = projectDirOf(chapterFile)
        val history = projectDir?.let { ChapterVersions.historyFiles(it, chapterFile.nameWithoutExtension) }.orEmpty()
        return runCatching {
            if (!chapterFile.renameTo(target)) {
                // rename 失败常见于跨挂载点或权限；明确报错，绝不退化成"复制一份留两份"
                error("重命名没成功（可能被别的程序占用）")
            }
            ChapterVersions.moveHistory(history, chapterFile.nameWithoutExtension, target.nameWithoutExtension)
            WriteResult.ok(target, "已改名为 $name")
        }.getOrElse { WriteResult.fail("改名失败：${it.message}") }
    }

    /**
     * [T-novel-chapter-reorder] 目录页「上移 / 下移」：两章**互换序号**，标题不动。
     *
     * 工作区里章节的顺序就是文件名里的序号，所以排序 = 改文件名：
     * `第005章：甲.txt` + `第006章：乙.txt` → `第006章：甲.txt` + `第005章：乙.txt`。
     * 只换文件名里的第一个数字，补零位数照原样（作者自己的 `第5章 甲.txt` 也照样认）。
     *
     * 守的规矩和别处一样：两章都必须在本书正文目录里；目标名被别的文件占着就拒绝、不覆盖；
     * 先把第一章挪到临时名再换，任何一步失败都把已经改过的名字改回去，正文内容一个字都不碰。
     * 两章的历史版本跟着各自的新名字走。
     */
    fun swapChapterNumbers(projectDir: File, first: File, second: File): WriteResult {
        val textDir = usableTextDir(projectDir)
            ?: return WriteResult.fail("这个目录不是小说项目（找不到正文目录），不敢动里面的文件")
        if (!NovelFileSafety.isInside(textDir, first) || !NovelFileSafety.isInside(textDir, second)) {
            return WriteResult.fail("这两章不都在该项目的正文目录里，不敢动")
        }
        if (!first.isFile || !second.isFile) return WriteResult.fail("找不到这一章的文件")
        if (first.canonicalPath == second.canonicalPath) return WriteResult.fail("是同一章，不用换")
        val na = numberIn(first.nameWithoutExtension)
        val nb = numberIn(second.nameWithoutExtension)
        if (na <= 0 || nb <= 0) return WriteResult.fail("有一章的文件名里没有序号，没法靠改序号来排顺序")
        if (na == nb) return WriteResult.fail("这两章序号一样（都是第 $na 章），先改掉其中一章的序号再排")
        val firstTarget = File(first.parentFile, renumber(first.name, nb))
        val secondTarget = File(second.parentFile, renumber(second.name, na))
        if (firstTarget.exists() && firstTarget.canonicalPath != second.canonicalPath) {
            return WriteResult.fail("「${firstTarget.name}」已经存在，不覆盖")
        }
        if (secondTarget.exists() && secondTarget.canonicalPath != first.canonicalPath) {
            return WriteResult.fail("「${secondTarget.name}」已经存在，不覆盖")
        }
        val firstStem = first.nameWithoutExtension
        val secondStem = second.nameWithoutExtension
        val firstHistory = ChapterVersions.historyFiles(projectDir, firstStem)
        val secondHistory = ChapterVersions.historyFiles(projectDir, secondStem)
        // 隐藏的临时名，不以 .txt 结尾，目录列表不会把它当成一章。
        val parking = File(first.parentFile, ".swap-${System.nanoTime()}.tmp")
        if (!first.renameTo(parking)) return WriteResult.fail("换序号没成功（可能被别的程序占用），两章都没动")
        if (!second.renameTo(secondTarget)) {
            parking.renameTo(first)
            return WriteResult.fail("换序号没成功（可能被别的程序占用），两章都没动")
        }
        if (!parking.renameTo(firstTarget)) {
            secondTarget.renameTo(second)
            parking.renameTo(first)
            return WriteResult.fail("换序号没成功（可能被别的程序占用），两章都没动")
        }
        ChapterVersions.moveHistory(firstHistory, firstStem, firstTarget.nameWithoutExtension)
        ChapterVersions.moveHistory(secondHistory, secondStem, secondTarget.nameWithoutExtension)
        return WriteResult.ok(firstTarget, "已把「${firstTarget.nameWithoutExtension}」和「${secondTarget.nameWithoutExtension}」换了位置")
    }

    /**
     * 把文件名里的第一个数字换成 [n]。原来补了零（`第009章`）就补到同样位数；
     * 三位以上没补零的（`第100章`）按本库的三位补零约定（换成 99 是 `第099章`）；
     * 两位以内没补零的（作者自己的 `第10章`）就不补。
     */
    internal fun renumber(name: String, n: Int): String {
        val m = Regex("\\d+").find(name) ?: return name
        val digits = m.value
        val width = when {
            digits.length > 1 && digits.startsWith("0") -> digits.length
            digits.length >= 3 -> 3
            else -> 1
        }
        return name.replaceRange(m.range, n.toString().padStart(width, '0'))
    }

    /** 章节文件所在的书（正文目录的上一级）；不像一本书就返回 null。 */
    private fun projectDirOf(chapterFile: File): File? =
        chapterFile.absoluteFile.parentFile?.parentFile?.takeIf { WorkspaceNovelLibrary.isProjectDir(it) }

    /**
     * "删除"一章：移动到项目的 `草稿/删除备份/` 下并加时间戳，**原文件不物理删除**。
     *
     * 为什么不用回收站/系统 API：这一层只处理文件，且必须保证在任何机器上
     * 都能找回——落在项目里的备份目录，用户自己也能看见、能拷走。
     */
    fun deleteChapter(chapterFile: File, projectDir: File): WriteResult {
        if (!chapterFile.isFile) return WriteResult.fail("找不到这一章的文件")
        // 守卫写成显式两步：上一版用 ?.parentFile!! 会在"不是小说项目"时直接抛异常，
        // 而不是给出人话拒绝——这种写法自己就是个 bug。
        val textDir = usableTextDir(projectDir)
            ?: return WriteResult.fail("这个目录不是小说项目（找不到正文目录），不敢动里面的文件")
        if (!NovelFileSafety.isInside(textDir, chapterFile)) {
            return WriteResult.fail("这个文件不在该项目的正文目录里，不敢动")
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val backupLeaf = BACKUP_DIRS.firstOrNull { File(projectDir, it).isDirectory } ?: BACKUP_DIRS.first()
        // [T-audit] 同一秒删两次同名章（删了又建又删）时撞名会让删除失败：撞名自动加序号。
        val dest = NovelFileSafety.uniqueFile(
            File(File(projectDir, backupLeaf), BACKUP_LEAF), "${chapterFile.nameWithoutExtension}.$stamp", "txt",
        )
        return runCatching {
            dest.parentFile.mkdirs()
            if (!chapterFile.copyTo(dest, overwrite = false).exists()) error("备份没写成")
            if (!chapterFile.delete()) {
                // 备份成功但原文件删不掉：留着，明确告知，不假装删过了
                return@runCatching WriteResult.ok(dest, "已备份到 ${relOf(dest, projectDir)}，但原文件没能删除（可能被占用）")
            }
            WriteResult.ok(dest, "已删除，原文备份在 ${relOf(dest, projectDir)}")
        }.getOrElse { WriteResult.fail("删除失败：${it.message}（原文件未动）") }
    }

    /** 标题清洗：去掉做不了文件名的字符，压掉首尾空白，限长，防止路径穿越。 */
    internal fun sanitizeTitle(raw: String): String =
        raw.trim()
            .replace(ILLEGAL, " ")
            .replace(Regex("""\s+"""), " ")
            .replace(".", "．") // 全角点：点号会让 "第001章..txt" 变成相对路径的一部分
            .trim()
            .take(60)

    /** 去掉开头的「第N章：」「第 12 章 」这类序号前缀（文件名会自己补序号）。 */
    internal fun stripChapterPrefix(title: String): String =
        title.replace(Regex("""^第\s*\d+\s*章[：:\s]*"""), "").trim()

    /** 取字符串里的第一个数字；没有返回 0。 */
    internal fun numberIn(name: String): Int =
        Regex("(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun relOf(file: File, base: File): String =
        if (file.absolutePath.startsWith(base.absolutePath)) {
            file.absolutePath.removePrefix(base.absolutePath).trimStart('/')
        } else {
            file.name
        }
}
