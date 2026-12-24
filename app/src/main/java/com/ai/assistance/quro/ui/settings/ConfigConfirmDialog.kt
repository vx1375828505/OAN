package com.ai.assistance.quro.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.ai.assistance.quro.R
import com.ai.assistance.quro.config.ConfigRisk
import com.ai.assistance.quro.config.confirm.ConfigConfirmationGate
import com.ai.assistance.quro.config.confirm.PendingConfigChange
import com.ai.assistance.quro.config.confirm.PendingConfigChangeItem
import com.ai.assistance.quro.config.plan.ConfigChangeImpact
import com.ai.assistance.quro.config.plan.ConfigImpact
import com.ai.assistance.quro.ui.components.MinisTextButton

/**
 * Root-level confirmation dialog for every minis-config write.
 * Mounted in [com.ai.assistance.quro.MainActivity] so it shows over any
 * active screen. Bound to [ConfigConfirmationGate.pending].
 *
 * The pending set is applied or cancelled as a whole: Apply and Cancel
 * are the only actions. Per-row switches are gone so one approval cannot
 * be widened or narrowed after the plan was shown.
 */
@Composable
fun ConfigConfirmDialogHost() {
    val pending by ConfigConfirmationGate.pending.collectAsState()
    val change = pending ?: return
    // Fresh composition per request: callbacks captured by a previous
    // request's dialog are disposed with it, and every action below is
    // bound to this change's id in the gate.
    key(change.id) {
        ConfigConfirmDialog(change)
    }
}

@Composable
private fun ConfigConfirmDialog(change: PendingConfigChange) {
    val items = change.items
    val localize = rememberReadableLocalizer()
    val summaryLines = if (items.size > 1) configSummaryLines(items, localize) else emptyList()
    val impacts = ConfigChangeImpact.ofAll(items.map { it.path })

    AlertDialog(
        onDismissRequest = { ConfigConfirmationGate.userReject(change.id) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
        title = {
            Text(
                if (items.size > 1) {
                    stringResource(R.string.config_confirm_title_many, items.size)
                } else {
                    stringResource(R.string.config_confirm_title_one)
                },
            )
        },
        text = {
            Column {
                if (!change.caption.isNullOrEmpty()) {
                    Text(
                        text = change.caption,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                if (impacts.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.config_confirm_impact_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    impacts.forEach { impact ->
                        Text(
                            text = stringResource(impactLabel(impact)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (impact in ConfigChangeImpact.ELEVATED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        ConfirmRow(item = item, localize = localize)
                    }
                    if (summaryLines.isNotEmpty()) {
                        item(key = "readable-summary") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.config_audit_summary_header),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                summaryLines.forEach { line ->
                                    Row(verticalAlignment = Alignment.Top) {
                                        Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Spacer(Modifier.width(8.dp))
                                        Text(text = line, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            MinisTextButton(
                onClick = {
                    ConfigConfirmationGate.userApprove(
                        change.id,
                        items.map { it.copy(isApproved = true) },
                    )
                },
                enabled = items.isNotEmpty(),
            ) {
                Text(stringResource(R.string.config_confirm_apply))
            }
        },
        dismissButton = {
            MinisTextButton(onClick = { ConfigConfirmationGate.userReject(change.id) }) {
                Text(stringResource(R.string.config_confirm_cancel))
            }
        },
    )
}

@Composable
private fun ConfirmRow(
    item: PendingConfigChangeItem,
    localize: (String) -> String?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(8.dp),
            )
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VerbBadge(item.verb)
            Spacer(Modifier.width(6.dp))
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            text = item.path,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.Top) {
            if (item.oldDisplay.isNotEmpty()) {
                Text(
                    text = item.oldDisplay,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            if (item.newDisplay.isNotEmpty()) {
                Text(
                    text = item.newDisplay,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = riskColor(item.risk),
                    maxLines = 2,
                )
            }
        }
        val readable = item.readable?.displayText(localize).orEmpty()
        if (readable.isNotEmpty()) {
            ConfigReadableDivider()
            Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 2.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp).height(14.dp).width(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = readable,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        when (item.risk) {
            ConfigRisk.DESTRUCTIVE -> RiskHint(
                text = stringResource(R.string.config_confirm_risk_destructive),
                color = MaterialTheme.colorScheme.error,
                icon = Icons.Filled.Warning,
            )
            ConfigRisk.SENSITIVE -> RiskHint(
                text = stringResource(R.string.config_confirm_risk_sensitive),
                color = Color(0xFFE65100),
                icon = Icons.Outlined.ErrorOutline,
            )
            else -> Unit
        }
    }
}

@Composable
private fun VerbBadge(verb: String) {
    val color = when (verb.lowercase()) {
        "remove", "delete" -> MaterialTheme.colorScheme.error
        "add", "create" -> Color(0xFF388E3C)
        "hide" -> MaterialTheme.colorScheme.outline
        "show" -> MaterialTheme.colorScheme.primary
        "revert" -> Color(0xFF8E5CD9)
        else -> MaterialTheme.colorScheme.primary
    }
    Box(
        modifier = Modifier
            .background(color, RoundedCornerShape(8.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = verb.uppercase(),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
            ),
            color = Color.White,
        )
    }
}

@Composable
private fun RiskHint(text: String, color: Color, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.height(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun riskColor(risk: ConfigRisk): Color = when (risk) {
    ConfigRisk.DESTRUCTIVE -> MaterialTheme.colorScheme.error
    ConfigRisk.SENSITIVE -> Color(0xFFE65100)
    ConfigRisk.NORMAL -> MaterialTheme.colorScheme.onSurface
}

private fun impactLabel(impact: ConfigImpact): Int = when (impact) {
    ConfigImpact.NETWORK -> R.string.config_confirm_impact_network
    ConfigImpact.CREDENTIALS -> R.string.config_confirm_impact_credentials
    ConfigImpact.TOOLS -> R.string.config_confirm_impact_tools
    ConfigImpact.PERMISSIONS -> R.string.config_confirm_impact_permissions
    ConfigImpact.MODELS -> R.string.config_confirm_impact_models
    ConfigImpact.ENVIRONMENT -> R.string.config_confirm_impact_environment
    ConfigImpact.MEMORY -> R.string.config_confirm_impact_memory
    ConfigImpact.APPEARANCE -> R.string.config_confirm_impact_appearance
}
