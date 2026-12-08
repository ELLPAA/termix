package dev.termix.app.model

enum class SshdConfigMode(val title: String, val subtitle: String, val isWarning: Boolean = false) {
    PRESERVE_EXISTING(
        title = "Preserve existing sshd_config (PC/LAN Safe)",
        subtitle = "Only appends TermiX public key to authorized_keys & starts sshd if needed",
        isWarning = false
    ),
    LOCALHOST_HARDENED(
        title = "Localhost-only Hardened (Disables LAN SSH)",
        subtitle = "Warning: overwrites ListenAddress 127.0.0.1 + PasswordAuthentication no — blocks PC/LAN SSH connections",
        isWarning = true
    )
}

data class SshConnectionConfig(
    val host: String = "127.0.0.1",
    val port: Int = 8022,
    val username: String = "termux",
    val sshdConfigMode: SshdConfigMode = SshdConfigMode.PRESERVE_EXISTING,
    val useTmuxSession: Boolean = false,
    val autoReconnect: Boolean = true
) {
    val hostPort: String get() = "${host.trim().ifBlank { "127.0.0.1" }}:$port"
}

data class SshKeyIdentity(
    val publicKeyLine: String,
    val fingerprintSha256: String,
    val algorithmLabel: String,
    val needsRegeneration: Boolean = false,
    val recoveryReason: String? = null
)

sealed interface SshConnectionState {
    data object Disconnected : SshConnectionState
    data object Connecting : SshConnectionState
    data class Connected(
        val host: String,
        val port: Int,
        val hostFingerprint: String,
        val usingTmux: Boolean
    ) : SshConnectionState
    data class Reconnecting(
        val attempt: Int,
        val maxAttempts: Int,
        val reason: String
    ) : SshConnectionState
    data class HostKeyMismatch(
        val hostPort: String,
        val expectedFingerprint: String,
        val actualFingerprint: String
    ) : SshConnectionState
    data class Error(val message: String) : SshConnectionState
}

data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
)

data class RemoteFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val permissions: Int,
    val modifiedEpochSec: Long
)

enum class ShellIntegrationStatus {
    UNKNOWN,
    CHECKING,
    INSTALLED,
    PARTIALLY_INSTALLED,
    NOT_INSTALLED,
    INSTALLING,
    ERROR
}

data class ProblemItem(
    val filePath: String,
    val line: Int,
    val column: Int? = null,
    val message: String,
    val rawLine: String
) {
    val locationLabel: String
        get() = if (column != null) "$filePath:$line:$column" else "$filePath:$line"
}

data class SshCommandBlock(
    val id: String = java.util.UUID.randomUUID().toString(),
    val command: String,
    val workingDir: String,
    val startedAtEpochMs: Long,
    val finishedAtEpochMs: Long,
    val durationMs: Long,
    val exitCode: Int,
    val ansiLines: List<String>,
    val plainText: String,
    val problems: List<ProblemItem> = emptyList(),
    val truncatedLinesCount: Int = 0,
    val totalRawBytes: Long = 0L,
    val savedDownloadsPath: String? = null,
    val savedSftpPath: String? = null
)

enum class SshComposerMode {
    RAW_PTY,
    COMPOSER
}

enum class ShareCollisionPolicy {
    AUTO_RENAME,
    OVERWRITE
}

data class PendingShareItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val uriString: String? = null,
    val inlineText: String? = null,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long
)

data class UploadedShareResult(
    val fileName: String,
    val remoteFullPath: String,
    val relativePath: String,
    val shellEscapedRelativePath: String,
    val bytesUploaded: Long
)

