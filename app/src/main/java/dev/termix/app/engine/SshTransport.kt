package dev.termix.app.engine

import dev.termix.app.model.ExecResult
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream

interface HostKeyPinStore {
    suspend fun getPinnedFingerprint(hostPort: String): String?
    suspend fun savePinnedFingerprint(hostPort: String, fingerprint: String)
}

/**
 * Seam for inspecting raw PTY bytes immediately before they enter the 2D terminal emulator
 * (used by WO2/WO3 for OSC 133 semantic block markers and >15s long-command detection).
 */
interface PtyByteTap {
    fun onPtyBytes(chunk: ByteArray, isAlternateScreen: Boolean)
}

object NoOpPtyByteTap : PtyByteTap {
    override fun onPtyBytes(chunk: ByteArray, isAlternateScreen: Boolean) = Unit
}

interface SshTransport {
    val connectionState: StateFlow<SshConnectionState>
    val ptyRawBytes: SharedFlow<ByteArray>

    suspend fun connect(
        config: SshConnectionConfig,
        cols: Int = 80,
        rows: Int = 24,
        widthPx: Int = 0,
        heightPx: Int = 0
    ): Result<Unit>

    suspend fun disconnect()

    fun enqueueStdin(bytes: ByteArray)

    fun enqueueText(text: String)

    suspend fun writeStdin(bytes: ByteArray)

    suspend fun writeText(text: String)

    fun resizePty(cols: Int, rows: Int, widthPx: Int = 0, heightPx: Int = 0)

    suspend fun execBackground(command: String, timeoutMs: Long = 15_000L): Result<ExecResult>

    suspend fun listFiles(remotePath: String): Result<List<RemoteFileEntry>>

    suspend fun getHomeDirectory(): Result<String>

    suspend fun remoteFileExists(remotePath: String): Result<Boolean>

    suspend fun mkdirs(remoteDir: String): Result<Unit>

    suspend fun readFileBytes(remotePath: String, maxBytes: Int = 1_048_576): Result<ByteArray>

    suspend fun uploadStream(
        inputStream: InputStream,
        remoteDestPath: String,
        onBytesTransferred: (Long) -> Unit = {}
    ): Result<Unit>

    suspend fun deleteFile(remotePath: String): Result<Unit>

    suspend fun statFile(remotePath: String): Result<RemoteFileEntry?>

    suspend fun resolveCanonicalPath(remotePath: String): Result<String>

    suspend fun writeFileAtomic(
        remotePath: String,
        bytes: ByteArray,
        preserveMode: Boolean = true,
        explicitMode: Int? = null
    ): Result<Unit>
}
