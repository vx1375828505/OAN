package com.ai.assistance.quro.ui.more

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.ui.settings.SettingsScaffold

/**
 * [T-codex-host-mobile-ui] Independent card-based "More" storage page.
 *
 * Reached from the sidebar "More" entry directly below "Scheduled tasks".
 * Houses "Novel writing" and "Relationship graph" moved out of Settings so
 * the sidebar stays uncluttered and Settings no longer duplicates them.
 */
enum class MoreToolEntry {
    NOVEL_WRITING,
    RELATION_GRAPH,
}

object MoreToolsCatalog {
    val entries: List<MoreToolEntry> = listOf(
        MoreToolEntry.NOVEL_WRITING,
        MoreToolEntry.RELATION_GRAPH,
    )
}

@Composable
fun MoreToolsScreen(
    onBack: () -> Unit,
    onOpenNovelWriting: () -> Unit,
    onOpenRelationGraph: () -> Unit,
    pluginManager: com.ai.assistance.quro.plugin.PluginManager? = null,
    onOpenPlugin: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    SettingsScaffold(
        title = stringResource(R.string.more_tools_title),
        onBack = onBack,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.more_tools_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            )

            MoreToolsCatalog.entries.forEach { entry ->
                when (entry) {
                    MoreToolEntry.NOVEL_WRITING -> MoreToolRow(
                        icon = Icons.Outlined.Book,
                        title = stringResource(R.string.more_tools_novel_writing_title),
                        description = stringResource(R.string.more_tools_novel_writing_desc),
                        onClick = onOpenNovelWriting,
                    )
                    MoreToolEntry.RELATION_GRAPH -> MoreToolRow(
                        icon = Icons.Outlined.GraphicEq,
                        title = stringResource(R.string.more_tools_relation_graph_title),
                        description = stringResource(R.string.more_tools_relation_graph_desc),
                        onClick = onOpenRelationGraph,
                    )
                }
            }

            if (pluginManager != null) {
                com.ai.assistance.quro.ui.plugins.MoreToolsInstalledPluginsSection(
                    pluginManager = pluginManager,
                    onOpenPlugin = onOpenPlugin,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MoreToolRow(
    icon: ImageVector,
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // [T-ui-rework] More page rows are full-width, not storage cards.
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 4.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = description,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(20.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 36.dp)
                .height(0.5.dp)
                .background(scheme.outlineVariant.copy(alpha = 0.5f)),
        )
    }
}
