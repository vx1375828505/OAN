package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.NovelBookRules
import com.ai.assistance.quro.core.novel.NovelPacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [T-novel-packs] 写作插件包：列出全部题材包，每行一个「装上 / 卸下」。
 * 装卸都在 IO 线程做；结果（包括没覆盖、没挪走的文件）原样显示在对话框里。
 */
@Composable
fun NovelPacksDialog(
    projectDir: File,
    /** 这本书绑定的对话；为 null 时只装文件，技能等绑定对话时再打开。 */
    sessionId: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        installed = withContext(Dispatchers.IO) { NovelPacks.installed(projectDir).map { it.id }.toSet() }
    }
    LaunchedEffect(projectDir) { refresh() }

    fun act(pack: NovelPacks.Pack, install: Boolean) {
        busy = true
        error = null
        message = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val r = if (install) NovelPacks.install(projectDir, pack) else NovelPacks.uninstall(projectDir, pack)
                    if (install && sessionId != null) NovelPacks.applyToSession(context, projectDir, sessionId, listOf(pack))
                    // 快捷指令菜单在内存里缓存：装卸后立刻作废，下次打 / 就是新的。
                    sessionId?.let { NovelBookRules.invalidate(it); NovelBookRules.prefetch(context, it) }
                    r
                }
            }
            res.onSuccess { r ->
                message = r.message + if (install && sessionId == null) {
                    "\n" + context.getString(R.string.novel_packs_bind_hint)
                } else {
                    ""
                }
            }.onFailure { error = it.message ?: it.toString() }
            refresh()
            busy = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.novel_packs_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    stringResource(R.string.novel_packs_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                )
                NovelPacks.ALL.forEach { pack ->
                    val on = pack.id in installed
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(pack.name, style = MaterialTheme.typography.titleSmall, color = NovelTextPrimary)
                            Text(pack.summary, style = MaterialTheme.typography.bodySmall, color = NovelTextSecondary)
                        }
                        TextButton(enabled = !busy, onClick = { act(pack, install = !on) }) {
                            Text(
                                stringResource(if (on) R.string.novel_packs_uninstall else R.string.novel_packs_install),
                                color = if (on) NovelTextSecondary else NovelAccent,
                            )
                        }
                    }
                }
                message?.let {
                    Text(it, modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = NovelSuccess)
                }
                error?.let {
                    Text(it, modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = NovelDanger)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.novel_packs_done)) }
        },
    )
}
