package com.ai.assistance.quro.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.core.novel.handoff.HandoffPack
import com.ai.assistance.quro.ui.theme.ChatColors

/**
 * [T-novel-handoff] 交接分割线（照 Codex Host 的交接分割条）：居中一行
 * 「从「源标题」接手 · A → B」，点开能看交接包内容、回到源对话。
 */
@Composable
internal fun HandoffDivider(
    marker: HandoffPack.Marker,
    onOpenSource: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable(marker.sourceSessionId) { mutableStateOf(false) }
    val line = ChatColors.tertiaryText.copy(alpha = 0.35f)
    Column(modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f).height(0.5.dp).background(line))
            Text(
                stringResource(R.string.handoff_divider, marker.sourceTitle, marker.fromModel, marker.toModel),
                fontSize = 12.sp,
                color = ChatColors.secondaryText,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(3f, fill = false),
            )
            Box(Modifier.weight(1f).height(0.5.dp).background(line))
        }
        AnimatedVisibility(visible = open) {
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(shape)
                    .background(ChatColors.secondaryBg)
                    .border(0.5.dp, line, shape)
                    .padding(12.dp),
            ) {
                Text(
                    stringResource(R.string.handoff_turns, marker.totalTurns, marker.upto),
                    fontSize = 12.sp,
                    color = ChatColors.tertiaryText,
                )
                Text(
                    marker.body,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = ChatColors.secondaryText,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                )
                if (onOpenSource != null) {
                    TextButton(onClick = { onOpenSource(marker.sourceSessionId) }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.handoff_open_source), color = ChatColors.link)
                    }
                }
            }
        }
    }
}
