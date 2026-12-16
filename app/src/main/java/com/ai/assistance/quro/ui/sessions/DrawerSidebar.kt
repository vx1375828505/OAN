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
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
 * [T-phone-home] 手机抽屉的头和脚（布局照 Codex Host 手机侧边栏：品牌行 → 几个大入口 →
 * 「会话」小标题 → 会话列表 → 底部设置）。只是外框，会话列表还是原来那份。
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
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.app_name),
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                networkBadges()
            }
            shellMenu()
            IconButton(onClick = onClose) {
                Icon(
                    GlassGlyphs.Sidebar,
                    contentDescription = stringResource(R.string.chat_hide_sidebar),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        DrawerNavRow(MinisIcons.SquareAndPencil, stringResource(R.string.new_chat), onNewChat)
        DrawerNavRow(Icons.Outlined.Search, stringResource(R.string.sessionlist_search_action), onSearch)
        DrawerNavRow(Icons.Outlined.Book, stringResource(R.string.drawer_bookshelf), onBookshelf)
        DrawerNavRow(Icons.Outlined.Forum, stringResource(R.string.drawer_group_chat), onGroupChat)
        DrawerNavRow(Icons.Outlined.Groups, stringResource(R.string.novel_collab_entry), onCollab)
        DrawerNavRow(
            Icons.Outlined.Schedule,
            stringResource(R.string.sessionlist_scheduled_tasks),
            onScheduled,
            trailing = scheduledCount?.takeIf { it > 0 }?.toString(),
        )
        Spacer(Modifier.height(14.dp))
        Text(
            stringResource(R.string.drawer_sessions),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp, bottom = 4.dp),
        )
    }
}

@Composable
internal fun DrawerSidebarFooter(showBadge: Boolean, onSettings: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 12.dp, end = 8.dp, bottom = 8.dp, top = 4.dp),
    ) {
        Box {
            DrawerNavRow(Icons.Outlined.Settings, stringResource(R.string.sessionlist_settings), onSettings)
            if (showBadge) {
                Box(
                    Modifier
                        .padding(start = 21.dp, top = 9.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun DrawerNavRow(icon: ImageVector, label: String, onClick: () -> Unit, trailing: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(trailing, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
