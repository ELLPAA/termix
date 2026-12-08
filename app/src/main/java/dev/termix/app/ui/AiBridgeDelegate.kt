package dev.termix.app.ui

import android.app.Application
import android.content.ClipboardManager
import dev.termix.app.engine.AiBridgeShareHelper
import dev.termix.app.engine.Osc133StreamTap
import dev.termix.app.engine.ProjectContextPacker
import dev.termix.app.engine.SftpPatchApplier
import dev.termix.app.engine.SshTransport
import dev.termix.app.engine.TermixBridgeParser
import dev.termix.app.engine.TransportRemotePatchFs
import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.AiBridgeTab
import dev.termix.app.model.AiUndoBatch
import dev.termix.app.model.ClipboardBridgeOffer
import dev.termix.app.model.LineEndingStyle
import dev.termix.app.model.PackedFileSnapshot
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.SshCommandBlock
import dev.termix.app.ui.components.AiBridgeUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiBridgeDelegate(
    private val app: Application,
    private val scope: CoroutineScope,
    private val clipboardManager: ClipboardManager,
    private val sshTransport: SshTransport,
    private val isSshActive: () -> Boolean,
    private val getLiveRemoteCwd: () -> String,
    private val getLatestBlock: () -> SshCommandBlock?,
    private val sendSshRawText: (String) -> Unit,
    private val openAiBridgeSheet: () -> Unit,
    private val closeSheet: () -> Unit,
    private val postStatus: (String) -> Unit
) {
    private val remoteFs = TransportRemotePatchFs(sshTransport)
    private var lastScanGitStatus: String = ""
    private var lastScanAllPaths: List<String> = emptyList()
    private var dismissedClipboardSha: String? = null

    private val _state = MutableStateFlow(
        AiBridgeUiState(projectRoot = Osc133StreamTap.DEFAULT_TERMUX_HOME)
    )
    val state: StateFlow<AiBridgeUiState> = _state.asStateFlow()

    private val _clipboardOffer = MutableStateFlow<ClipboardBridgeOffer?>(null)
    val clipboardOffer: StateFlow<ClipboardBridgeOffer?> = _clipboardOffer.asStateFlow()

    fun openPackTab(attachedBlock: SshCommandBlock? = null) {
        val currentRoot = _state.value.projectRoot
        val cwd = getLiveRemoteCwd().ifBlank { Osc133StreamTap.DEFAULT_TERMUX_HOME }
        val resolvedRoot = if (currentRoot.isBlank() || currentRoot == Osc133StreamTap.DEFAULT_TERMUX_HOME) {
            attachedBlock?.workingDir?.ifBlank { cwd } ?: cwd
        } else currentRoot

        _state.update {
            it.copy(
                activeTab = AiBridgeTab.PACK_SHARE,
                projectRoot = resolvedRoot,
                attachedBlock = attachedBlock ?: it.attachedBlock,
                statusBanner = null
            )
        }
        openAiBridgeSheet()
        if (isSshActive() && (_state.value.candidateFiles.isEmpty() || _state.value.projectRoot != resolvedRoot)) {
            scanProject()
        } else if (attachedBlock != null) {
            selectMentionedErrorFiles()
        }
    }

    fun openWithIncomingPayload(rawText: String) {
        val currentRoot = _state.value.projectRoot.ifBlank {
            getLiveRemoteCwd().ifBlank { Osc133StreamTap.DEFAULT_TERMUX_HOME }
        }
        _state.update {
            it.copy(
                activeTab = AiBridgeTab.REVIEW_APPLY,
                projectRoot = currentRoot,
                responseDraft = rawText,
                statusBanner = null
            )
        }
        _clipboardOffer.value = null
        openAiBridgeSheet()
        parseAndStageResponse(rawText)
    }

    fun selectTab(tab: AiBridgeTab) {
        _state.update { it.copy(activeTab = tab, statusBanner = null) }
        if (tab == AiBridgeTab.PACK_SHARE && isSshActive() && _state.value.candidateFiles.isEmpty()) {
            scanProject()
        }
    }

    fun updateProjectRoot(root: String) {
        _state.update { it.copy(projectRoot = root) }
    }

    fun scanProject() {
        if (!isSshActive()) {
            _state.update { it.copy(statusBanner = "Connect Termux SSH first to scan project files.") }
            return
        }
        val root = _state.value.projectRoot.ifBlank { getLiveRemoteCwd() }
        scope.launch {
            _state.update { it.copy(isScanning = true, statusBanner = null) }
            val result = ProjectContextPacker.scanProject(
                sshTransport = sshTransport,
                projectRoot = root,
                attachedBlock = _state.value.attachedBlock
            )
            result.onSuccess { scan ->
                lastScanGitStatus = scan.gitStatusShort
                lastScanAllPaths = scan.candidateFiles.map { it.relativePath }
                val autoErrorFiles = scan.candidateFiles
                    .filter { !it.isBlockedSensitive && it.isMentionedInError }
                    .map { it.relativePath }
                    .toSet()
                val preservedSelection = _state.value.selectedFiles
                    .filter { sel -> scan.candidateFiles.any { !it.isBlockedSensitive && it.relativePath == sel } }
                    .toSet()
                val nextSelection = if (preservedSelection.isNotEmpty()) preservedSelection else autoErrorFiles

                _state.update {
                    it.copy(
                        projectRoot = scan.projectRoot,
                        isScanning = false,
                        isGitRepo = scan.isGitRepo,
                        aiIgnoreRulesCount = scan.aiIgnoreRulesCount,
                        candidateFiles = scan.candidateFiles,
                        selectedFiles = nextSelection,
                        statusBanner = "Scanned ${scan.candidateFiles.size} file(s)" +
                            if (scan.isGitRepo) " (Git repo)" else " (Folder scan)"
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isScanning = false,
                        statusBanner = "Scan failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun updateFileFilter(query: String) {
        _state.update { it.copy(fileFilterQuery = query) }
    }

    fun toggleFileSelection(relativePath: String) {
        _state.update { cur ->
            val item = cur.candidateFiles.firstOrNull { it.relativePath == relativePath }
            if (item?.isBlockedSensitive == true) return@update cur
            val next = if (relativePath in cur.selectedFiles) {
                cur.selectedFiles - relativePath
            } else {
                cur.selectedFiles + relativePath
            }
            cur.copy(selectedFiles = next)
        }
    }

    fun selectAllTracked() {
        _state.update { cur ->
            val eligible = ProjectContextPacker.selectAllEligiblePaths(cur.candidateFiles, maxCount = 40)
            val totalEligible = cur.candidateFiles.count {
                !it.isBlockedSensitive &&
                    !it.isExcludedFromSelectAll &&
                    ProjectContextPacker.checkSensitiveDenylist(it.relativePath) == null &&
                    ProjectContextPacker.nonCodeOrHeavyReason(it.relativePath, it.sizeBytes) == null
            }
            val skippedHeavy = cur.candidateFiles.count { !it.isBlockedSensitive && it.isExcludedFromSelectAll }
            cur.copy(
                selectedFiles = eligible,
                statusBanner = when {
                    totalEligible > 40 ->
                        "Selected top 40 eligible code files (skipped non-code / >64 KB assets)."
                    skippedHeavy > 0 ->
                        "Selected ${eligible.size} code file(s) (skipped $skippedHeavy non-code / >64 KB file(s))."
                    else -> null
                }
            )
        }
    }

    fun selectErrorFiles() {
        _state.update { cur ->
            val errFiles = cur.candidateFiles
                .filter { !it.isBlockedSensitive && it.isMentionedInError }
                .map { it.relativePath }
                .toSet()
            cur.copy(selectedFiles = errFiles)
        }
    }

    fun clearFileSelection() {
        _state.update { it.copy(selectedFiles = emptySet()) }
    }

    fun updateTaskInstruction(task: String) {
        _state.update { it.copy(taskInstruction = task) }
    }

    fun toggleIncludeGitDiff(include: Boolean) {
        _state.update { it.copy(includeGitDiff = include) }
    }

    fun toggleAttachedBlock(block: SshCommandBlock?) {
        _state.update { it.copy(attachedBlock = block) }
    }

    fun packContext(preserveSessionNonce: String? = null) {
        if (!isSshActive()) {
            _state.update { it.copy(statusBanner = "Connect Termux SSH first to pack remote files.") }
            return
        }
        val snapshot = _state.value
        scope.launch {
            _state.update { it.copy(isPacking = true, statusBanner = null) }
            val result = ProjectContextPacker.packContext(
                sshTransport = sshTransport,
                projectRoot = snapshot.projectRoot.ifBlank { getLiveRemoteCwd() },
                selectedRelativePaths = snapshot.selectedFiles.toList(),
                taskInstruction = snapshot.taskInstruction,
                attachedBlock = snapshot.attachedBlock,
                includeGitDiff = snapshot.includeGitDiff,
                gitStatusShort = lastScanGitStatus,
                allTreePaths = lastScanAllPaths,
                existingNonce = preserveSessionNonce
            )
            result.onSuccess { bundle ->
                _state.update {
                    it.copy(
                        isPacking = false,
                        packedBundle = bundle,
                        activeSession = bundle.session,
                        statusBanner = "Packed ${bundle.packedFileCount} file(s) • session=${bundle.session.nonce}" +
                            if (bundle.totalRedactions > 0) " • ${bundle.totalRedactions} secret(s) redacted" else ""
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isPacking = false,
                        statusBanner = "Pack failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun copyPackedPrompt() {
        val bundle = _state.value.packedBundle ?: return
        AiBridgeShareHelper.copyPromptSensitive(app, clipboardManager, bundle.promptText)
        postStatus("Copied AI context (session=${bundle.session.nonce}, marked sensitive)")
        _state.update { it.copy(statusBanner = "Copied prompt to clipboard (IS_SENSITIVE set).") }
    }

    fun sharePackedPrompt(forceFile: Boolean) {
        val bundle = _state.value.packedBundle ?: return
        AiBridgeShareHelper.launchShareIntent(
            context = app,
            promptText = bundle.promptText,
            sessionNonce = bundle.session.nonce,
            forceFile = forceFile
        ).onSuccess { sentAsFile ->
            val mode = if (sentAsFile) "as .txt FileProvider attachment" else "as inline text"
            _state.update { it.copy(statusBanner = "Opened share chooser $mode.") }
        }.onFailure { err ->
            _state.update { it.copy(statusBanner = "Share failed: ${err.message}") }
        }
    }

    fun pasteResponseFromClipboard() {
        val clipText = runCatching {
            clipboardManager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString()
        }.getOrNull()

        if (clipText.isNullOrBlank()) {
            _state.update { it.copy(statusBanner = "Clipboard is empty or has no text.") }
            return
        }
        _state.update { it.copy(responseDraft = clipText, statusBanner = null) }
        parseAndStageResponse(clipText)
    }

    fun updateResponseDraft(raw: String) {
        _state.update { it.copy(responseDraft = raw, statusBanner = null) }
        parseAndStageResponse(raw)
    }

    fun revalidateStagedPatches() {
        val raw = _state.value.responseDraft
        if (raw.isNotBlank()) {
            parseAndStageResponse(raw)
        }
    }

    private fun parseAndStageResponse(raw: String) {
        val cur = _state.value
        val parsed = TermixBridgeParser.parse(raw, cur.activeSession?.nonce)
        _state.update {
            it.copy(
                parseResult = parsed,
                testCommandDraft = parsed.testCommand ?: it.testCommandDraft,
                stagedPatches = emptyList()
            )
        }

        if (!parsed.headerFound || parsed.patches.isEmpty()) return
        if (!isSshActive()) {
            _state.update { it.copy(statusBanner = "Connect Termux SSH to compute SFTP diff against project files.") }
            return
        }

        scope.launch {
            _state.update { it.copy(isStagingDiff = true) }
            val staged = SftpPatchApplier.stagePatches(
                fs = remoteFs,
                projectRoot = cur.projectRoot.ifBlank { getLiveRemoteCwd() },
                parseResult = parsed,
                activeSession = cur.activeSession
            )
            _state.update {
                it.copy(
                    isStagingDiff = false,
                    stagedPatches = staged,
                    allowStaleOverride = false
                )
            }
        }
    }

    fun togglePatchSelection(relativePath: String) {
        _state.update { cur ->
            val updated = cur.stagedPatches.map { patch ->
                if (patch.relativePath == relativePath) patch.copy(isSelected = !patch.isSelected) else patch
            }
            cur.copy(stagedPatches = updated)
        }
    }

    fun toggleAllowStaleOverride(allow: Boolean) {
        _state.update { cur ->
            val updated = cur.stagedPatches.map { patch ->
                if (patch.gateStatus == PatchGateStatus.STALE_MODIFIED_ON_DISK) {
                    patch.copy(isSelected = allow)
                } else patch
            }
            cur.copy(allowStaleOverride = allow, stagedPatches = updated)
        }
    }

    fun applySelectedPatches() {
        if (!isSshActive()) {
            _state.update { it.copy(statusBanner = "Connect Termux SSH first.") }
            return
        }
        val cur = _state.value
        val sessionNonce = cur.activeSession?.nonce ?: cur.parseResult?.sessionNonce ?: "manual"
        scope.launch {
            _state.update { it.copy(isApplyingPatch = true, statusBanner = null) }
            val res = SftpPatchApplier.applySelectedPatches(
                fs = remoteFs,
                projectRoot = cur.projectRoot.ifBlank { getLiveRemoteCwd() },
                sessionNonce = sessionNonce,
                stagedPatches = cur.stagedPatches,
                allowStaleOverride = cur.allowStaleOverride
            )
            res.onSuccess { batch ->
                // Advance active session snapshots so immediate follow-up patches see fresh hashes
                val updatedSession = cur.activeSession?.let { sess ->
                    refreshSessionAfterBatch(sess, cur.stagedPatches)
                }
                _state.update { state ->
                    val nextTab = if (state.testCommandDraft.isNotBlank()) {
                        AiBridgeTab.VERIFY_TEST
                    } else state.activeTab
                    state.copy(
                        isApplyingPatch = false,
                        activeSession = updatedSession ?: state.activeSession,
                        undoStack = state.undoStack + batch,
                        stagedPatches = emptyList(),
                        activeTab = nextTab,
                        statusBanner = "Applied ${batch.files.size} file(s) atomically (backup: ${batch.batchId})"
                    )
                }
                postStatus("Applied ${batch.files.size} AI patch file(s) safely")
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        isApplyingPatch = false,
                        statusBanner = "Patch failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun requestUndoLastBatch() {
        val batch = _state.value.undoStack.lastOrNull() ?: return
        if (!isSshActive()) {
            postStatus("Connect Termux SSH to undo AI patch")
            return
        }
        scope.launch {
            val conflictCheck = SftpPatchApplier.checkUndoConflicts(remoteFs, batch)
            if (conflictCheck.modifiedSincePatchFiles.isNotEmpty()) {
                _state.update { it.copy(pendingUndoConflict = conflictCheck) }
            } else {
                executeUndo(batch)
            }
        }
    }

    fun confirmUndoWithConflicts() {
        val batch = _state.value.pendingUndoConflict?.batch ?: return
        _state.update { it.copy(pendingUndoConflict = null) }
        executeUndo(batch)
    }

    fun dismissUndoConflict() {
        _state.update { it.copy(pendingUndoConflict = null) }
    }

    private fun executeUndo(batch: AiUndoBatch) {
        scope.launch {
            val res = SftpPatchApplier.undoBatch(remoteFs, batch)
            res.onSuccess { count ->
                _state.update { cur ->
                    val restoredSession = cur.activeSession?.let { sess ->
                        restoreSessionAfterUndo(sess, batch)
                    }
                    cur.copy(
                        activeSession = restoredSession ?: cur.activeSession,
                        undoStack = cur.undoStack.dropLast(1),
                        statusBanner = "Undid batch ${batch.batchId} ($count file(s) restored)"
                    )
                }
                postStatus("1-Tap AI Undo restored $count file(s)")
            }.onFailure { err ->
                _state.update { it.copy(statusBanner = "Undo failed: ${err.message}") }
                postStatus("Undo failed: ${err.message}")
            }
        }
    }

    fun updateTestCommand(cmd: String) {
        _state.update { it.copy(testCommandDraft = cmd) }
    }

    fun runApprovedTestCommand() {
        val cmd = _state.value.testCommandDraft.trim()
        if (cmd.isEmpty()) return
        if (!isSshActive()) {
            _state.update { it.copy(statusBanner = "Connect Termux SSH first to run test command.") }
            return
        }
        val cleanCmd = cmd.replace("\r", "").replace("\n", " && ")
        sendSshRawText("$cleanCmd\r")
        closeSheet()
        postStatus("Sent test command to Termux PTY")
    }

    fun packLatestResultForAi() {
        val latest = getLatestBlock()
        if (latest == null) {
            _state.update { it.copy(statusBanner = "No captured command block yet.") }
            return
        }
        val existingNonce = _state.value.activeSession?.nonce
        _state.update {
            it.copy(
                activeTab = AiBridgeTab.PACK_SHARE,
                attachedBlock = latest,
                statusBanner = null
            )
        }
        if (existingNonce != null && _state.value.selectedFiles.isNotEmpty()) {
            packContext(preserveSessionNonce = existingNonce)
        }
    }

    /**
     * Android 10–16 window-focus clipboard check:
     * Only inspects clipboard when window has focus, an active session exists, and mimeType starts with "text/".
     */
    fun onAppWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) return
        val session = _state.value.activeSession ?: return
        scope.launch {
            val offer = withContext(Dispatchers.IO) {
                val desc = runCatching { clipboardManager.primaryClipDescription }.getOrNull()
                    ?: return@withContext null
                val hasTextMime = (0 until desc.mimeTypeCount).any { idx ->
                    desc.getMimeType(idx).startsWith("text/", ignoreCase = true)
                }
                if (!hasTextMime) return@withContext null
                val clipText = runCatching {
                    clipboardManager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                }.getOrNull() ?: return@withContext null
                TermixBridgeParser.extractClipboardBridgeOffer(clipText, session.nonce)
            }
            if (offer != null && offer.sha256 != dismissedClipboardSha) {
                _clipboardOffer.value = offer
            }
        }
    }

    fun previewClipboardOffer() {
        val offer = _clipboardOffer.value ?: return
        dismissedClipboardSha = offer.sha256
        _clipboardOffer.value = null
        openWithIncomingPayload(offer.rawText)
    }

    fun dismissClipboardOffer() {
        _clipboardOffer.value?.let { dismissedClipboardSha = it.sha256 }
        _clipboardOffer.value = null
    }

    private fun refreshSessionAfterBatch(
        session: AiBridgeSession,
        stagedPatches: List<dev.termix.app.model.StagedFilePatch>
    ): AiBridgeSession {
        val updatedSnapshots = session.fileSnapshots.toMutableMap()
        stagedPatches.filter { it.isSelected && it.patchedSha256 != null }.forEach { patch ->
            val prev = updatedSnapshots[patch.relativePath]
            if (prev != null) {
                updatedSnapshots[patch.relativePath] = prev.copy(
                    sha256 = patch.patchedSha256!!,
                    byteLength = patch.patchedBytes?.size?.toLong() ?: prev.byteLength
                )
            }
        }
        return session.copy(fileSnapshots = updatedSnapshots)
    }

    private fun selectMentionedErrorFiles() {
        _state.update { cur ->
            val errFiles = cur.candidateFiles
                .filter { !it.isBlockedSensitive && it.isMentionedInError }
                .map { it.relativePath }
                .toSet()
            if (errFiles.isNotEmpty()) cur.copy(selectedFiles = cur.selectedFiles + errFiles) else cur
        }
    }

    companion object {
        internal fun restoreSessionAfterUndo(
            session: AiBridgeSession,
            batch: AiUndoBatch
        ): AiBridgeSession {
            val updated = session.fileSnapshots.toMutableMap()
            batch.files.forEach { record ->
                if (!record.existedBefore) {
                    updated.remove(record.relativePath)
                } else if (record.originalSha256 != null) {
                    val prev = updated[record.relativePath]
                    if (prev != null) {
                        updated[record.relativePath] = prev.copy(
                            sha256 = record.originalSha256,
                            permissions = record.originalPermissions ?: prev.permissions
                        )
                    } else {
                        updated[record.relativePath] = PackedFileSnapshot(
                            relativePath = record.relativePath,
                            sha256 = record.originalSha256,
                            byteLength = 0L,
                            lineEnding = LineEndingStyle.LF,
                            permissions = record.originalPermissions ?: 0b110_100_100,
                            trailingNewline = true
                        )
                    }
                }
            }
            return session.copy(fileSnapshots = updated)
        }
    }
}
