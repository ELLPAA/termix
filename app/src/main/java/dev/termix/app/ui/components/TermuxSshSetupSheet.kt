package dev.termix.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.engine.TermuxBootstrapHelper
import dev.termix.app.model.ShellIntegrationStatus
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import dev.termix.app.model.SshKeyIdentity
import dev.termix.app.model.SshdConfigMode
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TermuxSshSetupSheet(
    isTermuxInstalled: Boolean,
    sshConfig: SshConnectionConfig,
    sshState: SshConnectionState,
    keyIdentity: SshKeyIdentity,
    pinnedHostKeys: Map<String, String>,
    runCommandFeedback: String?,
    theme: TerminalThemeProfile,
    onSaveConfig: (SshConnectionConfig) -> Unit,
    onConnect: (SshConnectionConfig) -> Unit,
    onDisconnect: () -> Unit,
    onApproveMismatchAndReconnect: (hostPort: String, newFingerprint: String) -> Unit,
    onCopyPublicKey: () -> Unit,
    onRegenerateKey: () -> Unit,
    onCopyCommandAndOpenTermux: (String) -> Unit,
    onAutoSetupRunCommand: (String) -> Unit,
    onReportRunCommandFeedback: (String) -> Unit,
    onCopyPropertiesHint: () -> Unit,
    shellIntegrationStatus: ShellIntegrationStatus = ShellIntegrationStatus.UNKNOWN,
    onInstallShellHook: () -> Unit = {},
    onUninstallShellHook: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val red = Color(theme.ansiColors[1])
    val yellow = Color(theme.ansiColors[3])

    var hostText by remember(sshConfig.host) { mutableStateOf(sshConfig.host) }
    var portText by remember(sshConfig.port) { mutableStateOf(sshConfig.port.toString()) }
    var userText by remember(sshConfig.username) { mutableStateOf(sshConfig.username) }
    var selectedMode by remember(sshConfig.sshdConfigMode) { mutableStateOf(sshConfig.sshdConfigMode) }
    var useTmux by remember(sshConfig.useTmuxSession) { mutableStateOf(sshConfig.useTmuxSession) }
    var autoReconnect by remember(sshConfig.autoReconnect) { mutableStateOf(sshConfig.autoReconnect) }

    var showPhantomTip by remember { mutableStateOf(false) }
    var showRegenConfirm by remember { mutableStateOf(false) }
    var highlightManualCopyFallback by remember { mutableStateOf(false) }

    val parsedPort = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 8022
    val draftConfig = SshConnectionConfig(
        host = hostText.trim().ifBlank { "127.0.0.1" },
        port = parsedPort,
        username = userText.trim().ifBlank { "termux" },
        sshdConfigMode = selectedMode,
        useTmuxSession = useTmux,
        autoReconnect = autoReconnect
    )

    val bootstrapCommand = remember(keyIdentity.publicKeyLine, parsedPort, selectedMode) {
        TermuxBootstrapHelper.buildBootstrapCommand(
            publicKeyLine = keyIdentity.publicKeyLine,
            port = parsedPort,
            mode = selectedMode
        )
    }

    val runCommandPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            highlightManualCopyFallback = false
            onAutoSetupRunCommand(bootstrapCommand)
        } else {
            highlightManualCopyFallback = true
            onReportRunCommandFeedback(
                "Termux RUN_COMMAND permission denied. Use 'Copy Setup Command & Open Termux' below."
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header + Termux detection status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Surface(
                        color = accent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier
                                .padding(8.dp)
                                .size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Termux SSH / PTY Bridge",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isTermuxInstalled) {
                                "com.termux detected on device"
                            } else {
                                "Termux not detected (Local /system/bin/sh Preview active)"
                            },
                            fontSize = 11.5.sp,
                            color = if (isTermuxInstalled) green else yellow
                        )
                    }
                }
            }

            // Connection Status Summary Card
            val (statusColor, statusTitle, statusSub) = when (sshState) {
                is SshConnectionState.Connected -> Triple(
                    green,
                    "Connected to ${sshState.host}:${sshState.port}",
                    "Host pin: ${sshState.hostFingerprint.take(28)}… • ${if (sshState.usingTmux) "tmux" else "login shell PTY"}"
                )
                is SshConnectionState.Connecting -> Triple(
                    yellow,
                    "Connecting to ${draftConfig.hostPort}…",
                    "Authenticating with Keystore ${keyIdentity.algorithmLabel} key"
                )
                is SshConnectionState.Reconnecting -> Triple(
                    yellow,
                    "Reconnecting (${sshState.attempt}/${sshState.maxAttempts})…",
                    sshState.reason
                )
                is SshConnectionState.HostKeyMismatch -> Triple(
                    red,
                    "HOST KEY MISMATCH WARNING (${sshState.hostPort})",
                    "Connection blocked by TOFU host-key pinning"
                )
                is SshConnectionState.Error -> Triple(
                    red,
                    "Connection Error",
                    sshState.message
                )
                is SshConnectionState.Disconnected -> Triple(
                    accent,
                    "Offline Preview Mode (/system/bin/sh)",
                    "Connect SSH to unlock full Termux packages, Python, Git, Node & vim"
                )
            }

            Surface(
                color = statusColor.copy(alpha = 0.11f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (sshState is SshConnectionState.Connecting || sshState is SshConnectionState.Reconnecting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = statusColor
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statusTitle,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor
                        )
                        Text(
                            text = statusSub,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Host-Key Mismatch explicit resolution panel
            if (sshState is SshConnectionState.HostKeyMismatch) {
                Surface(
                    color = red.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, red.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, null, tint = red, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "SSH Server Fingerprint Changed!",
                                fontWeight = FontWeight.Bold,
                                color = red,
                                fontSize = 13.5.sp
                            )
                        }
                        Text(
                            text = "This happens if you reinstalled Termux/openssh, or if another service is listening on ${sshState.hostPort}. Verify before trusting:",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Expected: ${sshState.expectedFingerprint}\nActual:   ${sshState.actualFingerprint}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onSaveConfig(draftConfig)
                                    onApproveMismatchAndReconnect(sshState.hostPort, sshState.actualFingerprint)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = red),
                                modifier = Modifier.testTag("ssh_trust_new_hostkey_btn")
                            ) {
                                Text("Trust New Key & Reconnect", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = onDisconnect) {
                                Text("Cancel", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Host / Port / Username / tmux options
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Connection Endpoint",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hostText,
                            onValueChange = { hostText = it },
                            label = { Text("Host") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.4f)
                                .testTag("ssh_host_input")
                        )
                        OutlinedTextField(
                            value = portText,
                            onValueChange = { portText = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .weight(0.8f)
                                .testTag("ssh_port_input")
                        )
                    }
                    OutlinedTextField(
                        value = userText,
                        onValueChange = { userText = it },
                        label = { Text("Username (optional — Termux sshd accepts current UID)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ssh_username_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Attach to tmux session (optional)", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "Off by default (clean login shell PTY); turn on to wrap in tmux",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = useTmux,
                            onCheckedChange = {
                                useTmux = it
                                onSaveConfig(draftConfig.copy(useTmuxSession = it))
                            },
                            modifier = Modifier.testTag("ssh_tmux_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-reconnect on drop", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "Re-attaches automatically to your Termux PTY session",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoReconnect,
                            onCheckedChange = {
                                autoReconnect = it
                                onSaveConfig(draftConfig.copy(autoReconnect = it))
                            }
                        )
                    }
                }
            }

            // LAN-Safe sshd Configuration Mode (PRESERVE_EXISTING first & default)
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, null, tint = accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "LAN-Safe sshd_config Mode",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    SshdConfigMode.entries.forEach { mode ->
                        val selected = selectedMode == mode
                        val itemBg = when {
                            selected && mode.isWarning -> yellow.copy(alpha = 0.12f)
                            selected -> accent.copy(alpha = 0.10f)
                            else -> Color.Transparent
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(itemBg)
                                .then(
                                    if (selected && mode.isWarning) {
                                        Modifier.border(0.8.dp, yellow.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                    } else Modifier
                                )
                                .clickable {
                                    selectedMode = mode
                                    onSaveConfig(draftConfig.copy(sshdConfigMode = mode))
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                .testTag("ssh_mode_${mode.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    selectedMode = mode
                                    onSaveConfig(draftConfig.copy(sshdConfigMode = mode))
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.title,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (mode.isWarning) yellow else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    mode.subtitle,
                                    fontSize = 11.sp,
                                    color = if (mode.isWarning) yellow.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // AndroidKeyStore Encrypted Ed25519 Key Card
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Key, null, tint = accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${keyIdentity.algorithmLabel} Identity (AndroidKeyStore AES-GCM)",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Icon(
                            Icons.Default.Lock,
                            "Encrypted at rest",
                            tint = if (keyIdentity.needsRegeneration) red else green,
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    if (keyIdentity.needsRegeneration) {
                        Surface(
                            color = red.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.8.dp, red.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = keyIdentity.recoveryReason ?: "Keystore key needs regeneration.",
                                    fontSize = 11.5.sp,
                                    color = red,
                                    fontWeight = FontWeight.Medium
                                )
                                Button(
                                    onClick = onRegenerateKey,
                                    colors = ButtonDefaults.buttonColors(containerColor = red),
                                    modifier = Modifier.testTag("ssh_recover_regen_key_btn")
                                ) {
                                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text("Regenerate Key Now", fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (keyIdentity.fingerprintSha256.isNotBlank()) {
                        Text(
                            text = keyIdentity.fingerprintSha256,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (keyIdentity.publicKeyLine.isNotBlank()) {
                        Text(
                            text = keyIdentity.publicKeyLine,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (pinnedHostKeys[draftConfig.hostPort] != null) {
                        Text(
                            text = "TOFU pinned host (${draftConfig.hostPort}): ${pinnedHostKeys[draftConfig.hostPort]}",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = green,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onCopyPublicKey,
                            enabled = keyIdentity.publicKeyLine.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy Public Key", fontSize = 11.5.sp)
                        }
                        TextButton(
                            onClick = { showRegenConfirm = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(Icons.Default.Refresh, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Regenerate Key", fontSize = 11.5.sp)
                        }
                    }
                }
            }

            // One-Line Termux Bootstrap Command + Setup Buttons
            val shouldHighlightFallback = highlightManualCopyFallback || runCommandFeedback != null
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "One-Step Termux Bootstrap",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .horizontalScroll(rememberScrollState())
                            .padding(8.dp)
                    ) {
                        Text(
                            text = bootstrapCommand,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Button(
                        onClick = { onCopyCommandAndOpenTermux(bootstrapCommand) },
                        colors = if (shouldHighlightFallback) {
                            ButtonDefaults.buttonColors(containerColor = yellow, contentColor = Color.Black)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (shouldHighlightFallback) {
                                    Modifier.border(1.5.dp, yellow, RoundedCornerShape(24.dp))
                                } else Modifier
                            )
                            .testTag("ssh_copy_open_termux_btn")
                    ) {
                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (shouldHighlightFallback) {
                                "Recommended: Copy Setup Command & Open Termux"
                            } else {
                                "Copy Setup Command & Open Termux"
                            },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (TermuxBootstrapHelper.hasRunCommandPermission(context)) {
                                highlightManualCopyFallback = false
                                onAutoSetupRunCommand(bootstrapCommand)
                            } else {
                                runCommandPermissionLauncher.launch(TermuxBootstrapHelper.PERMISSION_RUN_COMMAND)
                            }
                        },
                        enabled = isTermuxInstalled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ssh_run_command_btn")
                    ) {
                        Icon(Icons.Default.Bolt, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Auto-Setup via Termux:RUN_COMMAND", fontSize = 12.5.sp)
                    }

                    AnimatedVisibility(visible = runCommandFeedback != null) {
                        Surface(
                            color = yellow.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.75.dp, yellow.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = runCommandFeedback.orEmpty(),
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 10.sp,
                                    color = accent
                                )
                                TextButton(
                                    onClick = onCopyPropertiesHint,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text("Copy termux.properties line", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Consent-based OSC 133 Shell Block Capture Hook Card
            val isSshConnectedNow = sshState is SshConnectionState.Connected
            val (hookLabel, hookCol) = when (shellIntegrationStatus) {
                ShellIntegrationStatus.INSTALLED -> "Installed" to green
                ShellIntegrationStatus.PARTIALLY_INSTALLED -> "Partially Installed" to yellow
                ShellIntegrationStatus.NOT_INSTALLED -> "Not Installed" to yellow
                ShellIntegrationStatus.CHECKING -> "Checking…" to yellow
                ShellIntegrationStatus.INSTALLING -> "Installing…" to yellow
                ShellIntegrationStatus.ERROR -> "Error" to red
                ShellIntegrationStatus.UNKNOWN -> if (isSshConnectedNow) "Checking…" to yellow else "Connect SSH first" to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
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
                            text = "Block Capture Hook (OSC 133)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Surface(
                            color = hookCol.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = hookLabel,
                                color = hookCol,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "Consent-only Bash/Zsh hook (~/.config/termix/shell_integration.sh) for command block timing, exit codes, and error extraction.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (shellIntegrationStatus == ShellIntegrationStatus.INSTALLED) {
                            OutlinedButton(
                                onClick = onUninstallShellHook,
                                enabled = isSshConnectedNow,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Uninstall Hook", color = red, fontSize = 11.5.sp)
                            }
                        } else {
                            Button(
                                onClick = onInstallShellHook,
                                enabled = isSshConnectedNow && shellIntegrationStatus != ShellIntegrationStatus.INSTALLING,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                Text("Enable Block Capture (OSC 133)", fontSize = 11.5.sp)
                            }
                        }
                    }
                }
            }

            // Expandable Android 12-16 Phantom Process Killer Tip
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.7.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showPhantomTip = !showPhantomTip }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Info, null, tint = yellow, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Android 12–16 Phantom Process Killer Tip",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Icon(
                            imageVector = if (showPhantomTip) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle phantom process tip",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    AnimatedVisibility(visible = showPhantomTip) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "• If Termux sshd stops with 'signal 9' in background, Android's Phantom Process Killer terminated child processes (limit: 32 across apps).",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "• On Android 14+: open Settings -> Developer Options -> enable 'Disable child process restrictions'.",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "• Disable Battery Optimization for both Termux and TermiX; TermiX's active foreground service also keeps your session alive while switching apps.",
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

            // Connect / Disconnect / Local Preview Actions
            val isConnectedOrBusy = sshState is SshConnectionState.Connected ||
                sshState is SshConnectionState.Connecting ||
                sshState is SshConnectionState.Reconnecting
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isConnectedOrBusy) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("ssh_disconnect_button")
                    ) {
                        Icon(Icons.Default.LinkOff, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Disconnect SSH", fontSize = 13.sp)
                    }
                } else {
                    Button(
                        onClick = {
                            onSaveConfig(draftConfig)
                            onConnect(draftConfig)
                        },
                        enabled = !keyIdentity.needsRegeneration,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("ssh_connect_button")
                    ) {
                        Icon(Icons.Default.RocketLaunch, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Connect Termux SSH", fontSize = 13.sp)
                    }
                }
            }

            if (!isConnectedOrBusy) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Use Offline Preview (/system/bin/sh)", fontSize = 12.sp)
                }
            }
        }
    }

    if (showRegenConfirm) {
        AlertDialog(
            onDismissRequest = { showRegenConfirm = false },
            title = { Text("Regenerate SSH Key?") },
            text = {
                Text("This replaces your Keystore-encrypted ${keyIdentity.algorithmLabel} key. You will need to run the setup command in Termux again to authorize the new public key.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRegenConfirm = false
                        onRegenerateKey()
                    }
                ) {
                    Text("Regenerate")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRegenConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
