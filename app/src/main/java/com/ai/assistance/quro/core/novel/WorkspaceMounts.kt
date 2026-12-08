package com.ai.assistance.quro.core.novel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * [T-novel-workspace-truth] 从挂载配置里取出可用的工作区根目录。
 *
 * ## 为什么不直接用 `MinisApp.mountedFoldersStore`
 * 那个单例是 `lateinit`，由 App 启动流程装配；`NovelRepository` 在界面里被 `remember` 出来，
 * 时机上可能早于它初始化，取一次就崩一次。这里改成**直接读那份配置文件**：
 * `MountedFoldersStore` 在构造时就同步 `loadFromDisk()`，两者读的是同一个文件，
 * 内容一致，而读文件这件事没有初始化顺序问题。
 *
 * 代价是这里重复了一遍 JSON 解析。重复的是"读"，不是"写"——写仍只有 MountedFoldersStore 一处，
 * 所以不会出现两份数据。真要给写也开第二个入口，那才是问题。
 *
 * ## 只返回真能用的
 * `resolvedHostPath` 为空（Drive/Dropbox 这类没有 POSIX 路径的提供方）、目录不存在、
 * 都不是目录——全部丢掉。宁可少列一本书，也不要拿一个打不开的路径去建 UI。
 */
object WorkspaceMounts {

    /** 与 [com.ai.assistance.quro.data.MountedFoldersStore] 的落盘位置同一处。 */
    private const val CONFIG_REL = "minis-config/mounted-folders.json"

    /** 读挂载配置，返回可访问的工作区根目录（顺序保持配置里的顺序）。 */
    fun roots(context: Context): List<File> =
        rootsFromFile(File(context.filesDir, CONFIG_REL))

    /** 纯函数版，给单测用——不碰 Android。 */
    fun rootsFromFile(storeFile: File): List<File> {
        if (!storeFile.isFile) return emptyList()
        val text = runCatching { storeFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        if (text.isBlank()) return emptyList()
        return runCatching {
            // MountedFoldersStore 落盘的是 `JSON.encodeToString(List<Entry>)`——
            // **顶层就是数组**，不是 {"entries": [...]}。按对象去取 entries 会永远拿到 null，
            // 于是整个工作区读取静默返回空表：不报错、不崩溃，只是什么都不显示。
            // 对象形态也一并兼容，将来存储格式改成带版本号的外壳时不至于突然失灵。
            val arr: JSONArray = if (text.trimStart().startsWith("[")) {
                JSONArray(text)
            } else {
                JSONObject(text).optJSONArray("entries") ?: JSONArray()
            }
            (0 until arr.length())
                .mapNotNull { i -> arr.optJSONObject(i) }
                .mapNotNull { it.optString("resolvedHostPath").trim().ifBlank { null } }
                .map(::File)
                .filter { it.isDirectory }
        }.getOrDefault(emptyList())
    }
}
