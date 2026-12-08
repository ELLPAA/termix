package dev.termix.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.engine.MobileCommandSanitizer
import dev.termix.app.model.SshComposerMode
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily

@Composable
fun CommandComposerBar(
    mode: SshComposerMode,
    draftText: String,
    autoSanitize: Boolean,
    liveRemoteCwd: String,
    isBracketedPasteActive: Boolean,
    theme: TerminalThemeProfile,
    font: TerminalFont,
    onSelectMode: (SshComposerMode) -> Unit,
    onDraftChange: (String) -> Unit,
    onToggleAutoSanitize: () -> Unit,
    onInsertPayload: (String) -> Unit,
    onRunPayload: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val yellow = Color(theme.ansiColors[3])
    val red = Color(theme.ansiColors[1])
    val mono = font.toFontFamily()

    var bypassSanitizeOnce by remember(draftText) { mutableStateOf(false) }
    var dangerousCommandPending by remember { mutableStateOf<String?>(null) }

    val sanitizeResult = remember(draftText) {
        MobileCommandSanitizer.sanitize(draftText, preserveQuotedFarsi = true)
    }
    val effectivePayload = if (autoSanitize && !bypassSanitizeOnce) {
        sanitizeResult.sanitized
    } else {
        draftText
    }

    val compactCwd = remember(liveRemoteCwd) {
        val homePrefix = "/data/data/com.termux/files/home"
        if (liveRemoteCwd.startsWith(homePrefix)) {
            "~" + liveRemoteCwd.removePrefix(homePrefix)
        } else liveRemoteCwd
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        // Mode Toggle Strip + Live CWD
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ModePill(
                    label = "RAW PTY",
                    icon = Icons.Default.Keyboard,
                    selected = mode == SshComposerMode.RAW_PTY,
                    accent = accent,
                    onClick = { onSelectMode(SshComposerMode.RAW_PTY) },
                    modifier = Modifier.testTag("composer_mode_raw")
                )
                ModePill(
                    label = "COMPOSER",
                    icon = Icons.Default.EditNote,
                    selected = mode == SshComposerMode.COMPOSER,
                    accent = accent,
                    onClick = { onSelectMode(SshComposerMode.COMPOSER) },
                    modifier = Modifier.testTag("composer_mode_text")
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isBracketedPasteActive) {
                    Text(
                        text = "BRK",
                        color = green,
                        fontSize = 9.5.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = compactCwd,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontFamily = JetBrainsMonoFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(120.dp)
                )
            }
        }

        // Expandable Multi-Line Android IME Composer
        AnimatedVisibility(visible = mode == SshComposerMode.COMPOSER) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = onToggleAutoSanitize,
                            color = if (autoSanitize) green.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.border(
                                0.6.dp,
                                if (autoSanitize) green.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(7.dp)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.AutoFixHigh,
                                    null,
                                    tint = if (autoSanitize) green else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (autoSanitize) "Auto-fix ON" else "Auto-fix OFF",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (autoSanitize) green else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (sanitizeResult.wasModified && autoSanitize) {
                            val badgeText = if (bypassSanitizeOnce) {
                                "Sending RAW unmodified (tap to re-enable fix)"
                            } else {
                                "Auto-fixed: ${sanitizeResult.changes.take(3).joinToString(", ")}"
                            }
                            Surface(
                                onClick = { bypassSanitizeOnce = !bypassSanitizeOnce },
                                color = yellow.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(7.dp)
                            ) {
                                Text(
                                    text = badgeText,
                                    color = yellow,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = draftText,
                    onValueChange = onDraftChange,
                    placeholder = {
                        Text(
                            "Type or dictate command (Return adds newline; tap Run to execute)",
                            fontSize = 11.5.sp
                        )
                    },
                    textStyle = TextStyle(
                        fontFamily = mono,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    singleLine = false,
                    minLines = 1,
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        autoCorrectEnabled = true,
                        imeAction = ImeAction.Default
                    ),
                    trailingIcon = {
                        if (draftText.isNotEmpty()) {
                            IconButton(onClick = { onDraftChange("") }) {
                                Icon(Icons.Default.Close, "Clear composer", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("composer_multiline_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            if (effectivePayload.isNotEmpty()) {
                                onInsertPayload(effectivePayload)
                                onDraftChange("")
                            }
                        },
                        enabled = draftText.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .testTag("composer_insert_btn")
                    ) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Insert (no Enter)", fontSize = 11.5.sp)
                    }

                    Button(
                        onClick = {
                            if (effectivePayload.isNotBlank()) {
                                if (MobileCommandSanitizer.detectsDangerousPattern(effectivePayload)) {
                                    dangerousCommandPending = effectivePayload
                                } else {
                                    onRunPayload(effectivePayload)
                                    onDraftChange("")
                                }
                            }
                        },
                        enabled = draftText.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .testTag("composer_run_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Run", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    dangerousCommandPending?.let { pendingCmd ->
        AlertDialog(
            onDismissRequest = { dangerousCommandPending = null },
            icon = { Icon(Icons.Default.Warning, null, tint = red) },
            title = { Text("Confirm Potentially Destructive Command") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Composer detected a high-risk pattern (rm -rf, mkfs, dd, chmod -R 777, or curl|sh). Execute in Termux?",
                        fontSize = 12.5.sp
                    )
                    Surface(
                        color = red.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.8.dp, red.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                    ) {
                        Text(
                            text = pendingCmd,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            color = red,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        dangerousCommandPending = null
                        onRunPayload(pendingCmd)
                        onDraftChange("")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = red)
                ) {
                    Text("Execute Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = { dangerousCommandPending = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ModePill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .then(
                if (selected) Modifier.border(0.7.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                else Modifier
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(13.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
