package dev.termix.app.engine

import dev.termix.app.model.ProblemItem
import dev.termix.app.model.SshCommandBlock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/**
 * Stateful pre-emulator OSC 133 + OSC 7 byte stream parser implementing [PtyByteTap].
 *
 * - Resilient to escape sequences and multi-byte UTF-8 split across arbitrary SSH read boundaries.
 * - Tracks Alternate Screen transitions (?1049h/l, ?1047h/l, ?47h/l) inline at exact byte offsets
 *   so interactive full-screen apps (vim, htop, less) never pollute command blocks or logs.
 * - Compresses `\r` progress-bar overwrites while advancing lines only on `\n` / `\r\n`.
 */
class Osc133StreamTap(
    initialCwd: String = DEFAULT_TERMUX_HOME,
    var onBlockFinalized: (SshCommandBlock) -> Unit = {}
) : PtyByteTap {

    companion object {
        const val DEFAULT_TERMUX_HOME = "/data/data/com.termux/files/home"
        const val MAX_BLOCK_LINES = 4000
        private const val HEAD_KEEP_LINES = 1000
        private const val TAIL_KEEP_LINES = 3000
        private const val MAX_CAPTURED_BLOCKS = 200
    }

    private enum class ParseState {
        GROUND,
        ESCAPE,
        CSI_ENTRY,
        OSC_STRING,
        DCS_STRING
    }

    private val lock = Any()

    private val utf8Decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val utf8Carry = ByteArray(8)
    private var utf8CarryLen = 0
    private var pendingHighSurrogate: Char = '\u0000'

    private var state = ParseState.GROUND
    private val csiBuffer = StringBuilder(64)
    private val oscBuffer = StringBuilder(512)
    private val dcsBuffer = StringBuilder(512)
    private var escPending = false

    private var inlineAltScreen = false
    private var inPromptInput = false
    private val promptInputRaw = StringBuilder(256)

    private var inCommandOutput = false
    private var activeCommandText = ""
    private var commandStartedAtMs = 0L
    private var totalRawBytesForBlock = 0L

    private val currentLine = StringBuilder(256)
    private var crOverwritePending = false
    private val headLines = ArrayList<String>(256)
    private val tailLines = ArrayDeque<String>(256)
    private var overflowedIntoTail = false
    private var truncatedCount = 0

    private val _capturedBlocks = MutableStateFlow<List<SshCommandBlock>>(emptyList())
    val capturedBlocks: StateFlow<List<SshCommandBlock>> = _capturedBlocks.asStateFlow()

    private val _liveRemoteCwd = MutableStateFlow(initialCwd)
    val liveRemoteCwd: StateFlow<String> = _liveRemoteCwd.asStateFlow()

    private val _isCommandRunning = MutableStateFlow(false)
    val isCommandRunning: StateFlow<Boolean> = _isCommandRunning.asStateFlow()

    private val _activeCommandName = MutableStateFlow<String?>(null)
    val activeCommandName: StateFlow<String?> = _activeCommandName.asStateFlow()

    private val _isPausedAltScreen = MutableStateFlow(false)
    val isPausedAltScreen: StateFlow<Boolean> = _isPausedAltScreen.asStateFlow()

    fun reset(clearBlocks: Boolean = false) {
        synchronized(lock) {
            utf8CarryLen = 0
            pendingHighSurrogate = '\u0000'
            utf8Decoder.reset()
            state = ParseState.GROUND
            csiBuffer.setLength(0)
            oscBuffer.setLength(0)
            dcsBuffer.setLength(0)
            escPending = false
            inlineAltScreen = false
            _isPausedAltScreen.value = false
            inPromptInput = false
            promptInputRaw.setLength(0)
            resetActiveCommandLocked()
            if (clearBlocks) {
                _capturedBlocks.value = emptyList()
            }
        }
    }

    fun clearCapturedBlocks() {
        synchronized(lock) {
            _capturedBlocks.value = emptyList()
        }
    }

    fun updateBlockExportPaths(
        blockId: String,
        downloadsPath: String? = null,
        sftpPath: String? = null
    ) {
        synchronized(lock) {
            _capturedBlocks.value = _capturedBlocks.value.map { blk ->
                if (blk.id != blockId) blk
                else blk.copy(
                    savedDownloadsPath = downloadsPath ?: blk.savedDownloadsPath,
                    savedSftpPath = sftpPath ?: blk.savedSftpPath
                )
            }
        }
    }

    override fun onPtyBytes(chunk: ByteArray, isAlternateScreen: Boolean) {
        feedInternal(chunk, externalAltHint = isAlternateScreen)
    }

    fun feed(chunk: ByteArray) {
        feedInternal(chunk, externalAltHint = inlineAltScreen)
    }

    private fun feedInternal(chunk: ByteArray, externalAltHint: Boolean) {
        if (chunk.isEmpty()) return
        synchronized(lock) {
            // Sync if external VT engine already exited alt screen before chunk
            if (externalAltHint != inlineAltScreen && externalAltHint) {
                inlineAltScreen = true
                _isPausedAltScreen.value = true
            }

            if (inCommandOutput && !inlineAltScreen) {
                totalRawBytesForBlock += chunk.size
            }

            val combined = if (utf8CarryLen > 0) {
                ByteArray(utf8CarryLen + chunk.size).also { out ->
                    System.arraycopy(utf8Carry, 0, out, 0, utf8CarryLen)
                    System.arraycopy(chunk, 0, out, utf8CarryLen, chunk.size)
                }
            } else {
                chunk
            }

            val inBuf = ByteBuffer.wrap(combined)
            val outBuf = CharBuffer.allocate(combined.size + 8)
            utf8Decoder.decode(inBuf, outBuf, false)

            utf8CarryLen = inBuf.remaining().coerceAtMost(utf8Carry.size)
            if (utf8CarryLen > 0) {
                inBuf.get(utf8Carry, 0, utf8CarryLen)
            }

            outBuf.flip()
            while (outBuf.hasRemaining()) {
                val ch = outBuf.get()
                if (pendingHighSurrogate != '\u0000') {
                    val hi = pendingHighSurrogate
                    pendingHighSurrogate = '\u0000'
                    if (Character.isLowSurrogate(ch)) {
                        processCodePointLocked(Character.toCodePoint(hi, ch))
                        continue
                    } else {
                        processCodePointLocked(hi.code)
                    }
                }
                if (Character.isHighSurrogate(ch)) {
                    pendingHighSurrogate = ch
                } else {
                    processCodePointLocked(ch.code)
                }
            }
        }
    }

    private fun processCodePointLocked(cp: Int) {
        when (state) {
            ParseState.OSC_STRING -> {
                handleOscCodePointLocked(cp)
                return
            }
            ParseState.DCS_STRING -> {
                handleDcsCodePointLocked(cp)
                return
            }
            else -> Unit
        }

        when (cp) {
            0x1B -> {
                state = ParseState.ESCAPE
                csiBuffer.setLength(0)
                return
            }
            0x9B -> {
                state = ParseState.CSI_ENTRY
                csiBuffer.setLength(0)
                return
            }
            0x9D -> {
                state = ParseState.OSC_STRING
                oscBuffer.setLength(0)
                escPending = false
                return
            }
            0x90 -> {
                state = ParseState.DCS_STRING
                dcsBuffer.setLength(0)
                escPending = false
                return
            }
        }

        when (state) {
            ParseState.GROUND -> handleGroundCodePointLocked(cp)
            ParseState.ESCAPE -> {
                val ch = cp.toChar()
                when (ch) {
                    '[' -> {
                        state = ParseState.CSI_ENTRY
                        csiBuffer.setLength(0)
                    }
                    ']' -> {
                        state = ParseState.OSC_STRING
                        oscBuffer.setLength(0)
                        escPending = false
                    }
                    'P' -> {
                        state = ParseState.DCS_STRING
                        dcsBuffer.setLength(0)
                        escPending = false
                    }
                    else -> state = ParseState.GROUND
                }
            }
            ParseState.CSI_ENTRY -> {
                if (cp in 0x40..0x7E) {
                    val raw = csiBuffer.toString()
                    csiBuffer.setLength(0)
                    state = ParseState.GROUND
                    handleCsiLocked(raw, cp.toChar())
                } else {
                    if (csiBuffer.length < 128) csiBuffer.appendCodePoint(cp)
                }
            }
            ParseState.OSC_STRING, ParseState.DCS_STRING -> Unit
        }
    }

    private fun handleCsiLocked(rawParams: String, finalChar: Char) {
        if (rawParams.startsWith("?") && (finalChar == 'h' || finalChar == 'l')) {
            val enable = (finalChar == 'h')
            val modes = rawParams.substring(1).split(';')
            for (m in modes) {
                when (m.toIntOrNull()) {
                    47, 1047, 1049 -> {
                        inlineAltScreen = enable
                        _isPausedAltScreen.value = enable
                    }
                }
            }
        }

        // Preserve ANSI SGR styling inside command output blocks
        if (inCommandOutput && !inlineAltScreen && finalChar == 'm') {
            if (crOverwritePending) {
                currentLine.setLength(0)
                crOverwritePending = false
            }
            currentLine.append('\u001B').append('[').append(rawParams).append('m')
        } else if (inCommandOutput && !inlineAltScreen && finalChar == 'K') {
            // EL (Erase in Line) after \r clears prior progress characters cleanly
            if (crOverwritePending) {
                currentLine.setLength(0)
                crOverwritePending = false
            }
        }
    }

    private fun handleOscCodePointLocked(cp: Int) {
        if (escPending) {
            escPending = false
            if (cp == '\\'.code) {
                dispatchOscPayloadLocked(oscBuffer.toString())
                oscBuffer.setLength(0)
                state = ParseState.GROUND
                return
            } else {
                oscBuffer.append('\u001B')
            }
        }
        when (cp) {
            0x07, 0x9C -> {
                dispatchOscPayloadLocked(oscBuffer.toString())
                oscBuffer.setLength(0)
                state = ParseState.GROUND
            }
            0x1B -> escPending = true
            else -> {
                if (oscBuffer.length < 65_536) {
                    oscBuffer.appendCodePoint(cp)
                }
            }
        }
    }

    private fun handleDcsCodePointLocked(cp: Int) {
        if (escPending) {
            if (cp == '\\'.code) {
                escPending = false
                val payload = dcsBuffer.toString()
                dcsBuffer.setLength(0)
                state = ParseState.GROUND
                handleTmuxDcsPayloadLocked(payload)
                return
            }
            // In tmux DCS passthrough, ESC is doubled (\033\033 -> single \033 inside inner payload)
            if (cp == 0x1B) {
                escPending = false
                if (dcsBuffer.length < 65_536) dcsBuffer.append('\u001B')
                return
            }
            escPending = false
            if (dcsBuffer.length < 65_536) dcsBuffer.append('\u001B')
        }
        when (cp) {
            0x9C -> {
                val payload = dcsBuffer.toString()
                dcsBuffer.setLength(0)
                state = ParseState.GROUND
                handleTmuxDcsPayloadLocked(payload)
            }
            0x1B -> escPending = true
            else -> {
                if (dcsBuffer.length < 65_536) {
                    dcsBuffer.appendCodePoint(cp)
                }
            }
        }
    }

    private fun handleTmuxDcsPayloadLocked(rawDcs: String) {
        if (!rawDcs.startsWith("tmux;")) return
        var inner = rawDcs.removePrefix("tmux;")
        // Strip leading ESC ] and trailing BEL/ST from wrapped OSC
        if (inner.startsWith("\u001B]")) {
            inner = inner.removePrefix("\u001B]")
        }
        inner = inner.trimEnd('\u0007', '\u009C')
        if (inner.isNotEmpty()) {
            dispatchOscPayloadLocked(inner)
        }
    }

    private fun handleGroundCodePointLocked(cp: Int) {
        if (inPromptInput && !inlineAltScreen) {
            if (promptInputRaw.length < 4096) {
                promptInputRaw.appendCodePoint(cp)
            }
        }

        if (!inCommandOutput || inlineAltScreen) return

        when (cp) {
            0x0D -> { // '\r'
                crOverwritePending = true
            }
            0x0A -> { // '\n'
                crOverwritePending = false
                commitLineLocked(currentLine.toString())
                currentLine.setLength(0)
            }
            0x08 -> { // BS
                if (crOverwritePending) {
                    currentLine.setLength(0)
                    crOverwritePending = false
                } else if (currentLine.isNotEmpty()) {
                    currentLine.deleteCharAt(currentLine.length - 1)
                }
            }
            0x09 -> { // TAB
                if (crOverwritePending) {
                    currentLine.setLength(0)
                    crOverwritePending = false
                }
                currentLine.append('\t')
            }
            else -> {
                if (cp >= 0x20 && cp != 0x7F) {
                    if (crOverwritePending) {
                        currentLine.setLength(0)
                        crOverwritePending = false
                    }
                    currentLine.appendCodePoint(cp)
                }
            }
        }
    }

    private fun dispatchOscPayloadLocked(payload: String) {
        val semi = payload.indexOf(';')
        if (semi < 0) return
        val code = payload.substring(0, semi).toIntOrNull() ?: return
        val body = payload.substring(semi + 1)

        when (code) {
            7 -> {
                // OSC 7: file://hostname/path/to/dir
                val idx = body.indexOf("://")
                if (idx >= 0) {
                    val afterScheme = body.substring(idx + 3)
                    val slashIdx = afterScheme.indexOf('/')
                    if (slashIdx >= 0) {
                        val rawPath = afterScheme.substring(slashIdx)
                        val decoded = runCatching {
                            URLDecoder.decode(rawPath, "UTF-8")
                        }.getOrDefault(rawPath)
                        if (decoded.isNotBlank()) {
                            _liveRemoteCwd.value = decoded
                        }
                    }
                }
            }
            133 -> handleOsc133Locked(body)
        }
    }

    private fun handleOsc133Locked(body: String) {
        val parts = body.split(';')
        val kind = parts.firstOrNull()?.trim().orEmpty()
        when (kind) {
            "A" -> {
                inPromptInput = false
                promptInputRaw.setLength(0)
            }
            "B" -> {
                inPromptInput = true
                promptInputRaw.setLength(0)
            }
            "C" -> {
                inPromptInput = false
                val b64Param = parts.drop(1)
                    .firstOrNull { it.startsWith("cmd_b64=") }
                    ?.removePrefix("cmd_b64=")
                val decodedCmd = if (!b64Param.isNullOrBlank()) {
                    decodeBase64Utf8(b64Param)
                } else {
                    derivePromptCommand(promptInputRaw.toString())
                }
                promptInputRaw.setLength(0)

                // If previous command never received D, reset cleanly without emitting partial junk
                resetActiveCommandLocked()
                inCommandOutput = true
                activeCommandText = decodedCmd.ifBlank { "(shell command)" }
                commandStartedAtMs = System.currentTimeMillis()
                totalRawBytesForBlock = 0L
                _isCommandRunning.value = true
                _activeCommandName.value = activeCommandText
            }
            "D" -> {
                inPromptInput = false
                promptInputRaw.setLength(0)
                if (!inCommandOutput) {
                    // Empty Enter at prompt or initial prompt without C -> ignore cleanly
                    return
                }
                val exitCode = parts.getOrNull(1)?.toIntOrNull() ?: 0
                finalizeActiveBlockLocked(exitCode)
            }
            "P" -> {
                for (param in parts.drop(1)) {
                    if (param.startsWith("cwd=")) {
                        val path = param.removePrefix("cwd=").trim()
                        if (path.isNotBlank()) {
                            _liveRemoteCwd.value = path
                        }
                    }
                }
            }
        }
    }

    private fun commitLineLocked(line: String) {
        if (!overflowedIntoTail) {
            if (headLines.size < HEAD_KEEP_LINES) {
                headLines.add(line)
            } else {
                overflowedIntoTail = true
                tailLines.addLast(line)
            }
        } else {
            if (tailLines.size >= TAIL_KEEP_LINES) {
                tailLines.removeFirst()
                truncatedCount++
            }
            tailLines.addLast(line)
        }
    }

    private fun finalizeActiveBlockLocked(exitCode: Int) {
        if (currentLine.isNotEmpty()) {
            commitLineLocked(currentLine.toString())
            currentLine.setLength(0)
        }
        val finishedAt = System.currentTimeMillis()
        val duration = (finishedAt - commandStartedAtMs).coerceAtLeast(1L)

        val allAnsiLines = buildList(headLines.size + tailLines.size + 1) {
            addAll(headLines)
            if (truncatedCount > 0) {
                add("\u001B[33m⋯ [$truncatedCount middle lines truncated in memory] ⋯\u001B[0m")
            }
            addAll(tailLines)
        }
        val plainLines = allAnsiLines.map { AnsiParser.stripAnsi(it) }
        val plainText = plainLines.joinToString("\n")
        val problems = parseProblems(plainLines)

        val block = SshCommandBlock(
            command = activeCommandText,
            workingDir = _liveRemoteCwd.value,
            startedAtEpochMs = commandStartedAtMs,
            finishedAtEpochMs = finishedAt,
            durationMs = duration,
            exitCode = exitCode,
            ansiLines = allAnsiLines,
            plainText = plainText,
            problems = problems,
            truncatedLinesCount = truncatedCount,
            totalRawBytes = totalRawBytesForBlock
        )

        resetActiveCommandLocked()

        val updated = (_capturedBlocks.value + block).takeLast(MAX_CAPTURED_BLOCKS)
        _capturedBlocks.value = updated
        onBlockFinalized(block)
    }

    private fun resetActiveCommandLocked() {
        inCommandOutput = false
        activeCommandText = ""
        commandStartedAtMs = 0L
        totalRawBytesForBlock = 0L
        currentLine.setLength(0)
        crOverwritePending = false
        headLines.clear()
        tailLines.clear()
        overflowedIntoTail = false
        truncatedCount = 0
        _isCommandRunning.value = false
        _activeCommandName.value = null
    }

    private fun derivePromptCommand(rawPromptEcho: String): String {
        val stripped = AnsiParser.stripAnsi(rawPromptEcho)
        val out = StringBuilder(stripped.length)
        for (ch in stripped) {
            when (ch) {
                '\u0008', '\u007F' -> if (out.isNotEmpty()) out.deleteCharAt(out.length - 1)
                '\r', '\n' -> Unit
                else -> if (ch.code >= 0x20) out.append(ch)
            }
        }
        return out.toString().trim()
    }

    private fun decodeBase64Utf8(b64: String): String {
        val clean = b64.trim().replace("\r", "").replace("\n", "")
        if (clean.isEmpty()) return ""
        return runCatching {
            String(decodeBase64Bytes(clean), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun decodeBase64Bytes(input: String): ByteArray {
        val inv = IntArray(256) { -1 }
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) inv[alphabet[i].code] = i
        inv['-'.code] = 62
        inv['_'.code] = 63

        val out = ArrayList<Byte>((input.length * 3) / 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=') break
            val code = ch.code
            if (code >= 256) continue
            val v = inv[code]
            if (v < 0) continue
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add(((acc ushr bits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    internal fun parseProblems(plainLines: List<String>): List<ProblemItem> {
        val pyRegex = Regex("""File "([^"]+)", line (\d+)""")
        val ktJavaRegex = Regex("""(?:^|[evw]:\s+)(?:file://)?([A-Za-z0-9_./~-]+\.(?:kt|kts|java|scala|go|rs|py|js|jsx|ts|tsx|c|cpp|cc|h|hpp|sh)):(\d+)(?::(\d+))?:?\s*(.*)$""")
        val tsParenRegex = Regex("""([A-Za-z0-9_./~-]+\.(?:ts|tsx|js|jsx))\((\d+),(\d+)\):\s*(.+)$""")
        val nodeStackRegex = Regex("""\(([^():]+\.(?:js|jsx|ts|tsx|mjs|cjs)):(\d+):(\d+)\)""")

        val results = mutableListOf<ProblemItem>()
        val seen = hashSetOf<String>()

        plainLines.forEachIndexed { idx, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEachIndexed

            val pyMatch = pyRegex.find(trimmed)
            if (pyMatch != null) {
                val path = pyMatch.groupValues[1]
                val line = pyMatch.groupValues[2].toIntOrNull() ?: 1
                val nextErr = plainLines.drop(idx + 1).take(4).firstOrNull {
                    it.contains("Error", ignoreCase = true) || it.contains("Exception", ignoreCase = true)
                }?.trim() ?: trimmed
                val key = "$path:$line"
                if (seen.add(key)) {
                    results.add(ProblemItem(path, line, null, nextErr, trimmed))
                }
                return@forEachIndexed
            }

            val tsMatch = tsParenRegex.find(trimmed)
            if (tsMatch != null) {
                val path = tsMatch.groupValues[1]
                val line = tsMatch.groupValues[2].toIntOrNull() ?: 1
                val col = tsMatch.groupValues[3].toIntOrNull()
                val msg = tsMatch.groupValues[4].trim()
                val key = "$path:$line:$col"
                if (seen.add(key)) {
                    results.add(ProblemItem(path, line, col, msg, trimmed))
                }
                return@forEachIndexed
            }

            val ktMatch = ktJavaRegex.find(trimmed)
            if (ktMatch != null) {
                val path = ktMatch.groupValues[1]
                val line = ktMatch.groupValues[2].toIntOrNull() ?: 1
                val col = ktMatch.groupValues[3].toIntOrNull()
                val msg = ktMatch.groupValues[4].trim().ifBlank { trimmed }
                val isErrorLine = trimmed.contains("error", ignoreCase = true) ||
                    trimmed.contains("e: ", ignoreCase = true) ||
                    trimmed.contains("exception", ignoreCase = true) ||
                    trimmed.contains("fatal", ignoreCase = true) ||
                    trimmed.contains("undefined", ignoreCase = true) ||
                    trimmed.contains("unresolved", ignoreCase = true)
                if (isErrorLine) {
                    val key = "$path:$line:$col"
                    if (seen.add(key)) {
                        results.add(ProblemItem(path, line, col, msg, trimmed))
                    }
                }
                return@forEachIndexed
            }

            val nodeMatch = nodeStackRegex.find(trimmed)
            if (nodeMatch != null) {
                val path = nodeMatch.groupValues[1]
                if (!path.contains("node_modules")) {
                    val line = nodeMatch.groupValues[2].toIntOrNull() ?: 1
                    val col = nodeMatch.groupValues[3].toIntOrNull()
                    val key = "$path:$line:$col"
                    if (seen.add(key)) {
                        results.add(ProblemItem(path, line, col, trimmed, trimmed))
                    }
                }
            }
        }

        return results.take(50)
    }
}
