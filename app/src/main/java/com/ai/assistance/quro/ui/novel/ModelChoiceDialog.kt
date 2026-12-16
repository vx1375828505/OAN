package com.ai.assistance.quro.ui.novel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.room.RoomModelChoice
import com.ai.assistance.quro.core.novel.room.RoomRuntime
import com.ai.assistance.quro.ui.theme.ChatColors

/**
 * [T-novel-room-model] 选一个模型：群聊成员换模型、换模型接着写都用这个。
 * [showFollowDefault] 时第一行是「跟随默认」（选它回调 null）。
 */
@Composable
internal fun ModelChoiceDialog(
    title: String,
    showFollowDefault: Boolean,
    current: String?,
    models: List<RoomRuntime.ModelOption>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    footer: String? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ChatColors.background,
        title = { Text(title) },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (footer != null) {
                    Text(footer, fontSize = 13.sp, color = ChatColors.secondaryText, modifier = Modifier.padding(bottom = 8.dp))
                }
                val ids = models.map { it.entryId }
                if (showFollowDefault) {
                    ModelChoiceRow(
                        title = stringResource(R.string.room_model_default),
                        subtitle = stringResource(R.string.room_model_default_hint),
                        selected = current == null || RoomModelChoice.isMissing(current, ids),
                        onClick = { onPick(null) },
                    )
                }
                for (opt in models) {
                    ModelChoiceRow(
                        title = opt.name,
                        subtitle = opt.provider,
                        selected = opt.entryId == current,
                        onClick = { onPick(opt.entryId) },
                    )
                }
                if (models.isEmpty()) {
                    Text(stringResource(R.string.room_model_none), fontSize = 13.sp, color = ChatColors.secondaryText)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun ModelChoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 15.sp,
                color = if (selected) ChatColors.link else ChatColors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(subtitle, fontSize = 12.sp, color = ChatColors.tertiaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (selected) Icon(Icons.Outlined.Check, null, tint = ChatColors.link)
    }
}
