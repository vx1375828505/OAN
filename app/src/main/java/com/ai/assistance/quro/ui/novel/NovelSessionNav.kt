package com.ai.assistance.quro.ui.novel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.ai.assistance.quro.core.novel.NovelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [T-novel-session-binding] 聊天侧反向入口：点「小说工作台」时先看当前会话绑没绑作品。
 *
 * 绑了就直接进那本作品的章节页，没绑（或读失败）才落到作品列表——避免用户从聊天点进去
 * 还要自己在一堆作品里找刚才聊的那本。读索引放在 IO 线程，不在主线程碰文件。
 */
@Composable
fun rememberNovelWorkspaceClick(
    sessionId: String?,
    onOpenWork: (String) -> Unit,
    onOpenList: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember(context) { NovelRepository.fromContext(context) }
    return remember(sessionId, repository) {
        {
            val sid = sessionId
            if (sid.isNullOrBlank()) {
                onOpenList()
            } else {
                scope.launch {
                    val work = runCatching {
                        withContext(Dispatchers.IO) { repository.findWorkBySession(sid) }
                    }.getOrNull()
                    if (work != null) onOpenWork(work.id) else onOpenList()
                }
            }
            Unit
        }
    }
}