package dev.termix.app.engine

import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.AiUndoBatch
import dev.termix.app.model.AiUndoFileRecord
import dev.termix.app.model.BridgeParseResult
import dev.termix.app.model.DiffLineKind
import dev.termix.app.model.DiffPreviewLine
import dev.termix.app.model.LineEndingStyle
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.ParsedFilePatch
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.StagedFilePatch
import dev.termix.app.model.UndoConflictCheck
import com.github.difflib.DiffUtils
import com.github.difflib.UnifiedDiffUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Abstraction over remote SFTP/SSH file operations used by [SftpPatchApplier] so both
 * production [JschSshTransport] and deterministic JVM unit tests run identically.
 */
interface RemotePatchFs {
    suspend fun resolveCanonicalPath(remotePath: String): Result<String>
    suspend fun statFile(remotePath: String): Result<RemoteFileEntry?>
    suspend fun readFileBytes(remotePath: String, maxBytes: Int = 2_097_152): Result<ByteArray>
    suspend fun mkdirs(remoteDir: String): Result<Unit>
    suspend fun writeFileAtomic(
        remotePath: String,
        bytes: ByteArray,
        preserveMode: Boolean = true,
        explicitMode: Int? = null
    ): Result<Unit>
    suspend fun deleteFile(remotePath: String): Result<Unit>
}

class TransportRemotePatchFs(
    private val sshTransport: SshTransport
) : RemotePatchFs {
    override suspend fun resolveCanonicalPath(remotePath: String): Result<String> =
        sshTransport.resolveCanonicalPath(remotePath)

    override suspend fun statFile(remotePath: String): Result<RemoteFileEntry?> =
        sshTransport.statFile(remotePath)

    override suspend fun readFileBytes(remotePath: String, maxBytes: Int): Result<ByteArray> =
        sshTransport.readFileBytes(remotePath, maxBytes)

    override suspend fun mkdirs(remoteDir: String): Result<Unit> =
        sshTransport.mkdirs(remoteDir)

    override suspend fun writeFileAtomic(
        remotePath: String,
        bytes: ByteArray,
        preserveMode: Boolean,
        explicitMode: Int?
    ): Result<Unit> = sshTransport.writeFileAtomic(remotePath, bytes, preserveMode, explicitMode)

    override suspend fun deleteFile(remotePath: String): Result<Unit> =
        sshTransport.deleteFile(remotePath)
}

object SftpPatchApplier {

    suspend fun stagePatches(
        fs: RemotePatchFs,
        projectRoot: String,
        parseResult: BridgeParseResult,
        activeSession: AiBridgeSession?
    ): List<StagedFilePatch> = withContext(Dispatchers.IO) {
        val canonicalRoot = fs.resolveCanonicalPath(projectRoot)
            .getOrElse { projectRoot.trimEnd('/').ifEmpty { "/" } }
        val rootPrefix = if (canonicalRoot == "/") "/" else "$canonicalRoot/"

        parseResult.patches.map { parsed ->
            stageSinglePatch(
                fs = fs,
                canonicalRoot = canonicalRoot,
                rootPrefix = rootPrefix,
                parsed = parsed,
                activeSession = activeSession
            )
        }
    }

    private suspend fun stageSinglePatch(
        fs: RemotePatchFs,
        canonicalRoot: String,
        rootPrefix: String,
        parsed: ParsedFilePatch,
        activeSession: AiBridgeSession?
    ): StagedFilePatch {
        val rawPath = parsed.relativePath

        // Gate 1a: Lexical path safety & Layer-2 secret denylist
        val safetyViolation = validateRelativeTargetPath(rawPath)
        if (safetyViolation != null) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.BLOCKED_PATH_SAFETY,
                statusDetail = safetyViolation,
                isSelected = false,
                isCreateFile = parsed.isCreateFile
            )
        }

        // Gate 1b: Canonical symlink escape protection
        val candidateAbs = "${canonicalRoot.trimEnd('/')}/$rawPath"
        val canonicalTargetRes = fs.resolveCanonicalPath(candidateAbs)
        if (canonicalTargetRes.isFailure) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.READ_ERROR,
                statusDetail = "Cannot resolve target path: ${canonicalTargetRes.exceptionOrNull()?.message}",
                isSelected = false,
                isCreateFile = parsed.isCreateFile
            )
        }
        val canonicalTarget = canonicalTargetRes.getOrThrow()
        if (!canonicalTarget.startsWith(rootPrefix)) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.BLOCKED_PATH_SAFETY,
                statusDetail = "Blocked symlink/canonical escape outside project root ($canonicalTarget)",
                isSelected = false,
                isCreateFile = parsed.isCreateFile
            )
        }

        if (parsed.parseErrors.isNotEmpty()) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.READ_ERROR,
                statusDetail = parsed.parseErrors.joinToString("; "),
                isSelected = false,
                isCreateFile = parsed.isCreateFile
            )
        }

        // Stat current target on disk
        val statRes = fs.statFile(candidateAbs)
        if (statRes.isFailure) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.READ_ERROR,
                statusDetail = "SFTP stat failed: ${statRes.exceptionOrNull()?.message}",
                isSelected = false,
                isCreateFile = parsed.isCreateFile
            )
        }
        val existingStat = statRes.getOrNull()
        val existedBefore = existingStat != null

        val isImplicitCreate = parsed.isCreateFile ||
            (parsed.hunks.isNotEmpty() && parsed.hunks.all { it.searchText.isEmpty() })

        if (!existedBefore && !isImplicitCreate) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.READ_ERROR,
                statusDetail = "Target file does not exist (use CREATE_FILE: or empty SEARCH to create new files)",
                isSelected = false,
                existedBefore = false,
                isCreateFile = false
            )
        }

        if (!existedBefore && isImplicitCreate) {
            // New file creation
            val newContent = parsed.hunks.joinToString("\n") { it.replaceText }
            val finalContent = if (newContent.isNotEmpty() && !newContent.endsWith("\n")) "$newContent\n" else newContent
            val patchedBytes = finalContent.toByteArray(Charsets.UTF_8)
            val diffResult = buildUnifiedDiffLines(
                relativePath = rawPath,
                originalText = "",
                patchedText = finalContent
            )
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.NEW_FILE,
                statusDetail = "New file (${patchedBytes.size} B)",
                isSelected = true,
                addedCount = diffResult.addedCount,
                removedCount = diffResult.removedCount,
                diffLines = diffResult.lines,
                patchedBytes = patchedBytes,
                originalSha256 = null,
                patchedSha256 = sha256Hex(patchedBytes),
                originalPermissions = null,
                existedBefore = false,
                isCreateFile = true
            )
        }

        // Existing file (FILE: or CREATE_FILE: when file already exists)
        val rawBytesRes = fs.readFileBytes(candidateAbs)
        if (rawBytesRes.isFailure) {
            return StagedFilePatch(
                relativePath = rawPath,
                gateStatus = PatchGateStatus.READ_ERROR,
                statusDetail = "Read failed: ${rawBytesRes.exceptionOrNull()?.message}",
                isSelected = false,
                existedBefore = true,
                isCreateFile = parsed.isCreateFile
            )
        }
        val originalBytes = rawBytesRes.getOrThrow()
        val currentSha = sha256Hex(originalBytes)
        val permissions = existingStat?.permissions ?: 0b110_100_100
        val rawOriginalText = originalBytes.toString(Charsets.UTF_8)
        val hasCrlf = rawOriginalText.contains("\r\n")
        val hadTrailingNewline = rawOriginalText.endsWith("\n")
        val lfOriginalText = rawOriginalText.replace("\r\n", "\n").replace("\r", "\n")

        // Gate 2: Base SHA-256 staleness check
        val snapshot = activeSession?.fileSnapshots?.get(rawPath)
        val isStale = snapshot != null && snapshot.sha256 != currentSha
        val isUnpacked = snapshot == null

        // Gate 3: Exact-once SEARCH/REPLACE matching top-to-bottom
        var workingText = lfOriginalText
        for ((idx, hunk) in parsed.hunks.withIndex()) {
            val lfSearch = hunk.searchText.replace("\r\n", "\n").replace("\r", "\n")
            val lfReplace = hunk.replaceText.replace("\r\n", "\n").replace("\r", "\n")

            if (lfSearch.isEmpty()) {
                return StagedFilePatch(
                    relativePath = rawPath,
                    gateStatus = PatchGateStatus.FAILED_EMPTY_SEARCH_ON_EXISTING,
                    statusDetail = "Hunk #${idx + 1} has empty SEARCH on an existing file (blocked)",
                    isSelected = false,
                    originalSha256 = currentSha,
                    originalPermissions = permissions,
                    existedBefore = true,
                    isCreateFile = parsed.isCreateFile
                )
            }

            when (val matchResult = replaceExactOnceWithFallback(workingText, lfSearch, lfReplace)) {
                is HunkReplaceResult.Replaced -> {
                    workingText = matchResult.updatedText
                }
                is HunkReplaceResult.NoMatch -> {
                    return StagedFilePatch(
                        relativePath = rawPath,
                        gateStatus = PatchGateStatus.FAILED_NO_MATCH,
                        statusDetail = "Hunk #${idx + 1} SEARCH block did not match file contents",
                        isSelected = false,
                        originalSha256 = currentSha,
                        originalPermissions = permissions,
                        existedBefore = true,
                        isCreateFile = parsed.isCreateFile
                    )
                }
                is HunkReplaceResult.Ambiguous -> {
                    return StagedFilePatch(
                        relativePath = rawPath,
                        gateStatus = PatchGateStatus.FAILED_AMBIGUOUS,
                        statusDetail = "Hunk #${idx + 1} matched ${matchResult.matchCount} locations (must be unique)",
                        isSelected = false,
                        originalSha256 = currentSha,
                        originalPermissions = permissions,
                        existedBefore = true,
                        isCreateFile = parsed.isCreateFile
                    )
                }
            }
        }

        val normalizedFinalLf = when {
            hadTrailingNewline && workingText.isNotEmpty() && !workingText.endsWith("\n") -> "$workingText\n"
            !hadTrailingNewline && workingText.endsWith("\n") && !lfOriginalText.endsWith("\n") ->
                workingText.removeSuffix("\n")
            else -> workingText
        }
        val finalDiskText = if (hasCrlf || snapshot?.lineEnding == LineEndingStyle.CRLF) {
            normalizedFinalLf.replace("\n", "\r\n")
        } else {
            normalizedFinalLf
        }
        val patchedBytes = finalDiskText.toByteArray(Charsets.UTF_8)

        // Gate 4: Real Unified Diff via java-diff-utils
        val diffResult = buildUnifiedDiffLines(
            relativePath = rawPath,
            originalText = lfOriginalText,
            patchedText = normalizedFinalLf
        )

        val (gateStatus, statusDetail, defaultSelected) = when {
            isStale -> Triple(
                PatchGateStatus.STALE_MODIFIED_ON_DISK,
                "Modified on disk since context pack — review & Re-validate before applying",
                false
            )
            isUnpacked -> Triple(
                PatchGateStatus.UNPACKED_FILE_WARNING,
                "Warning: file was not in packed context snapshot (verified exact match)",
                true
            )
            else -> Triple(
                PatchGateStatus.READY,
                "Ready (+${diffResult.addedCount} / -${diffResult.removedCount})",
                true
            )
        }

        return StagedFilePatch(
            relativePath = rawPath,
            gateStatus = gateStatus,
            statusDetail = statusDetail,
            isSelected = defaultSelected,
            addedCount = diffResult.addedCount,
            removedCount = diffResult.removedCount,
            diffLines = diffResult.lines,
            patchedBytes = patchedBytes,
            originalSha256 = currentSha,
            patchedSha256 = sha256Hex(patchedBytes),
            originalPermissions = permissions,
            existedBefore = true,
            isCreateFile = parsed.isCreateFile
        )
    }

    suspend fun applySelectedPatches(
        fs: RemotePatchFs,
        projectRoot: String,
        sessionNonce: String,
        stagedPatches: List<StagedFilePatch>,
        allowStaleOverride: Boolean = false
    ): Result<AiUndoBatch> = withContext(Dispatchers.IO) {
        val selected = stagedPatches.filter { patch ->
            patch.isSelected && patch.patchedBytes != null && (
                patch.canApply || (allowStaleOverride && patch.gateStatus == PatchGateStatus.STALE_MODIFIED_ON_DISK)
                )
        }
        if (selected.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("No valid selected patches to apply"))
        }

        val canonicalRoot = fs.resolveCanonicalPath(projectRoot)
            .getOrElse { projectRoot.trimEnd('/').ifEmpty { "/" } }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val batchId = "${stamp}_${sessionNonce.ifBlank { "manual" }}"
        val backupDir = "${canonicalRoot.trimEnd('/')}/.termix/backups/$batchId"
        fs.mkdirs(backupDir).getOrElse { err ->
            return@withContext Result.failure(IllegalStateException("Cannot create backup directory: ${err.message}"))
        }

        val undoRecords = mutableListOf<AiUndoFileRecord>()

        for (patch in selected) {
            val targetPath = "${canonicalRoot.trimEnd('/')}/${patch.relativePath}"
            var backupFilePath: String? = null

            if (patch.existedBefore) {
                val origBytes = fs.readFileBytes(targetPath).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Backup read failed for ${patch.relativePath}: ${err.message}")
                    )
                }
                // Re-verify SHA-256 right before write unless user explicitly overrode stale gate
                val diskSha = sha256Hex(origBytes)
                if (!allowStaleOverride && patch.originalSha256 != null && diskSha != patch.originalSha256) {
                    return@withContext Result.failure(
                        IllegalStateException("${patch.relativePath} changed on disk during preview. Re-validate before applying.")
                    )
                }
                backupFilePath = "$backupDir/files/${patch.relativePath}"
                fs.writeFileAtomic(
                    remotePath = backupFilePath,
                    bytes = origBytes,
                    preserveMode = false,
                    explicitMode = patch.originalPermissions
                ).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Failed to write backup for ${patch.relativePath}: ${err.message}")
                    )
                }
            }

            val patchedBytes = patch.patchedBytes!!
            fs.writeFileAtomic(
                remotePath = targetPath,
                bytes = patchedBytes,
                preserveMode = patch.existedBefore,
                explicitMode = patch.originalPermissions
            ).getOrElse { err ->
                return@withContext Result.failure(
                    IllegalStateException("Atomic write failed for ${patch.relativePath}: ${err.message}")
                )
            }

            val record = AiUndoFileRecord(
                relativePath = patch.relativePath,
                existedBefore = patch.existedBefore,
                backupPath = backupFilePath,
                originalSha256 = patch.originalSha256,
                patchedSha256 = patch.patchedSha256 ?: sha256Hex(patchedBytes),
                originalPermissions = patch.originalPermissions
            )
            undoRecords.add(record)
        }

        val createdAtMs = System.currentTimeMillis()
        val manifestPath = "$backupDir/manifest.json"
        val manifestText = buildManifestJson(
            batchId = batchId,
            createdAtEpochMs = createdAtMs,
            projectRoot = canonicalRoot,
            sessionNonce = sessionNonce,
            records = undoRecords
        )
        fs.writeFileAtomic(
            remotePath = manifestPath,
            bytes = manifestText.toByteArray(Charsets.UTF_8),
            preserveMode = false
        ).getOrElse { err ->
            return@withContext Result.failure(
                IllegalStateException("Failed to save undo manifest.json: ${err.message}")
            )
        }

        Result.success(
            AiUndoBatch(
                batchId = batchId,
                createdAtEpochMs = createdAtMs,
                projectRoot = canonicalRoot,
                sessionNonce = sessionNonce,
                files = undoRecords,
                backupManifestPath = manifestPath
            )
        )
    }

    suspend fun checkUndoConflicts(
        fs: RemotePatchFs,
        batch: AiUndoBatch
    ): UndoConflictCheck = withContext(Dispatchers.IO) {
        val modified = mutableListOf<String>()
        for (record in batch.files) {
            val targetPath = "${batch.projectRoot.trimEnd('/')}/${record.relativePath}"
            val bytes = fs.readFileBytes(targetPath).getOrNull()
            if (bytes == null) {
                if (record.existedBefore) {
                    modified.add(record.relativePath)
                }
            } else if (sha256Hex(bytes) != record.patchedSha256) {
                modified.add(record.relativePath)
            }
        }
        UndoConflictCheck(batch = batch, modifiedSincePatchFiles = modified)
    }

    suspend fun undoBatch(
        fs: RemotePatchFs,
        batch: AiUndoBatch
    ): Result<Int> = withContext(Dispatchers.IO) {
        var restoredCount = 0
        for (record in batch.files) {
            val targetPath = "${batch.projectRoot.trimEnd('/')}/${record.relativePath}"
            if (record.existedBefore) {
                val backupPath = record.backupPath
                    ?: return@withContext Result.failure(
                        IllegalStateException("Missing backup path for ${record.relativePath}")
                    )
                val backupBytes = fs.readFileBytes(backupPath).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Failed to read backup for ${record.relativePath}: ${err.message}")
                    )
                }
                fs.writeFileAtomic(
                    remotePath = targetPath,
                    bytes = backupBytes,
                    preserveMode = false,
                    explicitMode = record.originalPermissions
                ).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Restore write failed for ${record.relativePath}: ${err.message}")
                    )
                }
            } else {
                fs.deleteFile(targetPath).getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException("Failed to remove created file ${record.relativePath}: ${err.message}")
                    )
                }
            }
            restoredCount++
        }
        Result.success(restoredCount)
    }

    internal fun validateRelativeTargetPath(rawPath: String): String? {
        if (rawPath.isBlank()) return "Empty file path"
        if (rawPath.contains('\u0000')) return "NUL byte in path"
        if (rawPath.startsWith("/") || rawPath.startsWith("~") || rawPath.contains("\\")) {
            return "Path must be project-relative without leading `/`, `~`, or `\\`"
        }
        val segments = rawPath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return "Blocked path traversal (`..` or empty segment)"
        }
        val sensitiveReason = ProjectContextPacker.checkSensitiveDenylist(rawPath)
            ?: SecretRedactor.isSensitiveFilePath(rawPath)
        if (sensitiveReason != null) {
            return "Blocked sensitive file ($sensitiveReason)"
        }
        return null
    }

    internal sealed interface HunkReplaceResult {
        data class Replaced(val updatedText: String) : HunkReplaceResult
        data object NoMatch : HunkReplaceResult
        data class Ambiguous(val matchCount: Int) : HunkReplaceResult
    }

    internal fun replaceExactOnceWithFallback(
        sourceLf: String,
        searchLf: String,
        replaceLf: String
    ): HunkReplaceResult {
        // Pass 1: Strict exact substring match
        val exactIndices = findAllOccurrences(sourceLf, searchLf)
        if (exactIndices.size == 1) {
            val idx = exactIndices[0]
            return HunkReplaceResult.Replaced(
                sourceLf.substring(0, idx) + replaceLf + sourceLf.substring(idx + searchLf.length)
            )
        }
        if (exactIndices.size > 1) {
            return HunkReplaceResult.Ambiguous(exactIndices.size)
        }

        // Pass 2: Trailing-horizontal-whitespace-tolerant line match ONLY
        val srcLines = sourceLf.split('\n')
        val searchLines = searchLf.split('\n')
        if (searchLines.isEmpty() || searchLines.size > srcLines.size) {
            return HunkReplaceResult.NoMatch
        }

        val matchingStartLines = mutableListOf<Int>()
        for (start in 0..(srcLines.size - searchLines.size)) {
            var allMatch = true
            for (offset in searchLines.indices) {
                val a = srcLines[start + offset].trimEnd(' ', '\t')
                val b = searchLines[offset].trimEnd(' ', '\t')
                if (a != b) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) {
                matchingStartLines.add(start)
            }
        }

        return when (matchingStartLines.size) {
            0 -> HunkReplaceResult.NoMatch
            1 -> {
                val start = matchingStartLines[0]
                val endExclusive = start + searchLines.size
                val merged = buildList {
                    addAll(srcLines.subList(0, start))
                    addAll(replaceLf.split('\n'))
                    addAll(srcLines.subList(endExclusive, srcLines.size))
                }
                HunkReplaceResult.Replaced(merged.joinToString("\n"))
            }
            else -> HunkReplaceResult.Ambiguous(matchingStartLines.size)
        }
    }

    private fun findAllOccurrences(haystack: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<Int>()
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            hits.add(idx)
            idx = haystack.indexOf(needle, idx + 1)
        }
        return hits
    }

    internal data class UnifiedDiffBuild(
        val lines: List<DiffPreviewLine>,
        val addedCount: Int,
        val removedCount: Int
    )

    internal fun buildUnifiedDiffLines(
        relativePath: String,
        originalText: String,
        patchedText: String
    ): UnifiedDiffBuild {
        val origLines = if (originalText.isEmpty()) emptyList() else originalText.split('\n')
        val newLines = if (patchedText.isEmpty()) emptyList() else patchedText.split('\n')
        val patch = DiffUtils.diff(origLines, newLines)
        val unified = UnifiedDiffUtils.generateUnifiedDiff(
            "a/$relativePath",
            "b/$relativePath",
            origLines,
            patch,
            3
        )

        val previewLines = mutableListOf<DiffPreviewLine>()
        var added = 0
        var removed = 0
        for (line in unified) {
            when {
                line.startsWith("--- ") || line.startsWith("+++ ") -> Unit
                line.startsWith("@@") -> previewLines.add(DiffPreviewLine(DiffLineKind.HUNK_HEADER, line))
                line.startsWith("+") -> {
                    added++
                    previewLines.add(DiffPreviewLine(DiffLineKind.ADD, line))
                }
                line.startsWith("-") -> {
                    removed++
                    previewLines.add(DiffPreviewLine(DiffLineKind.DELETE, line))
                }
                else -> previewLines.add(DiffPreviewLine(DiffLineKind.CONTEXT, line))
            }
        }
        return UnifiedDiffBuild(previewLines, added, removed)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun buildManifestJson(
        batchId: String,
        createdAtEpochMs: Long,
        projectRoot: String,
        sessionNonce: String,
        records: List<AiUndoFileRecord>
    ): String = buildString {
        appendLine("{")
        appendLine("  \"batchId\": ${jsonString(batchId)},")
        appendLine("  \"createdAtEpochMs\": $createdAtEpochMs,")
        appendLine("  \"projectRoot\": ${jsonString(projectRoot)},")
        appendLine("  \"sessionNonce\": ${jsonString(sessionNonce)},")
        appendLine("  \"files\": [")
        records.forEachIndexed { idx, r ->
            val comma = if (idx < records.lastIndex) "," else ""
            appendLine("    {")
            appendLine("      \"relativePath\": ${jsonString(r.relativePath)},")
            appendLine("      \"existedBefore\": ${r.existedBefore},")
            appendLine("      \"backupPath\": ${r.backupPath?.let(::jsonString) ?: "null"},")
            appendLine("      \"originalSha256\": ${r.originalSha256?.let(::jsonString) ?: "null"},")
            appendLine("      \"patchedSha256\": ${jsonString(r.patchedSha256)},")
            appendLine("      \"originalPermissions\": ${r.originalPermissions ?: "null"}")
            appendLine("    }$comma")
        }
        appendLine("  ]")
        appendLine("}")
    }

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 4)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
