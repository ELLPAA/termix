package dev.termix.app.engine

import android.util.Base64
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction

/**
 * Immutable snapshot of a single terminal row for Compose rendering and plain-text export.
 */
class TerminalRowSnapshot(
    val codePoints: IntArray,
    val fgColors: IntArray,
    val bgColors: IntArray,
    val attrs: IntArray,
    val isSoftWrapped: Boolean = false
) {
    fun toPlainText(preserveTrailingSpaces: Boolean = false): String {
        var lastCol = codePoints.lastIndex
        if (!preserveTrailingSpaces) {
            while (lastCol >= 0 && codePoints[lastCol] == ' '.code) {
                lastCol--
            }
        }
        if (lastCol < 0) return ""
        val sb = StringBuilder(lastCol + 1)
        for (i in 0..lastCol) {
            val cp = codePoints[i]
            if (cp > 0 && cp != CONTINUATION_CODEPOINT) {
                sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    companion object {
        const val CONTINUATION_CODEPOINT = -2
    }
}

data class TerminalScreenSnapshot(
    val cols: Int = 80,
    val rows: Int = 24,
    val cursorRow: Int = 0,
    val cursorCol: Int = 0,
    val isCursorVisible: Boolean = true,
    val isAlternateScreen: Boolean = false,
    val scrollback: List<TerminalRowSnapshot> = emptyList(),
    val activeRows: List<TerminalRowSnapshot> = emptyList(),
    val revision: Long = 0L
) {
    fun allLinesPlainText(includeScrollback: Boolean = true): String {
        val activeTrimEndIdx = run {
            var lastNonEmpty = activeRows.lastIndex
            while (lastNonEmpty >= 0 && !activeRows[lastNonEmpty].isSoftWrapped && activeRows[lastNonEmpty].toPlainText().isEmpty()) {
                lastNonEmpty--
            }
            lastNonEmpty
        }

        val combined = ArrayList<TerminalRowSnapshot>(
            (if (includeScrollback && !isAlternateScreen) scrollback.size else 0) + (activeTrimEndIdx + 1).coerceAtLeast(0)
        )
        if (includeScrollback && !isAlternateScreen) {
            combined.addAll(scrollback)
        }
        if (activeTrimEndIdx >= 0) {
            for (i in 0..activeTrimEndIdx) {
                combined.add(activeRows[i])
            }
        }
        if (combined.isEmpty()) return ""

        val sb = StringBuilder()
        for (i in combined.indices) {
            val row = combined[i]
            val joinsNext = row.isSoftWrapped && i < combined.lastIndex
            if (joinsNext) {
                sb.append(row.toPlainText(preserveTrailingSpaces = true))
            } else {
                sb.append(row.toPlainText(preserveTrailingSpaces = false))
                if (i < combined.lastIndex) {
                    sb.append('\n')
                }
            }
        }
        return sb.toString().trimEnd('\n')
    }
}

/**
 * Full 2D VT100/xterm Terminal Emulator Engine.
 *
 * Supports:
 * - Streaming stateful UTF-8 byte decoding across chunk boundaries
 * - 2D rows x cols cell matrix (codePoint + 16/256/24-bit TrueColor + SGR attributes)
 * - Primary buffer with >= 2000-line scrollback ring + Alternate Screen (?1049h/l, ?1047h/l, ?47h/l)
 * - DECSTBM scroll regions (CSI top;bottom r), CSI S/T, ESC D/E/M, IL/DL/ICH/DCH/ECH
 * - DECCKM (?1h/l), DECOM (?6h/l), DECAWM (?7h/l), Cursor visibility (?25h/l), Bracketed Paste (?2004h/l)
 * - DSR (CSI 6n / 5n) and DA1/DA2 auto-replies through non-blocking transport stdin callback
 * - OSC 0/2 title & OSC 52 clipboard capture
 * - DEC Special Graphics box-drawing charset (ESC ( 0 / SO / SI)
 */
class Vt2dTerminalEngine(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 2500,
    var ptyByteTap: PtyByteTap = NoOpPtyByteTap,
    var onAutoReply: (ByteArray) -> Unit = {}
) {
    companion object {
        const val COLOR_DEFAULT = -1
        const val TRUECOLOR_FLAG = 0x01000000

        const val ATTR_BOLD = 1 shl 0
        const val ATTR_DIM = 1 shl 1
        const val ATTR_ITALIC = 1 shl 2
        const val ATTR_UNDERLINE = 1 shl 3
        const val ATTR_INVERSE = 1 shl 4
        const val ATTR_STRIKE = 1 shl 5

        fun encodeTrueColor(r: Int, g: Int, b: Int): Int {
            return TRUECOLOR_FLAG or
                ((r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or
                    b.coerceIn(0, 255))
        }
    }

    private enum class ParseState {
        GROUND,
        ESCAPE,
        ESCAPE_INTERMEDIATE,
        CSI_ENTRY,
        OSC_STRING,
        DCS_OR_PM_IGNORE
    }

    private class MutableRow(cols: Int) {
        var codePoints = IntArray(cols) { ' '.code }
        var fg = IntArray(cols) { COLOR_DEFAULT }
        var bg = IntArray(cols) { COLOR_DEFAULT }
        var attrs = IntArray(cols) { 0 }
        var wrapped = false

        fun clearRange(startCol: Int, endColExclusive: Int, fillFg: Int = COLOR_DEFAULT, fillBg: Int = COLOR_DEFAULT) {
            val s = startCol.coerceIn(0, codePoints.size)
            val e = endColExclusive.coerceIn(s, codePoints.size)
            for (c in s until e) {
                codePoints[c] = ' '.code
                fg[c] = fillFg
                bg[c] = fillBg
                attrs[c] = 0
            }
            if (s == 0 && e == codePoints.size) {
                wrapped = false
            }
        }

        fun resize(newCols: Int): MutableRow {
            if (newCols == codePoints.size) return this
            val copyLen = minOf(newCols, codePoints.size)
            val next = MutableRow(newCols)
            System.arraycopy(codePoints, 0, next.codePoints, 0, copyLen)
            System.arraycopy(fg, 0, next.fg, 0, copyLen)
            System.arraycopy(bg, 0, next.bg, 0, copyLen)
            System.arraycopy(attrs, 0, next.attrs, 0, copyLen)
            next.wrapped = wrapped && newCols >= codePoints.size
            return next
        }

        fun isVisuallyEmpty(): Boolean {
            if (wrapped) return false
            for (c in codePoints.indices) {
                if (codePoints[c] != ' '.code) return false
                if (bg[c] != COLOR_DEFAULT) return false
                if ((attrs[c] and (ATTR_UNDERLINE or ATTR_INVERSE or ATTR_STRIKE)) != 0) return false
            }
            return true
        }

        fun toSnapshot(): TerminalRowSnapshot = TerminalRowSnapshot(
            codePoints = codePoints.copyOf(),
            fgColors = fg.copyOf(),
            bgColors = bg.copyOf(),
            attrs = attrs.copyOf(),
            isSoftWrapped = wrapped
        )
    }

    private fun snapshotToMutableRow(snap: TerminalRowSnapshot, targetCols: Int): MutableRow {
        val next = MutableRow(targetCols)
        val copyLen = minOf(targetCols, snap.codePoints.size)
        System.arraycopy(snap.codePoints, 0, next.codePoints, 0, copyLen)
        System.arraycopy(snap.fgColors, 0, next.fg, 0, copyLen)
        System.arraycopy(snap.bgColors, 0, next.bg, 0, copyLen)
        System.arraycopy(snap.attrs, 0, next.attrs, 0, copyLen)
        next.wrapped = snap.isSoftWrapped && targetCols >= snap.codePoints.size
        return next
    }

    private data class SavedCursorState(
        val row: Int,
        val col: Int,
        val fg: Int,
        val bg: Int,
        val attrs: Int,
        val originMode: Boolean,
        val autoWrap: Boolean,
        val g0LineDrawing: Boolean,
        val g1LineDrawing: Boolean,
        val useG1: Boolean,
        val wrapPending: Boolean
    )

    private val lock = Any()

    private var cols = initialCols.coerceIn(20, 240)
    private var rows = initialRows.coerceIn(5, 120)

    private var primaryGrid = Array(rows) { MutableRow(cols) }
    private var altGrid = Array(rows) { MutableRow(cols) }
    private val scrollbackRing = ArrayDeque<TerminalRowSnapshot>(minOf(maxScrollback, 256))

    private var activeGrid: Array<MutableRow>
        get() = if (_isAlternateScreenActive.value) altGrid else primaryGrid
        set(value) {
            if (_isAlternateScreenActive.value) altGrid = value else primaryGrid = value
        }

    private var cursorRow = 0
    private var cursorCol = 0
    private var wrapPending = false

    private var curFg = COLOR_DEFAULT
    private var curBg = COLOR_DEFAULT
    private var curAttrs = 0

    private var scrollTop = 0
    private var scrollBottom = rows - 1
    private var originMode = false
    private var autoWrapMode = true
    private var insertMode = false
    private var g0LineDrawing = false
    private var g1LineDrawing = false
    private var useG1 = false

    private var savedPrimaryCursor: SavedCursorState? = null
    private var savedAltCursor: SavedCursorState? = null

    private var parseState = ParseState.GROUND
    private var escIntermediateChar: Char = '\u0000'
    private val csiBuffer = StringBuilder(64)
    private val oscBuffer = StringBuilder(256)
    private val dcsBuffer = StringBuilder(256)
    private var oscEscPending = false

    // Stateful streaming UTF-8 decoder across chunk boundaries
    private val utf8Decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val utf8Carry = ByteArray(8)
    private var utf8CarryLen = 0
    private var pendingHighSurrogate: Char = '\u0000'

    private var revisionCounter = 0L

    private val _isAlternateScreenActive = MutableStateFlow(false)
    val isAlternateScreenActive: StateFlow<Boolean> = _isAlternateScreenActive.asStateFlow()

    private val _isBracketedPasteActive = MutableStateFlow(false)
    val isBracketedPasteActive: StateFlow<Boolean> = _isBracketedPasteActive.asStateFlow()

    private val _isApplicationCursorKeys = MutableStateFlow(false)
    val isApplicationCursorKeys: StateFlow<Boolean> = _isApplicationCursorKeys.asStateFlow()

    private val _isCursorVisible = MutableStateFlow(true)
    val isCursorVisible: StateFlow<Boolean> = _isCursorVisible.asStateFlow()

    private val _windowTitle = MutableStateFlow("")
    val windowTitle: StateFlow<String> = _windowTitle.asStateFlow()

    private val _clipboardEvents = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val clipboardEvents: SharedFlow<String> = _clipboardEvents.asSharedFlow()

    private val _snapshot = MutableStateFlow(buildSnapshotLocked())
    val snapshot: StateFlow<TerminalScreenSnapshot> = _snapshot.asStateFlow()

    fun reset() {
        synchronized(lock) {
            primaryGrid = Array(rows) { MutableRow(cols) }
            altGrid = Array(rows) { MutableRow(cols) }
            scrollbackRing.clear()
            resetTerminalModesLocked()
            utf8CarryLen = 0
            pendingHighSurrogate = '\u0000'
            utf8Decoder.reset()
            publishSnapshotLocked()
        }
    }

    private fun resetTerminalModesLocked() {
        _isAlternateScreenActive.value = false
        _isBracketedPasteActive.value = false
        _isApplicationCursorKeys.value = false
        _isCursorVisible.value = true
        cursorRow = 0
        cursorCol = 0
        wrapPending = false
        curFg = COLOR_DEFAULT
        curBg = COLOR_DEFAULT
        curAttrs = 0
        scrollTop = 0
        scrollBottom = rows - 1
        originMode = false
        autoWrapMode = true
        insertMode = false
        g0LineDrawing = false
        g1LineDrawing = false
        useG1 = false
        savedPrimaryCursor = null
        savedAltCursor = null
        parseState = ParseState.GROUND
        escIntermediateChar = '\u0000'
        csiBuffer.setLength(0)
        oscBuffer.setLength(0)
        dcsBuffer.setLength(0)
        oscEscPending = false
    }

    fun clearPrimaryScreen() {
        synchronized(lock) {
            primaryGrid = Array(rows) { MutableRow(cols) }
            scrollbackRing.clear()
            if (!_isAlternateScreenActive.value) {
                cursorRow = 0
                cursorCol = 0
                wrapPending = false
            }
            publishSnapshotLocked()
        }
    }

    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceIn(20, 240)
        val targetRows = newRows.coerceIn(5, 120)
        synchronized(lock) {
            if (targetCols == cols && targetRows == rows) return
            val oldRows = rows
            val oldCols = cols
            val isAlt = _isAlternateScreenActive.value

            val primaryCur = if (isAlt) (savedPrimaryCursor?.row ?: 0).coerceIn(0, oldRows - 1) else cursorRow
            val (resizedPrimary, nextPrimaryCur) = resizePrimaryGridLocked(
                oldGrid = primaryGrid,
                oldRows = oldRows,
                oldCols = oldCols,
                newRows = targetRows,
                newCols = targetCols,
                primaryCursorRow = primaryCur
            )
            primaryGrid = resizedPrimary

            val altCur = if (isAlt) cursorRow else (savedAltCursor?.row ?: 0).coerceIn(0, oldRows - 1)
            val (resizedAlt, nextAltCur) = resizeSimpleGridLocked(
                oldGrid = altGrid,
                oldRows = oldRows,
                oldCols = oldCols,
                newRows = targetRows,
                newCols = targetCols,
                curRow = altCur
            )
            altGrid = resizedAlt

            cols = targetCols
            rows = targetRows
            scrollTop = 0
            scrollBottom = rows - 1
            cursorRow = (if (isAlt) nextAltCur else nextPrimaryCur).coerceIn(0, rows - 1)
            cursorCol = cursorCol.coerceIn(0, cols - 1)
            if (isAlt) {
                savedPrimaryCursor = savedPrimaryCursor?.let {
                    it.copy(row = nextPrimaryCur.coerceIn(0, rows - 1), col = it.col.coerceIn(0, cols - 1))
                }
            } else {
                savedAltCursor = savedAltCursor?.let {
                    it.copy(row = nextAltCur.coerceIn(0, rows - 1), col = it.col.coerceIn(0, cols - 1))
                }
            }
            wrapPending = false
            publishSnapshotLocked()
        }
    }

    private fun resizePrimaryGridLocked(
        oldGrid: Array<MutableRow>,
        oldRows: Int,
        oldCols: Int,
        newRows: Int,
        newCols: Int,
        primaryCursorRow: Int
    ): Pair<Array<MutableRow>, Int> {
        val clampedCur = primaryCursorRow.coerceIn(0, (oldRows - 1).coerceAtLeast(0))
        val next = Array(newRows) { MutableRow(newCols) }
        if (newRows == oldRows) {
            for (r in 0 until oldRows) {
                next[r] = if (newCols != oldCols) oldGrid[r].resize(newCols) else oldGrid[r]
            }
            return next to clampedCur
        }
        if (newRows < oldRows) {
            val shrinkNeeded = oldRows - newRows
            var trailingEmpty = 0
            for (r in (oldRows - 1) downTo (clampedCur + 1)) {
                if (oldGrid[r].isVisuallyEmpty()) trailingEmpty++ else break
            }
            val dropFromBottom = minOf(shrinkNeeded, trailingEmpty)
            val keptSpan = oldRows - dropFromBottom
            val pushCount = (keptSpan - newRows).coerceAtLeast(0)
            for (r in 0 until pushCount) {
                pushScrollbackLocked(oldGrid[r].toSnapshot())
            }
            for (r in 0 until newRows) {
                val srcRow = oldGrid[pushCount + r]
                next[r] = if (newCols != oldCols) srcRow.resize(newCols) else srcRow
            }
            return next to (clampedCur - pushCount).coerceIn(0, newRows - 1)
        } else {
            val growCount = newRows - oldRows
            val restoreCount = minOf(growCount, scrollbackRing.size)
            if (restoreCount > 0) {
                val restored = ArrayList<MutableRow>(restoreCount)
                for (i in 0 until restoreCount) {
                    restored.add(snapshotToMutableRow(scrollbackRing.removeLast(), newCols))
                }
                restored.reverse()
                for (r in 0 until restoreCount) {
                    next[r] = restored[r]
                }
            }
            for (r in 0 until oldRows) {
                val srcRow = oldGrid[r]
                next[restoreCount + r] = if (newCols != oldCols) srcRow.resize(newCols) else srcRow
            }
            return next to (clampedCur + restoreCount).coerceIn(0, newRows - 1)
        }
    }

    private fun resizeSimpleGridLocked(
        oldGrid: Array<MutableRow>,
        oldRows: Int,
        oldCols: Int,
        newRows: Int,
        newCols: Int,
        curRow: Int
    ): Pair<Array<MutableRow>, Int> {
        val clampedCur = curRow.coerceIn(0, (oldRows - 1).coerceAtLeast(0))
        val next = Array(newRows) { MutableRow(newCols) }
        return if (newRows >= oldRows) {
            for (r in 0 until oldRows) {
                next[r] = if (newCols != oldCols) oldGrid[r].resize(newCols) else oldGrid[r]
            }
            next to clampedCur
        } else {
            val keepStart = (clampedCur - newRows + 1).coerceIn(0, (oldRows - newRows).coerceAtLeast(0))
            for (r in 0 until newRows) {
                val srcRow = oldGrid[keepStart + r]
                next[r] = if (newCols != oldCols) srcRow.resize(newCols) else srcRow
            }
            next to (clampedCur - keepStart).coerceIn(0, newRows - 1)
        }
    }

    fun feed(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(lock) {
            ptyByteTap.onPtyBytes(bytes, _isAlternateScreenActive.value)

            val combined = if (utf8CarryLen > 0) {
                ByteArray(utf8CarryLen + bytes.size).also { out ->
                    System.arraycopy(utf8Carry, 0, out, 0, utf8CarryLen)
                    System.arraycopy(bytes, 0, out, utf8CarryLen, bytes.size)
                }
            } else {
                bytes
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
                        processCodePoint(Character.toCodePoint(hi, ch))
                        continue
                    } else {
                        processCodePoint(hi.code)
                    }
                }
                if (Character.isHighSurrogate(ch)) {
                    pendingHighSurrogate = ch
                } else {
                    processCodePoint(ch.code)
                }
            }

            publishSnapshotLocked()
        }
    }

    fun feedText(text: String) {
        if (text.isEmpty()) return
        feed(text.toByteArray(Charsets.UTF_8))
    }

    private fun processCodePoint(cp: Int) {
        // C0 controls executed immediately even inside CSI/ESC (standard VT behavior)
        when (parseState) {
            ParseState.OSC_STRING -> {
                handleOscCodePoint(cp)
                return
            }
            ParseState.DCS_OR_PM_IGNORE -> {
                handleDcsIgnoreCodePoint(cp)
                return
            }
            else -> Unit
        }

        when (cp) {
            0x00, 0x05, 0x07 -> return // NUL, ENQ, BEL
            0x08 -> { // BS
                if (cursorCol > 0) cursorCol--
                wrapPending = false
                return
            }
            0x09 -> { // HT
                val nextStop = ((cursorCol / 8) + 1) * 8
                cursorCol = nextStop.coerceAtMost(cols - 1)
                wrapPending = false
                return
            }
            0x0A, 0x0B, 0x0C -> { // LF, VT, FF (explicit line break)
                activeGrid[cursorRow].wrapped = false
                lineFeedLocked()
                wrapPending = false
                return
            }
            0x0D -> { // CR
                cursorCol = 0
                wrapPending = false
                return
            }
            0x0E -> { // SO (shift out -> G1)
                useG1 = true
                return
            }
            0x0F -> { // SI (shift in -> G0)
                useG1 = false
                return
            }
            0x18, 0x1A -> { // CAN / SUB cancels escape sequence
                parseState = ParseState.GROUND
                csiBuffer.setLength(0)
                return
            }
            0x1B -> { // ESC starts or restarts escape sequence
                parseState = ParseState.ESCAPE
                escIntermediateChar = '\u0000'
                csiBuffer.setLength(0)
                return
            }
            0x9B -> { // 8-bit CSI
                parseState = ParseState.CSI_ENTRY
                csiBuffer.setLength(0)
                return
            }
            0x9D -> { // 8-bit OSC
                parseState = ParseState.OSC_STRING
                oscBuffer.setLength(0)
                oscEscPending = false
                return
            }
        }

        if (cp < 0x20 || cp == 0x7F) return

        when (parseState) {
            ParseState.GROUND -> putPrintableCodePointLocked(cp)
            ParseState.ESCAPE -> handleEscapeCodePointLocked(cp)
            ParseState.ESCAPE_INTERMEDIATE -> handleEscapeIntermediateLocked(cp)
            ParseState.CSI_ENTRY -> handleCsiCodePointLocked(cp)
            ParseState.OSC_STRING, ParseState.DCS_OR_PM_IGNORE -> Unit
        }
    }

    private fun handleEscapeCodePointLocked(cp: Int) {
        val ch = cp.toChar()
        when (ch) {
            '[' -> {
                parseState = ParseState.CSI_ENTRY
                csiBuffer.setLength(0)
            }
            ']' -> {
                parseState = ParseState.OSC_STRING
                oscBuffer.setLength(0)
                oscEscPending = false
            }
            'P', '^', '_' -> { // DCS, PM, APC
                parseState = ParseState.DCS_OR_PM_IGNORE
                dcsBuffer.setLength(0)
                oscEscPending = false
            }
            '(', ')', '*', '+', '#', '%' -> {
                escIntermediateChar = ch
                parseState = ParseState.ESCAPE_INTERMEDIATE
            }
            '7' -> { // DECSC
                saveCursorLocked()
                parseState = ParseState.GROUND
            }
            '8' -> { // DECRC
                restoreCursorLocked()
                parseState = ParseState.GROUND
            }
            'D' -> { // IND
                activeGrid[cursorRow].wrapped = false
                lineFeedLocked()
                wrapPending = false
                parseState = ParseState.GROUND
            }
            'E' -> { // NEL
                activeGrid[cursorRow].wrapped = false
                cursorCol = 0
                lineFeedLocked()
                wrapPending = false
                parseState = ParseState.GROUND
            }
            'M' -> { // RI (Reverse Index)
                reverseIndexLocked()
                wrapPending = false
                parseState = ParseState.GROUND
            }
            'c' -> { // RIS Full Reset
                primaryGrid = Array(rows) { MutableRow(cols) }
                altGrid = Array(rows) { MutableRow(cols) }
                scrollbackRing.clear()
                resetTerminalModesLocked()
            }
            '=', '>' -> { // DECKPAM / DECKPNM
                parseState = ParseState.GROUND
            }
            else -> parseState = ParseState.GROUND
        }
    }

    private fun handleEscapeIntermediateLocked(cp: Int) {
        val ch = cp.toChar()
        when (escIntermediateChar) {
            '(' -> {
                g0LineDrawing = (ch == '0')
                parseState = ParseState.GROUND
            }
            ')' -> {
                g1LineDrawing = (ch == '0')
                parseState = ParseState.GROUND
            }
            '#' -> {
                if (ch == '8') { // DECALN fill screen with 'E'
                    for (r in 0 until rows) {
                        val row = activeGrid[r]
                        for (c in 0 until cols) {
                            row.codePoints[c] = 'E'.code
                            row.fg[c] = COLOR_DEFAULT
                            row.bg[c] = COLOR_DEFAULT
                            row.attrs[c] = 0
                        }
                    }
                }
                parseState = ParseState.GROUND
            }
            else -> {
                if (cp >= 0x30) {
                    parseState = ParseState.GROUND
                }
            }
        }
    }

    private fun handleOscCodePoint(cp: Int) {
        if (oscEscPending) {
            oscEscPending = false
            if (cp == '\\'.code) {
                dispatchOscLocked(oscBuffer.toString())
                oscBuffer.setLength(0)
                parseState = ParseState.GROUND
                return
            } else {
                oscBuffer.append('\u001B')
            }
        }
        when (cp) {
            0x07 -> {
                dispatchOscLocked(oscBuffer.toString())
                oscBuffer.setLength(0)
                parseState = ParseState.GROUND
            }
            0x1B -> oscEscPending = true
            0x9C -> {
                dispatchOscLocked(oscBuffer.toString())
                oscBuffer.setLength(0)
                parseState = ParseState.GROUND
            }
            else -> {
                if (oscBuffer.length < 262_144) {
                    oscBuffer.appendCodePoint(cp)
                }
            }
        }
    }

    private fun handleDcsIgnoreCodePoint(cp: Int) {
        if (oscEscPending) {
            oscEscPending = false
            when (cp) {
                '\\'.code -> {
                    dispatchDcsPassthroughLocked(dcsBuffer.toString())
                    dcsBuffer.setLength(0)
                    parseState = ParseState.GROUND
                    return
                }
                0x1B -> {
                    // Doubled ESC inside tmux passthrough (e.g. \033\033]52;...)
                    if (dcsBuffer.length < 262_144) {
                        dcsBuffer.append('\u001B')
                    }
                    return
                }
                else -> {
                    if (dcsBuffer.length < 262_144) {
                        dcsBuffer.append('\u001B').appendCodePoint(cp)
                    }
                    return
                }
            }
        }
        when (cp) {
            0x9C -> {
                dispatchDcsPassthroughLocked(dcsBuffer.toString())
                dcsBuffer.setLength(0)
                parseState = ParseState.GROUND
            }
            0x1B -> oscEscPending = true
            else -> {
                if (dcsBuffer.length < 262_144) {
                    dcsBuffer.appendCodePoint(cp)
                }
            }
        }
    }

    private fun dispatchDcsPassthroughLocked(rawDcs: String) {
        if (!rawDcs.startsWith("tmux;")) return
        val inner = rawDcs.substring(5)
        val oscStart = inner.indexOf("\u001B]52;")
        if (oscStart < 0) return
        val afterPrefix = inner.substring(oscStart + 2) // starts with "52;..."
        val belIdx = afterPrefix.indexOf('\u0007')
        val stIdx = afterPrefix.indexOf("\u001B\\")
        val c1StIdx = afterPrefix.indexOf('\u009C')
        val endIdx = listOf(belIdx, stIdx, c1StIdx).filter { it >= 0 }.minOrNull() ?: afterPrefix.length
        val oscPayload = afterPrefix.substring(0, endIdx)
        dispatchOscLocked(oscPayload)
    }

    private fun dispatchOscLocked(payload: String) {
        val semiIdx = payload.indexOf(';')
        if (semiIdx < 0) return
        val cmd = payload.substring(0, semiIdx).toIntOrNull() ?: return
        val body = payload.substring(semiIdx + 1)
        when (cmd) {
            0, 2 -> _windowTitle.value = body
            52 -> {
                val secondSemi = body.indexOf(';')
                if (secondSemi >= 0) {
                    val b64 = body.substring(secondSemi + 1).trim()
                    if (b64.isNotEmpty() && b64 != "?") {
                        runCatching {
                            String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                        }.getOrNull()?.let { decoded ->
                            _clipboardEvents.tryEmit(decoded)
                        }
                    }
                }
            }
        }
    }

    private fun handleCsiCodePointLocked(cp: Int) {
        if (cp in 0x40..0x7E) {
            val rawSeq = csiBuffer.toString()
            csiBuffer.setLength(0)
            parseState = ParseState.GROUND
            executeCsiLocked(rawSeq, cp.toChar())
        } else {
            if (csiBuffer.length < 128) {
                csiBuffer.appendCodePoint(cp)
            }
        }
    }

    private fun executeCsiLocked(rawParams: String, finalChar: Char) {
        val isPrivateQuestion = rawParams.startsWith('?')
        val isGreater = rawParams.startsWith('>')
        val cleaned = rawParams.trimStart('?', '>', '<', '=')
        val params = parseCsiParams(cleaned)

        when (finalChar) {
            'H', 'f' -> { // CUP / HVP
                val row1 = paramAt(params, 0, 1).coerceAtLeast(1)
                val col1 = paramAt(params, 1, 1).coerceAtLeast(1)
                val minRow = if (originMode) scrollTop else 0
                val maxRow = if (originMode) scrollBottom else rows - 1
                cursorRow = (minRow + row1 - 1).coerceIn(minRow, maxRow)
                cursorCol = (col1 - 1).coerceIn(0, cols - 1)
                wrapPending = false
            }
            'A' -> { // CUU
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                val minRow = if (cursorRow >= scrollTop) scrollTop else 0
                cursorRow = (cursorRow - n).coerceAtLeast(minRow)
                wrapPending = false
            }
            'B' -> { // CUD
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                val maxRow = if (cursorRow <= scrollBottom) scrollBottom else rows - 1
                cursorRow = (cursorRow + n).coerceAtMost(maxRow)
                wrapPending = false
            }
            'C' -> { // CUF
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                cursorCol = (cursorCol + n).coerceAtMost(cols - 1)
                wrapPending = false
            }
            'D' -> { // CUB
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                cursorCol = (cursorCol - n).coerceAtLeast(0)
                wrapPending = false
            }
            'E' -> { // CNL
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                val maxRow = if (cursorRow <= scrollBottom) scrollBottom else rows - 1
                cursorRow = (cursorRow + n).coerceAtMost(maxRow)
                cursorCol = 0
                wrapPending = false
            }
            'F' -> { // CPL
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                val minRow = if (cursorRow >= scrollTop) scrollTop else 0
                cursorRow = (cursorRow - n).coerceAtLeast(minRow)
                cursorCol = 0
                wrapPending = false
            }
            'G', '`' -> { // CHA / HPA
                val col1 = paramAt(params, 0, 1).coerceAtLeast(1)
                cursorCol = (col1 - 1).coerceIn(0, cols - 1)
                wrapPending = false
            }
            'd' -> { // VPA
                val row1 = paramAt(params, 0, 1).coerceAtLeast(1)
                val minRow = if (originMode) scrollTop else 0
                val maxRow = if (originMode) scrollBottom else rows - 1
                cursorRow = (minRow + row1 - 1).coerceIn(minRow, maxRow)
                wrapPending = false
            }
            's' -> { // SCP (if no private prefix)
                if (!isPrivateQuestion) saveCursorLocked()
            }
            'u' -> { // RCP
                if (!isPrivateQuestion) restoreCursorLocked()
            }
            'J' -> { // ED Erase in Display
                val mode = paramAt(params, 0, 0)
                eraseInDisplayLocked(mode)
                wrapPending = false
            }
            'K' -> { // EL Erase in Line
                val mode = paramAt(params, 0, 0)
                eraseInLineLocked(mode)
                wrapPending = false
            }
            'L' -> { // IL Insert Lines
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                if (cursorRow in scrollTop..scrollBottom) {
                    scrollRegionDownLocked(cursorRow, scrollBottom, n)
                }
                cursorCol = 0
                wrapPending = false
            }
            'M' -> { // DL Delete Lines
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                if (cursorRow in scrollTop..scrollBottom) {
                    scrollRegionUpLocked(cursorRow, scrollBottom, n, recordScrollback = false)
                }
                cursorCol = 0
                wrapPending = false
            }
            'P' -> { // DCH Delete Characters
                val n = paramAt(params, 0, 1).coerceAtLeast(1).coerceAtMost(cols - cursorCol)
                deleteCharsLocked(n)
                wrapPending = false
            }
            '@' -> { // ICH Insert Blank Characters
                val n = paramAt(params, 0, 1).coerceAtLeast(1).coerceAtMost(cols - cursorCol)
                insertBlankCharsLocked(n)
                wrapPending = false
            }
            'X' -> { // ECH Erase Characters
                val n = paramAt(params, 0, 1).coerceAtLeast(1).coerceAtMost(cols - cursorCol)
                activeGrid[cursorRow].clearRange(cursorCol, cursorCol + n, COLOR_DEFAULT, curBg)
                wrapPending = false
            }
            'S' -> { // SU Scroll Up
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                scrollRegionUpLocked(scrollTop, scrollBottom, n, recordScrollback = scrollTop == 0 && !_isAlternateScreenActive.value)
            }
            'T' -> { // SD Scroll Down
                val n = paramAt(params, 0, 1).coerceAtLeast(1)
                scrollRegionDownLocked(scrollTop, scrollBottom, n)
            }
            'r' -> { // DECSTBM
                if (!isPrivateQuestion) {
                    val top1 = paramAt(params, 0, 1).coerceIn(1, rows)
                    val bottom1 = paramAt(params, 1, rows).coerceIn(1, rows)
                    if (top1 < bottom1) {
                        scrollTop = top1 - 1
                        scrollBottom = bottom1 - 1
                    } else {
                        scrollTop = 0
                        scrollBottom = rows - 1
                    }
                    cursorRow = if (originMode) scrollTop else 0
                    cursorCol = 0
                    wrapPending = false
                }
            }
            'm' -> { // SGR
                if (!isPrivateQuestion && !isGreater) {
                    applySgrLocked(cleaned)
                }
            }
            'h', 'l' -> {
                val enable = finalChar == 'h'
                if (isPrivateQuestion) {
                    val modeList = if (cleaned.isEmpty()) emptyList() else cleaned.split(';').mapNotNull { it.toIntOrNull() }
                    for (mode in modeList) {
                        applyDecPrivateModeLocked(mode, enable)
                    }
                } else if (!isGreater) {
                    val modeList = if (cleaned.isEmpty()) emptyList() else cleaned.split(';').mapNotNull { it.toIntOrNull() }
                    for (mode in modeList) {
                        if (mode == 4) insertMode = enable
                    }
                }
            }
            'n' -> { // DSR Device Status Report
                val query = paramAt(params, 0, 0)
                when {
                    query == 5 && !isPrivateQuestion -> onAutoReply("\u001B[0n".toByteArray(Charsets.US_ASCII))
                    query == 6 && !isPrivateQuestion -> {
                        val repRow = if (originMode) (cursorRow - scrollTop + 1).coerceAtLeast(1) else (cursorRow + 1)
                        val repCol = cursorCol + 1
                        onAutoReply("\u001B[${repRow};${repCol}R".toByteArray(Charsets.US_ASCII))
                    }
                    query == 6 && isPrivateQuestion -> {
                        val repRow = if (originMode) (cursorRow - scrollTop + 1).coerceAtLeast(1) else (cursorRow + 1)
                        val repCol = cursorCol + 1
                        onAutoReply("\u001B[?${repRow};${repCol}R".toByteArray(Charsets.US_ASCII))
                    }
                }
            }
            'c' -> { // DA1 / DA2
                val arg = paramAt(params, 0, 0)
                if (isGreater) {
                    if (arg == 0) onAutoReply("\u001B[>1;10;0c".toByteArray(Charsets.US_ASCII))
                } else if (!isPrivateQuestion && arg == 0) {
                    onAutoReply("\u001B[?62;22c".toByteArray(Charsets.US_ASCII))
                }
            }
        }
    }

    private fun parseCsiParams(cleaned: String): List<Int?> {
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split(';').map { token ->
            token.substringBefore(':').toIntOrNull()
        }
    }

    private fun paramAt(params: List<Int?>, idx: Int, default: Int): Int {
        return params.getOrNull(idx) ?: default
    }

    private fun applyDecPrivateModeLocked(mode: Int, enable: Boolean) {
        when (mode) {
            1 -> _isApplicationCursorKeys.value = enable
            6 -> {
                originMode = enable
                cursorRow = if (originMode) scrollTop else 0
                cursorCol = 0
                wrapPending = false
            }
            7 -> autoWrapMode = enable
            25 -> _isCursorVisible.value = enable
            47 -> switchAlternateScreenLocked(enable, clearOnSwitch = false, saveRestoreCursor = false)
            1047 -> switchAlternateScreenLocked(enable, clearOnSwitch = true, saveRestoreCursor = false)
            1048 -> if (enable) saveCursorLocked() else restoreCursorLocked()
            1049 -> switchAlternateScreenLocked(enable, clearOnSwitch = true, saveRestoreCursor = true)
            2004 -> _isBracketedPasteActive.value = enable
        }
    }

    private fun switchAlternateScreenLocked(
        enable: Boolean,
        clearOnSwitch: Boolean,
        saveRestoreCursor: Boolean
    ) {
        val currentlyAlt = _isAlternateScreenActive.value
        if (enable == currentlyAlt) {
            if (enable && clearOnSwitch) {
                altGrid = Array(rows) { MutableRow(cols) }
                cursorRow = 0
                cursorCol = 0
                wrapPending = false
            }
            return
        }

        if (enable) {
            if (saveRestoreCursor) saveCursorLocked(forPrimary = true)
            if (clearOnSwitch) {
                altGrid = Array(rows) { MutableRow(cols) }
            }
            _isAlternateScreenActive.value = true
            scrollTop = 0
            scrollBottom = rows - 1
            if (saveRestoreCursor) {
                cursorRow = 0
                cursorCol = 0
                wrapPending = false
            }
        } else {
            if (clearOnSwitch) {
                altGrid = Array(rows) { MutableRow(cols) }
            }
            _isAlternateScreenActive.value = false
            scrollTop = 0
            scrollBottom = rows - 1
            if (saveRestoreCursor) {
                restoreCursorLocked(fromPrimary = true)
            }
        }
    }

    private fun saveCursorLocked(forPrimary: Boolean = !_isAlternateScreenActive.value) {
        val state = SavedCursorState(
            row = cursorRow,
            col = cursorCol,
            fg = curFg,
            bg = curBg,
            attrs = curAttrs,
            originMode = originMode,
            autoWrap = autoWrapMode,
            g0LineDrawing = g0LineDrawing,
            g1LineDrawing = g1LineDrawing,
            useG1 = useG1,
            wrapPending = wrapPending
        )
        if (forPrimary) savedPrimaryCursor = state else savedAltCursor = state
    }

    private fun restoreCursorLocked(fromPrimary: Boolean = !_isAlternateScreenActive.value) {
        val state = (if (fromPrimary) savedPrimaryCursor else savedAltCursor) ?: return
        cursorRow = state.row.coerceIn(0, rows - 1)
        cursorCol = state.col.coerceIn(0, cols - 1)
        curFg = state.fg
        curBg = state.bg
        curAttrs = state.attrs
        originMode = state.originMode
        autoWrapMode = state.autoWrap
        g0LineDrawing = state.g0LineDrawing
        g1LineDrawing = state.g1LineDrawing
        useG1 = state.useG1
        wrapPending = state.wrapPending
    }

    private fun applySgrLocked(cleaned: String) {
        if (cleaned.isEmpty()) {
            resetSgrLocked()
            return
        }
        // Support colon-delimited subparameters (e.g. 38:2::r:g:b) and semicolon-delimited params
        val tokens = cleaned.split(';')
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.contains(':')) {
                val sub = tok.split(':').map { it.toIntOrNull() }
                val head = sub.getOrNull(0) ?: 0
                when (head) {
                    38, 48 -> {
                        val isFg = head == 38
                        val kind = sub.getOrNull(1)
                        when (kind) {
                            5 -> {
                                val idx = (sub.getOrNull(2) ?: 0).coerceIn(0, 255)
                                if (isFg) curFg = idx else curBg = idx
                            }
                            2 -> {
                                // Both 38:2:r:g:b and 38:2:colorspace:r:g:b
                                val offset = if (sub.size >= 6) 3 else 2
                                val r = sub.getOrNull(offset) ?: 0
                                val g = sub.getOrNull(offset + 1) ?: 0
                                val b = sub.getOrNull(offset + 2) ?: 0
                                val tc = encodeTrueColor(r, g, b)
                                if (isFg) curFg = tc else curBg = tc
                            }
                        }
                    }
                    4 -> {
                        val subStyle = sub.getOrNull(1) ?: 1
                        if (subStyle == 0) curAttrs = curAttrs and ATTR_UNDERLINE.inv()
                        else curAttrs = curAttrs or ATTR_UNDERLINE
                    }
                }
                i++
                continue
            }

            when (val code = tok.toIntOrNull() ?: 0) {
                0 -> resetSgrLocked()
                1 -> curAttrs = curAttrs or ATTR_BOLD
                2 -> curAttrs = curAttrs or ATTR_DIM
                3 -> curAttrs = curAttrs or ATTR_ITALIC
                4 -> curAttrs = curAttrs or ATTR_UNDERLINE
                7 -> curAttrs = curAttrs or ATTR_INVERSE
                9 -> curAttrs = curAttrs or ATTR_STRIKE
                22 -> curAttrs = curAttrs and (ATTR_BOLD or ATTR_DIM).inv()
                23 -> curAttrs = curAttrs and ATTR_ITALIC.inv()
                24 -> curAttrs = curAttrs and ATTR_UNDERLINE.inv()
                27 -> curAttrs = curAttrs and ATTR_INVERSE.inv()
                29 -> curAttrs = curAttrs and ATTR_STRIKE.inv()
                in 30..37 -> curFg = code - 30
                39 -> curFg = COLOR_DEFAULT
                in 40..47 -> curBg = code - 40
                49 -> curBg = COLOR_DEFAULT
                in 90..97 -> curFg = (code - 90) + 8
                in 100..107 -> curBg = (code - 100) + 8
                38, 48 -> {
                    val isFg = code == 38
                    val mode = tokens.getOrNull(i + 1)?.toIntOrNull()
                    if (mode == 5 && i + 2 < tokens.size) {
                        val idx = (tokens[i + 2].toIntOrNull() ?: 0).coerceIn(0, 255)
                        if (isFg) curFg = idx else curBg = idx
                        i += 2
                    } else if (mode == 2 && i + 4 < tokens.size) {
                        val r = tokens[i + 2].toIntOrNull() ?: 0
                        val g = tokens[i + 3].toIntOrNull() ?: 0
                        val b = tokens[i + 4].toIntOrNull() ?: 0
                        val tc = encodeTrueColor(r, g, b)
                        if (isFg) curFg = tc else curBg = tc
                        i += 4
                    }
                }
            }
            i++
        }
    }

    private fun resetSgrLocked() {
        curFg = COLOR_DEFAULT
        curBg = COLOR_DEFAULT
        curAttrs = 0
    }

    private fun putPrintableCodePointLocked(rawCp: Int) {
        val cp = if (if (useG1) g1LineDrawing else g0LineDrawing) {
            mapDecLineDrawing(rawCp)
        } else {
            rawCp
        }

        if (wrapPending) {
            if (autoWrapMode) {
                activeGrid[cursorRow].wrapped = true
                cursorCol = 0
                lineFeedLocked()
            }
            wrapPending = false
        }

        val row = activeGrid[cursorRow]
        if (insertMode) {
            for (c in (cols - 1) downTo (cursorCol + 1)) {
                row.codePoints[c] = row.codePoints[c - 1]
                row.fg[c] = row.fg[c - 1]
                row.bg[c] = row.bg[c - 1]
                row.attrs[c] = row.attrs[c - 1]
            }
        }

        row.codePoints[cursorCol] = cp
        row.fg[cursorCol] = curFg
        row.bg[cursorCol] = curBg
        row.attrs[cursorCol] = curAttrs

        if (cursorCol >= cols - 1) {
            if (autoWrapMode) {
                wrapPending = true
            }
        } else {
            cursorCol++
        }
    }

    private fun lineFeedLocked() {
        if (cursorRow == scrollBottom) {
            scrollRegionUpLocked(
                top = scrollTop,
                bottom = scrollBottom,
                count = 1,
                recordScrollback = scrollTop == 0 && !_isAlternateScreenActive.value
            )
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndexLocked() {
        if (cursorRow == scrollTop) {
            scrollRegionDownLocked(scrollTop, scrollBottom, 1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun scrollRegionUpLocked(top: Int, bottom: Int, count: Int, recordScrollback: Boolean) {
        val grid = activeGrid
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val regionHeight = b - t + 1
        val shift = count.coerceIn(1, regionHeight)

        if (recordScrollback && t == 0) {
            for (i in 0 until shift) {
                pushScrollbackLocked(grid[i].toSnapshot())
            }
        }

        for (r in t..(b - shift)) {
            grid[r] = grid[r + shift]
        }
        for (r in (b - shift + 1)..b) {
            grid[r] = MutableRow(cols)
        }
    }

    private fun scrollRegionDownLocked(top: Int, bottom: Int, count: Int) {
        val grid = activeGrid
        val t = top.coerceIn(0, rows - 1)
        val b = bottom.coerceIn(t, rows - 1)
        val regionHeight = b - t + 1
        val shift = count.coerceIn(1, regionHeight)

        for (r in b downTo (t + shift)) {
            grid[r] = grid[r - shift]
        }
        for (r in t until (t + shift)) {
            grid[r] = MutableRow(cols)
        }
    }

    private fun pushScrollbackLocked(row: TerminalRowSnapshot) {
        if (maxScrollback <= 0) return
        if (scrollbackRing.size >= maxScrollback) {
            scrollbackRing.removeFirst()
        }
        scrollbackRing.addLast(row)
    }

    private fun eraseInDisplayLocked(mode: Int) {
        val grid = activeGrid
        when (mode) {
            0 -> { // Cursor to end
                grid[cursorRow].clearRange(cursorCol, cols, COLOR_DEFAULT, curBg)
                grid[cursorRow].wrapped = false
                for (r in (cursorRow + 1) until rows) {
                    grid[r].clearRange(0, cols, COLOR_DEFAULT, curBg)
                }
            }
            1 -> { // Start to cursor inclusive
                for (r in 0 until cursorRow) {
                    grid[r].clearRange(0, cols, COLOR_DEFAULT, curBg)
                }
                grid[cursorRow].clearRange(0, cursorCol + 1, COLOR_DEFAULT, curBg)
            }
            2 -> { // Whole screen
                for (r in 0 until rows) {
                    grid[r].clearRange(0, cols, COLOR_DEFAULT, curBg)
                }
            }
            3 -> { // Whole screen + clear primary scrollback
                for (r in 0 until rows) {
                    grid[r].clearRange(0, cols, COLOR_DEFAULT, curBg)
                }
                if (!_isAlternateScreenActive.value) {
                    scrollbackRing.clear()
                }
            }
        }
    }

    private fun eraseInLineLocked(mode: Int) {
        val row = activeGrid[cursorRow]
        when (mode) {
            0 -> {
                row.clearRange(cursorCol, cols, COLOR_DEFAULT, curBg)
                row.wrapped = false
            }
            1 -> row.clearRange(0, cursorCol + 1, COLOR_DEFAULT, curBg)
            2 -> {
                row.clearRange(0, cols, COLOR_DEFAULT, curBg)
                row.wrapped = false
            }
        }
    }

    private fun deleteCharsLocked(n: Int) {
        val row = activeGrid[cursorRow]
        for (c in cursorCol until (cols - n)) {
            row.codePoints[c] = row.codePoints[c + n]
            row.fg[c] = row.fg[c + n]
            row.bg[c] = row.bg[c + n]
            row.attrs[c] = row.attrs[c + n]
        }
        row.clearRange(cols - n, cols, COLOR_DEFAULT, curBg)
    }

    private fun insertBlankCharsLocked(n: Int) {
        val row = activeGrid[cursorRow]
        for (c in (cols - 1) downTo (cursorCol + n)) {
            row.codePoints[c] = row.codePoints[c - n]
            row.fg[c] = row.fg[c - n]
            row.bg[c] = row.bg[c - n]
            row.attrs[c] = row.attrs[c - n]
        }
        row.clearRange(cursorCol, cursorCol + n, COLOR_DEFAULT, curBg)
    }

    private fun mapDecLineDrawing(cp: Int): Int {
        return when (cp) {
            'a'.code -> 0x2592 // checker board
            'f'.code -> 0x00B0 // degree
            'g'.code -> 0x00B1 // plus/minus
            'j'.code -> 0x2518 // ┘
            'k'.code -> 0x2510 // ┐
            'l'.code -> 0x250C // ┌
            'm'.code -> 0x2514 // └
            'n'.code -> 0x253C // ┼
            'o'.code -> 0x23BA
            'p'.code -> 0x23BB
            'q'.code -> 0x2500 // ─
            'r'.code -> 0x23BC
            's'.code -> 0x23BD
            't'.code -> 0x251C // ├
            'u'.code -> 0x2524 // ┤
            'v'.code -> 0x2534 // ┴
            'w'.code -> 0x252C // ┬
            'x'.code -> 0x2502 // │
            'y'.code -> 0x2264 // ≤
            'z'.code -> 0x2265 // ≥
            '{'.code -> 0x03C0 // π
            '|'.code -> 0x2260 // ≠
            '}'.code -> 0x00A3 // £
            '~'.code -> 0x00B7 // ·
            else -> cp
        }
    }

    private fun publishSnapshotLocked() {
        _snapshot.value = buildSnapshotLocked()
    }

    private fun buildSnapshotLocked(): TerminalScreenSnapshot {
        revisionCounter++
        val alt = _isAlternateScreenActive.value
        val activeSnaps = ArrayList<TerminalRowSnapshot>(rows)
        val grid = activeGrid
        for (r in 0 until rows) {
            activeSnaps.add(grid[r].toSnapshot())
        }
        val scrollSnaps = if (alt) emptyList() else scrollbackRing.toList()
        return TerminalScreenSnapshot(
            cols = cols,
            rows = rows,
            cursorRow = cursorRow.coerceIn(0, rows - 1),
            cursorCol = cursorCol.coerceIn(0, cols - 1),
            isCursorVisible = _isCursorVisible.value,
            isAlternateScreen = alt,
            scrollback = scrollSnaps,
            activeRows = activeSnaps,
            revision = revisionCounter
        )
    }
}
