package dev.termix.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MoveToInbox
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.termix.app.model.ClipboardSource
import dev.termix.app.model.ShellIntegrationStatus
import dev.termix.app.model.SshCommandBlock
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import dev.termix.app.ui.components.AiBridgeSheet
import dev.termix.app.ui.components.ClipboardHistorySheet
import dev.termix.app.ui.components.CommandComposerBar
import dev.termix.app.ui.components.HomeFileBrowserSheet
import dev.termix.app.ui.components.SafePasteDialog
import dev.termix.app.ui.components.ShareToProjectSheet
import dev.termix.app.ui.components.SmartAuxKeyboard
import dev.termix.app.ui.components.SnippetsSheet
import dev.termix.app.ui.components.SshCommandBlocksSheet
import dev.termix.app.ui.components.StagedAiErrorSheet
import dev.termix.app.ui.components.TerminalPaneView
import dev.termix.app.ui.components.TermuxImportSheet
import dev.termix.app.ui.components.TermuxSshSetupSheet
import dev.termix.app.ui.components.ThemeStudioSheet
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily
import dev.termix.app.ui.theme.TermixTheme

@Composable
fun TermixApp(
    viewModel: TermixViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val aiBridgeState by viewModel.aiBridgeState.collectAsStateWithLifecycle()
    val clipboardOffer by viewModel.clipboardBridgeOffer.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var isZenMode by remember { mutableStateOf(false) }
    var pendingConnectConfig by remember { mutableStateOf<SshConnectionConfig?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        pendingConnectConfig?.let { cfg ->
            pendingConnectConfig = null
            viewModel.connectSsh(cfg)
        }
    }

    val uploadDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.openDocumentsForUpload(uris)
    }

    val connectWithPermissionCheck: (SshConnectionConfig) -> Unit = { cfg ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingConnectConfig = cfg
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.connectSsh(cfg)
        }
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    BackHandler(enabled = state.activeSheet != ActiveSheet.None || isZenMode) {
        if (state.previewFile != null) {
            viewModel.closeFilePreview()
        } else if (state.activeSheet != ActiveSheet.None) {
            viewModel.closeSheet()
        } else if (isZenMode) {
            isZenMode = false
        }
    }

    TermixTheme(activeProfile = state.activeTheme) {
        val activeTab = state.activeTab
        val activePane = activeTab?.activePane

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background
        ) { _ ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                    // Sleek Top Workspace Chrome (includes Search & Select; hidden in Zen Mode)
                    AnimatedVisibility(visible = !isZenMode) {
                        TermixTopBar(
                            tabs = state.tabs,
                            activeTabId = activeTab?.id.orEmpty(),
                            isSplit = activeTab?.isSplit == true,
                            isSearchActive = activePane?.isSearchVisible == true,
                            isSelectionActive = activePane?.selectionMode == true,
                            sshState = state.sshState,
                            accentColor = Color(state.activeTheme.accentColor),
                            greenColor = Color(state.activeTheme.ansiColors[2]),
                            yellowColor = Color(state.activeTheme.ansiColors[3]),
                            redColor = Color(state.activeTheme.ansiColors[1]),
                            hasTermuxImport = state.prefs.lastTermuxImport != null,
                            onSelectTab = viewModel::selectTab,
                            onCloseTab = viewModel::closeTab,
                            onAddTab = viewModel::addNewTab,
                            onOpenSshSetup = { viewModel.openSheet(ActiveSheet.TermuxSshSetup) },
                            onOpenAiBridge = { viewModel.aiBridge.openPackTab() },
                            onToggleSearch = { activePane?.let { viewModel.togglePaneSearch(it.id) } },
                            onToggleSelection = { activePane?.let { viewModel.toggleSelectionMode(it.id) } },
                            onToggleSplit = viewModel::toggleSplitPane,
                            onRotateSplit = viewModel::toggleSplitOrientation,
                            onOpenThemes = { viewModel.openSheet(ActiveSheet.ThemeStudio) },
                            onOpenTermuxImport = { viewModel.openSheet(ActiveSheet.TermuxImport) },
                            onOpenSnippets = { viewModel.openSheet(ActiveSheet.Snippets) },
                            onOpenFileBrowser = { viewModel.openSheet(ActiveSheet.FileBrowser) },
                            onOpenClipboardHistory = { viewModel.openSheet(ActiveSheet.ClipboardHistory) },
                            onUploadFileToTermux = { uploadDocumentLauncher.launch(arrayOf("*/*")) },
                            onExportSession = viewModel::exportActiveSessionTranscript,
                            onToggleZenMode = { isZenMode = true }
                        )
                    }

                    // Slim SSH PTY Header (OSC 133 hook chip, AI Bridge, Undo AI, Command Blocks, Upload shortcut)
                    AnimatedVisibility(
                        visible = !isZenMode && (
                            state.isSshConnected ||
                                state.sshCommandBlocks.isNotEmpty() ||
                                state.pendingShareItems.isNotEmpty() ||
                                aiBridgeState.undoStack.isNotEmpty()
                            )
                    ) {
                        SshPtyStatusHeader(
                            isSshConnected = state.isSshConnected,
                            liveRemoteCwd = state.liveRemoteCwd,
                            shellIntegrationStatus = state.shellIntegrationStatus,
                            blocks = state.sshCommandBlocks,
                            pendingSharesCount = state.pendingShareItems.size,
                            undoCount = aiBridgeState.undoStack.size,
                            accentColor = Color(state.activeTheme.accentColor),
                            greenColor = Color(state.activeTheme.ansiColors[2]),
                            yellowColor = Color(state.activeTheme.ansiColors[3]),
                            redColor = Color(state.activeTheme.ansiColors[1]),
                            onInstallHook = viewModel::installShellIntegration,
                            onOpenBlocks = { viewModel.openSheet(ActiveSheet.SshCommandBlocks) },
                            onOpenAiBridge = { viewModel.aiBridge.openPackTab() },
                            onUndoAiPatch = viewModel.aiBridge::requestUndoLastBatch,
                            onUploadOrOpenShare = {
                                if (state.pendingShareItems.isNotEmpty()) {
                                    viewModel.openSheet(ActiveSheet.ShareToProject)
                                } else {
                                    uploadDocumentLauncher.launch(arrayOf("*/*"))
                                }
                            }
                        )
                    }

                    // Window-Focus Clipboard @@termix-bridge Ready Banner (never auto-applies)
                    AnimatedVisibility(visible = !isZenMode && clipboardOffer != null) {
                        clipboardOffer?.let { offer ->
                            Surface(
                                onClick = viewModel.aiBridge::previewClipboardOffer,
                                color = Color(state.activeTheme.ansiColors[2]).copy(alpha = 0.13f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .border(
                                        0.8.dp,
                                        Color(state.activeTheme.ansiColors[2]).copy(alpha = 0.55f),
                                        RoundedCornerShape(10.dp)
                                    )
                                    .testTag("clipboard_ai_patch_ready_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = Color(state.activeTheme.ansiColors[2]),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "AI Patch Ready (session ${offer.nonce}) — Tap to Preview Diff",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(state.activeTheme.ansiColors[2])
                                        )
                                        Text(
                                            text = "Detected @@termix-bridge patch on clipboard",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(
                                        onClick = viewModel.aiBridge::dismissClipboardOffer,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.Close, "Dismiss clipboard patch banner", modifier = Modifier.size(15.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Incoming @@termix-bridge Share Detection Banner
                    AnimatedVisibility(visible = !isZenMode && state.incomingAiBridgeBanner != null) {
                        state.incomingAiBridgeBanner?.let { bridgePayload ->
                            Surface(
                                color = Color(state.activeTheme.accentColor).copy(alpha = 0.12f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .border(
                                        0.75.dp,
                                        Color(state.activeTheme.accentColor).copy(alpha = 0.5f),
                                        RoundedCornerShape(10.dp)
                                    )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = Color(state.activeTheme.accentColor),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "AI Bridge Payload Received",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(state.activeTheme.accentColor)
                                        )
                                        Text(
                                            text = bridgePayload.lines().take(2).joinToString(" "),
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            viewModel.copyToClipboard(bridgePayload, ClipboardSource.USER_COPY)
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.ContentCopy, "Copy bridge payload", modifier = Modifier.size(15.dp))
                                    }
                                    IconButton(
                                        onClick = viewModel::dismissAiBridgeBanner,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.Close, "Dismiss bridge banner", modifier = Modifier.size(15.dp))
                                    }
                                }
                            }
                        }
                    }

                // Terminal Workspace (Single or Dual Split Panes)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = if (activeTab?.isSplit == true) 4.dp else 0.dp)
                ) {
                    if (activeTab != null) {
                        val secondary = activeTab.secondaryPane
                        if (secondary == null) {
                            TerminalPaneView(
                                pane = activeTab.primaryPane,
                                formattedPath = viewModel.formatPromptPath(activeTab.primaryPane.workingDir),
                                theme = state.activeTheme,
                                font = state.prefs.font,
                                fontSizeSp = state.prefs.fontSizeSp,
                                cursorStyle = state.prefs.cursorStyle,
                                backgroundOpacity = state.prefs.backgroundOpacity,
                                isSplitMode = false,
                                isFocused = true,
                                onFocusPane = { viewModel.focusPane(activeTab.primaryPane.id) },
                                onInputChanged = { text, cursor ->
                                    viewModel.updatePaneInput(activeTab.primaryPane.id, text, cursor)
                                },
                                onSubmitCommand = { viewModel.submitActiveCommand(activeTab.primaryPane.id) },
                                onStopProcess = { viewModel.sendCtrlC(activeTab.primaryPane.id) },
                                onCopyBlockOutput = { blockId, plainText ->
                                    viewModel.copyToClipboard(
                                        text = plainText,
                                        source = ClipboardSource.BLOCK_COPY,
                                        paneId = activeTab.primaryPane.id,
                                        blockId = blockId
                                    )
                                },
                                onCopyFinalResult = { blockId ->
                                    viewModel.copyBlockFinalResult(activeTab.primaryPane.id, blockId)
                                },
                                onCopyErrorsOnly = { blockId ->
                                    viewModel.copyBlockErrorsOnly(activeTab.primaryPane.id, blockId)
                                },
                                onSaveBlockToDownloads = { blockId ->
                                    viewModel.saveBlockToDownloads(activeTab.primaryPane.id, blockId)
                                },
                                onShareBlock = { blockId ->
                                    viewModel.shareBlockOutput(activeTab.primaryPane.id, blockId)
                                },
                                onTogglePinBlock = { blockId ->
                                    viewModel.toggleBlockPinned(activeTab.primaryPane.id, blockId)
                                },
                                onCopyEntity = { entity ->
                                    viewModel.copyToClipboard(entity, ClipboardSource.ENTITY_TAP)
                                },
                                onRerunCommand = { cmd ->
                                    viewModel.executeCommand(activeTab.primaryPane.id, cmd)
                                },
                                onToggleCollapseBlock = { blockId ->
                                    viewModel.toggleBlockCollapsed(activeTab.primaryPane.id, blockId)
                                },
                                onToggleSelectionMode = {
                                    viewModel.toggleSelectionMode(activeTab.primaryPane.id)
                                },
                                onToggleSearch = { viewModel.togglePaneSearch(activeTab.primaryPane.id) },
                                onSearchQueryChange = { q -> viewModel.updatePaneSearchQuery(activeTab.primaryPane.id, q) },
                                onTogglePinnedFilter = { viewModel.togglePanePinnedFilter(activeTab.primaryPane.id) },
                                isSshConnected = state.isSshConnected,
                                ptySnapshot = state.ptySnapshot,
                                ptyUserInputTick = state.ptyUserInputTick,
                                isApplicationCursorKeys = state.isApplicationCursorKeys,
                                isBracketedPasteActive = state.isBracketedPasteActive,
                                onSendSshInput = { txt -> viewModel.sendSshDirectInput(activeTab.primaryPane.id, txt) },
                                onSendSshBackspace = viewModel::sendSshBackspace,
                                onSendSshEnter = viewModel::sendSshEnter,
                                onPtyViewportResized = viewModel::resizeSshPty,
                                onCopyLivePty = viewModel::copyLivePtyOutput,
                                onSaveLivePtyToDownloads = viewModel::saveLivePtyToDownloads
                            )
                        } else if (activeTab.isSplitVertical) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(activeTab.primaryPane, secondary).forEach { pane ->
                                    TerminalPaneView(
                                        pane = pane,
                                        formattedPath = viewModel.formatPromptPath(pane.workingDir),
                                        theme = state.activeTheme,
                                        font = state.prefs.font,
                                        fontSizeSp = state.prefs.fontSizeSp,
                                        cursorStyle = state.prefs.cursorStyle,
                                        backgroundOpacity = state.prefs.backgroundOpacity,
                                        isSplitMode = true,
                                        isFocused = activeTab.focusedPaneId == pane.id,
                                        onFocusPane = { viewModel.focusPane(pane.id) },
                                        onInputChanged = { text, cursor -> viewModel.updatePaneInput(pane.id, text, cursor) },
                                        onSubmitCommand = { viewModel.submitActiveCommand(pane.id) },
                                        onStopProcess = { viewModel.sendCtrlC(pane.id) },
                                        onCopyBlockOutput = { blockId, plainText ->
                                            viewModel.copyToClipboard(
                                                text = plainText,
                                                source = ClipboardSource.BLOCK_COPY,
                                                paneId = pane.id,
                                                blockId = blockId
                                            )
                                        },
                                        onCopyFinalResult = { blockId ->
                                            viewModel.copyBlockFinalResult(pane.id, blockId)
                                        },
                                        onCopyErrorsOnly = { blockId ->
                                            viewModel.copyBlockErrorsOnly(pane.id, blockId)
                                        },
                                        onSaveBlockToDownloads = { blockId ->
                                            viewModel.saveBlockToDownloads(pane.id, blockId)
                                        },
                                        onShareBlock = { blockId ->
                                            viewModel.shareBlockOutput(pane.id, blockId)
                                        },
                                        onTogglePinBlock = { blockId ->
                                            viewModel.toggleBlockPinned(pane.id, blockId)
                                        },
                                        onCopyEntity = { entity ->
                                            viewModel.copyToClipboard(entity, ClipboardSource.ENTITY_TAP)
                                        },
                                        onRerunCommand = { cmd -> viewModel.executeCommand(pane.id, cmd) },
                                        onToggleCollapseBlock = { blockId ->
                                            viewModel.toggleBlockCollapsed(pane.id, blockId)
                                        },
                                        onToggleSelectionMode = { viewModel.toggleSelectionMode(pane.id) },
                                        onToggleSearch = { viewModel.togglePaneSearch(pane.id) },
                                        onSearchQueryChange = { q -> viewModel.updatePaneSearchQuery(pane.id, q) },
                                        onTogglePinnedFilter = { viewModel.togglePanePinnedFilter(pane.id) },
                                        isSshConnected = state.isSshConnected && activeTab.focusedPaneId == pane.id,
                                        ptySnapshot = state.ptySnapshot,
                                        isApplicationCursorKeys = state.isApplicationCursorKeys,
                                        isBracketedPasteActive = state.isBracketedPasteActive,
                                        onSendSshInput = { txt -> viewModel.sendSshDirectInput(pane.id, txt) },
                                        onSendSshBackspace = viewModel::sendSshBackspace,
                                        onSendSshEnter = viewModel::sendSshEnter,
                                        onPtyViewportResized = viewModel::resizeSshPty,
                                        onCopyLivePty = viewModel::copyLivePtyOutput,
                                        onSaveLivePtyToDownloads = viewModel::saveLivePtyToDownloads,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(activeTab.primaryPane, secondary).forEach { pane ->
                                    TerminalPaneView(
                                        pane = pane,
                                        formattedPath = viewModel.formatPromptPath(pane.workingDir),
                                        theme = state.activeTheme,
                                        font = state.prefs.font,
                                        fontSizeSp = state.prefs.fontSizeSp,
                                        cursorStyle = state.prefs.cursorStyle,
                                        backgroundOpacity = state.prefs.backgroundOpacity,
                                        isSplitMode = true,
                                        isFocused = activeTab.focusedPaneId == pane.id,
                                        onFocusPane = { viewModel.focusPane(pane.id) },
                                        onInputChanged = { text, cursor -> viewModel.updatePaneInput(pane.id, text, cursor) },
                                        onSubmitCommand = { viewModel.submitActiveCommand(pane.id) },
                                        onStopProcess = { viewModel.sendCtrlC(pane.id) },
                                        onCopyBlockOutput = { blockId, plainText ->
                                            viewModel.copyToClipboard(
                                                text = plainText,
                                                source = ClipboardSource.BLOCK_COPY,
                                                paneId = pane.id,
                                                blockId = blockId
                                            )
                                        },
                                        onCopyFinalResult = { blockId ->
                                            viewModel.copyBlockFinalResult(pane.id, blockId)
                                        },
                                        onCopyErrorsOnly = { blockId ->
                                            viewModel.copyBlockErrorsOnly(pane.id, blockId)
                                        },
                                        onSaveBlockToDownloads = { blockId ->
                                            viewModel.saveBlockToDownloads(pane.id, blockId)
                                        },
                                        onShareBlock = { blockId ->
                                            viewModel.shareBlockOutput(pane.id, blockId)
                                        },
                                        onTogglePinBlock = { blockId ->
                                            viewModel.toggleBlockPinned(pane.id, blockId)
                                        },
                                        onCopyEntity = { entity ->
                                            viewModel.copyToClipboard(entity, ClipboardSource.ENTITY_TAP)
                                        },
                                        onRerunCommand = { cmd -> viewModel.executeCommand(pane.id, cmd) },
                                        onToggleCollapseBlock = { blockId ->
                                            viewModel.toggleBlockCollapsed(pane.id, blockId)
                                        },
                                        onToggleSelectionMode = { viewModel.toggleSelectionMode(pane.id) },
                                        onToggleSearch = { viewModel.togglePaneSearch(pane.id) },
                                        onSearchQueryChange = { q -> viewModel.updatePaneSearchQuery(pane.id, q) },
                                        onTogglePinnedFilter = { viewModel.togglePanePinnedFilter(pane.id) },
                                        isSshConnected = state.isSshConnected && activeTab.focusedPaneId == pane.id,
                                        ptySnapshot = state.ptySnapshot,
                                        isApplicationCursorKeys = state.isApplicationCursorKeys,
                                        isBracketedPasteActive = state.isBracketedPasteActive,
                                        onSendSshInput = { txt -> viewModel.sendSshDirectInput(pane.id, txt) },
                                        onSendSshBackspace = viewModel::sendSshBackspace,
                                        onSendSshEnter = viewModel::sendSshEnter,
                                        onPtyViewportResized = viewModel::resizeSshPty,
                                        onCopyLivePty = viewModel::copyLivePtyOutput,
                                        onSaveLivePtyToDownloads = viewModel::saveLivePtyToDownloads,
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                    )
                                }
                            }
                        }
                    }

                    // Floating unobtrusive Exit Zen pill
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isZenMode,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 8.dp)
                    ) {
                        Surface(
                            onClick = { isZenMode = false },
                            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .border(
                                    0.75.dp,
                                    Color(state.activeTheme.accentColor).copy(alpha = 0.5f),
                                    RoundedCornerShape(10.dp)
                                )
                                .testTag("exit_zen_mode_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = "Exit Zen Mode",
                                    tint = Color(state.activeTheme.accentColor),
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Zen",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                // Dual-Mode Command Composer + Bottom Smart Auxiliary Keyboard (hidden in Zen Mode)
                AnimatedVisibility(visible = !isZenMode && activePane != null) {
                    if (activePane != null) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (state.isSshConnected) {
                                CommandComposerBar(
                                    mode = state.composerMode,
                                    draftText = state.composerDraft,
                                    autoSanitize = state.composerAutoSanitize,
                                    liveRemoteCwd = state.liveRemoteCwd,
                                    isBracketedPasteActive = state.isBracketedPasteActive,
                                    theme = state.activeTheme,
                                    font = state.prefs.font,
                                    onSelectMode = viewModel::setComposerMode,
                                    onDraftChange = viewModel::updateComposerDraft,
                                    onToggleAutoSanitize = viewModel::toggleComposerAutoSanitize,
                                    onInsertPayload = viewModel::insertComposerPayload,
                                    onRunPayload = viewModel::runComposerPayload
                                )
                            }
                            SmartAuxKeyboard(
                                pane = activePane,
                                theme = state.activeTheme,
                                font = state.prefs.font,
                                clipboardCount = state.prefs.clipboardHistory.size,
                                isSshConnected = state.isSshConnected,
                                isApplicationCursorKeys = state.isApplicationCursorKeys,
                                onInsertToken = { token -> viewModel.appendToPaneInput(activePane.id, token) },
                                onSendRawSequence = { seq ->
                                    if (state.isSshConnected) viewModel.sendSshRawText(seq)
                                    else viewModel.appendToPaneInput(activePane.id, seq)
                                },
                                onRunQuickCommand = { cmd -> viewModel.executeCommand(activePane.id, cmd) },
                                onTabComplete = { viewModel.autocompleteInput(activePane.id) },
                                onToggleCtrl = { viewModel.toggleCtrlModifier(activePane.id) },
                                onToggleAlt = { viewModel.toggleAltModifier(activePane.id) },
                                onHistoryOlder = { viewModel.navigateHistory(activePane.id, older = true) },
                                onHistoryNewer = { viewModel.navigateHistory(activePane.id, older = false) },
                                onMoveCursorLeft = { viewModel.moveCursor(activePane.id, -1) },
                                onMoveCursorRight = { viewModel.moveCursor(activePane.id, +1) },
                                onToggleSelectionMode = { viewModel.toggleSelectionMode(activePane.id) },
                                onPasteClick = { viewModel.pasteFromSystemClipboard(activePane.id) },
                                onOpenClipboardHistory = { viewModel.openSheet(ActiveSheet.ClipboardHistory) },
                                onOpenSnippets = { viewModel.openSheet(ActiveSheet.Snippets) },
                                onOpenFileBrowser = { viewModel.openSheet(ActiveSheet.FileBrowser) },
                                onToggleSearch = { viewModel.togglePaneSearch(activePane.id) },
                                onExportSession = viewModel::exportActiveSessionTranscript
                            )
                        }
                    }
                }
            }
        }

        // Modal Sheets & Dialogs
        when (state.activeSheet) {
            ActiveSheet.ThemeStudio -> ThemeStudioSheet(
                activeTheme = state.activeTheme,
                allThemes = state.allThemes,
                activeFont = state.prefs.font,
                fontSizeSp = state.prefs.fontSizeSp,
                cursorStyle = state.prefs.cursorStyle,
                backgroundOpacity = state.prefs.backgroundOpacity,
                onSelectTheme = viewModel::selectTheme,
                onSelectFont = viewModel::setFont,
                onChangeFontSize = viewModel::setFontSize,
                onSelectCursorStyle = viewModel::setCursorStyle,
                onChangeOpacity = viewModel::setBackgroundOpacity,
                onImportPropertiesText = viewModel::importColorsProperties,
                onImportPropertiesUri = viewModel::importTermuxArchiveOrProperties,
                onSaveCustomTheme = viewModel::saveCustomTheme,
                onDeleteCustomTheme = viewModel::deleteCustomTheme,
                onExportThemeProperties = { props ->
                    viewModel.copyToClipboard(props, ClipboardSource.USER_COPY)
                },
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.TermuxImport -> TermuxImportSheet(
                lastSummary = state.prefs.lastTermuxImport,
                isImporting = state.isImportingTermux,
                onImportFolderTree = viewModel::importTermuxFolder,
                onImportBackupFile = viewModel::importTermuxArchiveOrProperties,
                onCopyBackupCommand = { cmd ->
                    viewModel.copyToClipboard(cmd, ClipboardSource.USER_COPY)
                },
                onRunTermuxStatusCommand = {
                    activePane?.let { viewModel.executeCommand(it.id, "termux-status") }
                },
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.TermuxSshSetup -> TermuxSshSetupSheet(
                isTermuxInstalled = state.isTermuxInstalled,
                sshConfig = state.prefs.sshConfig,
                sshState = state.sshState,
                keyIdentity = state.sshKeyIdentity,
                pinnedHostKeys = state.prefs.pinnedHostKeys,
                runCommandFeedback = state.sshRunCommandFeedback,
                theme = state.activeTheme,
                onSaveConfig = viewModel::saveSshConfig,
                onConnect = connectWithPermissionCheck,
                onDisconnect = viewModel::disconnectSsh,
                onApproveMismatchAndReconnect = viewModel::trustMismatchedHostKeyAndReconnect,
                onCopyPublicKey = viewModel::copySshPublicKey,
                onRegenerateKey = viewModel::regenerateSshKey,
                onCopyCommandAndOpenTermux = viewModel::copySetupCommandAndOpenTermux,
                onAutoSetupRunCommand = viewModel::autoSetupViaRunCommand,
                onReportRunCommandFeedback = viewModel::reportRunCommandFeedback,
                onCopyPropertiesHint = viewModel::copyTermuxPropertiesHint,
                shellIntegrationStatus = state.shellIntegrationStatus,
                onInstallShellHook = viewModel::installShellIntegration,
                onUninstallShellHook = viewModel::uninstallShellIntegration,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.ClipboardHistory -> ClipboardHistorySheet(
                entries = state.prefs.clipboardHistory,
                onInsertText = { text ->
                    activePane?.let { viewModel.requestPaste(text, it.id) }
                    viewModel.closeSheet()
                },
                onCopyText = { text ->
                    viewModel.copyToClipboard(text, ClipboardSource.SYSTEM)
                },
                onTogglePin = viewModel::togglePinClipboardEntry,
                onDeleteEntry = viewModel::deleteClipboardEntry,
                onClearUnpinned = viewModel::clearUnpinnedClipboardHistory,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.Snippets -> SnippetsSheet(
                snippets = state.prefs.snippets,
                onInsertCommand = { cmd ->
                    activePane?.let { viewModel.appendToPaneInput(it.id, cmd) }
                },
                onRunCommand = { cmd ->
                    activePane?.let { viewModel.executeCommand(it.id, cmd) }
                },
                onAddSnippet = viewModel::addSnippet,
                onToggleFavorite = viewModel::toggleSnippetFavorite,
                onDeleteSnippet = viewModel::deleteSnippet,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.FileBrowser -> HomeFileBrowserSheet(
                currentDir = state.currentBrowserDir,
                formattedDir = viewModel.formatPromptPath(state.currentBrowserDir),
                files = state.browserFiles,
                previewFile = state.previewFile,
                onNavigateUp = viewModel::navigateBrowserUp,
                onOpenDir = viewModel::refreshBrowserFiles,
                onOpenFile = viewModel::openFilePreview,
                onSaveFile = viewModel::saveFilePreview,
                onClosePreview = viewModel::closeFilePreview,
                onCdToCurrent = viewModel::cdToDirectory,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.SshCommandBlocks -> SshCommandBlocksSheet(
                blocks = state.sshCommandBlocks,
                shellIntegrationStatus = state.shellIntegrationStatus,
                liveRemoteCwd = state.liveRemoteCwd,
                theme = state.activeTheme,
                onInstallShellHook = viewModel::installShellIntegration,
                onUninstallShellHook = viewModel::uninstallShellIntegration,
                onRefreshShellHookStatus = viewModel::refreshShellHookStatus,
                onSourceHookInActiveShell = viewModel::sourceShellHookInActiveShell,
                onCopyOutput = viewModel::copySshBlockOutput,
                onCopyErrorsOnly = viewModel::copySshBlockErrors,
                onSaveToDownloads = viewModel::saveSshBlockToDownloads,
                onSaveToTermuxLogs = viewModel::saveSshBlockToTermuxLogs,
                onStageErrorForAi = viewModel::stageSshBlockErrorForAi,
                onCopyProblemLocation = { loc ->
                    viewModel.copyToClipboard(loc, ClipboardSource.ENTITY_TAP)
                },
                onClearBlocks = viewModel::clearSshCommandBlocks,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.ShareToProject -> ShareToProjectSheet(
                pendingItems = state.pendingShareItems,
                uploadedResults = state.uploadedShareResults,
                isSshConnected = state.isSshConnected,
                liveRemoteCwd = state.liveRemoteCwd,
                targetRemoteDir = state.shareTargetDir,
                collisionPolicy = state.shareCollisionPolicy,
                remoteFolderEntries = state.remoteShareFolderEntries,
                isBrowsingRemote = state.isBrowsingRemoteShare,
                isUploading = state.isUploadingShare,
                uploadBytesDone = state.shareUploadBytesDone,
                uploadBytesTotal = state.shareUploadBytesTotal,
                theme = state.activeTheme,
                onUpdateSingleFileName = viewModel::updateSingleShareFileName,
                onChangeTargetDir = viewModel::updateShareTargetDir,
                onBrowseRemoteDir = viewModel::browseRemoteShareDir,
                onCreateRemoteSubdir = viewModel::createRemoteShareSubdir,
                onChangeCollisionPolicy = viewModel::setShareCollisionPolicy,
                onConnectSshAndUpload = viewModel::connectSshAndUploadPending,
                onUploadNow = viewModel::uploadPendingSharesNow,
                onCopyUploadedPath = viewModel::copyUploadedRelativePath,
                onInsertUploadedPath = viewModel::insertUploadedRelativePathInTerminal,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.StagedAiError -> {
                val draft = state.stagedAiErrorDraft
                if (draft != null) {
                    StagedAiErrorSheet(
                        draftText = draft,
                        theme = state.activeTheme,
                        onCopyRedacted = viewModel::copyRedactedStagedError,
                        onDismiss = viewModel::closeSheet
                    )
                } else {
                    LaunchedEffect(Unit) { viewModel.closeSheet() }
                }
            }

            ActiveSheet.AiBridge -> AiBridgeSheet(
                uiState = aiBridgeState,
                liveRemoteCwd = state.liveRemoteCwd,
                isSshConnected = state.isSshConnected,
                latestBlock = state.sshCommandBlocks.lastOrNull(),
                theme = state.activeTheme,
                onSelectTab = viewModel.aiBridge::selectTab,
                onUpdateProjectRoot = viewModel.aiBridge::updateProjectRoot,
                onScanProject = viewModel.aiBridge::scanProject,
                onUpdateFileFilter = viewModel.aiBridge::updateFileFilter,
                onToggleFileSelection = viewModel.aiBridge::toggleFileSelection,
                onSelectAllTracked = viewModel.aiBridge::selectAllTracked,
                onSelectErrorFiles = viewModel.aiBridge::selectErrorFiles,
                onClearFileSelection = viewModel.aiBridge::clearFileSelection,
                onUpdateTaskInstruction = viewModel.aiBridge::updateTaskInstruction,
                onToggleIncludeGitDiff = viewModel.aiBridge::toggleIncludeGitDiff,
                onToggleAttachedBlock = viewModel.aiBridge::toggleAttachedBlock,
                onPackContext = { viewModel.aiBridge.packContext() },
                onCopyPrompt = viewModel.aiBridge::copyPackedPrompt,
                onSharePrompt = viewModel.aiBridge::sharePackedPrompt,
                onPasteFromClipboard = viewModel.aiBridge::pasteResponseFromClipboard,
                onUpdateResponseDraft = viewModel.aiBridge::updateResponseDraft,
                onRevalidatePatches = viewModel.aiBridge::revalidateStagedPatches,
                onTogglePatchSelection = viewModel.aiBridge::togglePatchSelection,
                onToggleAllowStaleOverride = viewModel.aiBridge::toggleAllowStaleOverride,
                onApplySelectedPatches = viewModel.aiBridge::applySelectedPatches,
                onRequestUndoLastBatch = viewModel.aiBridge::requestUndoLastBatch,
                onConfirmUndoWithConflicts = viewModel.aiBridge::confirmUndoWithConflicts,
                onDismissUndoConflict = viewModel.aiBridge::dismissUndoConflict,
                onUpdateTestCommand = viewModel.aiBridge::updateTestCommand,
                onRunTestCommand = viewModel.aiBridge::runApprovedTestCommand,
                onPackLatestResultForAi = viewModel.aiBridge::packLatestResultForAi,
                onDismiss = viewModel::closeSheet
            )

            ActiveSheet.None -> Unit
        }

        state.safePasteRequest?.let { req ->
            SafePasteDialog(
                request = req,
                onConfirm = viewModel::confirmSafePaste,
                onDismiss = viewModel::dismissSafePaste
            )
        }
    }
}

@Composable
private fun TermixTopBar(
    tabs: List<dev.termix.app.model.TerminalTab>,
    activeTabId: String,
    isSplit: Boolean,
    isSearchActive: Boolean,
    isSelectionActive: Boolean,
    sshState: SshConnectionState,
    accentColor: Color,
    greenColor: Color,
    yellowColor: Color,
    redColor: Color,
    hasTermuxImport: Boolean,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onAddTab: () -> Unit,
    onOpenSshSetup: () -> Unit,
    onOpenAiBridge: () -> Unit,
    onToggleSearch: () -> Unit,
    onToggleSelection: () -> Unit,
    onToggleSplit: () -> Unit,
    onRotateSplit: () -> Unit,
    onOpenThemes: () -> Unit,
    onOpenTermuxImport: () -> Unit,
    onOpenSnippets: () -> Unit,
    onOpenFileBrowser: () -> Unit,
    onOpenClipboardHistory: () -> Unit,
    onUploadFileToTermux: () -> Unit,
    onExportSession: () -> Unit,
    onToggleZenMode: () -> Unit
) {
    var workspaceMenuExpanded by remember { mutableStateOf(false) }

    val (chipLabel, chipColor) = when (sshState) {
        is SshConnectionState.Connected -> "Connected :${sshState.port}" to greenColor
        is SshConnectionState.Connecting -> "Connecting…" to yellowColor
        is SshConnectionState.Reconnecting -> "Reconnecting…" to yellowColor
        is SshConnectionState.HostKeyMismatch -> "Host Key Warning" to redColor
        is SshConnectionState.Error -> "SSH Error" to redColor
        is SshConnectionState.Disconnected -> "Setup Termux SSH" to accentColor
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Sleek Compact SSH Status Pill (opens Termux SSH Onboarding & Controls)
            Surface(
                onClick = onOpenSshSetup,
                color = chipColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .border(0.6.dp, chipColor.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                    .testTag("ssh_status_chip")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(chipColor)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = chipLabel,
                        color = chipColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(4.dp))

            // Scrollable Tab Strip
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEach { tab ->
                    val isSelected = tab.id == activeTabId
                    val running = tab.primaryPane.isRunning || (tab.secondaryPane?.isRunning == true)
                    Surface(
                        onClick = { onSelectTab(tab.id) },
                        color = if (isSelected) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                        shape = RoundedCornerShape(7.dp),
                        modifier = Modifier
                            .then(
                                if (isSelected) {
                                    Modifier.border(0.75.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                                } else Modifier
                            )
                            .testTag("tab_item_${tab.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (running) {
                                Box(
                                    modifier = Modifier
                                        .size(5.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.secondary)
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                text = tab.title,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                onClick = { onCloseTab(tab.id) },
                                modifier = Modifier.size(20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close ${tab.title}",
                                    modifier = Modifier.size(11.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                IconButton(
                    onClick = onAddTab,
                    modifier = Modifier
                        .size(26.dp)
                        .testTag("add_tab_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "New terminal tab",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Compact Workspace + AI Bridge + Search + Select Actions
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onOpenAiBridge,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("top_ai_bridge_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Open AI Coding Bridge",
                        tint = accentColor,
                        modifier = Modifier.size(17.dp)
                    )
                }
                IconButton(
                    onClick = onToggleSearch,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("pane_search_toggle")
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search terminal output",
                        tint = if (isSearchActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onToggleSelection,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("pane_selection_toggle")
                ) {
                    Icon(
                        imageVector = Icons.Default.SelectAll,
                        contentDescription = if (isSelectionActive) "Done selecting" else "Select text mode",
                        tint = if (isSelectionActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
                AnimatedVisibility(visible = isSplit) {
                    IconButton(
                        onClick = onRotateSplit,
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("rotate_split_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SwapVert,
                            contentDescription = "Switch split orientation",
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onToggleSplit,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("split_pane_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Splitscreen,
                        contentDescription = if (isSplit) "Close split pane" else "Split pane",
                        tint = if (isSplit) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onOpenThemes,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("theme_studio_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = "Open Theme Studio",
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onToggleZenMode,
                    modifier = Modifier
                        .size(30.dp)
                        .testTag("zen_mode_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Zen Fullscreen Mode",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Box {
                    IconButton(
                        onClick = { workspaceMenuExpanded = true },
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("workspace_menu_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Workspace tools",
                            tint = if (hasTermuxImport) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = workspaceMenuExpanded,
                        onDismissRequest = { workspaceMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Termux SSH Setup", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.Terminal, null, tint = chipColor, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenSshSetup()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("AI Coding Bridge (Zero-Key)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.AutoAwesome, null, tint = accentColor, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("menu_ai_bridge_item"),
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenAiBridge()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Import Termux Data", fontSize = 13.sp) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.MoveToInbox,
                                    null,
                                    tint = if (hasTermuxImport) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            modifier = Modifier.testTag("termux_import_button"),
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenTermuxImport()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Workflows & Snippets", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Bolt, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenSnippets()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Home Files & Editor", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenFileBrowser()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Upload File to Termux (SFTP)", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.CloudUpload, null, tint = accentColor, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("upload_file_termux_menu_item"),
                            onClick = {
                                workspaceMenuExpanded = false
                                onUploadFileToTermux()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Clipboard History", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.History, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                workspaceMenuExpanded = false
                                onOpenClipboardHistory()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Save Session Log (.txt)", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                workspaceMenuExpanded = false
                                onExportSession()
                            }
                        )
                    }
                }
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun SshPtyStatusHeader(
    isSshConnected: Boolean,
    liveRemoteCwd: String,
    shellIntegrationStatus: ShellIntegrationStatus,
    blocks: List<SshCommandBlock>,
    pendingSharesCount: Int,
    undoCount: Int,
    accentColor: Color,
    greenColor: Color,
    yellowColor: Color,
    redColor: Color,
    onInstallHook: () -> Unit,
    onOpenBlocks: () -> Unit,
    onOpenAiBridge: () -> Unit,
    onUndoAiPatch: () -> Unit,
    onUploadOrOpenShare: () -> Unit
) {
    val compactCwd = remember(liveRemoteCwd) {
        val homePrefix = "/data/data/com.termux/files/home"
        if (liveRemoteCwd.startsWith(homePrefix)) {
            "~" + liveRemoteCwd.removePrefix(homePrefix)
        } else liveRemoteCwd
    }
    val lastBlock = blocks.lastOrNull()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSshConnected) {
            Text(
                text = compactCwd,
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Captured Command Blocks + Last Command Exit/Error Badge
        val (lastBadgeText, badgeColor) = if (lastBlock == null) {
            "Blocks (${blocks.size})" to accentColor
        } else if (lastBlock.exitCode == 0 && lastBlock.problems.isEmpty()) {
            "Blocks (${blocks.size}) • ✓ 0" to greenColor
        } else {
            val errSuffix = if (lastBlock.problems.isNotEmpty()) " • ${lastBlock.problems.size} err" else ""
            "Blocks (${blocks.size}) • ✗ ${lastBlock.exitCode}$errSuffix" to redColor
        }

        Surface(
            onClick = onOpenBlocks,
            color = badgeColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(7.dp),
            modifier = Modifier
                .border(0.6.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                .testTag("ssh_blocks_status_chip")
        ) {
            Text(
                text = lastBadgeText,
                color = badgeColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = JetBrainsMonoFontFamily,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
            )
        }

        // Consent-based OSC 133 Hook Banner/Chip
        if (isSshConnected && shellIntegrationStatus != ShellIntegrationStatus.INSTALLED) {
            Surface(
                onClick = {
                    if (shellIntegrationStatus == ShellIntegrationStatus.NOT_INSTALLED ||
                        shellIntegrationStatus == ShellIntegrationStatus.PARTIALLY_INSTALLED ||
                        shellIntegrationStatus == ShellIntegrationStatus.ERROR
                    ) {
                        onInstallHook()
                    } else {
                        onOpenBlocks()
                    }
                },
                color = yellowColor.copy(alpha = 0.14f),
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .border(0.6.dp, yellowColor.copy(alpha = 0.45f), RoundedCornerShape(7.dp))
                    .testTag("header_enable_osc133_chip")
            ) {
                Text(
                    text = when (shellIntegrationStatus) {
                        ShellIntegrationStatus.INSTALLING -> "Installing OSC 133…"
                        ShellIntegrationStatus.PARTIALLY_INSTALLED -> "Repair Block Capture (OSC 133)"
                        else -> "Enable Block Capture (OSC 133)"
                    },
                    color = yellowColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }

        // AI Coding Bridge Chip
        Surface(
            onClick = onOpenAiBridge,
            color = accentColor.copy(alpha = 0.14f),
            shape = RoundedCornerShape(7.dp),
            modifier = Modifier
                .border(0.6.dp, accentColor.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                .testTag("header_ai_bridge_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = "Open AI Coding Bridge",
                    tint = accentColor,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "AI Bridge",
                    color = accentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 1-Tap AI Undo Chip (visible whenever undo batches exist)
        if (undoCount > 0) {
            Surface(
                onClick = onUndoAiPatch,
                color = yellowColor.copy(alpha = 0.16f),
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .border(0.6.dp, yellowColor.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                    .testTag("header_undo_ai_chip")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Undo AI patch",
                        tint = yellowColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Undo AI ($undoCount)",
                        color = yellowColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Quick SFTP Upload / Share Dropzone Chip
        Surface(
            onClick = onUploadOrOpenShare,
            color = accentColor.copy(alpha = 0.12f),
            shape = RoundedCornerShape(7.dp),
            modifier = Modifier.testTag("header_upload_sftp_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.CloudUpload,
                    contentDescription = "Upload to Termux",
                    tint = accentColor,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (pendingSharesCount > 0) "Upload ($pendingSharesCount)" else "SFTP Upload",
                    color = accentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
