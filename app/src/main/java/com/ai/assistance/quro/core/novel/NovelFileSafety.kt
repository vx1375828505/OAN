package com.ai.assistance.quro.core.novel

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * [T-audit] 写书文件的两条底线，所有小说相关的落盘都走这里：
 *
 * 1. [replaceText]：先写同目录临时文件并刷盘，再一步换名顶替原文件。
 *    任何一步失败，原文件都还在（旧写法是「先删原文件再换名」，换名失败就两头都丢）。
 * 2. [isInside]：按真实路径判断文件在不在某个目录里，挡住 `../` 和软链接跳出书目录。
 */
object NovelFileSafety {

    /**
     * 原子替换 [target] 的内容。失败抛 [IOException]，原文件保持原样。
     * 临时文件名带纳秒，避免两次并发写互相踩同一个临时文件。
     */
    @Throws(IOException::class)
    fun replaceText(target: File, content: String) {
        val dir = target.absoluteFile.parentFile ?: throw IOException("没有上级目录：${target.path}")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("无法创建目录：${dir.path}")
        }
        val tmp = File(dir, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            try {
                Files.move(
                    tmp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                // 个别文件系统（外置存储 / FUSE）不支持原子换名：退回普通替换，仍不先删原文件。
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException(e.message ?: e.toString(), e)
        }
    }

    /** [file] 的真实路径是否就是 [root] 或在 [root] 之下（解析 `..` 与软链接）。 */
    fun isInside(root: File, file: File): Boolean = runCatching {
        val r = root.canonicalFile
        val f = file.canonicalFile
        f == r || f.path.startsWith(r.path + File.separator)
    }.getOrDefault(false)

    /** 一个不会覆盖已有文件的名字：`名字.txt` 已存在就试 `名字_2.txt`、`名字_3.txt`…… */
    fun uniqueFile(dir: File, baseName: String, ext: String): File {
        var f = File(dir, "$baseName.$ext")
        var n = 2
        while (f.exists()) {
            f = File(dir, "${baseName}_$n.$ext")
            n++
        }
        return f
    }
}
