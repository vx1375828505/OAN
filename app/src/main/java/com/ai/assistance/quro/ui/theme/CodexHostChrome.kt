package com.ai.assistance.quro.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * [T-codex-host-mobile-ui] Unified mobile design tokens derived from Codex Host's
 * web-ui design platform (DESIGN.md, ConversationRoot, InputBar, MessageItem,
 * TurnProcessNodeView, and Modal CSS modules) — strictly OAO-branded with calm
 * neutral work surfaces, thin 48dp headers, 0.5dp hairlines, and 44dp+ touch targets.
 */
object CodexHostRadii {
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 10.dp
    val Lg = 14.dp
    val Xl = 18.dp
    val Panel = 22.dp
}

object CodexHostChrome {
    val TopBarHeight = 48.dp
    val HairlineThickness = 0.5.dp
    val RowMinHeight = 48.dp
    val CardHorizontalPadding = 16.dp
    val IconChipSize = 28.dp
    val IconGlyphSize = 16.dp

    @Composable
    @ReadOnlyComposable
    fun hairlineColor(): Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
}

/**
 * Thin 48dp Codex Host-style top bar without tabs or decorative chrome.
 * Seamless against the page background with an optional 0.5dp bottom hairline.
 */
@Composable
fun CodexHostTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    centerTitle: Boolean = false,
    titleSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    showHairline: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.background,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(CodexHostChrome.TopBarHeight)
                .padding(horizontal = 4.dp),
        ) {
            if (centerTitle) {
                if (navigationIcon != null) {
                    Box(
                        modifier = Modifier.align(Alignment.CenterStart),
                        contentAlignment = Alignment.Center,
                    ) { navigationIcon() }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = title,
                        fontSize = titleSize,
                        fontWeight = if (titleSize.value <= 15f) FontWeight.Medium else FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (actions != null) {
                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(CodexHostChrome.TopBarHeight),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (navigationIcon != null) {
                        navigationIcon()
                    } else {
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                    ) {
                        Text(
                            text = title,
                            fontSize = titleSize,
                            fontWeight = if (titleSize.value <= 15f) FontWeight.Medium else FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (actions != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions,
                        )
                    }
                }
            }
        }
        if (showHairline) {
            HorizontalDivider(
                thickness = CodexHostChrome.HairlineThickness,
                color = CodexHostChrome.hairlineColor(),
            )
        }
    }
}

/**
 * Calm inline role pill (4dp radius, neutral tint + hairline) for writing-group
 * speaker roles and member badges.
 */
@Composable
fun CodexHostRoleBadge(
    text: String,
    accent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val bg = if (accent) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    }
    val fg = if (accent) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = text,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = fg,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(CodexHostRadii.Xs))
            .background(bg)
            .border(
                CodexHostChrome.HairlineThickness,
                if (accent) fg.copy(alpha = 0.25f) else CodexHostChrome.hairlineColor(),
                RoundedCornerShape(CodexHostRadii.Xs),
            )
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * Entry shown inside an expanded [CodexHostRunProcessBar].
 */
data class RunProcessEntry(
    val id: String,
    val title: String,
    val roleLabel: String?,
    val statusText: String,
    val onOpenDetail: (() -> Unit)? = null,
)

/**
 * Expandable run-process disclosure bar modeled on Codex Host's TurnProcessNodeView:
 * compact 36dp+ disclosure header with breathing status dots, rotating chevron,
 * tabular count, and a subtle hairline-grouped breakdown of active runners.
 */
@Composable
fun CodexHostRunProcessBar(
    summaryText: String,
    countBadge: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    entries: List<RunProcessEntry>,
    openActionLabel: String,
    modifier: Modifier = Modifier,
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "runProcessChevron",
    )
    val pulse = rememberInfiniteTransition(label = "runProcessPulse")
    val shape = RoundedCornerShape(CodexHostRadii.Lg)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(CodexHostChrome.HairlineThickness, CodexHostChrome.hairlineColor(), shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { i ->
                val a by pulse.animateFloat(
                    initialValue = 0.25f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        tween(600, delayMillis = i * 180, easing = FastOutSlowInEasing),
                        RepeatMode.Reverse,
                    ),
                    label = "pulseDot$i",
                )
                Box(
                    Modifier
                        .padding(end = 3.dp)
                        .size(5.dp)
                        .alpha(a)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = summaryText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = countBadge,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation),
            )
        }

        AnimatedVisibility(
            visible = expanded && entries.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(
                    thickness = CodexHostChrome.HairlineThickness,
                    color = CodexHostChrome.hairlineColor(),
                )
                entries.forEachIndexed { idx, entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (entry.onOpenDetail != null) {
                                    Modifier.clickable(onClick = entry.onOpenDetail)
                                } else Modifier,
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = entry.title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!entry.roleLabel.isNullOrBlank()) {
                            CodexHostRoleBadge(text = entry.roleLabel)
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = entry.statusText,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        if (entry.onOpenDetail != null) {
                            Text(
                                text = openActionLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (idx < entries.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            thickness = CodexHostChrome.HairlineThickness,
                            color = CodexHostChrome.hairlineColor(),
                        )
                    }
                }
            }
        }
    }
}
