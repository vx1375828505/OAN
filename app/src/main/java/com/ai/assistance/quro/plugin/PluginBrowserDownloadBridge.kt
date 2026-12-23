package com.ai.assistance.quro.plugin

import com.ai.assistance.quro.browser.BrowserTabPool
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Collections

/**
 * [T-oao-plugin-system] Bridge between built-in browser completed downloads and
 * [PluginManager]'s dedicated pending directory.
 *
 * Only completed `.oaoplugin` files are ingested; downloads never auto-install or
 * auto-execute. Ready to be wired into `BrowserTabPool.finishDownload` or a collector
 * observing `BrowserTabPool.downloads` once Dot confirms the shared integration point.
 */
class PluginBrowserDownloadBridge(
    private val pluginManager: PluginManager,
) {
    private val handledDownloadIds: MutableSet<Long> =
        Collections.synchronizedSet(mutableSetOf())

    /** Process a single completed download file directly. */
    fun onDownloadFileCompleted(file: File?): PendingPluginItem? {
        if (file == null || !file.isFile) return null
        if (!PluginFormat.isSupportedFileName(file.name)) return null
        return pluginManager.ingestBrowserDownload(file)
    }

    /** Process a snapshot from [BrowserTabPool.downloads], deduplicating by entry id only after successful intake. */
    fun onDownloadEntriesUpdated(entries: List<BrowserTabPool.DownloadEntry>): List<PendingPluginItem> {
        val ingested = mutableListOf<PendingPluginItem>()
        for (entry in entries) {
            if (entry.state != BrowserTabPool.DownloadState.COMPLETED) continue
            if (!PluginFormat.isSupportedFileName(entry.filename)) continue
            if (entry.id in handledDownloadIds) continue
            val dest = entry.destination ?: continue
            if (!dest.isFile) continue
            val item = synchronized(handledDownloadIds) {
                if (entry.id in handledDownloadIds) {
                    null
                } else {
                    pluginManager.ingestBrowserDownload(dest)?.also {
                        handledDownloadIds.add(entry.id)
                    }
                }
            }
            if (item != null) {
                ingested += item
            }
        }
        return ingested
    }

    suspend fun collectFrom(downloads: StateFlow<List<BrowserTabPool.DownloadEntry>>) {
        downloads.collect { entries ->
            onDownloadEntriesUpdated(entries)
        }
    }
}
