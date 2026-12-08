package dev.termix.app.engine

import android.util.Log
import dev.termix.app.model.ExecResult
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

private const val TAG = "JschSshTransport"
private const val SERVER_ALIVE_INTERVAL_MS = 15_000
private const val SERVER_ALIVE_COUNT_MAX = 3
private const val CONNECT_TIMEOUT_MS = 10_000
private const val CHANNEL_TIMEOUT_MS = 8_000
private const val RESIZE_DEBOUNCE_MS = 180L
private const val MAX_RECONNECT_ATTEMPTS = 5

class JschSshTransport(
    private val keyManager: SshKeyManager,
    private val hostKeyStore: HostKeyPinStore
) : SshTransport {

    private val transportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val execMutex = Mutex()
    private val sftpMutex = Mutex()

    private val _connectionState = MutableStateFlow<SshConnectionState>(SshConnectionState.Disconnected)
    override val connectionState: StateFlow<SshConnectionState> = _connectionState.asStateFlow()

    private val _ptyRawBytes = MutableSharedFlow<ByteArray>(
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.SUSPEND
    )
    override val ptyRawBytes: SharedFlow<ByteArray> = _ptyRawBytes.asSharedFlow()

    private val stdinQueue = Channel<ByteArray>(Channel.UNLIMITED)

    @Volatile private var session: Session? = null
    @Volatile private var shellChannel: ChannelShell? = null
    @Volatile private var sftpChannel: ChannelSftp? = null
    @Volatile private var ptyStdin: OutputStream? = null
    @Volatile private var activeConfig: SshConnectionConfig = SshConnectionConfig()

    @Volatile private var manualDisconnect = false
    private var readerJob: Job? = null
    private var writerJob: Job? = null
    private var resizeJob: Job? = null
    private var reconnectJob: Job? = null

    @Volatile private var lastCols = 80
    @Volatile private var lastRows = 24
    @Volatile private var lastWidthPx = 0
    @Volatile private var lastHeightPx = 0

    override suspend fun connect(
        config: SshConnectionConfig,
        cols: Int,
        rows: Int,
        widthPx: Int,
        heightPx: Int
    ): Result<Unit> = connectMutex.withLock {
        manualDisconnect = false
        reconnectJob?.cancel()
        activeConfig = config
        lastCols = cols.coerceIn(20, 240)
        lastRows = rows.coerceIn(5, 120)
        lastWidthPx = widthPx.coerceAtLeast(0)
        lastHeightPx = heightPx.coerceAtLeast(0)

        closeConnectionResourcesLocked()
        _connectionState.value = SshConnectionState.Connecting

        return@withLock withContext(Dispatchers.IO) {
            establishSessionAndShell(config, lastCols, lastRows, lastWidthPx, lastHeightPx)
        }
    }

    private suspend fun establishSessionAndShell(
        config: SshConnectionConfig,
        cols: Int,
        rows: Int,
        widthPx: Int,
        heightPx: Int
    ): Result<Unit> {
        var mismatchDetected: SshConnectionState.HostKeyMismatch? = null
        var negotiatedFingerprint = ""

        return try {
            val jsch = JSch()

            val prvBytes = keyManager.loadPrivateKeyBytes()
            val pubBytes = keyManager.loadPublicKeyBytes()
            try {
                jsch.addIdentity("termix-key", prvBytes, pubBytes, null)
            } finally {
                prvBytes.fill(0)
            }

            val hostPort = config.hostPort
            val expectedPin = hostKeyStore.getPinnedFingerprint(hostPort)

            jsch.hostKeyRepository = object : HostKeyRepository {
                private val recorded = mutableListOf<HostKey>()

                override fun check(host: String, key: ByteArray): Int {
                    val actualFp = SshKeyManager.computeSha256Fingerprint(key)
                    negotiatedFingerprint = actualFp
                    return when {
                        expectedPin == null -> {
                            runBlocking { hostKeyStore.savePinnedFingerprint(hostPort, actualFp) }
                            HostKeyRepository.OK
                        }
                        expectedPin == actualFp -> HostKeyRepository.OK
                        else -> {
                            mismatchDetected = SshConnectionState.HostKeyMismatch(
                                hostPort = hostPort,
                                expectedFingerprint = expectedPin,
                                actualFingerprint = actualFp
                            )
                            HostKeyRepository.CHANGED
                        }
                    }
                }

                override fun add(hostkey: HostKey, ui: UserInfo?) {
                    recorded.add(hostkey)
                }

                override fun remove(host: String?, type: String?) {
                    recorded.removeAll { it.host == host && (type == null || it.type == type) }
                }

                override fun remove(host: String?, type: String?, key: ByteArray?) {
                    recorded.removeAll { it.host == host }
                }

                override fun getKnownHostsRepositoryID(): String = "termix-tofu-pin-store"

                override fun getHostKey(): Array<HostKey> = recorded.toTypedArray()

                override fun getHostKey(host: String?, type: String?): Array<HostKey> =
                    recorded.filter { it.host == host }.toTypedArray()
            }

            val cleanHost = config.host.trim().ifBlank { "127.0.0.1" }
            val cleanUser = config.username.trim().ifBlank { "termux" }
            val newSession = jsch.getSession(cleanUser, cleanHost, config.port).apply {
                setConfig("StrictHostKeyChecking", "yes")
                setConfig("PreferredAuthentications", "publickey")
                setConfig(
                    "kex",
                    "curve25519-sha256,curve25519-sha256@libssh.org,ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group16-sha512,diffie-hellman-group14-sha256"
                )
                setConfig("server_host_key", "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256")
                serverAliveInterval = SERVER_ALIVE_INTERVAL_MS
                serverAliveCountMax = SERVER_ALIVE_COUNT_MAX
                timeout = CONNECT_TIMEOUT_MS
            }

            newSession.connect(CONNECT_TIMEOUT_MS)

            val shell = (newSession.openChannel("shell") as ChannelShell).apply {
                setPty(true)
                setPtyType("xterm-256color")
                setPtySize(cols, rows, widthPx, heightPx)
            }
            val stdin = shell.outputStream
            val stdout = shell.inputStream
            shell.connect(CHANNEL_TIMEOUT_MS)

            session = newSession
            shellChannel = shell
            ptyStdin = stdin

            drainStaleStdinQueue()
            startPtyWriter(stdin)

            if (config.useTmuxSession) {
                enqueueText(" command -v tmux >/dev/null 2>&1 && exec tmux new -A -s termix || exec \$SHELL -l\r")
            }

            if (negotiatedFingerprint.isBlank()) {
                negotiatedFingerprint = expectedPin ?: ""
            }
            _connectionState.value = SshConnectionState.Connected(
                host = cleanHost,
                port = config.port,
                hostFingerprint = negotiatedFingerprint,
                usingTmux = config.useTmuxSession
            )

            startPtyReader(stdout, shell)
            Result.success(Unit)
        } catch (e: Exception) {
            closeConnectionResourcesLocked()
            val mismatch = mismatchDetected
            if (mismatch != null) {
                _connectionState.value = mismatch
                Result.failure(SecurityException("Host key mismatch for ${mismatch.hostPort}"))
            } else {
                val msg = friendlyConnectionError(e, config)
                Log.w(TAG, "SSH connect failed: ${e.message}", e)
                _connectionState.value = SshConnectionState.Error(msg)
                Result.failure(e)
            }
        }
    }

    private fun startPtyWriter(stdin: OutputStream) {
        writerJob?.cancel()
        writerJob = transportScope.launch {
            try {
                for (chunk in stdinQueue) {
                    if (!isActive || manualDisconnect) break
                    if (chunk.isEmpty()) continue
                    runCatching {
                        stdin.write(chunk)
                        // Batch any immediately queued keystrokes before flushing
                        while (true) {
                            val next = stdinQueue.tryReceive().getOrNull() ?: break
                            if (next.isNotEmpty()) stdin.write(next)
                        }
                        stdin.flush()
                    }.onFailure { err ->
                        Log.w(TAG, "PTY stdin write failed: ${err.message}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun drainStaleStdinQueue() {
        while (stdinQueue.tryReceive().isSuccess) {
            // discard buffered bytes from previous session
        }
    }

    private fun startPtyReader(stdout: InputStream, channel: ChannelShell) {
        readerJob?.cancel()
        readerJob = transportScope.launch {
            val byteArray = ByteArray(8192)
            try {
                while (isActive && !manualDisconnect) {
                    val readCount = stdout.read(byteArray)
                    if (readCount < 0) break
                    if (readCount == 0) continue
                    _ptyRawBytes.emit(byteArray.copyOf(readCount))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "PTY stream ended: ${e.message}")
            } finally {
                val droppedUnexpectedly = !manualDisconnect &&
                    (_connectionState.value is SshConnectionState.Connected || !channel.isConnected)
                if (droppedUnexpectedly && activeConfig.autoReconnect) {
                    scheduleAutoReconnect("SSH connection dropped")
                } else if (!manualDisconnect && _connectionState.value is SshConnectionState.Connected) {
                    _connectionState.value = SshConnectionState.Disconnected
                }
            }
        }
    }

    private fun scheduleAutoReconnect(reason: String) {
        if (manualDisconnect || reconnectJob?.isActive == true) return
        reconnectJob = transportScope.launch {
            for (attempt in 1..MAX_RECONNECT_ATTEMPTS) {
                if (manualDisconnect || !isActive) return@launch
                _connectionState.value = SshConnectionState.Reconnecting(
                    attempt = attempt,
                    maxAttempts = MAX_RECONNECT_ATTEMPTS,
                    reason = reason
                )
                delay((1000L * attempt).coerceAtMost(8000L))
                if (manualDisconnect || !isActive) return@launch

                val res = connectMutex.withLock {
                    closeConnectionResourcesLocked()
                    establishSessionAndShell(activeConfig, lastCols, lastRows, lastWidthPx, lastHeightPx)
                }
                if (res.isSuccess) return@launch
                if (_connectionState.value is SshConnectionState.HostKeyMismatch) return@launch
            }
            if (!manualDisconnect) {
                _connectionState.value = SshConnectionState.Error("Reconnect failed after $MAX_RECONNECT_ATTEMPTS attempts")
            }
        }
    }

    override suspend fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        resizeJob?.cancel()
        connectMutex.withLock {
            closeConnectionResourcesLocked()
            _connectionState.value = SshConnectionState.Disconnected
        }
    }

    private fun closeConnectionResourcesLocked() {
        readerJob?.cancel()
        readerJob = null
        writerJob?.cancel()
        writerJob = null
        drainStaleStdinQueue()
        runCatching { ptyStdin?.close() }
        ptyStdin = null
        runCatching { shellChannel?.disconnect() }
        shellChannel = null
        runCatching { sftpChannel?.disconnect() }
        sftpChannel = null
        runCatching { session?.disconnect() }
        session = null
    }

    override fun enqueueStdin(bytes: ByteArray) {
        if (bytes.isEmpty() || ptyStdin == null) return
        stdinQueue.trySend(bytes.copyOf())
    }

    override fun enqueueText(text: String) {
        if (text.isEmpty() || ptyStdin == null) return
        stdinQueue.trySend(text.toByteArray(Charsets.UTF_8))
    }

    override suspend fun writeStdin(bytes: ByteArray) {
        enqueueStdin(bytes)
    }

    override suspend fun writeText(text: String) {
        enqueueText(text)
    }

    override fun resizePty(cols: Int, rows: Int, widthPx: Int, heightPx: Int) {
        val safeCols = cols.coerceIn(20, 240)
        val safeRows = rows.coerceIn(5, 120)
        if (safeCols == lastCols && safeRows == lastRows) return
        lastCols = safeCols
        lastRows = safeRows
        lastWidthPx = widthPx.coerceAtLeast(0)
        lastHeightPx = heightPx.coerceAtLeast(0)

        resizeJob?.cancel()
        resizeJob = transportScope.launch {
            delay(RESIZE_DEBOUNCE_MS)
            val shell = shellChannel ?: return@launch
            if (shell.isConnected) {
                runCatching {
                    shell.setPtySize(lastCols, lastRows, lastWidthPx, lastHeightPx)
                }.onFailure { err ->
                    Log.w(TAG, "setPtySize failed: ${err.message}")
                }
            }
        }
    }

    override suspend fun execBackground(command: String, timeoutMs: Long): Result<ExecResult> =
        execMutex.withLock {
            withContext(Dispatchers.IO) {
                val activeSession = session?.takeIf { it.isConnected }
                    ?: return@withContext Result.failure(IllegalStateException("SSH session is not connected"))

                var channel: ChannelExec? = null
                try {
                    withTimeout(timeoutMs) {
                        channel = (activeSession.openChannel("exec") as ChannelExec).apply {
                            setCommand(command)
                            inputStream = null
                        }
                        val exec = channel!!
                        val stdoutStream = exec.inputStream
                        val stderrStream = exec.errStream
                        exec.connect(CHANNEL_TIMEOUT_MS)

                        val outBytes = ByteArrayOutputStream()
                        val errBytes = ByteArrayOutputStream()
                        val buf = ByteArray(4096)

                        val stdoutReader = launch {
                            while (isActive) {
                                val n = stdoutStream.read(buf)
                                if (n < 0) break
                                outBytes.write(buf, 0, n)
                            }
                        }
                        val stderrBuf = ByteArray(4096)
                        val stderrReader = launch {
                            while (isActive) {
                                val n = stderrStream.read(stderrBuf)
                                if (n < 0) break
                                errBytes.write(stderrBuf, 0, n)
                            }
                        }

                        stdoutReader.join()
                        stderrReader.join()
                        while (!exec.isClosed && isActive) {
                            delay(15L)
                        }

                        Result.success(
                            ExecResult(
                                exitCode = exec.exitStatus,
                                stdout = outBytes.toString(Charsets.UTF_8.name()),
                                stderr = errBytes.toString(Charsets.UTF_8.name())
                            )
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    runCatching { channel?.disconnect() }
                }
            }
        }

    private fun getOrOpenSftpLocked(): ChannelSftp {
        val activeSession = session?.takeIf { it.isConnected }
            ?: throw IllegalStateException("SSH session is not connected")
        val existing = sftpChannel
        if (existing != null && existing.isConnected) return existing

        runCatching { existing?.disconnect() }
        return (activeSession.openChannel("sftp") as ChannelSftp).apply {
            connect(CHANNEL_TIMEOUT_MS)
            sftpChannel = this
        }
    }

    private fun resolveRemotePathLocked(sftp: ChannelSftp, rawPath: String): String {
        require(!rawPath.contains('\u0000')) { "Invalid remote path (null byte)" }
        val trimmed = rawPath.trim().ifBlank { "." }
        val home = runCatching { sftp.home }.getOrDefault("/data/data/com.termux/files/home")
        return when {
            trimmed == "~" -> home
            trimmed.startsWith("~/") -> "$home/${trimmed.removePrefix("~/")}"
            else -> trimmed
        }
    }

    override suspend fun getHomeDirectory(): Result<String> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    getOrOpenSftpLocked().home
                }
            }
        }

    override suspend fun remoteFileExists(remotePath: String): Result<Boolean> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remotePath)
                    try {
                        sftp.lstat(resolved)
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        }

    override suspend fun mkdirs(remoteDir: String): Result<Unit> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remoteDir)
                    ensureRemoteDirsLocked(sftp, resolved)
                }
            }
        }

    private fun ensureRemoteDirsLocked(sftp: ChannelSftp, targetDir: String) {
        if (targetDir.isBlank() || targetDir == "." || targetDir == "/") return
        val isAbsolute = targetDir.startsWith("/")
        val segments = targetDir.split('/').filter { it.isNotEmpty() }
        var current = if (isAbsolute) "" else "."
        for (seg in segments) {
            current = if (current == ".") seg else "$current/$seg"
            val exists = try {
                sftp.lstat(current).isDir
            } catch (_: Exception) {
                false
            }
            if (!exists) {
                runCatching { sftp.mkdir(current) }
            }
        }
    }

    override suspend fun listFiles(remotePath: String): Result<List<RemoteFileEntry>> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val normalized = resolveRemotePathLocked(sftp, remotePath)
                    val entries = sftp.ls(normalized)
                    buildList {
                        for (item in entries) {
                            val entry = item as? ChannelSftp.LsEntry ?: continue
                            val name = entry.filename
                            if (name == "." || name == "..") continue
                            val fullPath = if (normalized.endsWith("/")) "$normalized$name" else "$normalized/$name"
                            add(
                                RemoteFileEntry(
                                    name = name,
                                    path = fullPath,
                                    isDirectory = entry.attrs.isDir,
                                    sizeBytes = entry.attrs.size,
                                    permissions = entry.attrs.permissions,
                                    modifiedEpochSec = entry.attrs.mTime.toLong()
                                )
                            )
                        }
                    }.sortedWith(compareBy<RemoteFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
                }
            }
        }

    override suspend fun readFileBytes(remotePath: String, maxBytes: Int): Result<ByteArray> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remotePath)
                    sftp.get(resolved).use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        var remaining = maxBytes
                        while (remaining > 0) {
                            val n = input.read(buf, 0, minOf(buf.size, remaining))
                            if (n < 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                        out.toByteArray()
                    }
                }
            }
        }

    override suspend fun uploadStream(
        inputStream: InputStream,
        remoteDestPath: String,
        onBytesTransferred: (Long) -> Unit
    ): Result<Unit> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remoteDestPath)
                    val parent = resolved.substringBeforeLast('/', "")
                    if (parent.isNotBlank()) {
                        ensureRemoteDirsLocked(sftp, parent)
                    }
                    sftp.put(resolved, ChannelSftp.OVERWRITE).use { remoteOut ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = inputStream.read(buf)
                            if (n < 0) break
                            if (n > 0) {
                                remoteOut.write(buf, 0, n)
                                total += n
                                onBytesTransferred(total)
                            }
                        }
                        remoteOut.flush()
                    }
                    Unit
                }
            }
        }

    override suspend fun deleteFile(remotePath: String): Result<Unit> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remotePath)
                    sftp.rm(resolved)
                }
            }
        }

    override suspend fun statFile(remotePath: String): Result<RemoteFileEntry?> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remotePath)
                    val attrs = try {
                        sftp.lstat(resolved)
                    } catch (e: com.jcraft.jsch.SftpException) {
                        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return@runCatching null
                        throw e
                    }
                    val name = resolved.substringAfterLast('/').ifBlank { resolved }
                    RemoteFileEntry(
                        name = name,
                        path = resolved,
                        isDirectory = attrs.isDir,
                        sizeBytes = attrs.size,
                        permissions = attrs.permissions and 0xFFF,
                        modifiedEpochSec = attrs.mTime.toLong()
                    )
                }
            }
        }

    override suspend fun resolveCanonicalPath(remotePath: String): Result<String> =
        sftpMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    val sftp = getOrOpenSftpLocked()
                    val resolved = resolveRemotePathLocked(sftp, remotePath)
                    val isAbs = resolved.startsWith("/")
                    val rawSegments = resolved.split('/').filter { it.isNotEmpty() }
                    val cleanSegments = mutableListOf<String>()
                    for (seg in rawSegments) {
                        when (seg) {
                            "." -> Unit
                            ".." -> if (cleanSegments.isNotEmpty()) cleanSegments.removeAt(cleanSegments.lastIndex)
                            else -> cleanSegments.add(seg)
                        }
                    }

                    // Walk from deepest candidate up until an existing path can be realpath'd
                    var existingPrefix: String? = null
                    var splitIndex = cleanSegments.size
                    while (splitIndex >= 0) {
                        val candidate = if (splitIndex == 0) {
                            if (isAbs) "/" else "."
                        } else {
                            val joined = cleanSegments.subList(0, splitIndex).joinToString("/")
                            if (isAbs) "/$joined" else joined
                        }
                        val real = runCatching { sftp.realpath(candidate) }.getOrNull()
                        if (real != null) {
                            existingPrefix = real.trimEnd('/').ifEmpty { "/" }
                            break
                        }
                        if (!isAbs && splitIndex == 0) break
                        splitIndex--
                    }

                    val base = existingPrefix ?: runCatching { sftp.realpath(".") }.getOrDefault(
                        if (isAbs) "/" else "/data/data/com.termux/files/home"
                    ).trimEnd('/').ifEmpty { "/" }
                    val tail = cleanSegments.drop(splitIndex)
                    if (tail.isEmpty()) base
                    else if (base == "/") "/${tail.joinToString("/")}"
                    else "$base/${tail.joinToString("/")}"
                }
            }
        }

    override suspend fun writeFileAtomic(
        remotePath: String,
        bytes: ByteArray,
        preserveMode: Boolean,
        explicitMode: Int?
    ): Result<Unit> = sftpMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val sftp = getOrOpenSftpLocked()
                val resolved = resolveRemotePathLocked(sftp, remotePath)
                val parent = resolved.substringBeforeLast('/', "")
                if (parent.isNotBlank()) {
                    ensureRemoteDirsLocked(sftp, parent)
                }
                val tmpName = ".termix_tmp_${UUID.randomUUID().toString().take(8)}"
                val tmpPath = if (parent.isEmpty()) tmpName else "$parent/$tmpName"

                val targetMode = explicitMode ?: if (preserveMode) {
                    runCatching { sftp.lstat(resolved).permissions and 0xFFF }.getOrNull()
                } else null

                try {
                    ByteArrayInputStream(bytes).use { stream ->
                        sftp.put(stream, tmpPath, ChannelSftp.OVERWRITE)
                    }
                    if (targetMode != null) {
                        runCatching { sftp.chmod(targetMode, tmpPath) }
                    }
                    try {
                        sftp.rename(tmpPath, resolved)
                    } catch (_: Exception) {
                        runCatching { sftp.rm(resolved) }
                        sftp.rename(tmpPath, resolved)
                    }
                } catch (e: Exception) {
                    runCatching { sftp.rm(tmpPath) }
                    throw e
                }
                Unit
            }
        }
    }

    private fun friendlyConnectionError(e: Exception, config: SshConnectionConfig): String {
        val raw = e.message.orEmpty()
        return when {
            e is JSchException && raw.contains("Auth fail", ignoreCase = true) ->
                "Public key rejected by ${config.hostPort}. Run the Termux setup command to authorize this key."
            e is JSchException && (raw.contains("ECONNREFUSED") || raw.contains("Connection refused", ignoreCase = true)) ->
                "Connection refused at ${config.hostPort}. Open Termux and start sshd (or tap Auto-Setup)."
            e is JSchException && raw.contains("timeout", ignoreCase = true) ->
                "Timed out connecting to ${config.hostPort}."
            else -> raw.ifBlank { "SSH connection error" }
        }
    }
}
