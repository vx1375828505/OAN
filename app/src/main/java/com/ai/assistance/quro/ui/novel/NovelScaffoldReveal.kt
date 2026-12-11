package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import java.io.File

/**
 * [T-novel-xuanzhi-2] 宣纸墨韵第二批 ⑤：新建书之后，把刚铺好的骨架（13 个文件 + 几个文件夹）
 * 一层一层展开给用户看——先顶层，再里层。让「软件替你把目录铺好了」这件事看得见。
 *
 * 只是展示：列表是建完书后从磁盘真读出来的（不是写死的清单），点「开始写」就关掉。
 */
internal data class ScaffoldEntry(
    val name: String,
    val depth: Int,
    val isDir: Boolean,
    /** 同一层里的第几个（决定同层内的错开）。 */
    val orderInLayer: Int,
)

/**
 * 读出这本书目录下的树，目录在前、文件在后、各自按名字排。读不到就返回空表（不弹对话框）。
 * 层数和条数都有上限，防止用户的目录里本来就有一大堆东西时对话框拖得很长。
 */
internal fun readScaffoldEntries(root: File, maxDepth: Int = 3, maxEntries: Int = 40): List<ScaffoldEntry> {
    val out = mutableListOf<ScaffoldEntry>()
    val perLayer = IntArray(maxDepth + 1)
    fun walk(dir: File, depth: Int) {
        if (depth > maxDepth || out.size >= maxEntries) return
        val children = dir.listFiles()
            ?.filterNot { it.name.startsWith(".") }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name }))
            .orEmpty()
        for (child in children) {
            if (out.size >= maxEntries) return
            out += ScaffoldEntry(child.name, depth, child.isDirectory, perLayer[depth]++)
            if (child.isDirectory) walk(child, depth + 1)
        }
    }
    runCatching { walk(root, 0) }
    return out
}

@Composable
internal fun NovelScaffoldRevealDialog(
    bookTitle: String,
    entries: List<ScaffoldEntry>,
    onDismiss: () -> Unit,
) {
    val fileCount = entries.count { !it.isDir }
    val dirCount = entries.count { it.isDir }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { NovelInkText(text = stringResource(R.string.novel_scaffold_reveal_title, bookTitle)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.novel_scaffold_reveal_body, fileCount, dirCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = NovelTextSecondary,
                )
                Spacer(Modifier.height(12.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    entries.forEach { entry ->
                        NovelLayerReveal(depth = entry.depth, order = entry.orderInLayer) {
                            ScaffoldRow(entry)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.novel_scaffold_reveal_ok), color = NovelAccent)
            }
        },
    )
}

@Composable
private fun ScaffoldRow(entry: ScaffoldEntry) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (entry.depth * 16).dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 文件夹一个朱砂方块，文件一个淡墨点：不靠图标库，哪台机器上都一样。
        Text(
            text = if (entry.isDir) "▪" else "·",
            style = MaterialTheme.typography.bodyMedium,
            color = if (entry.isDir) NovelAccent else NovelTextTertiary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = entry.name,
            style = MaterialTheme.typography.bodySmall,
            color = if (entry.isDir) NovelTextPrimary else NovelTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
