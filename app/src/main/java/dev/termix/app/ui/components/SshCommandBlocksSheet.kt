package dev.termix.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.model.ShellIntegrationStatus
import dev.termix.app.model.SshCommandBlock
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SshCommandBlocksSheet(
    blocks: List<SshCommandBlock>,
    shellIntegrationStatus: ShellIntegrationStatus,
    liveRemoteCwd: String,
    theme: TerminalThemeProfile,
    onInstallShellHook: () -> Unit,
    onUninstallShellHook: () -> Unit,
    onRefreshShellHookStatus: () -> Unit,
    onSourceHookInActiveShell: () -> Unit,
    onCopyOutput: (SshCommandBlock) -> Unit,
    onCopyErrorsOnly: (SshCommandBlock) -> Unit,
    onSaveToDownloads: (SshCommandBlock) -> Unit,
    onSaveToTermuxLogs: (SshCommandBlock) -> Unit,
    onStageErrorForAi: (SshCommandBlock) -> Unit,
    onCopyProblemLocation: (String) -> Unit,
    onClearBlocks: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val red = Color(theme.ansiColors[1])
    val yellow = Color(theme.ansiColors[3])

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Terminal, null, tint = accent)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "SSH Command Blocks (${blocks.size})",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "CWD: $liveRemoteCwd",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (blocks.isNotEmpty()) {
                    IconButton(onClick = onClearBlocks) {
                        Icon(Icons.Default.DeleteSweep, "Clear captured blocks")
                    }
                }
            }

            // Consent-based OSC 133 Shell Hook Card
            val (statusLabel, statusColor) = when (shellIntegrationStatus) {
                ShellIntegrationStatus.INSTALLED -> "Installed" to green
                ShellIntegrationStatus.PARTIALLY_INSTALLED -> "Partially Installed" to yellow
                ShellIntegrationStatus.NOT_INSTALLED -> "Not Installed" to yellow
                ShellIntegrationStatus.CHECKING -> "Checking…" to yellow
                ShellIntegrationStatus.INSTALLING -> "Installing…" to yellow
                ShellIntegrationStatus.ERROR -> "Check Failed" to red
                ShellIntegrationStatus.UNKNOWN -> "Unknown" to MaterialTheme.colorScheme.onSurfaceVariant
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "OSC 133 Block Capture Hook",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Surface(
                            color = statusColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = statusLabel,
                                color = statusColor,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Text(
                        text = "Writes ~/.config/termix/shell_integration.sh and adds 1 guarded source line in ~/.bashrc / ~/.zshrc. Captures command boundaries, exit codes, and live working directory without breaking vim/htop/tmux.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (shellIntegrationStatus == ShellIntegrationStatus.INSTALLED) {
                            OutlinedButton(
                                onClick = onSourceHookInActiveShell,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Activate in Shell", fontSize = 11.5.sp)
                            }
                            TextButton(
                                onClick = onUninstallShellHook,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .height(34.dp)
                                    .testTag("uninstall_osc133_btn")
                            ) {
                                Text("Uninstall", color = red, fontSize = 11.5.sp)
                            }
                        } else {
                            Button(
                                onClick = onInstallShellHook,
                                enabled = shellIntegrationStatus != ShellIntegrationStatus.INSTALLING,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .height(36.dp)
                                    .testTag("install_osc133_btn")
                            ) {
                                if (shellIntegrationStatus == ShellIntegrationStatus.INSTALLING) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = if (shellIntegrationStatus == ShellIntegrationStatus.PARTIALLY_INSTALLED) {
                                        "Repair Block Capture (OSC 133)"
                                    } else {
                                        "Enable Block Capture (OSC 133)"
                                    },
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                        IconButton(
                            onClick = onRefreshShellHookStatus,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Refresh, "Re-check OSC 133 status", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (blocks.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.CheckCircle, null, tint = accent, modifier = Modifier.size(28.dp))
                        Text(
                            text = "No captured SSH command blocks yet",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Install the OSC 133 hook above and run any command in Termux to inspect outputs, errors, and save .txt logs.",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val ordered = remember(blocks) { blocks.asReversed() }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(ordered, key = { it.id }) { block ->
                        SshCapturedBlockCard(
                            block = block,
                            accent = accent,
                            green = green,
                            red = red,
                            onCopyOutput = { onCopyOutput(block) },
                            onCopyErrors = { onCopyErrorsOnly(block) },
                            onSaveDownloads = { onSaveToDownloads(block) },
                            onSaveTermux = { onSaveToTermuxLogs(block) },
                            onStageForAi = { onStageErrorForAi(block) },
                            onCopyProblemLocation = onCopyProblemLocation
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SshCapturedBlockCard(
    block: SshCommandBlock,
    accent: Color,
    green: Color,
    red: Color,
    onCopyOutput: () -> Unit,
    onCopyErrors: () -> Unit,
    onSaveDownloads: () -> Unit,
    onSaveTermux: () -> Unit,
    onStageForAi: () -> Unit,
    onCopyProblemLocation: (String) -> Unit
) {
    val isFailure = block.exitCode != 0 || block.problems.isNotEmpty()
    val borderCol = if (isFailure) red.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant
    var expanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.8.dp, borderCol, RoundedCornerShape(12.dp))
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$ ${block.command}",
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                val badgeCol = if (block.exitCode == 0) green else red
                val durationLabel = if (block.durationMs >= 1000) {
                    String.format(Locale.US, "%.1fs", block.durationMs / 1000.0)
                } else "${block.durationMs}ms"

                Surface(
                    color = badgeCol.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (block.exitCode == 0) "✓ 0 • $durationLabel" else "✗ ${block.exitCode} • $durationLabel",
                        color = badgeCol,
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Text(
                text = "${block.workingDir} • ${block.plainText.lines().size} lines (${block.totalRawBytes} B)",
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Parsed file:line problems
            if (block.problems.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    block.problems.forEach { prob ->
                        Surface(
                            onClick = { onCopyProblemLocation(prob.locationLabel) },
                            color = red.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier.border(0.6.dp, red.copy(alpha = 0.4f), RoundedCornerShape(7.dp))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.ErrorOutline, null, tint = red, modifier = Modifier.size(12.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "${prob.locationLabel} • ${prob.message.take(34)}",
                                    color = red,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            if (block.plainText.isNotBlank()) {
                val preview = remember(block.plainText, expanded) {
                    val lines = block.plainText.lines()
                    if (expanded || lines.size <= 6) block.plainText
                    else (lines.take(3) + "⋯ (${lines.size - 6} lines hidden) ⋯" + lines.takeLast(3)).joinToString("\n")
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                        .padding(8.dp)
                ) {
                    Text(
                        text = preview,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (block.plainText.lines().size > 6) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Text(if (expanded) "Collapse output" else "Expand full block", fontSize = 10.5.sp)
                    }
                }
            }

            if (block.savedDownloadsPath != null || block.savedSftpPath != null) {
                Text(
                    text = listOfNotNull(
                        block.savedDownloadsPath?.let { "Downloads: $it" },
                        block.savedSftpPath?.let { "Termux: $it" }
                    ).joinToString(" | "),
                    color = green,
                    fontSize = 10.sp,
                    fontFamily = JetBrainsMonoFontFamily
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyOutput,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy Output", fontSize = 11.sp)
                }

                if (isFailure) {
                    OutlinedButton(
                        onClick = onCopyErrors,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.ErrorOutline, null, tint = red, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Errors", color = red, fontSize = 11.sp)
                    }
                }

                OutlinedButton(
                    onClick = onSaveDownloads,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.Download, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save .txt", fontSize = 11.sp)
                }

                OutlinedButton(
                    onClick = onSaveTermux,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("~/termix-logs", fontSize = 11.sp)
                }

                Button(
                    onClick = onStageForAi,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isFailure) red else accent
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stage for AI", fontSize = 11.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StagedAiErrorSheet(
    draftText: String,
    theme: TerminalThemeProfile,
    onCopyRedacted: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(theme.accentColor)
    val red = Color(theme.ansiColors[1])
    val redacted = remember(draftText) { SecretRedactor.redact(draftText) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, tint = red)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Staged for AI Bridge",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (redacted.redactionCount > 0) {
                            "Masked ${redacted.redactionCount} secret(s) automatically"
                        } else {
                            "Secret-checked error bundle ready to paste into AI"
                        },
                        fontSize = 11.5.sp,
                        color = accent
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(10.dp))
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(10.dp)
            ) {
                Text(
                    text = redacted.redactedText,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Close")
                }
                Button(
                    onClick = { onCopyRedacted(redacted.redactedText) },
                    modifier = Modifier.weight(1.5f)
                ) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Redacted Error")
                }
            }
        }
    }
}
