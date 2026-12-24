package com.ai.assistance.quro.ui.plugins

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ai.assistance.quro.R

/**
 * [T-oao-plugin-system] Compatibility inspection result dialog.
 *
 * Strictly enforces the two states specified by task 04:
 * - Header: top-left "×" close button + title ("Plugin Available" or "Plugin Unavailable").
 * - Body: plugin purpose summary (+ incompatibility reason when unavailable).
 * - Footer:
 *   - Available -> "Install this plugin?" with "Yes" / "No" buttons.
 *   - Unavailable -> NO footer install section and NO Yes/No buttons.
 */
@Composable
fun PluginCheckResultDialog(
    model: PluginDialogUiModel,
    onCloseOrDecline: () -> Unit,
    onConfirmInstall: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onCloseOrDecline,
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = scheme.surface,
            border = BorderStroke(0.5.dp, scheme.outlineVariant),
            tonalElevation = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (model.showTopLeftClose) {
                        IconButton(onClick = onCloseOrDecline) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.plugins_dialog_close_cd),
                                tint = scheme.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = model.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (model.isAvailable) scheme.onSurface else scheme.error,
                    )
                }

                HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Text(
                        text = model.descriptionBody,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    if (model.detailLines.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        model.detailLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }

                if (model.isAvailable && model.installQuestion != null && model.yesLabel != null && model.noLabel != null) {
                    HorizontalDivider(thickness = 0.5.dp, color = scheme.outlineVariant)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = model.installQuestion,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            OutlinedButton(
                                onClick = onCloseOrDecline,
                                enabled = !model.isInstalling,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(model.noLabel)
                            }
                            Button(
                                onClick = onConfirmInstall,
                                enabled = !model.isInstalling,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(model.yesLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}
