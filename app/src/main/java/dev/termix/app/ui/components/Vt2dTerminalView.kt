package dev.termix.app.ui.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import dev.termix.app.R
import dev.termix.app.engine.TerminalRowSnapshot
import dev.termix.app.engine.TerminalScreenSnapshot
import dev.termix.app.engine.Vt2dTerminalEngine
import dev.termix.app.model.CursorStyle
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalThemeProfile

@Composable
fun Vt2dTerminalView(
    paneId: String,
    snapshot: TerminalScreenSnapshot,
    ptyUserInputTick: Long = 0L,
    theme: TerminalThemeProfile,
    font: TerminalFont,
    fontSizeSp: Float,
    cursorStyle: CursorStyle,
    selectionMode: Boolean,
    searchQuery: String,
    ctrlActive: Boolean,
    altActive: Boolean,
    isApplicationCursorKeys: Boolean,
    isBracketedPasteActive: Boolean,
    onFocusPane: () -> Unit,
    onSendInput: (String) -> Unit,
    onSendBackspace: () -> Unit,
    onSendEnter: () -> Unit,
    onViewportResized: (cols: Int, rows: Int, widthPx: Int, heightPx: Int) -> Unit,
    onCopyAll: () -> Unit,
    onSaveToDownloads: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    val termFg = Color(theme.foregroundColor)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val yellow = Color(theme.ansiColors[3])
    val cursorColor = Color(theme.cursorColor)
    val fontFamily = font.toFontFamily()

    var scrollOffsetLines by remember(paneId) { mutableIntStateOf(0) }
    var dragRemainderPx by remember(paneId) { mutableFloatStateOf(0f) }

    val visibleScrollOffset = if (snapshot.isAlternateScreen) {
        0
    } else {
        clampTerminalScrollOffset(scrollOffsetLines, snapshot.scrollback.size)
    }

    LaunchedEffect(snapshot.isAlternateScreen, snapshot.scrollback.size, snapshot.rows) {
        scrollOffsetLines = if (snapshot.isAlternateScreen) {
            0
        } else {
            clampTerminalScrollOffset(scrollOffsetLines, snapshot.scrollback.size)
        }
    }
    LaunchedEffect(ptyUserInputTick) {
        if (ptyUserInputTick > 0L) {
            scrollOffsetLines = 0
        }
    }

    val sendInputResetScroll: (String) -> Unit = { seq ->
        scrollOffsetLines = 0
        onSendInput(seq)
    }
    val sendBackspaceResetScroll: () -> Unit = {
        scrollOffsetLines = 0
        onSendBackspace()
    }
    val sendEnterResetScroll: () -> Unit = {
        scrollOffsetLines = 0
        onSendEnter()
    }

    val nativeTypeface = remember(context, font) {
        val resId = when (font) {
            TerminalFont.JETBRAINS_MONO -> R.font.jetbrains_mono
            TerminalFont.FIRA_CODE -> R.font.fira_code
            TerminalFont.SOURCE_CODE_PRO -> R.font.source_code_pro
        }
        ResourcesCompat.getFont(context, resId) ?: Typeface.MONOSPACE
    }

    val textPaint = remember(nativeTypeface, fontSizeSp, density.fontScale) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = nativeTypeface
            textSize = with(density) { fontSizeSp.sp.toPx() }
            isSubpixelText = true
        }
    }

    val boldTypeface = remember(nativeTypeface) {
        Typeface.create(nativeTypeface, Typeface.BOLD)
    }
    val italicTypeface = remember(nativeTypeface) {
        Typeface.create(nativeTypeface, Typeface.ITALIC)
    }
    val boldItalicTypeface = remember(nativeTypeface) {
        Typeface.create(nativeTypeface, Typeface.BOLD_ITALIC)
    }

    val infiniteTransition = rememberInfiniteTransition(label = "vt2dCursorBlink")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(620),
            repeatMode = RepeatMode.Reverse
        ),
        label = "vt2dCursorAlpha"
    )

    val sentinel = "\u200B"
    var hiddenInputValue by remember { mutableStateOf(TextFieldValue(sentinel, TextRange(1))) }

    Column(modifier = modifier.fillMaxSize()) {
        // Sleek 26dp Live 2D PTY Telemetry & Quick Actions Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(green.copy(alpha = 0.09f))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(green)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = buildString {
                        append("SSH PTY • ${snapshot.cols}×${snapshot.rows}")
                        if (snapshot.isAlternateScreen) append(" • ALT")
                        if (isBracketedPasteActive) append(" • BRK")
                        if (ctrlActive) append(" • CTRL+")
                        if (altActive) append(" • ALT+")
                    },
                    color = green,
                    fontFamily = fontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Surface(
                    onClick = {
                        onFocusPane()
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    },
                    color = termFg.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.testTag("vt2d_keyboard_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Keyboard, "Show Keyboard", tint = termFg, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("KB", color = termFg, fontSize = 10.sp)
                    }
                }
                Surface(
                    onClick = onCopyAll,
                    color = termFg.copy(alpha = 0.10f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.ContentCopy, "Copy PTY", tint = termFg, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Copy", color = termFg, fontSize = 10.sp)
                    }
                }
                Surface(
                    onClick = onSaveToDownloads,
                    color = accent.copy(alpha = 0.15f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Download, "Save PTY", tint = accent, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Save", color = accent, fontSize = 10.sp)
                    }
                }
            }
        }

        // Hidden predictive-text-free raw IME input target (no dots echoed)
        BasicTextField(
            value = hiddenInputValue,
            onValueChange = { next ->
                onFocusPane()
                val text = next.text
                when {
                    text.isEmpty() -> sendBackspaceResetScroll()
                    text.length > sentinel.length -> {
                        val inserted = if (text.startsWith(sentinel)) text.drop(sentinel.length)
                        else text.replace(sentinel, "")
                        if (inserted.isNotEmpty()) {
                            sendInputResetScroll(inserted.replace("\n", "\r"))
                        }
                    }
                }
                hiddenInputValue = TextFieldValue(sentinel, TextRange(sentinel.length))
            },
            textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
            singleLine = true,
            cursorBrush = SolidColor(Color.Transparent),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.None
            ),
            keyboardActions = KeyboardActions(
                onDone = { sendEnterResetScroll() },
                onSend = { sendEnterResetScroll() }
            ),
            modifier = Modifier
                .size(1.dp)
                .alpha(0f)
                .focusRequester(focusRequester)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter -> { sendEnterResetScroll(); true }
                        Key.Backspace -> { sendBackspaceResetScroll(); true }
                        Key.Tab -> { sendInputResetScroll("\t"); true }
                        Key.Escape -> { sendInputResetScroll("\u001B"); true }
                        Key.DirectionUp -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOA" else "\u001B[A"); true
                        }
                        Key.DirectionDown -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOB" else "\u001B[B"); true
                        }
                        Key.DirectionRight -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOC" else "\u001B[C"); true
                        }
                        Key.DirectionLeft -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOD" else "\u001B[D"); true
                        }
                        Key.MoveHome -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOH" else "\u001B[H"); true
                        }
                        Key.MoveEnd -> {
                            sendInputResetScroll(if (isApplicationCursorKeys) "\u001BOF" else "\u001B[F"); true
                        }
                        Key.PageUp -> { sendInputResetScroll("\u001B[5~"); true }
                        Key.PageDown -> { sendInputResetScroll("\u001B[6~"); true }
                        else -> false
                    }
                }
                .testTag("ssh_pty_direct_input_$paneId")
        )

        // 2D Terminal Viewport
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val cellMetrics = remember(fontFamily, fontSizeSp) {
                val layout = textMeasurer.measure(
                    text = "W",
                    style = TextStyle(
                        fontFamily = fontFamily,
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp * 1.28f).sp
                    )
                )
                val w = textPaint.measureText("M").coerceAtLeast(layout.size.width.toFloat()).coerceAtLeast(4f)
                val fm = textPaint.fontMetrics
                val h = (fm.descent - fm.ascent + fm.leading).coerceAtLeast(layout.size.height.toFloat()).coerceAtLeast(8f)
                w to h
            }
            val cellW = cellMetrics.first
            val cellH = cellMetrics.second

            val widthPx = with(density) { maxWidth.roundToPx() }
            val heightPx = with(density) { maxHeight.roundToPx() }
            val horizPadPx = with(density) { 8.dp.toPx() }
            val vertPadPx = with(density) { 6.dp.toPx() }

            val cols = ((widthPx - horizPadPx).coerceAtLeast(80f) / cellW).toInt().coerceIn(20, 240)
            val rows = ((heightPx - vertPadPx).coerceAtLeast(40f) / cellH).toInt().coerceIn(5, 120)

            LaunchedEffect(cols, rows, widthPx, heightPx) {
                onViewportResized(cols, rows, widthPx, heightPx)
            }

            if (selectionMode) {
                // Native Android SelectionContainer view over live 2D buffer lines when Selection Mode is active
                val combinedLines = remember(snapshot.revision) {
                    val rawRows = ArrayList<TerminalRowSnapshot>(snapshot.scrollback.size + snapshot.activeRows.size).apply {
                        if (!snapshot.isAlternateScreen) addAll(snapshot.scrollback)
                        addAll(snapshot.activeRows)
                    }
                    val logicalLines = ArrayList<String>(rawRows.size)
                    val cur = StringBuilder()
                    for (idx in rawRows.indices) {
                        val row = rawRows[idx]
                        if (row.isSoftWrapped && idx < rawRows.lastIndex) {
                            cur.append(row.toPlainText(preserveTrailingSpaces = true))
                        } else {
                            cur.append(row.toPlainText(preserveTrailingSpaces = false))
                            logicalLines.add(cur.toString())
                            cur.setLength(0)
                        }
                    }
                    if (cur.isNotEmpty()) {
                        logicalLines.add(cur.toString())
                    }
                    logicalLines
                }
                val selListState = rememberLazyListState()
                LaunchedEffect(combinedLines.size) {
                    if (combinedLines.isNotEmpty()) {
                        selListState.scrollToItem(combinedLines.lastIndex)
                    }
                }
                SelectionContainer(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = selListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        items(combinedLines) { line ->
                            Text(
                                text = line.ifEmpty { " " },
                                fontFamily = fontFamily,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * 1.28f).sp,
                                color = termFg
                            )
                        }
                    }
                }
            } else {
                val bgArgb = Color(theme.backgroundColor).toArgb()
                val fgArgb = termFg.toArgb()
                val searchBg = yellow.copy(alpha = 0.35f)
                val queryLower = searchQuery.trim().lowercase()

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(paneId) {
                            detectTapGestures(
                                onTap = {
                                    onFocusPane()
                                    focusRequester.requestFocus()
                                    keyboardController?.show()
                                }
                            )
                        }
                        .pointerInput(snapshot.isAlternateScreen, snapshot.scrollback.size, cellH, isApplicationCursorKeys) {
                            detectVerticalDragGestures(
                                onDragEnd = { dragRemainderPx = 0f },
                                onDragCancel = { dragRemainderPx = 0f }
                            ) { _, dragAmount ->
                                dragRemainderPx += dragAmount
                                val step = cellH.coerceAtLeast(10f)
                                val linesDelta = (dragRemainderPx / step).toInt()
                                if (linesDelta != 0) {
                                    dragRemainderPx -= linesDelta * step
                                    if (snapshot.isAlternateScreen) {
                                        // Drag down -> send Up arrows; drag up -> send Down arrows for pagers/less/vim
                                        val seq = if (linesDelta > 0) {
                                            if (isApplicationCursorKeys) "\u001BOA" else "\u001B[A"
                                        } else {
                                            if (isApplicationCursorKeys) "\u001BOB" else "\u001B[B"
                                        }
                                        val count = kotlin.math.abs(linesDelta).coerceAtMost(4)
                                        onSendInput(seq.repeat(count))
                                    } else {
                                        scrollOffsetLines = clampTerminalScrollOffset(
                                            offsetLines = scrollOffsetLines + linesDelta,
                                            maxScrollbackLines = snapshot.scrollback.size
                                        )
                                    }
                                }
                            }
                        }
                        .testTag("vt2d_terminal_canvas_$paneId")
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val originX = 4.dp.toPx()
                        val originY = 3.dp.toPx()
                        val maxDisplayRows = snapshot.rows.coerceAtMost(
                            ((size.height - originY * 2f) / cellH).toInt().coerceAtLeast(1)
                        )
                        val maxDisplayCols = snapshot.cols.coerceAtMost(
                            ((size.width - originX * 2f) / cellW).toInt().coerceAtLeast(1)
                        )

                        val combinedSource: List<TerminalRowSnapshot> = if (snapshot.isAlternateScreen || visibleScrollOffset == 0) {
                            snapshot.activeRows
                        } else {
                            val totalHistory = snapshot.scrollback.size
                            val startScroll = (totalHistory - visibleScrollOffset).coerceIn(0, totalHistory)
                            val visible = ArrayList<TerminalRowSnapshot>(snapshot.rows)
                            for (i in 0 until snapshot.rows) {
                                val combinedIdx = startScroll + i
                                val row = when {
                                    combinedIdx < totalHistory -> snapshot.scrollback[combinedIdx]
                                    combinedIdx - totalHistory < snapshot.activeRows.size -> snapshot.activeRows[combinedIdx - totalHistory]
                                    else -> null
                                }
                                if (row != null) visible.add(row)
                            }
                            visible
                        }

                        val fm = textPaint.fontMetrics
                        val baselineOffset = -fm.ascent

                        for (r in 0 until minOf(maxDisplayRows, combinedSource.size)) {
                            val row = combinedSource[r]
                            val topY = originY + r * cellH
                            val rowPlain = if (queryLower.isNotEmpty()) row.toPlainText().lowercase() else ""
                            val rowMatches = if (queryLower.isNotEmpty() && rowPlain.contains(queryLower)) {
                                findMatchRanges(rowPlain, queryLower)
                            } else emptyList()

                            val colLimit = minOf(maxDisplayCols, row.codePoints.size)
                            for (c in 0 until colLimit) {
                                val cellX = originX + c * cellW
                                val attrs = row.attrs[c]
                                val isInverse = (attrs and Vt2dTerminalEngine.ATTR_INVERSE) != 0

                                var fgVal = resolvePackedColor(row.fgColors[c], fgArgb, theme)
                                var bgVal = if (row.bgColors[c] == Vt2dTerminalEngine.COLOR_DEFAULT) {
                                    android.graphics.Color.TRANSPARENT
                                } else {
                                    resolvePackedColor(row.bgColors[c], bgArgb, theme)
                                }

                                if (isInverse) {
                                    val origBg = if (bgVal == android.graphics.Color.TRANSPARENT) bgArgb else bgVal
                                    bgVal = fgVal
                                    fgVal = origBg
                                }

                                if (bgVal != android.graphics.Color.TRANSPARENT) {
                                    drawRect(
                                        color = Color(bgVal),
                                        topLeft = Offset(cellX, topY),
                                        size = Size(cellW + 0.5f, cellH + 0.5f)
                                    )
                                }

                                if (rowMatches.any { c in it }) {
                                    drawRect(
                                        color = searchBg,
                                        topLeft = Offset(cellX, topY),
                                        size = Size(cellW, cellH)
                                    )
                                }

                                val cp = row.codePoints[c]
                                if (cp != ' '.code && cp > 0 && cp != TerminalRowSnapshot.CONTINUATION_CODEPOINT) {
                                    val isBold = (attrs and Vt2dTerminalEngine.ATTR_BOLD) != 0
                                    val isItalic = (attrs and Vt2dTerminalEngine.ATTR_ITALIC) != 0
                                    val isDim = (attrs and Vt2dTerminalEngine.ATTR_DIM) != 0
                                    val isUnderline = (attrs and Vt2dTerminalEngine.ATTR_UNDERLINE) != 0
                                    val isStrike = (attrs and Vt2dTerminalEngine.ATTR_STRIKE) != 0

                                    textPaint.typeface = when {
                                        isBold && isItalic -> boldItalicTypeface
                                        isBold -> boldTypeface
                                        isItalic -> italicTypeface
                                        else -> nativeTypeface
                                    }
                                    textPaint.color = fgVal
                                    textPaint.alpha = if (isDim) 158 else 255
                                    textPaint.isUnderlineText = isUnderline
                                    textPaint.isStrikeThruText = isStrike

                                    val glyph = String(Character.toChars(cp))
                                    drawIntoCanvas { canvas ->
                                        canvas.nativeCanvas.drawText(
                                            glyph,
                                            cellX,
                                            topY + baselineOffset,
                                            textPaint
                                        )
                                    }
                                } else if ((attrs and Vt2dTerminalEngine.ATTR_UNDERLINE) != 0) {
                                    drawRect(
                                        color = Color(fgVal),
                                        topLeft = Offset(cellX, topY + cellH - 2f),
                                        size = Size(cellW, 1.5f)
                                    )
                                }
                            }
                        }

                        // Draw Cursor when scrolled to live bottom and cursor is visible
                        if (visibleScrollOffset == 0 && snapshot.isCursorVisible) {
                            val curR = snapshot.cursorRow.coerceIn(0, maxDisplayRows - 1)
                            val curC = snapshot.cursorCol.coerceIn(0, maxDisplayCols - 1)
                            val cx = originX + curC * cellW
                            val cy = originY + curR * cellH
                            val col = cursorColor.copy(alpha = 0.78f * cursorAlpha)

                            when (cursorStyle) {
                                CursorStyle.BLOCK -> drawRect(
                                    color = col,
                                    topLeft = Offset(cx, cy),
                                    size = Size(cellW, cellH)
                                )
                                CursorStyle.BAR -> drawRect(
                                    color = cursorColor.copy(alpha = cursorAlpha),
                                    topLeft = Offset(cx, cy),
                                    size = Size(2.5.dp.toPx(), cellH)
                                )
                                CursorStyle.UNDERLINE -> drawRect(
                                    color = cursorColor.copy(alpha = cursorAlpha),
                                    topLeft = Offset(cx, cy + cellH - 2.5.dp.toPx()),
                                    size = Size(cellW, 2.5.dp.toPx())
                                )
                            }
                        }
                    }

                    // Jump-to-bottom pill when scrolled into scrollback history
                    if (visibleScrollOffset > 0) {
                        Surface(
                            onClick = { scrollOffsetLines = 0 },
                            color = accent.copy(alpha = 0.92f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp)
                                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                                .semantics { contentDescription = "Jump to live bottom" }
                                .testTag("vt2d_scroll_bottom_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = formatScrollBottomPillLabel(visibleScrollOffset),
                                    color = Color.Black,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun clampTerminalScrollOffset(offsetLines: Int, maxScrollbackLines: Int): Int {
    val maxValid = maxScrollbackLines.coerceAtLeast(0)
    return offsetLines.coerceIn(0, maxValid)
}

internal fun formatScrollBottomPillLabel(linesFromBottom: Int): String {
    val clamped = linesFromBottom.coerceAtLeast(0)
    val unit = if (clamped == 1) "line" else "lines"
    return "↓ $clamped $unit"
}

private fun findMatchRanges(rowLower: String, queryLower: String): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var idx = 0
    while (true) {
        val found = rowLower.indexOf(queryLower, idx)
        if (found < 0) break
        ranges.add(found until (found + queryLower.length))
        idx = found + queryLower.length
    }
    return ranges
}

private fun resolvePackedColor(encoded: Int, defaultArgb: Int, theme: TerminalThemeProfile): Int {
    if (encoded == Vt2dTerminalEngine.COLOR_DEFAULT) return defaultArgb
    if ((encoded and Vt2dTerminalEngine.TRUECOLOR_FLAG) != 0) {
        return (0xFF000000.toInt()) or (encoded and 0x00FFFFFF)
    }
    val idx = encoded.coerceIn(0, 255)
    if (idx < 16) return theme.ansiColors[idx].toInt()
    if (idx in 16..231) {
        val v = idx - 16
        val r = v / 36
        val g = (v % 36) / 6
        val b = v % 6
        val steps = intArrayOf(0, 95, 135, 175, 215, 255)
        return android.graphics.Color.rgb(steps[r], steps[g], steps[b])
    }
    val gray = 8 + (idx - 232) * 10
    return android.graphics.Color.rgb(gray, gray, gray)
}
