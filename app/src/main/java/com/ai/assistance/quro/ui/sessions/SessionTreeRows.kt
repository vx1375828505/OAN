package com.ai.assistance.quro.ui.sessions

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ai.assistance.quro.R
import com.ai.assistance.quro.agent.jobs.HelperRunner
import com.ai.assistance.quro.data.db.ChatSessionEntity

/**
 * [T-session-tree] 侧边栏会话树的行（设计参考 Codex Host 侧栏会话树，Compose 重写）。
 *
 * 顶层对话下面先是一条摘要/开关行；展开后是全部子代理会话，每级缩进 24dp（最多 3 级），
 * 左边一条肘形引导线。状态点只表达最高优先级：在跑（呼吸）> 未读（实心）> 无（虚线圈）。
 * 进出用 250ms 单调缓动，和分组展开一致。
 */
internal fun LazyListScope.sessionTreeRows(
    parent: ChatSessionEntity,
    index: Map<String, List<ChatSessionEntity>>,
    expanded: Boolean,
    running: Set<String>,
    unread: Set<String>,
    markers: Map<String, SessionReviewMarkers.Marker> = emptyMap(),
    selectedSessionId: String?,
    onToggle: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenReview: (String, SessionReviewMarkers.Target) -> Unit = { id, _ -> onOpen(id) },
) {
    if (index[parent.id].isNullOrEmpty()) return
    val summary = SessionTreeModel.summary(parent.id, index, running, unread)
    item(key = "tree_sum_${parent.id}") {
        Box(
            Modifier.animateItem(
                fadeInSpec = tween(250),
                fadeOutSpec = tween(250),
                placementSpec = tween(250),
            ),
        ) {
            TreeSummaryRow(
                summary = summary,
                review = SessionReviewMarkers.summary(parent.id, index, markers),
                expanded = expanded,
                onClick = onToggle,
            )
        }
    }
    if (!expanded) return
    SessionTreeModel.descendants(parent.id, index).forEach { row ->
        item(key = "tree_${row.session.id}") {
            Box(
                Modifier.animateItem(
                    fadeInSpec = tween(250),
                    fadeOutSpec = tween(250),
                    placementSpec = tween(250),
                ),
            ) {
                TreeChildRow(
                    row = row,
                    isRunning = row.session.id in running,
                    isUnread = row.session.id in unread,
                    marker = markers[row.session.id],
                    isSelected = row.session.id == selectedSessionId,
                    onClick = { onOpen(row.session.id) },
                    onChipClick = markers[row.session.id]?.primaryTarget?.let { t -> { onOpenReview(row.session.id, t) } },
                )
            }
        }
    }
}

private val TREE_INDENT = 24.dp
private val TREE_GUTTER = 28.dp
private val CHILD_ROW_HEIGHT = 44.dp

@Composable
private fun TreeSummaryRow(
    summary: SessionTreeModel.Summary,
    review: SessionReviewMarkers.Summary,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(250), label = "treeChevron")
    val parts = buildList {
        add(stringResource(R.string.session_tree_children, summary.total))
        if (summary.running > 0) add(stringResource(R.string.session_tree_running, summary.running))
        if (summary.unread > 0) add(stringResource(R.string.session_tree_unread, summary.unread))
        // 待审/待决定排在未读之后、但用强调色点单独提示（见下方圆点），不与未读混同。
        if (review.review > 0) add(stringResource(R.string.session_tree_review_count, review.review))
        if (review.decide > 0) add(stringResource(R.string.session_tree_decide_count, review.decide))
    }
    val label = if (expanded) stringResource(R.string.session_tree_collapse) else parts.joinToString(" · ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = TREE_GUTTER, end = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 8.dp),
    ) {
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp).rotate(angle),
        )
        Spacer(Modifier.width(6.dp))
        if (!expanded && summary.running > 0) {
            StatusDot(running = true, unread = false, size = 8.dp)
            Spacer(Modifier.width(6.dp))
        }
        if (!expanded && !review.isEmpty) {
            // 收起时后代有待审/待决定：强调色实心点，展开后落到具体子会话的胶囊上。
            Box(
                Modifier.size(8.dp).clip(CircleShape).background(
                    if (review.review > 0) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary,
                ),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TreeChildRow(
    row: SessionTreeModel.Row,
    isRunning: Boolean,
    isUnread: Boolean,
    marker: SessionReviewMarkers.Marker?,
    isSelected: Boolean,
    onClick: () -> Unit,
    onChipClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val lineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val title = row.session.title?.takeIf { it.isNotBlank() }
        ?.let { HelperRunner.stripChildSessionTitlePrefix(context, it) }
        ?: stringResource(R.string.session_tree_untitled)
    val time = android.text.format.DateUtils.getRelativeTimeSpanString(
        row.session.updatedAt,
        System.currentTimeMillis(),
        android.text.format.DateUtils.MINUTE_IN_MILLIS,
        android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
    val indent: Dp = TREE_GUTTER + TREE_INDENT * (row.indentLevels - 1)
    val markerContentDescription = when (marker?.kind) {
        SessionReviewMarkers.Kind.REVIEW ->
            stringResource(R.string.session_tree_review_cd, title, marker.reviewCount)
        SessionReviewMarkers.Kind.DECIDE ->
            stringResource(R.string.session_tree_decide_cd, title, marker.decideCount)
        null -> title
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(CHILD_ROW_HEIGHT)
            .padding(end = 16.dp)
            .drawBehind {
                // 肘形引导线：竖线从上沿下来，到行中间圆滑拐向右边；不是最后一个兄弟时竖线穿过整行。
                val stroke = 1.dp.toPx()
                val x = (indent - 12.dp).toPx() + 8.dp.toPx()
                val midY = size.height / 2f
                val r = 8.dp.toPx()
                val elbowEnd = x + 10.dp.toPx()
                val path = Path().apply {
                    moveTo(x, 0f)
                    lineTo(x, midY - r)
                    quadraticTo(x, midY, x + r, midY)
                    lineTo(elbowEnd, midY)
                }
                drawPath(path, lineColor, style = Stroke(width = stroke, cap = StrokeCap.Round))
                if (!row.isLast) {
                    drawLine(lineColor, Offset(x, midY), Offset(x, size.height), stroke)
                }
                // 祖先层还有后续兄弟时，把它们的竖线接着画下去
                row.lastFlags.dropLast(1).forEachIndexed { level, ancestorIsLast ->
                    if (!ancestorIsLast && level + 1 < row.indentLevels) {
                        val ax = (TREE_GUTTER + TREE_INDENT * level - 12.dp).toPx() + 8.dp.toPx()
                        drawLine(lineColor, Offset(ax, 0f), Offset(ax, size.height), stroke)
                    }
                }
            }
            .padding(start = indent + 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
            )
            .clickable(onClick = onClick)
            .semantics {
                if (marker != null) {
                    contentDescription = markerContentDescription
                }
            }
            .padding(horizontal = 8.dp),
    ) {
        StatusDot(running = isRunning, unread = isUnread, size = 10.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (marker != null) {
            Spacer(Modifier.width(8.dp))
            ReviewChip(marker, onChipClick)
        } else {
            Spacer(Modifier.width(8.dp))
            Text(
                text = time,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * 「待你审核 / 待你决定」胶囊。审核用 tertiary（暖色强调）、决定用 primary 容器色，
 * 深浅色都走主题色；文字不缩略，小屏时先让标题省略、时间让位。
 * 胶囊单独可点，定位到原审核卡（requestId/toolCallId）；整行其余区域普通打开会话。
 */
@Composable
private fun ReviewChip(marker: SessionReviewMarkers.Marker, onClick: (() -> Unit)? = null) {
    val isReview = marker.kind == SessionReviewMarkers.Kind.REVIEW
    val container = if (isReview) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val content = if (isReview) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val label = stringResource(
        if (isReview) R.string.session_tree_review else R.string.session_tree_decide,
    )
    val count = if (isReview) marker.reviewCount else marker.decideCount
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(container)
            // 胶囊单独可点：按 requestId/toolCallId 定位原审核卡；
            // 行其余区域仍是普通打开会话。
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = if (count > 1) "$label $count" else label,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            maxLines = 1,
        )
    }
}

/** 在跑：主色呼吸圆点；未读：主色实心点；其它：淡虚线圈。 */
@Composable
private fun StatusDot(running: Boolean, unread: Boolean, size: Dp) {
    val color = MaterialTheme.colorScheme.primary
    if (running) {
        val t = rememberInfiniteTransition(label = "treeDot")
        val pulse by t.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
            label = "treeDotPulse",
        )
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(size).clip(CircleShape)
                    .background(color.copy(alpha = 0.25f * pulse)),
            )
            Box(Modifier.size(size * 0.55f).clip(CircleShape).background(color.copy(alpha = 0.6f + 0.4f * pulse)))
        }
    } else if (unread) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Box(Modifier.size(size * 0.6f).clip(CircleShape).background(color))
        }
    } else {
        val ring = MaterialTheme.colorScheme.outline
        Canvas(Modifier.size(size)) {
            drawCircle(
                color = ring,
                radius = this.size.minDimension / 2f - 1.dp.toPx(),
                style = Stroke(
                    width = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx())),
                ),
            )
        }
    }
}
