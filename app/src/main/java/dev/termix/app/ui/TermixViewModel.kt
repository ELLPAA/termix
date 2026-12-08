package dev.termix.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.termix.app.data.TermixPreferencesRepository
import dev.termix.app.data.TermixPreferencesSnapshot
import dev.termix.app.engine.AnsiParser
import dev.termix.app.engine.CommandAlertNotifier
import dev.termix.app.engine.HostKeyPinStore
import dev.termix.app.engine.IncomingIntentAction
import dev.termix.app.engine.JschSshTransport
import dev.termix.app.engine.Osc133StreamTap
import dev.termix.app.engine.OutputExporter
import dev.termix.app.engine.OutputExtractor
import dev.termix.app.engine.PtyByteTap
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.engine.ShareToProjectHelper
import dev.termix.app.engine.ShellEngine
import dev.termix.app.engine.ShellIntegrationManager
import dev.termix.app.engine.SshKeyManager
import dev.termix.app.engine.SshTransport
import dev.termix.app.engine.TerminalScreenSnapshot
import dev.termix.app.engine.TermixSessionService
import dev.termix.app.engine.TermuxBootstrapHelper
import dev.termix.app.engine.TermuxImporter
import dev.termix.app.engine.Vt2dTerminalEngine
import dev.termix.app.model.BuiltInThemes
import dev.termix.app.model.ClipboardBridgeOffer
import dev.termix.app.model.ClipboardEntry
import dev.termix.app.model.ClipboardSource
import dev.termix.app.model.CommandBlock
import dev.termix.app.model.CommandSnippet
import dev.termix.app.model.CursorStyle
import dev.termix.app.model.HomeFileItem
import dev.termix.app.model.PendingShareItem
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.SafePasteRequest
import dev.termix.app.model.ShareCollisionPolicy
import dev.termix.app.model.ShellIntegrationStatus
import dev.termix.app.model.SshCommandBlock
import dev.termix.app.model.SshComposerMode
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import dev.termix.app.model.SshKeyIdentity
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalPaneState
import dev.termix.app.model.TerminalTab
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.model.TermuxImportSummary
import dev.termix.app.model.TermuxPropertiesParser
import dev.termix.app.model.UploadedShareResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface ActiveSheet {
    data object None : ActiveSheet
    data object ThemeStudio : ActiveSheet
    data object TermuxImport : ActiveSheet
    data object TermuxSshSetup : ActiveSheet
    data object ClipboardHistory : ActiveSheet
    data object Snippets : ActiveSheet
    data object FileBrowser : ActiveSheet
    data object SshCommandBlocks : ActiveSheet
    data object ShareToProject : ActiveSheet
    data object StagedAiError : ActiveSheet
    data object AiBridge : ActiveSheet
}

data class TermixUiState(
    val tabs: List<TerminalTab> = emptyList(),
    val activeTabId: String = "",
    val prefs: TermixPreferencesSnapshot = TermixPreferencesSnapshot(),
    val activeTheme: TerminalThemeProfile = BuiltInThemes.first(),
    val allThemes: List<TerminalThemeProfile> = BuiltInThemes,
    val activeSheet: ActiveSheet = ActiveSheet.None,
    val safePasteRequest: SafePasteRequest? = null,
    val statusMessage: String? = null,
    val isImportingTermux: Boolean = false,
    val currentBrowserDir: String = "",
    val browserFiles: List<HomeFileItem> = emptyList(),
    val previewFile: Pair<String, String>? = null,
    val sshState: SshConnectionState = SshConnectionState.Disconnected,
    val ptySnapshot: TerminalScreenSnapshot = TerminalScreenSnapshot(),
    val isAlternateScreenActive: Boolean = false,
    val isBracketedPasteActive: Boolean = false,
    val isApplicationCursorKeys: Boolean = false,
    val ptyUserInputTick: Long = 0L,
    val sshKeyIdentity: SshKeyIdentity = SshKeyIdentity("", "", "Ed25519"),
    val isTermuxInstalled: Boolean = false,
    val sshRunCommandFeedback: String? = null,
    val sshCommandBlocks: List<SshCommandBlock> = emptyList(),
    val liveRemoteCwd: String = Osc133StreamTap.DEFAULT_TERMUX_HOME,
    val shellIntegrationStatus: ShellIntegrationStatus = ShellIntegrationStatus.UNKNOWN,
    val composerMode: SshComposerMode = SshComposerMode.RAW_PTY,
    val composerDraft: String = "",
    val composerAutoSanitize: Boolean = true,
    val stagedAiErrorDraft: String? = null,
    val incomingAiBridgeBanner: String? = null,
    val pendingShareItems: List<PendingShareItem> = emptyList(),
    val uploadedShareResults: List<UploadedShareResult> = emptyList(),
    val shareTargetDir: String = Osc133StreamTap.DEFAULT_TERMUX_HOME,
    val shareCollisionPolicy: ShareCollisionPolicy = ShareCollisionPolicy.AUTO_RENAME,
    val remoteShareFolderEntries: List<RemoteFileEntry> = emptyList(),
    val isBrowsingRemoteShare: Boolean = false,
    val isUploadingShare: Boolean = false,
    val shareUploadBytesDone: Long = 0L,
    val shareUploadBytesTotal: Long = 0L
) {
    val activeTab: TerminalTab?
        get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
    val isSshConnected: Boolean
        get() = sshState is SshConnectionState.Connected
}

class TermixViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = TermixPreferencesRepository(application)
    private val shellEngine = ShellEngine(application)
    private val termuxImporter = TermuxImporter(application, shellEngine.homeDir)
    private val clipboardManager =
        application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val sshKeyManager = SshKeyManager(application)
    private val hostKeyPinStore = object : HostKeyPinStore {
        override suspend fun getPinnedFingerprint(hostPort: String): String? =
            repo.getPinnedHostKey(hostPort)

        override suspend fun savePinnedFingerprint(hostPort: String, fingerprint: String) {
            repo.savePinnedHostKey(hostPort, fingerprint)
        }
    }
    val sshTransport: SshTransport = JschSshTransport(sshKeyManager, hostKeyPinStore)
    val shellIntegrationManager = ShellIntegrationManager(sshTransport)
    val oscTap = Osc133StreamTap(
        onBlockFinalized = { block ->
            CommandAlertNotifier.maybeNotifyCommandFinished(
                context = getApplication(),
                block = block,
                isAppInBackground = _isAppInBackground.value
            )
        }
    )

    private var lastPtyCols = 80
    private var lastPtyRows = 24
    private var lastPtyWidthPx = 0
    private var lastPtyHeightPx = 0
    val vtEngine = Vt2dTerminalEngine(
        initialCols = lastPtyCols,
        initialRows = lastPtyRows,
        ptyByteTap = oscTap,
        onAutoReply = { reply -> sshTransport.enqueueStdin(reply) }
    )

    private val runningJobs = ConcurrentHashMap<String, Job>()

    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    private val _activeTabId = MutableStateFlow("")
    private val _activeSheet = MutableStateFlow<ActiveSheet>(ActiveSheet.None)
    private val _safePasteRequest = MutableStateFlow<SafePasteRequest?>(null)
    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _isImportingTermux = MutableStateFlow(false)
    private val _currentBrowserDir = MutableStateFlow(shellEngine.homeDir.absolutePath)
    private val _browserFiles = MutableStateFlow<List<HomeFileItem>>(emptyList())
    private val _previewFile = MutableStateFlow<Pair<String, String>?>(null)
    private val _sshKeyIdentity = MutableStateFlow(sshKeyManager.getOrCreateIdentity())
    private val _isTermuxInstalled = MutableStateFlow(TermuxBootstrapHelper.isTermuxInstalled(application))
    private val _sshRunCommandFeedback = MutableStateFlow<String?>(null)
    private val _isAppInBackground = MutableStateFlow(false)
    private val _ptyUserInputTick = MutableStateFlow(0L)

    // WO2 State Flows
    private val _shellIntegrationStatus = MutableStateFlow(ShellIntegrationStatus.UNKNOWN)
    private val _composerMode = MutableStateFlow(SshComposerMode.RAW_PTY)
    private val _composerDraft = MutableStateFlow("")
    private val _composerAutoSanitize = MutableStateFlow(true)
    private val _stagedAiErrorDraft = MutableStateFlow<String?>(null)
    private val _incomingAiBridgeBanner = MutableStateFlow<String?>(null)
    private val _pendingShareItems = MutableStateFlow<List<PendingShareItem>>(emptyList())
    private val _uploadedShareResults = MutableStateFlow<List<UploadedShareResult>>(emptyList())
    private val _shareTargetDir = MutableStateFlow(Osc133StreamTap.DEFAULT_TERMUX_HOME)
    private val _shareCollisionPolicy = MutableStateFlow(ShareCollisionPolicy.AUTO_RENAME)
    private val _remoteShareEntries = MutableStateFlow<List<RemoteFileEntry>>(emptyList())
    private val _isBrowsingRemoteShare = MutableStateFlow(false)
    private val _isUploadingShare = MutableStateFlow(false)
    private val _shareUploadBytesDone = MutableStateFlow(0L)
    private val _shareUploadBytesTotal = MutableStateFlow(0L)
    private var pendingAutoUploadOnConnect = false

    private data class LocalWorkspaceState(
        val tabs: List<TerminalTab>,
        val activeTabId: String,
        val activeSheet: ActiveSheet,
        val safePaste: SafePasteRequest?,
        val status: String?,
        val importing: Boolean,
        val browserDir: String,
        val browserFiles: List<HomeFileItem>,
        val previewFile: Pair<String, String>?
    )

    private data class PtyUiSnapshot(
        val screen: TerminalScreenSnapshot,
        val altScreen: Boolean,
        val bracketedPaste: Boolean,
        val appCursorKeys: Boolean,
        val userInputTick: Long
    )

    private data class SshUiSnapshot(
        val state: SshConnectionState,
        val pty: PtyUiSnapshot,
        val keyIdentity: SshKeyIdentity,
        val termuxInstalled: Boolean,
        val feedback: String?
    )

    private data class Wo2UiSnapshot(
        val blocks: List<SshCommandBlock> = emptyList(),
        val liveCwd: String = Osc133StreamTap.DEFAULT_TERMUX_HOME,
        val integrationStatus: ShellIntegrationStatus = ShellIntegrationStatus.UNKNOWN,
        val composerMode: SshComposerMode = SshComposerMode.RAW_PTY,
        val composerDraft: String = "",
        val composerAutoSanitize: Boolean = true,
        val stagedAiDraft: String? = null,
        val aiBridgeBanner: String? = null,
        val pendingShares: List<PendingShareItem> = emptyList(),
        val uploadedShares: List<UploadedShareResult> = emptyList(),
        val shareTargetDir: String = Osc133StreamTap.DEFAULT_TERMUX_HOME,
        val shareCollisionPolicy: ShareCollisionPolicy = ShareCollisionPolicy.AUTO_RENAME,
        val remoteShareEntries: List<RemoteFileEntry> = emptyList(),
        val isBrowsingRemoteShare: Boolean = false,
        val isUploadingShare: Boolean = false,
        val uploadDone: Long = 0L,
        val uploadTotal: Long = 0L
    )

    private val localFlow = combine(
        _tabs,
        _activeTabId,
        _activeSheet,
        _safePasteRequest,
        _statusMessage
    ) { tabs, activeTabId, sheet, safePaste, status ->
        LocalWorkspaceState(
            tabs = tabs,
            activeTabId = activeTabId,
            activeSheet = sheet,
            safePaste = safePaste,
            status = status,
            importing = false,
            browserDir = "",
            browserFiles = emptyList(),
            previewFile = null
        )
    }.combine(_isImportingTermux) { acc, importing ->
        acc.copy(importing = importing)
    }.combine(_currentBrowserDir) { acc, dir ->
        acc.copy(browserDir = dir)
    }.combine(_browserFiles) { acc, files ->
        acc.copy(browserFiles = files)
    }.combine(_previewFile) { acc, preview ->
        acc.copy(previewFile = preview)
    }

    private val ptyUiFlow = combine(
        vtEngine.snapshot,
        vtEngine.isAlternateScreenActive,
        vtEngine.isBracketedPasteActive,
        vtEngine.isApplicationCursorKeys,
        _ptyUserInputTick
    ) { screen, alt, brk, appCursor, inputTick ->
        PtyUiSnapshot(screen, alt, brk, appCursor, inputTick)
    }

    private val sshUiFlow = combine(
        sshTransport.connectionState,
        ptyUiFlow,
        _sshKeyIdentity,
        _isTermuxInstalled,
        _sshRunCommandFeedback
    ) { sshState, pty, keyId, termuxInstalled, feedback ->
        SshUiSnapshot(
            state = sshState,
            pty = pty,
            keyIdentity = keyId,
            termuxInstalled = termuxInstalled,
            feedback = feedback
        )
    }

    private val wo2Flow = combine(
        oscTap.capturedBlocks,
        oscTap.liveRemoteCwd,
        _shellIntegrationStatus,
        _composerMode,
        _composerDraft
    ) { blocks, cwd, hookStatus, mode, draft ->
        Wo2UiSnapshot(
            blocks = blocks,
            liveCwd = cwd,
            integrationStatus = hookStatus,
            composerMode = mode,
            composerDraft = draft
        )
    }.combine(_composerAutoSanitize) { acc, sanitize ->
        acc.copy(composerAutoSanitize = sanitize)
    }.combine(_stagedAiErrorDraft) { acc, staged ->
        acc.copy(stagedAiDraft = staged)
    }.combine(_incomingAiBridgeBanner) { acc, banner ->
        acc.copy(aiBridgeBanner = banner)
    }.combine(_pendingShareItems) { acc, items ->
        acc.copy(pendingShares = items)
    }.combine(_uploadedShareResults) { acc, uploaded ->
        acc.copy(uploadedShares = uploaded)
    }.combine(_shareTargetDir) { acc, dir ->
        acc.copy(shareTargetDir = dir)
    }.combine(_shareCollisionPolicy) { acc, policy ->
        acc.copy(shareCollisionPolicy = policy)
    }.combine(_remoteShareEntries) { acc, entries ->
        acc.copy(remoteShareEntries = entries)
    }.combine(_isBrowsingRemoteShare) { acc, browsing ->
        acc.copy(isBrowsingRemoteShare = browsing)
    }.combine(_isUploadingShare) { acc, uploading ->
        acc.copy(isUploadingShare = uploading)
    }.combine(_shareUploadBytesDone) { acc, done ->
        acc.copy(uploadDone = done)
    }.combine(_shareUploadBytesTotal) { acc, total ->
        acc.copy(uploadTotal = total)
    }

    val uiState: StateFlow<TermixUiState> = combine(
        localFlow,
        repo.preferencesFlow,
        sshUiFlow,
        wo2Flow
    ) { local, prefs, sshUi, wo2 ->
        val allThemes = BuiltInThemes + prefs.customThemes
        val activeTheme = allThemes.firstOrNull { it.id == prefs.activeThemeId } ?: BuiltInThemes.first()
        TermixUiState(
            tabs = local.tabs,
            activeTabId = local.activeTabId,
            prefs = prefs,
            activeTheme = activeTheme,
            allThemes = allThemes,
            activeSheet = local.activeSheet,
            safePasteRequest = local.safePaste,
            statusMessage = local.status,
            isImportingTermux = local.importing,
            currentBrowserDir = local.browserDir,
            browserFiles = local.browserFiles,
            previewFile = local.previewFile,
            sshState = sshUi.state,
            ptySnapshot = sshUi.pty.screen,
            isAlternateScreenActive = sshUi.pty.altScreen,
            isBracketedPasteActive = sshUi.pty.bracketedPaste,
            isApplicationCursorKeys = sshUi.pty.appCursorKeys,
            ptyUserInputTick = sshUi.pty.userInputTick,
            sshKeyIdentity = sshUi.keyIdentity,
            isTermuxInstalled = sshUi.termuxInstalled,
            sshRunCommandFeedback = sshUi.feedback,
            sshCommandBlocks = wo2.blocks,
            liveRemoteCwd = wo2.liveCwd,
            shellIntegrationStatus = wo2.integrationStatus,
            composerMode = wo2.composerMode,
            composerDraft = wo2.composerDraft,
            composerAutoSanitize = wo2.composerAutoSanitize,
            stagedAiErrorDraft = wo2.stagedAiDraft,
            incomingAiBridgeBanner = wo2.aiBridgeBanner,
            pendingShareItems = wo2.pendingShares,
            uploadedShareResults = wo2.uploadedShares,
            shareTargetDir = wo2.shareTargetDir,
            shareCollisionPolicy = wo2.shareCollisionPolicy,
            remoteShareFolderEntries = wo2.remoteShareEntries,
            isBrowsingRemoteShare = wo2.isBrowsingRemoteShare,
            isUploadingShare = wo2.isUploadingShare,
            shareUploadBytesDone = wo2.uploadDone,
            shareUploadBytesTotal = wo2.uploadTotal
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TermixUiState(
            sshKeyIdentity = _sshKeyIdentity.value,
            isTermuxInstalled = _isTermuxInstalled.value
        )
    )

    val aiBridge: AiBridgeDelegate by lazy {
        AiBridgeDelegate(
            app = getApplication(),
            scope = viewModelScope,
            clipboardManager = clipboardManager,
            sshTransport = sshTransport,
            isSshActive = { isSshActive() },
            getLiveRemoteCwd = { oscTap.liveRemoteCwd.value },
            getLatestBlock = { oscTap.capturedBlocks.value.lastOrNull() },
            sendSshRawText = { payload -> sendSshRawText(payload) },
            openAiBridgeSheet = { _activeSheet.value = ActiveSheet.AiBridge },
            closeSheet = { _activeSheet.value = ActiveSheet.None },
            postStatus = { msg -> _statusMessage.value = msg }
        )
    }

    val aiBridgeState: StateFlow<dev.termix.app.ui.components.AiBridgeUiState> get() = aiBridge.state
    val clipboardBridgeOffer: StateFlow<ClipboardBridgeOffer?> get() = aiBridge.clipboardOffer

    fun onAppWindowFocusChanged(hasFocus: Boolean) {
        aiBridge.onAppWindowFocusChanged(hasFocus)
    }

    init {
        val initialPane = createFreshPane(title = "sh-1")
        val initialTab = TerminalTab(
            title = "Main",
            primaryPane = initialPane,
            focusedPaneId = initialPane.id
        )
        _tabs.value = listOf(initialTab)
        _activeTabId.value = initialTab.id
        refreshBrowserFiles(shellEngine.homeDir.absolutePath)

        viewModelScope.launch {
            sshTransport.connectionState.collect { state ->
                when (state) {
                    is SshConnectionState.Connected -> {
                        TermixSessionService.start(getApplication(), "${state.host}:${state.port}")
                        _statusMessage.value = "Connected to Termux SSH (${state.host}:${state.port})"
                        if (_activeSheet.value == ActiveSheet.TermuxSshSetup) {
                            _activeSheet.value = ActiveSheet.None
                        }
                        refreshShellHookStatus()
                        if (pendingAutoUploadOnConnect && _pendingShareItems.value.isNotEmpty()) {
                            pendingAutoUploadOnConnect = false
                            uploadPendingSharesNow()
                        }
                    }
                    is SshConnectionState.HostKeyMismatch -> {
                        pendingAutoUploadOnConnect = false
                        TermixSessionService.stop(getApplication())
                        _activeSheet.value = ActiveSheet.TermuxSshSetup
                        _statusMessage.value = "SSH Host Key changed — verification required"
                    }
                    is SshConnectionState.Disconnected,
                    is SshConnectionState.Error -> {
                        pendingAutoUploadOnConnect = false
                        _shellIntegrationStatus.value = ShellIntegrationStatus.UNKNOWN
                        TermixSessionService.stop(getApplication())
                    }
                    else -> Unit
                }
            }
        }

        viewModelScope.launch(Dispatchers.Default) {
            sshTransport.ptyRawBytes.collect { chunk ->
                vtEngine.feed(chunk)
            }
        }

        viewModelScope.launch {
            vtEngine.clipboardEvents.collect { decoded ->
                copyToClipboard(decoded, ClipboardSource.OSC_52, announce = true)
            }
        }

        viewModelScope.launch {
            TermixSessionService.disconnectRequests.collect {
                disconnectSsh()
            }
        }
    }

    private fun createFreshPane(title: String): TerminalPaneState {
        val (envs, aliases) = shellEngine.parseRcEnvironment()
        val welcomeBlock = CommandBlock(
            command = "termix --welcome",
            workingDir = "~",
            outputLines = listOf(
                "\u001B[1;36mTermiX Shell\u001B[0m \u001B[2m•\u001B[0m \u001B[32mAndroid Linux Workspace Ready\u001B[0m",
                "Home: \u001B[33m${shellEngine.homeDir.absolutePath}\u001B[0m",
                "Type \u001B[1;34mhelp\u001B[0m for built-in tools, \u001B[1;35msh ~/scripts/ansi_demo.sh\u001B[0m for colors, or import Termux data from the top bar."
            ),
            exitCode = 0,
            durationMs = 4L,
            isRunning = false,
            detectedEntities = AnsiParser.extractEntities(listOf(shellEngine.homeDir.absolutePath))
        )
        return TerminalPaneState(
            title = title,
            workingDir = shellEngine.homeDir.absolutePath,
            blocks = listOf(welcomeBlock),
            envVars = envs,
            aliases = aliases
        )
    }

    fun formatPromptPath(workingDir: String): String = shellEngine.formatPromptPath(workingDir)

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun showStatus(message: String) {
        _statusMessage.value = message
    }

    fun openSheet(sheet: ActiveSheet) {
        if (sheet == ActiveSheet.ClipboardHistory) {
            syncSystemClipboardIntoHistory()
        } else if (sheet == ActiveSheet.FileBrowser) {
            refreshBrowserFiles(_currentBrowserDir.value.ifBlank { shellEngine.homeDir.absolutePath })
        } else if (sheet == ActiveSheet.TermuxSshSetup) {
            _isTermuxInstalled.value = TermuxBootstrapHelper.isTermuxInstalled(getApplication())
            _sshRunCommandFeedback.value = null
        }
        _activeSheet.value = sheet
    }

    fun closeSheet() {
        _activeSheet.value = ActiveSheet.None
        _previewFile.value = null
    }

    // --- Tab & Split Pane Management ---

    fun addNewTab() {
        val index = _tabs.value.size + 1
        val pane = createFreshPane("sh-$index")
        val tab = TerminalTab(
            title = "Tab $index",
            primaryPane = pane,
            focusedPaneId = pane.id
        )
        _tabs.update { it + tab }
        _activeTabId.value = tab.id
    }

    fun selectTab(tabId: String) {
        _activeTabId.value = tabId
    }

    fun closeTab(tabId: String) {
        val current = _tabs.value
        val target = current.firstOrNull { it.id == tabId } ?: return
        runningJobs.remove(target.primaryPane.id)?.cancel()
        shellEngine.killProcess(target.primaryPane.id)
        target.secondaryPane?.let {
            runningJobs.remove(it.id)?.cancel()
            shellEngine.killProcess(it.id)
        }

        if (current.size <= 1) {
            val freshPane = createFreshPane("sh-1")
            val freshTab = TerminalTab(title = "Main", primaryPane = freshPane, focusedPaneId = freshPane.id)
            _tabs.value = listOf(freshTab)
            _activeTabId.value = freshTab.id
            return
        }
        val remaining = current.filterNot { it.id == tabId }
        _tabs.value = remaining
        if (_activeTabId.value == tabId) {
            _activeTabId.value = remaining.last().id
        }
    }

    fun toggleSplitPane() {
        val tabId = _activeTabId.value
        _tabs.update { tabs ->
            tabs.map { tab ->
                if (tab.id != tabId) tab
                else if (tab.secondaryPane == null) {
                    val splitPane = createFreshPane("${tab.title}-2").copy(
                        workingDir = tab.primaryPane.workingDir
                    )
                    tab.copy(
                        secondaryPane = splitPane,
                        focusedPaneId = splitPane.id
                    )
                } else {
                    runningJobs.remove(tab.secondaryPane.id)?.cancel()
                    shellEngine.killProcess(tab.secondaryPane.id)
                    tab.copy(
                        secondaryPane = null,
                        focusedPaneId = tab.primaryPane.id
                    )
                }
            }
        }
    }

    fun toggleSplitOrientation() {
        val tabId = _activeTabId.value
        _tabs.update { tabs ->
            tabs.map { tab ->
                if (tab.id == tabId) tab.copy(isSplitVertical = !tab.isSplitVertical) else tab
            }
        }
    }

    fun focusPane(paneId: String) {
        val tabId = _activeTabId.value
        _tabs.update { tabs ->
            tabs.map { tab ->
                if (tab.id == tabId) tab.copy(focusedPaneId = paneId) else tab
            }
        }
    }

    // --- Input & Auxiliary Keyboard ---

    fun updatePaneInput(paneId: String, newText: String, newCursor: Int = newText.length) {
        updatePane(paneId) { pane ->
            var text = newText
            var cursor = newCursor.coerceIn(0, text.length)
            var ctrl = pane.ctrlActive
            if (ctrl && text.length > pane.inputText.length) {
                val added = text.lastOrNull()?.lowercaseChar()
                if (added == 'c') {
                    ctrl = false
                    text = ""
                    cursor = 0
                    sendCtrlC(paneId)
                } else if (added == 'l') {
                    ctrl = false
                    text = ""
                    cursor = 0
                    clearPane(paneId)
                }
            }
            pane.copy(inputText = text, inputCursor = cursor, ctrlActive = ctrl)
        }
    }

    fun moveCursor(paneId: String, delta: Int) {
        if (isSshActive()) {
            val app = vtEngine.isApplicationCursorKeys.value
            val seq = if (delta < 0) {
                if (app) "\u001BOD" else "\u001B[D"
            } else {
                if (app) "\u001BOC" else "\u001B[C"
            }
            sendSshRawText(seq)
            return
        }
        updatePane(paneId) { pane ->
            val next = (pane.inputCursor + delta).coerceIn(0, pane.inputText.length)
            pane.copy(inputCursor = next)
        }
    }

    fun appendToPaneInput(paneId: String, snippet: String) {
        if (isSshActive()) {
            sendSshDirectInput(paneId, snippet)
            return
        }
        updatePane(paneId) { pane ->
            val pos = pane.inputCursor.coerceIn(0, pane.inputText.length)
            val updated = buildString {
                append(pane.inputText.substring(0, pos))
                append(snippet)
                append(pane.inputText.substring(pos))
            }
            pane.copy(inputText = updated, inputCursor = pos + snippet.length)
        }
    }

    fun toggleCtrlModifier(paneId: String) {
        updatePane(paneId) { it.copy(ctrlActive = !it.ctrlActive) }
    }

    fun toggleAltModifier(paneId: String) {
        updatePane(paneId) { it.copy(altActive = !it.altActive) }
    }

    fun navigateHistory(paneId: String, older: Boolean) {
        if (isSshActive()) {
            val app = vtEngine.isApplicationCursorKeys.value
            val seq = if (older) {
                if (app) "\u001BOA" else "\u001B[A"
            } else {
                if (app) "\u001BOB" else "\u001B[B"
            }
            sendSshRawText(seq)
            return
        }
        updatePane(paneId) { pane ->
            val hist = pane.commandHistory
            if (hist.isEmpty()) return@updatePane pane
            val nextIdx = if (older) {
                if (pane.historyIndex == -1) hist.lastIndex else (pane.historyIndex - 1).coerceAtLeast(0)
            } else {
                if (pane.historyIndex == -1) -1
                else if (pane.historyIndex >= hist.lastIndex) -1
                else pane.historyIndex + 1
            }
            val nextText = if (nextIdx in hist.indices) hist[nextIdx] else ""
            pane.copy(inputText = nextText, inputCursor = nextText.length, historyIndex = nextIdx)
        }
    }

    fun autocompleteInput(paneId: String) {
        if (isSshActive()) {
            sendSshRawText("\t")
            return
        }
        val pane = findPane(paneId) ?: return
        val current = pane.inputText
        val token = current.substringAfterLast(' ')
        if (token.isEmpty()) return
        val dir = File(pane.workingDir)
        val searchDir = if (token.contains('/')) {
            shellEngine.resolvePath(token.substringBeforeLast('/') + "/", pane.workingDir)
        } else dir
        val prefix = token.substringAfterLast('/')
        val match = searchDir.listFiles()?.firstOrNull { it.name.startsWith(prefix) }
        if (match != null) {
            val completedToken = if (token.contains('/')) {
                token.substringBeforeLast('/') + "/" + match.name + if (match.isDirectory) "/" else ""
            } else {
                match.name + if (match.isDirectory) "/" else ""
            }
            val updated = current.dropLast(token.length) + completedToken
            updatePane(paneId) { it.copy(inputText = updated, inputCursor = updated.length) }
        }
    }

    // --- Command Execution ---

    fun submitActiveCommand(paneId: String) {
        if (isSshActive()) {
            sendSshRawText("\r")
            return
        }
        val pane = findPane(paneId) ?: return
        val raw = pane.inputText.trim()
        if (raw.isEmpty()) return
        updatePane(paneId) { it.copy(inputText = "", inputCursor = 0, historyIndex = -1) }
        executeCommand(paneId, raw)
    }

    fun executeCommand(paneId: String, rawCommand: String) {
        if (isSshActive()) {
            sendSshRawText("$rawCommand\r")
            return
        }
        launchCommandJob(paneId, rawCommand)
    }

    suspend fun executeCommandAndAwait(paneId: String, rawCommand: String): CommandBlock? {
        val launched = launchCommandJob(paneId, rawCommand) ?: return null
        val (blockId, job) = launched
        job.join()
        return findPane(paneId)?.blocks?.firstOrNull { it.id == blockId }
    }

    private fun launchCommandJob(paneId: String, rawCommand: String): Pair<String, Job>? {
        val pane = findPane(paneId) ?: return null
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) return null

        // Expand alias for first token
        val firstWord = trimmed.substringBefore(' ')
        val rest = if (trimmed.contains(' ')) trimmed.substringAfter(' ') else ""
        val expandedCmd = pane.aliases[firstWord]?.let { aliasVal ->
            if (rest.isEmpty()) aliasVal else "$aliasVal $rest"
        } ?: trimmed

        val updatedHistory = (pane.commandHistory + trimmed).takeLast(100)
        val promptPath = shellEngine.formatPromptPath(pane.workingDir)

        if (expandedCmd == "clear") {
            updatePane(paneId) { it.copy(blocks = emptyList(), commandHistory = updatedHistory) }
            return null
        }

        val blockId = UUID.randomUUID().toString()
        val pendingBlock = CommandBlock(
            id = blockId,
            command = trimmed,
            workingDir = promptPath,
            outputLines = emptyList(),
            isRunning = true
        )

        updatePane(paneId) {
            it.copy(
                blocks = it.blocks + pendingBlock,
                commandHistory = updatedHistory,
                isRunning = true
            )
        }

        val startTime = System.currentTimeMillis()
        val job = viewModelScope.launch {
            var exitCode = 0
            val lines = mutableListOf<String>()
            val stderrIndices = mutableSetOf<Int>()

            when {
                expandedCmd == "cd" || expandedCmd.startsWith("cd ") -> {
                    val arg = expandedCmd.removePrefix("cd").trim()
                    val target = if (arg.isEmpty()) shellEngine.homeDir else shellEngine.resolvePath(arg, pane.workingDir)
                    if (target.exists() && target.isDirectory) {
                        updatePane(paneId) { it.copy(workingDir = target.absolutePath) }
                    } else {
                        lines.add("\u001B[31mcd: no such directory: $arg\u001B[0m")
                        exitCode = 1
                    }
                }
                expandedCmd == "pwd" -> {
                    lines.add(pane.workingDir)
                }
                expandedCmd == "history" -> {
                    updatedHistory.forEachIndexed { idx, cmd ->
                        lines.add("\u001B[2m${(idx + 1).toString().padStart(3)}\u001B[0m  $cmd")
                    }
                }
                expandedCmd.startsWith("export ") -> {
                    val body = expandedCmd.removePrefix("export ").trim()
                    if (body.contains('=')) {
                        val k = body.substringBefore('=').trim()
                        val v = body.substringAfter('=').trim().trim('"', '\'')
                        updatePane(paneId) { it.copy(envVars = it.envVars + (k to v)) }
                        lines.add("\u001B[32mExported\u001B[0m $k=$v")
                    } else {
                        lines.add("\u001B[33mUsage: export KEY=VALUE\u001B[0m")
                        exitCode = 1
                    }
                }
                expandedCmd == "alias" -> {
                    if (pane.aliases.isEmpty()) {
                        lines.add("No aliases defined.")
                    } else {
                        pane.aliases.forEach { (k, v) -> lines.add("alias \u001B[36m$k\u001B[0m='$v'") }
                    }
                }
                expandedCmd.startsWith("alias ") -> {
                    val body = expandedCmd.removePrefix("alias ").trim()
                    if (body.contains('=')) {
                        val k = body.substringBefore('=').trim()
                        val v = body.substringAfter('=').trim().trim('"', '\'')
                        updatePane(paneId) { it.copy(aliases = it.aliases + (k to v)) }
                        lines.add("\u001B[32mAlias set:\u001B[0m $k='$v'")
                    }
                }
                expandedCmd.startsWith("clip ") -> {
                    val payload = expandedCmd.removePrefix("clip ").trim().trim('"', '\'')
                    val b64 = Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    val osc = "\u001B]52;c;$b64\u0007"
                    AnsiParser.extractOsc52ClipboardPayloads(osc).forEach { decoded ->
                        copyToClipboard(decoded, ClipboardSource.OSC_52, announce = false)
                    }
                    lines.add("\u001B[32m✓ Copied via OSC 52 to Android Clipboard:\u001B[0m $payload")
                }
                expandedCmd == "theme" || expandedCmd.startsWith("theme ") -> {
                    val query = expandedCmd.removePrefix("theme").trim()
                    val all = uiState.value.allThemes
                    if (query.isEmpty()) {
                        lines.add("\u001B[1;36mAvailable Themes:\u001B[0m (current: ${uiState.value.activeTheme.name})")
                        all.forEach { t ->
                            val marker = if (t.id == uiState.value.activeTheme.id) "\u001B[32m●\u001B[0m" else "○"
                            lines.add("  $marker ${t.name} \u001B[2m(${t.id})\u001B[0m")
                        }
                        lines.add("Run \u001B[33mtheme <name>\u001B[0m to switch instantly.")
                    } else {
                        val found = all.firstOrNull {
                            it.id.equals(query, ignoreCase = true) ||
                                it.name.contains(query, ignoreCase = true)
                        }
                        if (found != null) {
                            selectTheme(found.id)
                            lines.add("\u001B[32m✓ Switched theme to ${found.name}\u001B[0m")
                        } else {
                            lines.add("\u001B[31mTheme not found: $query\u001B[0m")
                            exitCode = 1
                        }
                    }
                }
                expandedCmd == "termux-status" -> {
                    val summary = uiState.value.prefs.lastTermuxImport
                    lines.add("\u001B[1;36mTermux Migration Status\u001B[0m")
                    lines.add("Home path: ${shellEngine.homeDir.absolutePath}")
                    if (summary == null) {
                        lines.add("\u001B[33mNo Termux import completed yet.\u001B[0m Tap the Termux icon in the toolbar to import.")
                    } else {
                        lines.add("Last source: \u001B[32m${summary.sourceLabel}\u001B[0m")
                        lines.add("Files imported: ${summary.homeFilesCount}")
                        lines.add("Configs found: ${summary.configsFound.joinToString(", ").ifEmpty { "None" }}")
                        lines.add("Cataloged dpkg packages: ${summary.packagesDetected.size}")
                    }
                }
                expandedCmd == "save-last" || expandedCmd.startsWith("save-last ") -> {
                    val customName = expandedCmd.removePrefix("save-last").trim().ifBlank { null }
                    val prevBlock = pane.blocks.lastOrNull { it.id != blockId }
                    if (prevBlock == null) {
                        lines.add("\u001B[33mNo previous command block to save.\u001B[0m")
                        exitCode = 1
                    } else {
                        val content = OutputExporter.formatBlockForExport(prevBlock)
                        runCatching {
                            OutputExporter.saveTextToDownloads(
                                context = getApplication(),
                                content = content,
                                prefix = prevBlock.command.substringBefore(' '),
                                customFileName = customName
                            )
                        }.onSuccess { exported ->
                            updateBlock(paneId, prevBlock.id) { it.copy(savedFilePath = exported.displayLocation) }
                            lines.add("\u001B[32m✓ Saved (${OutputExporter.formatByteSize(exported.byteSize)}) to:\u001B[0m ${exported.displayLocation}")
                        }.onFailure { err ->
                            lines.add("\u001B[31mSave failed: ${err.message}\u001B[0m")
                            exitCode = 1
                        }
                    }
                }
                expandedCmd == "gen-log" || expandedCmd.startsWith("gen-log ") -> {
                    val count = expandedCmd.removePrefix("gen-log").trim().toIntOrNull()?.coerceIn(50, 25000) ?: 5500
                    for (i in 1..count) {
                        val level = when {
                            i % 37 == 0 -> "\u001B[31mERROR\u001B[0m"
                            i % 13 == 0 -> "\u001B[33mWARN\u001B[0m "
                            else -> "\u001B[32mINFO\u001B[0m "
                        }
                        lines.add("[2026-12-06 12:30:${(i % 60).toString().padStart(2, '0')}] $level worker-${i % 8} processed batch #$i payload=${i * 128}B host=10.0.0.${(i % 250) + 1}")
                    }
                    val approxBytes = lines.sumOf { it.length + 1 }
                    lines.add("\u001B[1;36mGenerated $count lines (~${OutputExporter.formatByteSize(approxBytes)}). Tap Copy on this block to trigger Downloads auto-save.\u001B[0m")
                }
                expandedCmd == "copy-result" -> {
                    val prevBlock = pane.blocks.lastOrNull { it.id != blockId }
                    if (prevBlock == null) {
                        lines.add("\u001B[33mNo previous command block.\u001B[0m")
                        exitCode = 1
                    } else {
                        val extracted = OutputExtractor.extractFinalResult(prevBlock)
                        copyToClipboard(
                            text = extracted,
                            source = ClipboardSource.FINAL_RESULT,
                            announce = false,
                            paneId = paneId,
                            blockId = prevBlock.id,
                            filePrefix = "result"
                        )
                        lines.add("\u001B[32m✓ Copied Final Result (${extracted.lines().size} line(s)):\u001B[0m")
                        extracted.lines().take(5).forEach { lines.add("  $it") }
                    }
                }
                expandedCmd == "copy-errors" -> {
                    val prevBlock = pane.blocks.lastOrNull { it.id != blockId }
                    if (prevBlock == null) {
                        lines.add("\u001B[33mNo previous command block.\u001B[0m")
                        exitCode = 1
                    } else {
                        val errorsText = OutputExtractor.extractErrorsText(prevBlock)
                        if (errorsText.isBlank()) {
                            lines.add("\u001B[32m✓ No errors found in previous command output.\u001B[0m")
                        } else {
                            copyToClipboard(
                                text = errorsText,
                                source = ClipboardSource.ERRORS_ONLY,
                                announce = false,
                                paneId = paneId,
                                blockId = prevBlock.id,
                                filePrefix = "errors"
                            )
                            val errLines = errorsText.lines()
                            lines.add("\u001B[31m✓ Copied ${errLines.size} Error line(s):\u001B[0m")
                            errLines.take(6).forEach { lines.add("  $it") }
                        }
                    }
                }
                expandedCmd == "help" -> {
                    lines.addAll(
                        listOf(
                            "\u001B[1;36mTermiX Power Commands\u001B[0m",
                            "  \u001B[32mcd / pwd / ls / cat / grep\u001B[0m  Real Android shell execution",
                            "  \u001B[32mclip \"text\"\u001B[0m                 Copy via OSC 52 to Android clipboard",
                            "  \u001B[32mcopy-result / copy-errors\u001B[0m   Copy only final answer or errors of last cmd",
                            "  \u001B[32msave-last [file.txt]\u001B[0m        Export last output to Downloads/TermiX",
                            "  \u001B[32mgen-log [lines]\u001B[0m             Generate large log to test Search & Auto-Save",
                            "  \u001B[32mtheme [name]\u001B[0m                Hot-swap terminal & UI theme",
                            "  \u001B[32mtermux-status\u001B[0m               Inspect imported Termux configs & dpkg",
                            "  \u001B[32msh ~/scripts/ansi_demo.sh\u001B[0m   Test ANSI colors & entity tap-to-copy",
                            "  \u001B[32mclear\u001B[0m                       Clear current pane blocks"
                        )
                    )
                }
                else -> {
                    exitCode = shellEngine.executeExternalCommand(
                        paneId = paneId,
                        command = expandedCmd,
                        workingDir = pane.workingDir,
                        envVars = pane.envVars
                    ) { line, isStderr ->
                        // Check for OSC 52 clipboard escape sequences in real-time output
                        val oscPayloads = AnsiParser.extractOsc52ClipboardPayloads(line)
                        oscPayloads.forEach { decoded ->
                            copyToClipboard(decoded, ClipboardSource.OSC_52, announce = true)
                        }
                        val cleaned = if (oscPayloads.isNotEmpty()) {
                            line.replace(Regex("\u001B\\]52;[^;]*;[A-Za-z0-9+/=]+(?:\u0007|\u001B\\\\)"), "")
                        } else line
                        if (cleaned.isNotEmpty() || oscPayloads.isEmpty()) {
                            lines.add(cleaned)
                            if (isStderr) {
                                stderrIndices.add(lines.lastIndex)
                            }
                            updateBlock(paneId, blockId) { b ->
                                b.copy(
                                    outputLines = lines.toList(),
                                    stderrLineIndices = stderrIndices.toSet()
                                )
                            }
                        }
                    }
                }
            }

            val elapsed = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
            val entities = AnsiParser.extractEntities(lines)
            updateBlock(paneId, blockId) { block ->
                block.copy(
                    outputLines = lines.toList(),
                    exitCode = exitCode,
                    durationMs = elapsed,
                    isRunning = false,
                    detectedEntities = entities,
                    stderrLineIndices = stderrIndices.toSet()
                )
            }
            updatePane(paneId) { it.copy(isRunning = false) }
            runningJobs.remove(paneId)
        }
        runningJobs[paneId] = job
        return blockId to job
    }

    fun sendCtrlC(paneId: String) {
        if (isSshActive()) {
            sshTransport.enqueueStdin(byteArrayOf(0x03))
            return
        }
        runningJobs.remove(paneId)?.cancel()
        shellEngine.killProcess(paneId)
        updatePane(paneId) { pane ->
            val updatedBlocks = pane.blocks.map { b ->
                if (b.isRunning) {
                    b.copy(
                        outputLines = b.outputLines + "\u001B[31m^C (Interrupted)\u001B[0m",
                        exitCode = 130,
                        isRunning = false
                    )
                } else b
            }
            pane.copy(blocks = updatedBlocks, isRunning = false)
        }
    }

    fun clearPane(paneId: String) {
        if (isSshActive()) {
            vtEngine.clearPrimaryScreen()
            sshTransport.enqueueStdin(byteArrayOf(0x0C))
            return
        }
        updatePane(paneId) { it.copy(blocks = emptyList()) }
    }

    fun toggleBlockCollapsed(paneId: String, blockId: String) {
        updateBlock(paneId, blockId) { it.copy(isCollapsed = !it.isCollapsed) }
    }

    fun toggleBlockPinned(paneId: String, blockId: String) {
        updateBlock(paneId, blockId) { it.copy(isPinned = !it.isPinned) }
    }

    fun togglePaneSearch(paneId: String) {
        updatePane(paneId) { pane ->
            val next = !pane.isSearchVisible
            pane.copy(
                isSearchVisible = next,
                searchQuery = if (next) pane.searchQuery else "",
                onlyPinnedFilter = if (next) pane.onlyPinnedFilter else false
            )
        }
    }

    fun updatePaneSearchQuery(paneId: String, query: String) {
        updatePane(paneId) { it.copy(searchQuery = query) }
    }

    fun togglePanePinnedFilter(paneId: String) {
        updatePane(paneId) { it.copy(onlyPinnedFilter = !it.onlyPinnedFilter) }
    }

    fun copyBlockFinalResult(paneId: String, blockId: String) {
        val pane = findPane(paneId) ?: return
        val block = pane.blocks.firstOrNull { it.id == blockId } ?: return
        val extracted = OutputExtractor.extractFinalResult(block)
        copyToClipboard(
            text = extracted,
            source = ClipboardSource.FINAL_RESULT,
            announce = true,
            paneId = paneId,
            blockId = blockId,
            filePrefix = "result_${block.command.substringBefore(' ')}"
        )
    }

    fun copyBlockErrorsOnly(paneId: String, blockId: String) {
        val pane = findPane(paneId) ?: return
        val block = pane.blocks.firstOrNull { it.id == blockId } ?: return
        val errorsText = OutputExtractor.extractErrorsText(block)
        if (errorsText.isBlank()) {
            _statusMessage.value = "No errors detected in this output"
            return
        }
        copyToClipboard(
            text = errorsText,
            source = ClipboardSource.ERRORS_ONLY,
            announce = true,
            paneId = paneId,
            blockId = blockId,
            filePrefix = "errors_${block.command.substringBefore(' ')}"
        )
    }

    fun saveBlockToDownloads(paneId: String, blockId: String) {
        val pane = findPane(paneId) ?: return
        val block = pane.blocks.firstOrNull { it.id == blockId } ?: return
        viewModelScope.launch {
            val formatted = OutputExporter.formatBlockForExport(block)
            runCatching {
                OutputExporter.saveTextToDownloads(
                    context = getApplication(),
                    content = formatted,
                    prefix = block.command.substringBefore(' ')
                )
            }.onSuccess { exported ->
                updateBlock(paneId, blockId) { it.copy(savedFilePath = exported.displayLocation) }
                _statusMessage.value = "Saved (${OutputExporter.formatByteSize(exported.byteSize)}) to ${exported.displayLocation}"
            }.onFailure { err ->
                _statusMessage.value = "Export failed: ${err.message}"
            }
        }
    }

    fun shareBlockOutput(paneId: String, blockId: String) {
        val pane = findPane(paneId) ?: return
        val block = pane.blocks.firstOrNull { it.id == blockId } ?: return
        val plain = AnsiParser.stripAnsi(block.plainOutput).ifBlank { block.command }
        viewModelScope.launch {
            if (OutputExporter.exceedsClipboardLimit(plain) || plain.length > 64_000) {
                val formatted = OutputExporter.formatBlockForExport(block)
                runCatching {
                    OutputExporter.saveTextToDownloads(
                        context = getApplication(),
                        content = formatted,
                        prefix = block.command.substringBefore(' ')
                    )
                }.onSuccess { exported ->
                    updateBlock(paneId, blockId) { it.copy(savedFilePath = exported.displayLocation) }
                    OutputExporter.shareTextOrFile(
                        context = getApplication(),
                        title = "TermiX: ${block.command}",
                        plainText = plain,
                        exportedUri = exported.uri
                    )
                }.onFailure { err ->
                    _statusMessage.value = "Share failed: ${err.message}"
                }
            } else {
                OutputExporter.shareTextOrFile(
                    context = getApplication(),
                    title = "TermiX: ${block.command}",
                    plainText = plain
                )
            }
        }
    }

    fun exportActiveSessionTranscript() {
        val tab = uiState.value.activeTab ?: return
        val pane = tab.activePane
        if (pane.blocks.isEmpty()) {
            _statusMessage.value = "No output blocks in active pane to export"
            return
        }
        viewModelScope.launch {
            val transcript = OutputExporter.formatSessionForExport(tab.title, pane.blocks)
            runCatching {
                OutputExporter.saveTextToDownloads(
                    context = getApplication(),
                    content = transcript,
                    prefix = "session_${tab.title}"
                )
            }.onSuccess { exported ->
                _statusMessage.value = "Session transcript (${OutputExporter.formatByteSize(exported.byteSize)}) saved to ${exported.displayLocation}"
            }.onFailure { err ->
                _statusMessage.value = "Session export failed: ${err.message}"
            }
        }
    }

    // --- Copy / Paste / Clipboard History ---

    fun toggleSelectionMode(paneId: String) {
        updatePane(paneId) { pane ->
            val next = !pane.selectionMode
            _statusMessage.value = if (next) {
                "Selection Mode ON — drag across text to copy"
            } else {
                "Selection Mode OFF"
            }
            pane.copy(selectionMode = next)
        }
    }

    fun copyToClipboard(
        text: String,
        source: ClipboardSource,
        announce: Boolean = true,
        paneId: String? = null,
        blockId: String? = null,
        filePrefix: String = "output"
    ) {
        if (text.isBlank()) return

        if (OutputExporter.exceedsClipboardLimit(text)) {
            autoSaveOversizedToDownloads(text, paneId, blockId, filePrefix)
            return
        }

        val clipSaved = runCatching {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("TermiX", text))
        }.isSuccess

        if (!clipSaved) {
            autoSaveOversizedToDownloads(text, paneId, blockId, filePrefix)
            return
        }

        viewModelScope.launch {
            val current = uiState.value.prefs.clipboardHistory
            val existingPinned = current.firstOrNull { it.text == text }?.isPinned ?: false
            val newEntry = ClipboardEntry(
                text = text,
                source = source,
                isPinned = existingPinned
            )
            val deduped = listOf(newEntry) + current.filterNot { it.text == text }
            val sorted = deduped.sortedByDescending { it.isPinned }
            repo.saveClipboardHistory(sorted.take(40))
        }
        if (announce) {
            val preview = text.trim().replace("\n", " ").take(36)
            _statusMessage.value = "Copied (${source.label}): $preview"
        }
    }

    private fun autoSaveOversizedToDownloads(
        text: String,
        paneId: String?,
        blockId: String?,
        filePrefix: String
    ) {
        viewModelScope.launch {
            val pane = paneId?.let { findPane(it) }
            val block = if (pane != null && blockId != null) pane.blocks.firstOrNull { it.id == blockId } else null
            val contentToWrite = if (block != null) OutputExporter.formatBlockForExport(block) else text
            val effectivePrefix = block?.command?.substringBefore(' ') ?: filePrefix

            runCatching {
                OutputExporter.saveTextToDownloads(
                    context = getApplication(),
                    content = contentToWrite,
                    prefix = effectivePrefix
                )
            }.onSuccess { exported ->
                if (paneId != null && blockId != null) {
                    updateBlock(paneId, blockId) { it.copy(savedFilePath = exported.displayLocation) }
                }
                // Copy the saved path to clipboard so user can also paste the file path immediately
                runCatching {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("TermiX Path", exported.displayLocation))
                }
                _statusMessage.value =
                    "Output exceeded clipboard limit (${OutputExporter.formatByteSize(exported.byteSize)}) — saved as .txt to ${exported.displayLocation}"
            }.onFailure { err ->
                _statusMessage.value = "Output too large for clipboard & save failed: ${err.message}"
            }
        }
    }

    fun syncSystemClipboardIntoHistory() {
        val clip = clipboardManager.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(getApplication())?.toString() ?: return
        if (text.isBlank()) return
        val current = uiState.value.prefs.clipboardHistory
        if (current.any { it.text == text }) return
        viewModelScope.launch {
            val entry = ClipboardEntry(text = text, source = ClipboardSource.SYSTEM)
            repo.saveClipboardHistory((listOf(entry) + current).take(40))
        }
    }

    fun togglePinClipboardEntry(id: String) {
        viewModelScope.launch {
            val updated = uiState.value.prefs.clipboardHistory.map {
                if (it.id == id) it.copy(isPinned = !it.isPinned) else it
            }.sortedByDescending { it.isPinned }
            repo.saveClipboardHistory(updated)
        }
    }

    fun deleteClipboardEntry(id: String) {
        viewModelScope.launch {
            val updated = uiState.value.prefs.clipboardHistory.filterNot { it.id == id }
            repo.saveClipboardHistory(updated)
        }
    }

    fun clearUnpinnedClipboardHistory() {
        viewModelScope.launch {
            val pinned = uiState.value.prefs.clipboardHistory.filter { it.isPinned }
            repo.saveClipboardHistory(pinned)
        }
    }

    fun pasteFromSystemClipboard(paneId: String) {
        val clip = clipboardManager.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(getApplication())?.toString().orEmpty()
        } else {
            uiState.value.prefs.clipboardHistory.firstOrNull()?.text.orEmpty()
        }
        if (text.isEmpty()) {
            _statusMessage.value = "Clipboard is empty"
            return
        }
        requestPaste(text, paneId)
    }

    fun requestPaste(rawText: String, targetPaneId: String) {
        val normalized = rawText.replace("\r\n", "\n").replace("\r", "\n")
        if (isSshActive() && vtEngine.isBracketedPasteActive.value) {
            sendSshRawText("\u001B[200~$normalized\u001B[201~")
            return
        }
        val lines = normalized.lines()
        val hasDangerous = listOf("rm -rf", "mkfs", "dd if=", ":(){", "chmod -R 777").any {
            normalized.contains(it, ignoreCase = true)
        }
        if (lines.size > 1 || hasDangerous) {
            _safePasteRequest.value = SafePasteRequest(
                text = normalized,
                targetPaneId = targetPaneId,
                lineCount = lines.size,
                hasDangerousPattern = hasDangerous
            )
        } else {
            appendToPaneInput(targetPaneId, normalized)
        }
    }

    fun confirmSafePaste(editedText: String, flattenToSingleLine: Boolean) {
        val req = _safePasteRequest.value ?: return
        _safePasteRequest.value = null
        val final = if (flattenToSingleLine) {
            editedText.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" && ")
        } else {
            editedText
        }
        if (isSshActive()) {
            if (vtEngine.isBracketedPasteActive.value) {
                sendSshRawText("\u001B[200~$final\u001B[201~")
            } else {
                sendSshRawText(final.replace("\n", "\r"))
            }
        } else if (final.contains('\n')) {
            // Execute multi-line script block cleanly or put first line
            executeCommand(req.targetPaneId, final)
        } else {
            appendToPaneInput(req.targetPaneId, final)
        }
    }

    fun dismissSafePaste() {
        _safePasteRequest.value = null
    }

    // --- Theme Studio ---

    fun selectTheme(themeId: String) {
        viewModelScope.launch {
            repo.setActiveThemeId(themeId)
        }
    }

    fun setFont(font: TerminalFont) {
        viewModelScope.launch { repo.setFont(font) }
    }

    fun setFontSize(sizeSp: Float) {
        viewModelScope.launch { repo.setFontSize(sizeSp) }
    }

    fun setCursorStyle(style: CursorStyle) {
        viewModelScope.launch { repo.setCursorStyle(style) }
    }

    fun setBackgroundOpacity(opacity: Float) {
        viewModelScope.launch { repo.setBackgroundOpacity(opacity) }
    }

    fun importColorsProperties(rawProperties: String, name: String) {
        val parsed = TermuxPropertiesParser.parseColorsProperties(
            rawText = rawProperties,
            themeName = name.ifBlank { "Termux Imported" }
        )
        if (parsed == null) {
            _statusMessage.value = "No valid color properties found"
            return
        }
        viewModelScope.launch {
            val updated = uiState.value.prefs.customThemes + parsed
            repo.saveCustomThemes(updated)
            repo.setActiveThemeId(parsed.id)
            _statusMessage.value = "Applied theme '${parsed.name}'"
        }
    }

    fun saveCustomTheme(profile: TerminalThemeProfile) {
        viewModelScope.launch {
            val existing = uiState.value.prefs.customThemes.filterNot { it.id == profile.id }
            repo.saveCustomThemes(existing + profile)
            repo.setActiveThemeId(profile.id)
            _statusMessage.value = "Saved theme '${profile.name}'"
        }
    }

    fun deleteCustomTheme(themeId: String) {
        viewModelScope.launch {
            val updated = uiState.value.prefs.customThemes.filterNot { it.id == themeId }
            repo.saveCustomThemes(updated)
            if (uiState.value.prefs.activeThemeId == themeId) {
                repo.setActiveThemeId(BuiltInThemes.first().id)
            }
        }
    }

    // --- Termux Migration ---

    fun importTermuxFolder(treeUri: Uri) {
        viewModelScope.launch {
            _isImportingTermux.value = true
            val result = runCatching { termuxImporter.importFromDocumentTree(treeUri) }
            result.onSuccess { res ->
                applyImportResult(res.summary, res.importedTheme)
            }.onFailure { err ->
                _statusMessage.value = "Import failed: ${err.message}"
            }
            _isImportingTermux.value = false
        }
    }

    fun importTermuxArchiveOrProperties(fileUri: Uri) {
        viewModelScope.launch {
            _isImportingTermux.value = true
            val result = runCatching { termuxImporter.importFromFileUri(fileUri) }
            result.onSuccess { res ->
                applyImportResult(res.summary, res.importedTheme)
            }.onFailure { err ->
                _statusMessage.value = "Import failed: ${err.message}"
            }
            _isImportingTermux.value = false
        }
    }

    private suspend fun applyImportResult(
        summary: TermuxImportSummary,
        importedTheme: TerminalThemeProfile?
    ) {
        repo.saveLastTermuxImport(summary)
        if (importedTheme != null) {
            val updated = uiState.value.prefs.customThemes.filterNot { it.name == importedTheme.name } + importedTheme
            repo.saveCustomThemes(updated)
            repo.setActiveThemeId(importedTheme.id)
        }
        // Reload rc env & aliases into all open panes
        val (envs, aliases) = shellEngine.parseRcEnvironment()
        _tabs.update { tabs ->
            tabs.map { tab ->
                tab.copy(
                    primaryPane = tab.primaryPane.copy(
                        envVars = tab.primaryPane.envVars + envs,
                        aliases = tab.primaryPane.aliases + aliases
                    ),
                    secondaryPane = tab.secondaryPane?.copy(
                        envVars = tab.secondaryPane.envVars + envs,
                        aliases = tab.secondaryPane.aliases + aliases
                    )
                )
            }
        }
        refreshBrowserFiles(shellEngine.homeDir.absolutePath)
        _statusMessage.value = summary.notes
    }

    // --- Snippets ---

    fun addSnippet(name: String, description: String, command: String, category: String) {
        if (name.isBlank() || command.isBlank()) return
        viewModelScope.launch {
            val item = CommandSnippet(
                name = name.trim(),
                description = description.trim(),
                commandTemplate = command.trim(),
                category = category.trim().ifBlank { "Custom" }
            )
            repo.saveSnippets(listOf(item) + uiState.value.prefs.snippets)
            _statusMessage.value = "Saved workflow '${item.name}'"
        }
    }

    fun toggleSnippetFavorite(id: String) {
        viewModelScope.launch {
            val updated = uiState.value.prefs.snippets.map {
                if (it.id == id) it.copy(isFavorite = !it.isFavorite) else it
            }
            repo.saveSnippets(updated)
        }
    }

    fun deleteSnippet(id: String) {
        viewModelScope.launch {
            repo.saveSnippets(uiState.value.prefs.snippets.filterNot { it.id == id })
        }
    }

    // --- Home File Browser ---

    fun refreshBrowserFiles(dirPath: String) {
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                val dir = File(dirPath).takeIf { it.exists() && it.isDirectory } ?: shellEngine.homeDir
                _currentBrowserDir.value = dir.absolutePath
                (dir.listFiles()?.toList() ?: emptyList())
                    .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                    .map { f ->
                        HomeFileItem(
                            name = f.name,
                            path = f.absolutePath,
                            isDirectory = f.isDirectory,
                            sizeBytes = if (f.isFile) f.length() else 0L,
                            isHidden = f.name.startsWith(".")
                        )
                    }
            }
            _browserFiles.value = items
        }
    }

    fun navigateBrowserUp() {
        val current = File(_currentBrowserDir.value)
        val homeCanonical = shellEngine.homeDir.canonicalPath
        val parent = current.parentFile ?: return
        if (parent.canonicalPath.startsWith(homeCanonical)) {
            refreshBrowserFiles(parent.absolutePath)
        }
    }

    fun openFilePreview(path: String) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                val f = File(path)
                if (!f.exists() || !f.isFile) return@withContext null
                if (f.length() > 128_000L) {
                    f.inputStream().bufferedReader().use { r ->
                        val buf = CharArray(8192)
                        val count = r.read(buf)
                        if (count > 0) String(buf, 0, count) + "\n\n[Truncated preview > 128KB]" else ""
                    }
                } else {
                    f.readText()
                }
            }
            if (content != null) {
                _previewFile.value = path to content
            }
        }
    }

    fun saveFilePreview(path: String, newContent: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                File(path).writeText(newContent)
            }
            _previewFile.value = null
            _statusMessage.value = "Saved ${File(path).name}"
        }
    }

    fun closeFilePreview() {
        _previewFile.value = null
    }

    fun cdToDirectory(path: String) {
        val activePane = uiState.value.activeTab?.activePane ?: return
        updatePane(activePane.id) { it.copy(workingDir = path) }
        closeSheet()
        _statusMessage.value = "cd ${shellEngine.formatPromptPath(path)}"
    }

    // --- SSH / PTY / Keystore / Termux Onboarding ---

    private fun isSshActive(): Boolean = sshTransport.connectionState.value is SshConnectionState.Connected

    fun saveSshConfig(config: SshConnectionConfig) {
        viewModelScope.launch {
            repo.saveSshConfig(config)
        }
    }

    fun connectSsh(config: SshConnectionConfig = uiState.value.prefs.sshConfig) {
        viewModelScope.launch {
            repo.saveSshConfig(config)
            oscTap.reset(clearBlocks = false)
            vtEngine.reset()
            vtEngine.feedText("\u001B[2mConnecting to ${config.hostPort} via SSH…\u001B[0m\r\n")
            val result = sshTransport.connect(
                config = config,
                cols = lastPtyCols,
                rows = lastPtyRows,
                widthPx = lastPtyWidthPx,
                heightPx = lastPtyHeightPx
            )
            result.onFailure { err ->
                val state = sshTransport.connectionState.value
                if (state !is SshConnectionState.HostKeyMismatch) {
                    _statusMessage.value = err.message ?: "SSH connection failed"
                }
            }
        }
    }

    fun disconnectSsh() {
        viewModelScope.launch {
            sshTransport.disconnect()
            TermixSessionService.stop(getApplication())
            _statusMessage.value = "SSH disconnected — Offline Local Preview active"
        }
    }

    fun trustMismatchedHostKeyAndReconnect(hostPort: String, newFingerprint: String) {
        viewModelScope.launch {
            repo.savePinnedHostKey(hostPort, newFingerprint)
            connectSsh(uiState.value.prefs.sshConfig)
        }
    }

    fun copySshPublicKey() {
        val pub = _sshKeyIdentity.value.publicKeyLine
        if (pub.isBlank()) return
        clipboardManager.setPrimaryClip(ClipData.newPlainText("TermiX SSH Public Key", pub))
        _statusMessage.value = "Public key copied to clipboard"
    }

    fun regenerateSshKey() {
        viewModelScope.launch(Dispatchers.IO) {
            val identity = sshKeyManager.regenerateKey()
            _sshKeyIdentity.value = identity
            withContext(Dispatchers.Main) {
                _statusMessage.value = "New ${identity.algorithmLabel} key generated — run Termux setup again"
            }
        }
    }

    fun copySetupCommandAndOpenTermux(command: String) {
        val launched = TermuxBootstrapHelper.copyAndOpenTermux(getApplication(), command)
        _statusMessage.value = if (launched) {
            "Setup command copied! Paste it into Termux and press Enter."
        } else {
            "Setup command copied to clipboard (install Termux from F-Droid/GitHub)."
        }
    }

    fun autoSetupViaRunCommand(command: String) {
        when (val res = TermuxBootstrapHelper.tryAutoSetupViaRunCommand(getApplication(), command)) {
            is TermuxBootstrapHelper.RunCommandResult.Sent -> {
                _sshRunCommandFeedback.value = null
                _statusMessage.value = "Auto-setup command sent to Termux! Waiting 2s then tap Connect."
            }
            is TermuxBootstrapHelper.RunCommandResult.MissingRuntimePermission -> {
                _sshRunCommandFeedback.value =
                    "Termux RUN_COMMAND permission is not granted. Enable external apps in Termux or use 'Copy Setup Command & Open Termux'."
            }
            is TermuxBootstrapHelper.RunCommandResult.Failed -> {
                _sshRunCommandFeedback.value = res.reason
            }
        }
    }

    fun reportRunCommandFeedback(message: String) {
        _sshRunCommandFeedback.value = message
    }

    fun copyTermuxPropertiesHint() {
        val line = "echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"
        clipboardManager.setPrimaryClip(ClipData.newPlainText("Termux Properties", line))
        _statusMessage.value = "Copied allow-external-apps command"
    }

    fun attachPtyByteTap(tap: PtyByteTap) {
        vtEngine.ptyByteTap = tap
    }

    // --- WO2: Lifecycle, OSC 133 Shell Integration, Command Blocks & >15s Alerts ---

    fun setAppInBackground(inBackground: Boolean) {
        _isAppInBackground.value = inBackground
    }

    fun handleIncomingIntent(intent: Intent?) {
        when (val action = ShareToProjectHelper.parseIncomingIntent(getApplication(), intent)) {
            is IncomingIntentAction.None -> Unit
            is IncomingIntentAction.AiBridgePayload -> {
                _incomingAiBridgeBanner.value = null
                aiBridge.openWithIncomingPayload(action.rawText)
                _statusMessage.value = "Loaded @@termix-bridge payload (${action.rawText.length} chars)"
            }
            is IncomingIntentAction.StageAiBlock -> {
                val block = oscTap.capturedBlocks.value.firstOrNull { it.id == action.blockId }
                if (block != null) {
                    stageSshBlockErrorForAi(block)
                } else {
                    _statusMessage.value = "Command block no longer in buffer"
                }
            }
            is IncomingIntentAction.ShareItems -> {
                queueShareItemsAndOpenSheet(action.items)
            }
        }
    }

    fun dismissAiBridgeBanner() {
        _incomingAiBridgeBanner.value = null
    }

    fun openDocumentsForUpload(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                ShareToProjectHelper.resolvePendingItemsFromUris(getApplication(), uris)
            }
            if (items.isNotEmpty()) {
                queueShareItemsAndOpenSheet(items)
            } else {
                _statusMessage.value = "Could not read selected file(s)"
            }
        }
    }

    private fun queueShareItemsAndOpenSheet(items: List<PendingShareItem>) {
        _pendingShareItems.value = items
        _uploadedShareResults.value = emptyList()
        _shareTargetDir.value = oscTap.liveRemoteCwd.value.ifBlank { Osc133StreamTap.DEFAULT_TERMUX_HOME }
        _activeSheet.value = ActiveSheet.ShareToProject
    }

    fun refreshShellHookStatus() {
        if (!isSshActive()) return
        viewModelScope.launch {
            _shellIntegrationStatus.value = ShellIntegrationStatus.CHECKING
            _shellIntegrationStatus.value = shellIntegrationManager.checkStatus()
        }
    }

    fun installShellIntegration() {
        if (!isSshActive()) {
            _statusMessage.value = "Connect Termux SSH first"
            return
        }
        viewModelScope.launch {
            _shellIntegrationStatus.value = ShellIntegrationStatus.INSTALLING
            shellIntegrationManager.install().onSuccess {
                val verified = shellIntegrationManager.checkStatus()
                _shellIntegrationStatus.value = verified
                if (verified == ShellIntegrationStatus.INSTALLED) {
                    _statusMessage.value = "OSC 133 hook installed! Tap 'Activate in Shell' or open a new prompt."
                } else {
                    _statusMessage.value = "OSC 133 install incomplete ($verified). Please retry."
                }
            }.onFailure { err ->
                val actual = shellIntegrationManager.checkStatus()
                _shellIntegrationStatus.value = if (actual == ShellIntegrationStatus.NOT_INSTALLED || actual == ShellIntegrationStatus.PARTIALLY_INSTALLED) {
                    actual
                } else {
                    ShellIntegrationStatus.ERROR
                }
                _statusMessage.value = "OSC 133 install failed: ${err.message}"
            }
        }
    }

    fun uninstallShellIntegration() {
        if (!isSshActive()) return
        viewModelScope.launch {
            shellIntegrationManager.uninstall().onSuccess {
                _shellIntegrationStatus.value = ShellIntegrationStatus.NOT_INSTALLED
                _statusMessage.value = "Removed TermiX OSC 133 shell hook"
            }.onFailure { err ->
                _statusMessage.value = "Uninstall failed: ${err.message}"
            }
        }
    }

    fun sourceShellHookInActiveShell() {
        if (!isSshActive()) {
            _statusMessage.value = "Connect Termux SSH first"
            return
        }
        viewModelScope.launch {
            var verified = shellIntegrationManager.checkStatus()
            if (verified != ShellIntegrationStatus.INSTALLED) {
                _shellIntegrationStatus.value = ShellIntegrationStatus.INSTALLING
                val installRes = shellIntegrationManager.install()
                if (installRes.isFailure) {
                    _shellIntegrationStatus.value = ShellIntegrationStatus.ERROR
                    _statusMessage.value = "OSC 133 install failed: ${installRes.exceptionOrNull()?.message ?: "check SSH/SFTP"}"
                    return@launch
                }
                verified = shellIntegrationManager.checkStatus()
            }
            _shellIntegrationStatus.value = verified
            if (verified != ShellIntegrationStatus.INSTALLED) {
                _statusMessage.value = "OSC 133 hook file not verified on remote host."
                return@launch
            }
            sendSshRawText(" . \"\$HOME/.config/termix/shell_integration.sh\"\r")
            _activeSheet.value = ActiveSheet.None
            _statusMessage.value = "Activated OSC 133 hook in active shell"
        }
    }

    fun clearSshCommandBlocks() {
        oscTap.clearCapturedBlocks()
    }

    fun copySshBlockOutput(block: SshCommandBlock) {
        val clean = block.plainText.ifBlank { block.command }
        copyToClipboard(clean, ClipboardSource.BLOCK_COPY, announce = true, filePrefix = "ssh_block")
    }

    fun copySshBlockErrors(block: SshCommandBlock) {
        val errText = if (block.problems.isNotEmpty()) {
            block.problems.joinToString("\n") { "${it.locationLabel}: ${it.message}" }
        } else {
            val pseudo = CommandBlock(
                command = block.command,
                workingDir = block.workingDir,
                outputLines = block.ansiLines,
                exitCode = block.exitCode,
                isRunning = false
            )
            OutputExtractor.extractErrorsText(pseudo)
        }
        if (errText.isBlank()) {
            _statusMessage.value = "No errors extracted from this command"
            return
        }
        copyToClipboard(errText, ClipboardSource.ERRORS_ONLY, announce = true, filePrefix = "ssh_errors")
    }

    fun saveSshBlockToDownloads(block: SshCommandBlock) {
        viewModelScope.launch {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val content = buildString {
                appendLine("# TermiX SSH Command Log")
                appendLine("# Command : ${block.command}")
                appendLine("# Dir     : ${block.workingDir}")
                appendLine("# Time    : ${fmt.format(Date(block.startedAtEpochMs))}")
                appendLine("# Exit    : ${block.exitCode} (${block.durationMs}ms)")
                appendLine("# ----------------------------------------")
                appendLine(block.plainText)
            }
            runCatching {
                OutputExporter.saveTextToDownloads(
                    context = getApplication(),
                    content = content,
                    prefix = block.command.substringBefore(' ')
                )
            }.onSuccess { exported ->
                oscTap.updateBlockExportPaths(block.id, downloadsPath = exported.displayLocation)
                _statusMessage.value = "Saved (${OutputExporter.formatByteSize(exported.byteSize)}) to ${exported.displayLocation}"
            }.onFailure { err ->
                _statusMessage.value = "Save failed: ${err.message}"
            }
        }
    }

    fun saveSshBlockToTermuxLogs(block: SshCommandBlock) {
        if (!isSshActive()) {
            _statusMessage.value = "SSH disconnected — save locally to Downloads instead"
            return
        }
        viewModelScope.launch {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(block.startedAtEpochMs))
            val safeCmd = ShareToProjectHelper.sanitizeFileName(block.command.substringBefore(' '), "cmd").take(28)
            val remotePath = "~/termix-logs/$stamp-$safeCmd.txt"
            val body = buildString {
                appendLine("# TermiX SSH Command Log")
                appendLine("# Command : ${block.command}")
                appendLine("# Dir     : ${block.workingDir}")
                appendLine("# Exit    : ${block.exitCode} (${block.durationMs}ms)")
                appendLine("# ----------------------------------------")
                appendLine(block.plainText)
            }
            sshTransport.writeFileAtomic(remotePath, body.toByteArray(Charsets.UTF_8), preserveMode = false)
                .onSuccess {
                    oscTap.updateBlockExportPaths(block.id, sftpPath = remotePath)
                    _statusMessage.value = "Saved log to $remotePath"
                }
                .onFailure { err ->
                    _statusMessage.value = "Termux log save failed: ${err.message}"
                }
        }
    }

    fun stageSshBlockErrorForAi(block: SshCommandBlock) {
        aiBridge.openPackTab(attachedBlock = block)
    }

    fun copyRedactedStagedError(redacted: String) {
        copyToClipboard(redacted, ClipboardSource.ERRORS_ONLY, announce = true)
        _stagedAiErrorDraft.value = null
        _activeSheet.value = ActiveSheet.None
    }

    // --- WO2: Dual-Mode Composer Actions ---

    fun setComposerMode(mode: SshComposerMode) {
        _composerMode.value = mode
    }

    fun updateComposerDraft(draft: String) {
        _composerDraft.value = draft
    }

    fun toggleComposerAutoSanitize() {
        _composerAutoSanitize.value = !_composerAutoSanitize.value
    }

    fun insertComposerPayload(payload: String) {
        if (!isSshActive() || payload.isEmpty()) return
        val normalized = payload.replace("\r\n", "\n").replace("\r", "\n")
        if (vtEngine.isBracketedPasteActive.value) {
            sendSshRawText("\u001B[200~$normalized\u001B[201~")
        } else {
            sendSshRawText(normalized)
        }
    }

    fun runComposerPayload(payload: String) {
        if (!isSshActive() || payload.isBlank()) return
        val normalized = payload.replace("\r\n", "\n").replace("\r", "\n")
        if (normalized.contains('\n')) {
            if (vtEngine.isBracketedPasteActive.value) {
                sendSshRawText("\u001B[200~$normalized\u001B[201~\r")
            } else {
                sendSshRawText(normalized.replace("\n", "\r") + "\r")
            }
        } else {
            sendSshRawText("$normalized\r")
        }
    }

    // --- WO2: Share-to-Project SFTP Actions ---

    fun updateSingleShareFileName(newName: String) {
        _pendingShareItems.update { items ->
            if (items.size != 1) items
            else listOf(items.first().copy(fileName = newName))
        }
    }

    fun updateShareTargetDir(dir: String) {
        _shareTargetDir.value = dir
    }

    fun setShareCollisionPolicy(policy: ShareCollisionPolicy) {
        _shareCollisionPolicy.value = policy
    }

    fun browseRemoteShareDir(dirPath: String) {
        if (!isSshActive()) return
        viewModelScope.launch {
            _isBrowsingRemoteShare.value = true
            sshTransport.listFiles(dirPath.ifBlank { "~" })
                .onSuccess { entries -> _remoteShareEntries.value = entries }
                .onFailure { err -> _statusMessage.value = "SFTP browse failed: ${err.message}" }
            _isBrowsingRemoteShare.value = false
        }
    }

    fun createRemoteShareSubdir(folderName: String) {
        if (!isSshActive()) return
        val cleanFolder = ShareToProjectHelper.sanitizeFileName(folderName, "folder")
        val base = _shareTargetDir.value.trimEnd('/').ifBlank { "~" }
        val newPath = "$base/$cleanFolder"
        viewModelScope.launch {
            sshTransport.mkdirs(newPath)
                .onSuccess {
                    _shareTargetDir.value = newPath
                    browseRemoteShareDir(newPath)
                    _statusMessage.value = "Created folder $cleanFolder"
                }
                .onFailure { err ->
                    _statusMessage.value = "mkdir failed: ${err.message}"
                }
        }
    }

    fun connectSshAndUploadPending() {
        pendingAutoUploadOnConnect = true
        connectSsh(uiState.value.prefs.sshConfig)
    }

    fun uploadPendingSharesNow() {
        val items = _pendingShareItems.value
        if (items.isEmpty() || _isUploadingShare.value) return
        if (!isSshActive()) {
            _statusMessage.value = "Connect Termux SSH first"
            return
        }

        viewModelScope.launch {
            _isUploadingShare.value = true
            _shareUploadBytesDone.value = 0L
            _shareUploadBytesTotal.value = items.sumOf { it.sizeBytes }

            val homeDir = sshTransport.getHomeDirectory().getOrDefault(Osc133StreamTap.DEFAULT_TERMUX_HOME)
            val rawTargetDir = _shareTargetDir.value.trim().ifBlank { oscTap.liveRemoteCwd.value }
            val resolvedTargetDir = when {
                rawTargetDir == "~" -> homeDir
                rawTargetDir.startsWith("~/") -> "${homeDir.trimEnd('/')}/${rawTargetDir.removePrefix("~/")}"
                else -> rawTargetDir
            }.trimEnd('/').ifBlank { homeDir }

            val mkdirRes = sshTransport.mkdirs(resolvedTargetDir)
            if (mkdirRes.isFailure) {
                _isUploadingShare.value = false
                _statusMessage.value = "Could not prepare target directory: ${mkdirRes.exceptionOrNull()?.message}"
                return@launch
            }

            val results = mutableListOf<UploadedShareResult>()
            var completedBytes = 0L
            val app = getApplication<Application>()

            for (item in items) {
                val baseName = ShareToProjectHelper.sanitizeFileName(item.fileName)
                var chosenName = baseName
                if (_shareCollisionPolicy.value == ShareCollisionPolicy.AUTO_RENAME) {
                    var idx = 1
                    while (sshTransport.remoteFileExists("$resolvedTargetDir/$chosenName").getOrDefault(false)) {
                        chosenName = ShareToProjectHelper.indexedCollisionName(baseName, idx++)
                    }
                }
                val destPath = "$resolvedTargetDir/$chosenName"

                val uploadRes = withContext(Dispatchers.IO) {
                    val inline = item.inlineText
                    if (inline != null) {
                        val bytes = inline.toByteArray(Charsets.UTF_8)
                        ByteArrayInputStream(bytes).use { stream ->
                            sshTransport.uploadStream(stream, destPath) { done ->
                                _shareUploadBytesDone.value = completedBytes + done
                            }
                        }
                    } else {
                        val uri = Uri.parse(item.uriString)
                        app.contentResolver.openInputStream(uri)?.use { stream ->
                            sshTransport.uploadStream(stream, destPath) { done ->
                                _shareUploadBytesDone.value = completedBytes + done
                            }
                        } ?: Result.failure(IllegalStateException("Unable to open stream for ${item.fileName}"))
                    }
                }

                if (uploadRes.isFailure) {
                    _isUploadingShare.value = false
                    _statusMessage.value = "Upload failed (${item.fileName}): ${uploadRes.exceptionOrNull()?.message}"
                    return@launch
                }

                val uploadedBytes = if (item.sizeBytes > 0) item.sizeBytes else (_shareUploadBytesDone.value - completedBytes).coerceAtLeast(0L)
                completedBytes += uploadedBytes
                _shareUploadBytesDone.value = completedBytes

                val relPath = ShareToProjectHelper.computeRelativePath(
                    remoteFullPath = destPath,
                    remoteCwd = oscTap.liveRemoteCwd.value,
                    homeDir = homeDir
                )
                val escapedRel = ShareToProjectHelper.shellEscapePath(relPath)
                results.add(
                    UploadedShareResult(
                        fileName = chosenName,
                        remoteFullPath = destPath,
                        relativePath = relPath,
                        shellEscapedRelativePath = escapedRel,
                        bytesUploaded = uploadedBytes
                    )
                )
            }

            _uploadedShareResults.value = results
            _pendingShareItems.value = emptyList()
            _isUploadingShare.value = false

            if (results.isNotEmpty()) {
                val clipVal = results.joinToString(" ") { it.shellEscapedRelativePath }
                copyToClipboard(clipVal, ClipboardSource.USER_COPY, announce = false)
                _statusMessage.value = "Uploaded ${results.size} file(s) & copied relative path"
            }
        }
    }

    fun copyUploadedRelativePath(escapedPath: String) {
        copyToClipboard(escapedPath, ClipboardSource.USER_COPY, announce = true)
    }

    fun insertUploadedRelativePathInTerminal(escapedPath: String) {
        if (isSshActive()) {
            sendSshRawText(escapedPath)
            _activeSheet.value = ActiveSheet.None
            _statusMessage.value = "Inserted $escapedPath into terminal"
        } else {
            val paneId = uiState.value.activeTab?.activePane?.id
            if (paneId != null) {
                appendToPaneInput(paneId, escapedPath)
                _activeSheet.value = ActiveSheet.None
            }
        }
    }

    fun sendSshDirectInput(paneId: String, text: String) {
        if (text.isEmpty()) return
        val pane = findPane(paneId)
        val ctrl = pane?.ctrlActive == true
        val alt = pane?.altActive == true
        if (ctrl && text.length == 1) {
            val ch = text[0].lowercaseChar()
            if (ch in 'a'..'z') {
                val ctrlByte = (ch.code - 'a'.code + 1).toByte()
                updatePane(paneId) { it.copy(ctrlActive = false) }
                _ptyUserInputTick.update { it + 1L }
                sshTransport.enqueueStdin(byteArrayOf(ctrlByte))
                return
            }
        }
        if (alt) {
            updatePane(paneId) { it.copy(altActive = false) }
            sendSshRawText("\u001B$text")
            return
        }
        sendSshRawText(text)
    }

    fun sendSshBackspace() {
        _ptyUserInputTick.update { it + 1L }
        sshTransport.enqueueStdin(byteArrayOf(0x7F))
    }

    fun sendSshEnter() {
        sendSshRawText("\r")
    }

    fun sendSshRawText(text: String) {
        if (text.isNotEmpty()) {
            _ptyUserInputTick.update { it + 1L }
        }
        sshTransport.enqueueText(text)
    }

    fun resizeSshPty(cols: Int, rows: Int, widthPx: Int, heightPx: Int) {
        lastPtyCols = cols
        lastPtyRows = rows
        lastPtyWidthPx = widthPx
        lastPtyHeightPx = heightPx
        vtEngine.resize(cols, rows)
        sshTransport.resizePty(cols, rows, widthPx, heightPx)
    }

    fun copyLivePtyOutput() {
        val plain = vtEngine.snapshot.value.allLinesPlainText(includeScrollback = true)
        if (plain.isBlank()) return
        copyToClipboard(plain, ClipboardSource.BLOCK_COPY, announce = true, filePrefix = "termux_pty")
    }

    fun saveLivePtyToDownloads() {
        val plain = vtEngine.snapshot.value.allLinesPlainText(includeScrollback = true)
        if (plain.isBlank()) return
        viewModelScope.launch {
            runCatching {
                OutputExporter.saveTextToDownloads(
                    context = getApplication(),
                    content = plain,
                    prefix = "termux_pty"
                )
            }.onSuccess { exported ->
                _statusMessage.value = "Saved (${OutputExporter.formatByteSize(exported.byteSize)}) to ${exported.displayLocation}"
            }.onFailure { err ->
                _statusMessage.value = "Save failed: ${err.message}"
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        TermixSessionService.stop(getApplication())
    }

    // --- Helpers ---

    private fun findPane(paneId: String): TerminalPaneState? {
        _tabs.value.forEach { tab ->
            if (tab.primaryPane.id == paneId) return tab.primaryPane
            if (tab.secondaryPane?.id == paneId) return tab.secondaryPane
        }
        return null
    }

    private fun updatePane(paneId: String, transform: (TerminalPaneState) -> TerminalPaneState) {
        _tabs.update { tabs ->
            tabs.map { tab ->
                when {
                    tab.primaryPane.id == paneId -> tab.copy(primaryPane = transform(tab.primaryPane))
                    tab.secondaryPane?.id == paneId -> tab.copy(secondaryPane = transform(tab.secondaryPane))
                    else -> tab
                }
            }
        }
    }

    private fun updateBlock(
        paneId: String,
        blockId: String,
        transform: (CommandBlock) -> CommandBlock
    ) {
        updatePane(paneId) { pane ->
            pane.copy(
                blocks = pane.blocks.map { block ->
                    if (block.id == blockId) transform(block) else block
                }
            )
        }
    }
}
