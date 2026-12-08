package dev.termix.app.ui.components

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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import dev.termix.app.engine.MobileCommandSanitizer
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.AiBridgeTab
import dev.termix.app.model.AiUndoBatch
import dev.termix.app.model.BridgeParseResult
import dev.termix.app.model.DiffLineKind
import dev.termix.app.model.NonceValidationStatus
import dev.termix.app.model.PackedAiBundle
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.ProjectCandidateFile
import dev.termix.app.model.SshCommandBlock
import dev.termix.app.model.StagedFilePatch
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.model.UndoConflictCheck
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

data class AiBridgeUiState(
    val activeTab: AiBridgeTab = AiBridgeTab.PACK_SHARE,
    val projectRoot: String = "",
    val isScanning: Boolean = false,
    val isGitRepo: Boolean = false,
    val aiIgnoreRulesCount: Int = 0,
    val candidateFiles: List<ProjectCandidateFile> = emptyList(),
    val selectedFiles: Set<String> = emptySet(),
    val fileFilterQuery: String = "",
    val taskInstruction: String = "",
    val includeGitDiff: Boolean = false,
    val attachedBlock: SshCommandBlock? = null,
    val isPacking: Boolean = false,
    val packedBundle: PackedAiBundle? = null,
    val activeSession: AiBridgeSession? = null,
    val responseDraft: String = "",
    val parseResult: BridgeParseResult? = null,
    val stagedPatches: List<StagedFilePatch> = emptyList(),
    val isStagingDiff: Boolean = false,
    val isApplyingPatch: Boolean = false,
    val allowStaleOverride: Boolean = false,
    val testCommandDraft: String = "",
    val undoStack: List<AiUndoBatch> = emptyList(),
    val pendingUndoConflict: UndoConflictCheck? = null,
    val statusBanner: String? = null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiBridgeSheet(
    uiState: AiBridgeUiState,
    liveRemoteCwd: String,
    isSshConnected: Boolean,
    latestBlock: SshCommandBlock?,
    theme: TerminalThemeProfile,
    onSelectTab: (AiBridgeTab) -> Unit,
    onUpdateProjectRoot: (String) -> Unit,
    onScanProject: () -> Unit,
    onUpdateFileFilter: (String) -> Unit,
    onToggleFileSelection: (String) -> Unit,
    onSelectAllTracked: () -> Unit,
    onSelectErrorFiles: () -> Unit,
    onClearFileSelection: () -> Unit,
    onUpdateTaskInstruction: (String) -> Unit,
    onToggleIncludeGitDiff: (Boolean) -> Unit,
    onToggleAttachedBlock: (SshCommandBlock?) -> Unit,
    onPackContext: () -> Unit,
    onCopyPrompt: () -> Unit,
    onSharePrompt: (Boolean) -> Unit,
    onPasteFromClipboard: () -> Unit,
    onUpdateResponseDraft: (String) -> Unit,
    onRevalidatePatches: () -> Unit,
    onTogglePatchSelection: (String) -> Unit,
    onToggleAllowStaleOverride: (Boolean) -> Unit,
    onApplySelectedPatches: () -> Unit,
    onRequestUndoLastBatch: () -> Unit,
    onConfirmUndoWithConflicts: () -> Unit,
    onDismissUndoConflict: () -> Unit,
    onUpdateTestCommand: (String) -> Unit,
    onRunTestCommand: () -> Unit,
    onPackLatestResultForAi: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val red = Color(theme.ansiColors[1])
    val yellow = Color(theme.ansiColors[3])
    val cyan = Color(theme.ansiColors[6])

    var showRedactedPreviewDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = accent)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "AI Coding Bridge",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val sessionLabel = uiState.activeSession?.let {
                            "Active session: ${it.nonce} • ${it.fileSnapshots.size} snapshot(s)"
                        } ?: "Zero-key bridge for any AI app (SFTP atomic diff)"
                        Text(
                            text = sessionLabel,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (uiState.undoStack.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onRequestUndoLastBatch,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .testTag("ai_bridge_undo_top_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, tint = yellow, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Undo (${uiState.undoStack.size})", fontSize = 11.sp, color = yellow)
                    }
                }
            }

            if (!isSshConnected) {
                Surface(
                    color = yellow.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(0.75.dp, yellow.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.WarningAmber, contentDescription = null, tint = yellow, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Connect Termux SSH to scan project files and apply atomic SFTP patches.",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            uiState.statusBanner?.let { banner ->
                Surface(
                    color = accent.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = banner,
                        fontSize = 11.5.sp,
                        color = accent,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            PrimaryTabRow(selectedTabIndex = uiState.activeTab.ordinal) {
                AiBridgeTab.entries.forEach { tab ->
                    val badgeSuffix = when (tab) {
                        AiBridgeTab.PACK_SHARE -> if (uiState.selectedFiles.isNotEmpty()) " (${uiState.selectedFiles.size})" else ""
                        AiBridgeTab.REVIEW_APPLY -> if (uiState.stagedPatches.isNotEmpty()) " (${uiState.stagedPatches.size})" else ""
                        AiBridgeTab.VERIFY_TEST -> ""
                    }
                    Tab(
                        selected = uiState.activeTab == tab,
                        onClick = { onSelectTab(tab) },
                        text = {
                            Text(
                                text = tab.title + badgeSuffix,
                                fontSize = 12.sp,
                                fontWeight = if (uiState.activeTab == tab) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        modifier = Modifier.testTag("ai_bridge_tab_${tab.name.lowercase()}")
                    )
                }
            }

            when (uiState.activeTab) {
                AiBridgeTab.PACK_SHARE -> PackAndShareTab(
                    uiState = uiState,
                    liveRemoteCwd = liveRemoteCwd,
                    isSshConnected = isSshConnected,
                    latestBlock = latestBlock,
                    accent = accent,
                    green = green,
                    red = red,
                    yellow = yellow,
                    onUpdateProjectRoot = onUpdateProjectRoot,
                    onScanProject = onScanProject,
                    onUpdateFileFilter = onUpdateFileFilter,
                    onToggleFileSelection = onToggleFileSelection,
                    onSelectAllTracked = onSelectAllTracked,
                    onSelectErrorFiles = onSelectErrorFiles,
                    onClearFileSelection = onClearFileSelection,
                    onUpdateTaskInstruction = onUpdateTaskInstruction,
                    onToggleIncludeGitDiff = onToggleIncludeGitDiff,
                    onToggleAttachedBlock = onToggleAttachedBlock,
                    onPackContext = onPackContext,
                    onOpenPreview = { showRedactedPreviewDialog = true },
                    onCopyPrompt = onCopyPrompt,
                    onSharePrompt = onSharePrompt
                )

                AiBridgeTab.REVIEW_APPLY -> ReviewAndApplyTab(
                    uiState = uiState,
                    isSshConnected = isSshConnected,
                    accent = accent,
                    green = green,
                    red = red,
                    yellow = yellow,
                    cyan = cyan,
                    onPasteFromClipboard = onPasteFromClipboard,
                    onUpdateResponseDraft = onUpdateResponseDraft,
                    onRevalidatePatches = onRevalidatePatches,
                    onTogglePatchSelection = onTogglePatchSelection,
                    onToggleAllowStaleOverride = onToggleAllowStaleOverride,
                    onApplySelectedPatches = onApplySelectedPatches,
                    onRequestUndoLastBatch = onRequestUndoLastBatch
                )

                AiBridgeTab.VERIFY_TEST -> VerifyTestTab(
                    uiState = uiState,
                    isSshConnected = isSshConnected,
                    latestBlock = latestBlock,
                    accent = accent,
                    green = green,
                    red = red,
                    onUpdateTestCommand = onUpdateTestCommand,
                    onRunTestCommand = onRunTestCommand,
                    onPackLatestResultForAi = onPackLatestResultForAi
                )
            }
        }
    }

    if (showRedactedPreviewDialog && uiState.packedBundle != null) {
        val bundle = uiState.packedBundle
        AlertDialog(
            onDismissRequest = { showRedactedPreviewDialog = false },
            title = {
                Text(
                    text = "Redacted Bundle Preview (session=${bundle.session.nonce})",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${bundle.packedFileCount} file(s) • ${formatKb(bundle.utf8Bytes)} • ~${bundle.estimatedTokens} tokens • ${bundle.totalRedactions} secret(s) masked",
                        fontSize = 11.5.sp,
                        color = accent
                    )
                    if (bundle.skippedFiles.isNotEmpty()) {
                        Text(
                            text = "Skipped: ${bundle.skippedFiles.joinToString(", ")}",
                            fontSize = 10.5.sp,
                            color = yellow
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp)
                    ) {
                        Text(
                            text = bundle.promptText,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showRedactedPreviewDialog = false
                    onCopyPrompt()
                }) {
                    Text("Copy Prompt")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRedactedPreviewDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    uiState.pendingUndoConflict?.let { conflict ->
        AlertDialog(
            onDismissRequest = onDismissUndoConflict,
            icon = { Icon(Icons.Default.WarningAmber, contentDescription = null, tint = yellow) },
            title = { Text("Manual Edits Detected Since AI Patch") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "The following file(s) were edited after batch ${conflict.batch.batchId} was applied. Restoring the backup will overwrite those manual edits:",
                        fontSize = 12.5.sp
                    )
                    conflict.modifiedSincePatchFiles.forEach { file ->
                        Text(
                            text = "• $file",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.5.sp,
                            color = red
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = onConfirmUndoWithConflicts,
                    colors = ButtonDefaults.buttonColors(containerColor = red)
                ) {
                    Text("Overwrite & Restore Backup")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissUndoConflict) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun PackAndShareTab(
    uiState: AiBridgeUiState,
    liveRemoteCwd: String,
    isSshConnected: Boolean,
    latestBlock: SshCommandBlock?,
    accent: Color,
    green: Color,
    red: Color,
    yellow: Color,
    onUpdateProjectRoot: (String) -> Unit,
    onScanProject: () -> Unit,
    onUpdateFileFilter: (String) -> Unit,
    onToggleFileSelection: (String) -> Unit,
    onSelectAllTracked: () -> Unit,
    onSelectErrorFiles: () -> Unit,
    onClearFileSelection: () -> Unit,
    onUpdateTaskInstruction: (String) -> Unit,
    onToggleIncludeGitDiff: (Boolean) -> Unit,
    onToggleAttachedBlock: (SshCommandBlock?) -> Unit,
    onPackContext: () -> Unit,
    onOpenPreview: () -> Unit,
    onCopyPrompt: () -> Unit,
    onSharePrompt: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Project Root + Scan
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = uiState.projectRoot,
                onValueChange = onUpdateProjectRoot,
                label = { Text("Project Root (Termux)", fontSize = 11.sp) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                modifier = Modifier
                    .weight(1f)
                    .testTag("ai_bridge_project_root_input")
            )
            OutlinedButton(
                onClick = { onUpdateProjectRoot(liveRemoteCwd) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("CWD", fontSize = 11.sp)
            }
            Button(
                onClick = onScanProject,
                enabled = isSshConnected && !uiState.isScanning,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("ai_bridge_scan_btn")
            ) {
                if (uiState.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan", fontSize = 11.5.sp)
                }
            }
        }

        if (!uiState.isScanning && !uiState.isGitRepo && isTermuxHomeRoot(uiState.projectRoot)) {
            Surface(
                color = yellow.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, yellow.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .testTag("ai_bridge_home_dir_hint")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.WarningAmber, contentDescription = null, tint = yellow, modifier = Modifier.size(16.dp))
                    Text(
                        text = "Scanning Termux \$HOME. Select a project subfolder (e.g. ~/my-project) for focused context.",
                        fontSize = 11.sp,
                        color = yellow
                    )
                }
            }
        }

        // Task Input
        OutlinedTextField(
            value = uiState.taskInstruction,
            onValueChange = onUpdateTaskInstruction,
            label = { Text("Task / Bug Description for AI", fontSize = 11.sp) },
            placeholder = { Text("Describe what to implement or fix…", fontSize = 12.sp) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_bridge_task_input")
        )

        // Attached Block + Git Diff toggles
        val candidateBlock = uiState.attachedBlock ?: latestBlock
        if (candidateBlock != null) {
            val isAttached = uiState.attachedBlock != null
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        0.75.dp,
                        if (isAttached) accent.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(10.dp)
                    )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.AttachFile,
                        contentDescription = null,
                        tint = if (candidateBlock.exitCode != 0) red else accent,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isAttached) "Attached Command Output" else "Attach Latest Command Output",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "$ ${candidateBlock.command} (exit ${candidateBlock.exitCode})",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = isAttached,
                        onCheckedChange = { checked ->
                            onToggleAttachedBlock(if (checked) candidateBlock else null)
                        }
                    )
                }
            }
        }

        if (uiState.isGitRepo) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Include git diff (redacted)",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = uiState.includeGitDiff,
                    onCheckedChange = onToggleIncludeGitDiff
                )
            }
        }

        // File Picker Header + Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = false,
                onClick = onSelectAllTracked,
                label = { Text("Select All Tracked", fontSize = 11.sp) }
            )
            if (uiState.candidateFiles.any { it.isMentionedInError }) {
                FilterChip(
                    selected = false,
                    onClick = onSelectErrorFiles,
                    label = { Text("Auto-select Error Files", fontSize = 11.sp) }
                )
            }
            if (uiState.selectedFiles.isNotEmpty()) {
                FilterChip(
                    selected = false,
                    onClick = onClearFileSelection,
                    label = { Text("Clear (${uiState.selectedFiles.size})", fontSize = 11.sp) }
                )
            }
            if (uiState.aiIgnoreRulesCount > 0) {
                Surface(
                    color = green.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = ".aiignore (${uiState.aiIgnoreRulesCount})",
                        fontSize = 10.sp,
                        color = green,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (uiState.candidateFiles.isNotEmpty()) {
            OutlinedTextField(
                value = uiState.fileFilterQuery,
                onValueChange = onUpdateFileFilter,
                label = { Text("Filter ${uiState.candidateFiles.size} project files", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            val filtered = remember(uiState.candidateFiles, uiState.fileFilterQuery) {
                val q = uiState.fileFilterQuery.trim()
                if (q.isEmpty()) uiState.candidateFiles
                else uiState.candidateFiles.filter { it.relativePath.contains(q, ignoreCase = true) }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(175.dp)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    items(filtered, key = { it.relativePath }) { item ->
                        val isSelected = item.relativePath in uiState.selectedFiles
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !item.isBlockedSensitive) {
                                    onToggleFileSelection(item.relativePath)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (item.isBlockedSensitive) {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = "Blocked sensitive file",
                                    tint = red,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp)
                                        .size(16.dp)
                                )
                            } else {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { onToggleFileSelection(item.relativePath) },
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.relativePath,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 11.sp,
                                    color = if (item.isBlockedSensitive) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.isBlockedSensitive && item.sensitiveReason != null) {
                                    Text(
                                        text = "Locked • ${item.sensitiveReason}",
                                        fontSize = 9.5.sp,
                                        color = red
                                    )
                                } else if (item.isMentionedInError) {
                                    Text(
                                        text = "Mentioned in error",
                                        fontSize = 9.5.sp,
                                        color = yellow,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                } else if (item.isExcludedFromSelectAll && item.exclusionReason != null) {
                                    Text(
                                        text = "Skipped by Select All • ${item.exclusionReason}",
                                        fontSize = 9.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pack & Metrics Strip
        Button(
            onClick = onPackContext,
            enabled = isSshConnected && !uiState.isPacking &&
                (uiState.selectedFiles.isNotEmpty() || uiState.attachedBlock != null || uiState.taskInstruction.isNotBlank()),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("ai_bridge_pack_btn")
        ) {
            if (uiState.isPacking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(15.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(Modifier.width(8.dp))
                Text("Packing & Redacting Secrets…", fontSize = 12.5.sp)
            } else {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Build Redacted Context Pack", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        uiState.packedBundle?.let { bundle ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${formatKb(bundle.utf8Bytes)} • ~${bundle.estimatedTokens} tokens • ${bundle.totalRedactions} redacted",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = onOpenPreview,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Preview", fontSize = 11.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCopyPrompt,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .testTag("ai_bridge_copy_prompt_btn")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy", fontSize = 11.5.sp)
                        }
                        Button(
                            onClick = { onSharePrompt(false) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1.3f)
                                .heightIn(min = 44.dp)
                                .testTag("ai_bridge_share_app_btn")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Share to AI", fontSize = 11.5.sp)
                        }
                        OutlinedButton(
                            onClick = { onSharePrompt(true) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(0.9f)
                                .heightIn(min = 44.dp)
                        ) {
                            Text(".txt", fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewAndApplyTab(
    uiState: AiBridgeUiState,
    isSshConnected: Boolean,
    accent: Color,
    green: Color,
    red: Color,
    yellow: Color,
    cyan: Color,
    onPasteFromClipboard: () -> Unit,
    onUpdateResponseDraft: (String) -> Unit,
    onRevalidatePatches: () -> Unit,
    onTogglePatchSelection: (String) -> Unit,
    onToggleAllowStaleOverride: (Boolean) -> Unit,
    onApplySelectedPatches: () -> Unit,
    onRequestUndoLastBatch: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onPasteFromClipboard,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag("ai_bridge_paste_clipboard_btn")
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Paste Clipboard", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onRevalidatePatches,
                enabled = isSshConnected && uiState.responseDraft.isNotBlank() && !uiState.isStagingDiff,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .testTag("ai_bridge_revalidate_btn")
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Re-validate", fontSize = 12.sp)
            }
        }

        OutlinedTextField(
            value = uiState.responseDraft,
            onValueChange = onUpdateResponseDraft,
            label = { Text("AI Response (@@termix-bridge v1)", fontSize = 11.sp) },
            placeholder = { Text("Paste AI reply here…", fontSize = 11.5.sp) },
            minLines = 3,
            maxLines = 5,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_bridge_response_input")
        )

        // Session Nonce Status Badge
        uiState.parseResult?.let { parsed ->
            val (badgeText, badgeCol) = when (val ns = parsed.nonceStatus) {
                is NonceValidationStatus.Matched -> "Session Nonce Verified (${ns.nonce})" to green
                is NonceValidationStatus.Mismatched ->
                    "Session Mismatch (expected ${ns.expected}, got ${ns.actual ?: "none"})" to yellow
                is NonceValidationStatus.NoActiveSession ->
                    "No packed session active (patch session=${ns.actual ?: "none"})" to yellow
            }
            Surface(
                color = badgeCol.copy(alpha = 0.13f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.6.dp, badgeCol.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            ) {
                Text(
                    text = badgeText,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeCol,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }

            if (parsed.parseErrors.isNotEmpty()) {
                Surface(
                    color = red.copy(alpha = 0.13f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = parsed.parseErrors.joinToString("\n"),
                        fontSize = 11.sp,
                        color = red,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        if (uiState.isStagingDiff) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Validating SFTP targets & generating diff…", fontSize = 12.sp)
            }
        }

        val hasStale = uiState.stagedPatches.any { it.gateStatus == PatchGateStatus.STALE_MODIFIED_ON_DISK }
        if (hasStale) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Allow applying stale file(s) after review",
                    fontSize = 11.5.sp,
                    color = yellow
                )
                Switch(
                    checked = uiState.allowStaleOverride,
                    onCheckedChange = onToggleAllowStaleOverride
                )
            }
        }

        // Staged File Patch Cards
        uiState.stagedPatches.forEach { patch ->
            StagedPatchCard(
                patch = patch,
                allowStaleOverride = uiState.allowStaleOverride,
                green = green,
                red = red,
                yellow = yellow,
                cyan = cyan,
                onToggleSelect = { onTogglePatchSelection(patch.relativePath) }
            )
        }

        // Apply / Undo Action Bar
        val applyableSelectedCount = uiState.stagedPatches.count {
            it.isSelected && (it.canApply || (uiState.allowStaleOverride && it.gateStatus == PatchGateStatus.STALE_MODIFIED_ON_DISK))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (uiState.undoStack.isNotEmpty()) {
                OutlinedButton(
                    onClick = onRequestUndoLastBatch,
                    modifier = Modifier
                        .weight(0.9f)
                        .heightIn(min = 48.dp)
                        .testTag("ai_bridge_undo_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("1-Tap Undo", fontSize = 12.sp)
                }
            }
            Button(
                onClick = onApplySelectedPatches,
                enabled = isSshConnected && applyableSelectedCount > 0 && !uiState.isApplyingPatch,
                modifier = Modifier
                    .weight(1.4f)
                    .heightIn(min = 48.dp)
                    .testTag("ai_bridge_apply_btn")
            ) {
                if (uiState.isApplyingPatch) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Writing SFTP…", fontSize = 12.sp)
                } else {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Apply Selected ($applyableSelectedCount)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun StagedPatchCard(
    patch: StagedFilePatch,
    allowStaleOverride: Boolean,
    green: Color,
    red: Color,
    yellow: Color,
    cyan: Color,
    onToggleSelect: () -> Unit
) {
    var expanded by remember(patch.relativePath, patch.patchedSha256) { mutableStateOf(true) }
    val (statusLabel, statusCol) = when (patch.gateStatus) {
        PatchGateStatus.READY -> "READY" to green
        PatchGateStatus.NEW_FILE -> "CREATE" to green
        PatchGateStatus.UNPACKED_FILE_WARNING -> "UNPACKED" to yellow
        PatchGateStatus.STALE_MODIFIED_ON_DISK -> "STALE" to yellow
        PatchGateStatus.FAILED_NO_MATCH -> "NO MATCH" to red
        PatchGateStatus.FAILED_AMBIGUOUS -> "AMBIGUOUS" to red
        PatchGateStatus.FAILED_EMPTY_SEARCH_ON_EXISTING -> "EMPTY SEARCH" to red
        PatchGateStatus.BLOCKED_PATH_SAFETY -> "BLOCKED" to red
        PatchGateStatus.READ_ERROR -> "ERROR" to red
    }
    val selectable = patch.canApply || (allowStaleOverride && patch.gateStatus == PatchGateStatus.STALE_MODIFIED_ON_DISK)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.8.dp, statusCol.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = patch.isSelected && selectable,
                    onCheckedChange = { if (selectable) onToggleSelect() },
                    enabled = selectable,
                    modifier = Modifier.size(34.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = patch.relativePath,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = patch.statusDetail,
                        fontSize = 10.sp,
                        color = statusCol
                    )
                }
                Surface(
                    color = statusCol.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (patch.diffLines.isNotEmpty()) "$statusLabel +${patch.addedCount}/-${patch.removedCount}" else statusLabel,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusCol,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (patch.diffLines.isNotEmpty()) {
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle diff"
                        )
                    }
                }
            }

            if (expanded && patch.diffLines.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                        .horizontalScroll(rememberScrollState())
                        .padding(6.dp)
                ) {
                    patch.diffLines.forEach { line ->
                        val (bgCol, fgCol) = when (line.kind) {
                            DiffLineKind.ADD -> green.copy(alpha = 0.14f) to green
                            DiffLineKind.DELETE -> red.copy(alpha = 0.14f) to red
                            DiffLineKind.HUNK_HEADER -> cyan.copy(alpha = 0.12f) to cyan
                            DiffLineKind.CONTEXT -> Color.Transparent to MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = line.text,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = fgCol,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bgCol)
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VerifyTestTab(
    uiState: AiBridgeUiState,
    isSshConnected: Boolean,
    latestBlock: SshCommandBlock?,
    accent: Color,
    green: Color,
    red: Color,
    onUpdateTestCommand: (String) -> Unit,
    onRunTestCommand: () -> Unit,
    onPackLatestResultForAi: () -> Unit
) {
    val isDangerous = remember(uiState.testCommandDraft) {
        MobileCommandSanitizer.detectsDangerousPattern(uiState.testCommandDraft)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Human-approved verification: review or edit the TEST command before running it in the Termux terminal.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = uiState.testCommandDraft,
            onValueChange = onUpdateTestCommand,
            label = { Text("TEST Command", fontSize = 11.sp) },
            placeholder = { Text("e.g. pytest -q  or  npm test", fontSize = 12.sp) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_bridge_test_cmd_input")
        )

        if (isDangerous) {
            Surface(
                color = red.copy(alpha = 0.15f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, red, RoundedCornerShape(10.dp))
                    .testTag("ai_bridge_dangerous_test_banner")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Dangerous, contentDescription = null, tint = red, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Dangerous command pattern detected (rm -rf, mkfs, dd, chmod -R 777, or curl|sh). Verify carefully before executing!",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = red
                    )
                }
            }
        }

        Button(
            onClick = onRunTestCommand,
            enabled = isSshConnected && uiState.testCommandDraft.isNotBlank(),
            colors = if (isDangerous) ButtonDefaults.buttonColors(containerColor = red) else ButtonDefaults.buttonColors(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("ai_bridge_run_test_btn")
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (isDangerous) "Run Risky Command in Terminal" else "Run Test in Terminal",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        HorizontalDivider()

        if (latestBlock != null) {
            val badgeCol = if (latestBlock.exitCode == 0) green else red
            val redactedTail = remember(latestBlock.id, latestBlock.plainText) {
                SecretRedactor.redact(latestBlock.plainText.lines().takeLast(24).joinToString("\n")).redactedText
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, badgeCol.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Latest Command Result",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "exit ${latestBlock.exitCode} • ${latestBlock.durationMs}ms",
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.5.sp,
                            color = badgeCol,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "$ ${latestBlock.command}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (redactedTail.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp)
                        ) {
                            Text(
                                text = redactedTail,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp
                            )
                        }
                    }
                    Button(
                        onClick = onPackLatestResultForAi,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .testTag("ai_bridge_pack_latest_result_btn")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pack Latest Result for AI (Keep Session)", fontSize = 12.sp)
                    }
                }
            }
        } else {
            Text(
                text = "Run a test command (with OSC 133 hook active) to capture results for the next AI iteration.",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun isTermuxHomeRoot(projectRoot: String): Boolean {
    val clean = projectRoot.trim().trimEnd('/')
    return clean == "/data/data/com.termux/files/home" || clean == "~"
}

private fun formatKb(bytes: Int): String {
    return if (bytes < 1024) "$bytes B" else String.format(Locale.US, "%.1f KB", bytes / 1024.0)
}
