package com.ai.assistance.quro.core.novel

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-novel-export-book] 把一本书的全部章节按目录顺序拼成一个 .txt，交给系统分享。
 *
 * 用途：投稿、发给编辑/朋友看、自己备份一份完整稿。只读书，不改书里任何文件；
 * 导出的文件放在应用缓存的 `share/novel-export/`（FileProvider 已登记 `share/`），
 * 每次导出前清掉上一次的，不越攒越多。
 *
 * 格式：第一行书名，空一行；多卷的书每卷前写卷名；每章写章名，空一行，正文，章与章之间空两行。
 * 换行统一成 `\n`，正文首尾空白去掉，章内文字一个字不改。
 */
object NovelBookExport {

    /** 应用缓存下的导出目录（在 FileProvider 的 `share/` 之下）。 */
    const val EXPORT_DIR = "share/novel-export"

    data class Section(val volumeTitle: String?, val chapterTitle: String, val content: String)

    /** 按卷、章顺序取出 [work] 的正文。读不到的章写空正文，不中断整本导出。 */
    fun sectionsOf(work: NovelWork, readContent: (chapterId: String) -> String): List<Section> {
        val volumes = work.volumes.sortedWith(compareBy({ it.order }, { it.createdAt }))
        val multi = volumes.size > 1
        val out = mutableListOf<Section>()
        if (volumes.isEmpty()) {
            work.chapters.sortedWith(compareBy({ it.order }, { it.createdAt })).forEach { ch ->
                out += Section(null, ch.title.ifBlank { ch.id }, runCatching { readContent(ch.id) }.getOrDefault(""))
            }
            return out
        }
        volumes.forEach { v ->
            work.chaptersOfVolume(v.id).forEachIndexed { i, ch ->
                out += Section(
                    volumeTitle = if (multi && i == 0) v.title.ifBlank { v.id } else null,
                    chapterTitle = ch.title.ifBlank { ch.id },
                    content = runCatching { readContent(ch.id) }.getOrDefault(""),
                )
            }
        }
        return out
    }

    /** 拼成整本书的文字（纯函数，单测直接测它）。 */
    fun buildText(bookTitle: String, sections: List<Section>): String = buildString {
        append(bookTitle.trim())
        append("\n\n")
        sections.forEachIndexed { i, s ->
            if (i > 0) append("\n\n")
            s.volumeTitle?.let {
                append(it.trim())
                append("\n\n")
            }
            append(s.chapterTitle.trim())
            append("\n\n")
            val body = s.content.replace("\r\n", "\n").replace('\r', '\n').trim()
            if (body.isNotEmpty()) {
                append(body)
                append('\n')
            }
        }
    }

    /** 导出文件名：`书名-全书-yyyyMMdd.txt`，做不了文件名的字符换成空格。 */
    fun fileName(bookTitle: String, now: Date = Date()): String {
        val clean = WorkspaceNovelWriter.sanitizeTitle(bookTitle).ifBlank { "作品" }
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(now)
        return "$clean-全书-$day.txt"
    }

    /** 写出导出文件并返回它；先清掉上一次导出的。失败抛异常，消息给人看。 */
    fun export(context: Context, repository: NovelRepository, workId: String): File {
        val work = repository.findWorkAny(workId) ?: throw IllegalArgumentException("找不到这本书")
        val sections = sectionsOf(work) { repository.readChapterContent(workId, it) }
        if (sections.isEmpty()) throw IllegalStateException("这本书还没有章节，没有可导出的内容")
        val dir = File(context.cacheDir, EXPORT_DIR)
        dir.listFiles()?.forEach { it.delete() }
        if (!dir.isDirectory && !dir.mkdirs()) throw IllegalStateException("没法创建导出目录")
        val title = work.title.ifBlank { work.id }
        val target = File(dir, fileName(title))
        NovelFileSafety.replaceText(target, buildText(title, sections))
        return target
    }
}
