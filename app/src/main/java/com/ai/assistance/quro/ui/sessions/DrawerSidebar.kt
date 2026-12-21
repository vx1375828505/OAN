package com.ai.assistance.quro.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.ui.components.GlassGlyphs
import com.ai.assistance.quro.ui.components.MinisIcons

/**
 * [T-codex-host-mobile-ui] Extra sidebar navigation actions supplied by [ChatSplitScaffold].
 */
data class DrawerExtraActions(
    val onProjects: () -> Unit = {},
    val onMore: () -> Unit = {},
)

internal val LocalDrawerExtraActions = staticCompositionLocalOf { DrawerExtraActions() }

/**
 * [T-codex-host-mobile-ui] Canonical sidebar top-navigation order.
 *
 * Matches Codex Host mobile sidebar ergonomics while placing "Projects" near
 * the top, keeping existing top entries intact, and placing "More" directly
 * below "Scheduled tasks" (opening an independent card-based storage page
 * rather than expanding inline inside the sidebar).
 */
enum class DrawerNavItem {
    NEW_CHAT,
    PROJECTS,
    SEARCH,
    BOOKSHELF,
    GROUP_CHAT,
    COLLAB,
    SCHEDULED_TASKS,
    MORE,
}

object DrawerSidebarSpec {
    val topOrder: List<DrawerNavItem> = listOf(
        DrawerNavItem.NEW_CHAT,
        DrawerNavItem.PROJECTS,
        DrawerNavItem.SEARCH,
        DrawerNavItem.BOOKSHELF,
        DrawerNavItem.GROUP_CHAT,
        DrawerNavItem.COLLAB,
        DrawerNavItem.SCHEDULED_TASKS,
        DrawerNavItem.MORE,
    )
}

/**
 * [T-phone-home] 手机抽屉的头和脚（布局照 Codex Host 手机侧边栏：品牌行 → 顶部主入口 →
 * 「会话」小标题 → 下半部分会话列表 → 底部设置）。只是外框，会话列表还是原来那份。
 */
@Composable
internal fun DrawerSidebarHeader(
    networkBadges: @Composable () -> Unit,
    shellMenu: @Composable () -> Unit,
    scheduledCount: Int?,
    onClose: () -> Unit,
    onNewChat: () -> Unit,
    onSearch: () -> Unit,
    onBookshelf: () -> Unit,
    onCollab: () -> Unit,
    onGroupChat: () -> Unit,
    onScheduled: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val extra = LocalDrawerExtraActions.current
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.app_name),
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    letterSpacing = (-0.3).sp,
                    color = scheme.onBackground,
                )
                networkBadges()
            }
            shellMenu()
            IconButton(onClick = onClose) {
                Icon(
                    GlassGlyphs.Sidebar,
                    contentDescription = stringResource(R.string.chat_hide_sidebar),
                    modifier = Modifier.size(20.dp),
                    tint = scheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        DrawerSidebarSpec.topOrder.forEach { item ->
            when (item) {
                DrawerNavItem.NEW_CHAT -> DrawerNavRow(
                    icon = MinisIcons.SquareAndPencil,
                    label = stringResource(R.string.new_chat),
                    onClick = onNewChat,
                )
                DrawerNavItem.PROJECTS -> DrawerNavRow(
                    icon = Icons.Outlined.Folder,
                    label = stringResource(R.string.drawer_projects),
                    onClick = { onClose(); extra.onProjects() },
                )
                DrawerNavItem.SEARCH -> DrawerNavRow(
                    icon = Icons.Outlined.Search,
                    label = stringResource(R.string.sessionlist_search_action),
                    onClick = onSearch,
                )
                DrawerNavItem.BOOKSHELF -> DrawerNavRow(
                    icon = Icons.Outlined.Book,
                    label = stringResource(R.string.drawer_bookshelf),
                    onClick = onBookshelf,
                )
                DrawerNavItem.GROUP_CHAT -> DrawerNavRow(
                    icon = Icons.Outlined.Forum,
                    label = stringResource(R.string.drawer_group_chat),
                    onClick = onGroupChat,
                )
                DrawerNavItem.COLLAB -> DrawerNavRow(
                    icon = Icons.Outlined.Groups,
                    label = stringResource(R.string.novel_collab_entry),
                    onClick = onCollab,
                )
                DrawerNavItem.SCHEDULED_TASKS -> DrawerNavRow(
                    icon = Icons.Outlined.Schedule,
                    label = stringResource(R.string.sessionlist_scheduled_tasks),
                    onClick = onScheduled,
                    trailing = scheduledCount?.takeIf { it > 0 }?.toString(),
                )
                DrawerNavItem.MORE -> DrawerNavRow(
                    icon = Icons.Outlined.Apps,
                    label = stringResource(R.string.drawer_more),
                    onClick = { onClose(); extra.onMore() },
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.drawer_sessions),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
        )
    }
}

@Composable
internal fun DrawerSidebarFooter(showBadge: Boolean, onSettings: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 12.dp, end = 8.dp, bottom = 8.dp, top = 4.dp),
    ) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = scheme.outlineVariant.copy(alpha = 0.5f),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
        )
        Box {
            DrawerNavRow(Icons.Outlined.Settings, stringResource(R.string.sessionlist_settings), onSettings)
            if (showBadge) {
                Box(
                    Modifier
                        .padding(start = 21.dp, top = 9.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(scheme.primary),
                )
            }
        }
    }
}

@Composable
private fun DrawerNavRow(icon: ImageVector, label: String, onClick: () -> Unit, trailing: String? = null) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp), tint = scheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = scheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(trailing, fontSize = 12.sp, color = scheme.onSurfaceVariant)
        }
    }
}
