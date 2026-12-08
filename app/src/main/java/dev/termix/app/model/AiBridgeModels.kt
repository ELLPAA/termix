package dev.termix.app.model

enum class AiBridgeTab(val title: String) {
    PACK_SHARE("1. Pack"),
    REVIEW_APPLY("2. Diff"),
    VERIFY_TEST("3. Verify")
}

data class ProjectCandidateFile(
    val relativePath: String,
    val sizeBytes: Long = 0L,
    val isBlockedSensitive: Boolean = false,
    val sensitiveReason: String? = null,
    val isMentionedInError: Boolean = false,
    val isExcludedFromSelectAll: Boolean = false,
    val exclusionReason: String? = null
)

enum class LineEndingStyle {
    LF,
    CRLF
}

data class PackedFileSnapshot(
    val relativePath: String,
    val sha256: String,
    val byteLength: Long,
    val lineEnding: LineEndingStyle,
    val permissions: Int,
    val trailingNewline: Boolean
)

data class AiBridgeSession(
    val nonce: String,
    val projectRoot: String,
    val createdAtEpochMs: Long,
    val fileSnapshots: Map<String, PackedFileSnapshot>,
    val redactionCount: Int = 0
)

data class PackedAiBundle(
    val session: AiBridgeSession,
    val promptText: String,
    val utf8Bytes: Int,
    val estimatedTokens: Int,
    val packedFileCount: Int,
    val skippedFiles: List<String>,
    val totalRedactions: Int
)

sealed interface NonceValidationStatus {
    data class Matched(val nonce: String) : NonceValidationStatus
    data class Mismatched(val expected: String, val actual: String?) : NonceValidationStatus
    data class NoActiveSession(val actual: String?) : NonceValidationStatus
}

data class ParsedHunk(
    val searchText: String,
    val replaceText: String
)

data class ParsedFilePatch(
    val relativePath: String,
    val isCreateFile: Boolean,
    val hunks: List<ParsedHunk> = emptyList(),
    val parseErrors: List<String> = emptyList()
)

data class BridgeParseResult(
    val headerFound: Boolean,
    val protocolTag: String = "",
    val sessionNonce: String? = null,
    val nonceStatus: NonceValidationStatus = NonceValidationStatus.NoActiveSession(null),
    val patches: List<ParsedFilePatch> = emptyList(),
    val testCommand: String? = null,
    val parseWarnings: List<String> = emptyList(),
    val parseErrors: List<String> = emptyList()
) {
    val isValidHeader: Boolean get() = headerFound && parseErrors.isEmpty()
}

enum class DiffLineKind {
    HUNK_HEADER,
    CONTEXT,
    ADD,
    DELETE
}

data class DiffPreviewLine(
    val kind: DiffLineKind,
    val text: String
)

enum class PatchGateStatus {
    READY,
    NEW_FILE,
    FAILED_NO_MATCH,
    FAILED_AMBIGUOUS,
    FAILED_EMPTY_SEARCH_ON_EXISTING,
    STALE_MODIFIED_ON_DISK,
    UNPACKED_FILE_WARNING,
    BLOCKED_PATH_SAFETY,
    READ_ERROR
}

data class StagedFilePatch(
    val relativePath: String,
    val gateStatus: PatchGateStatus,
    val statusDetail: String,
    val isSelected: Boolean,
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val diffLines: List<DiffPreviewLine> = emptyList(),
    val patchedBytes: ByteArray? = null,
    val originalSha256: String? = null,
    val patchedSha256: String? = null,
    val originalPermissions: Int? = null,
    val existedBefore: Boolean = true,
    val isCreateFile: Boolean = false
) {
    val canApply: Boolean
        get() = patchedBytes != null && (
            gateStatus == PatchGateStatus.READY ||
                gateStatus == PatchGateStatus.NEW_FILE ||
                gateStatus == PatchGateStatus.UNPACKED_FILE_WARNING
            )
}

data class AiUndoFileRecord(
    val relativePath: String,
    val existedBefore: Boolean,
    val backupPath: String?,
    val originalSha256: String?,
    val patchedSha256: String,
    val originalPermissions: Int?
)

data class AiUndoBatch(
    val batchId: String,
    val createdAtEpochMs: Long,
    val projectRoot: String,
    val sessionNonce: String,
    val files: List<AiUndoFileRecord>,
    val backupManifestPath: String
)

data class UndoConflictCheck(
    val batch: AiUndoBatch,
    val modifiedSincePatchFiles: List<String>
)

data class ClipboardBridgeOffer(
    val sha256: String,
    val nonce: String,
    val rawText: String
)
