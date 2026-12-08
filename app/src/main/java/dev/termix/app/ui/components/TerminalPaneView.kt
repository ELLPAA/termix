package dev.termix.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterCenterFocus
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.engine.AnsiParser
import dev.termix.app.engine.OutputExporter
import dev.termix.app.engine.OutputExtractor
import dev.termix.app.engine.OutputLineKind
import dev.termix.app.engine.TerminalScreenSnapshot
import dev.termix.app.model.CommandBlock
import dev.termix.app.model.CursorStyle
import dev.termix.app.model.DetectedEntityType
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalPaneState
import dev.termix.app.model.TerminalThemeProfile

@Composable
fun TerminalPaneView(
    pane: TerminalPaneState,
    formattedPath: String,
    theme: TerminalThemeProfile,
    font: TerminalFont,
    fontSizeSp: Float,
    cursorStyle: CursorStyle,
    backgroundOpacity: Float,
    isSplitMode: Boolean,
    isFocused: Boolean,
    onFocusPane: () -> Unit,
    onInputChanged: (String, Int) -> Unit,
    onSubmitCommand: () -> Unit,
    onStopProcess: () -> Unit,
    onCopyBlockOutput: (blockId: String, plainText: String) -> Unit,
    onCopyFinalResult: (blockId: String) -> Unit,
    onCopyErrorsOnly: (blockId: String) -> Unit,
    onSaveBlockToDownloads: (blockId: String) -> Unit,
    onShareBlock: (blockId: String) -> Unit,
    onTogglePinBlock: (blockId: String) -> Unit,
    onCopyEntity: (String) -> Unit,
    onRerunCommand: (String) -> Unit,
    onToggleCollapseBlock: (String) -> Unit,
    onToggleSelectionMode: () -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onTogglePinnedFilter: () -> Unit,
    isSshConnected: Boolean = false,
    ptySnapshot: TerminalScreenSnapshot = TerminalScreenSnapshot(),
    ptyUserInputTick: Long = 0L,
    isApplicationCursorKeys: Boolean = false,
    isBracketedPasteActive: Boolean = false,
    onSendSshInput: (String) -> Unit = {},
    onSendSshBackspace: () -> Unit = {},
    onSendSshEnter: () -> Unit = {},
    onPtyViewportResized: (cols: Int, rows: Int, widthPx: Int, heightPx: Int) -> Unit = { _, _, _, _ -> },
    onCopyLivePty: () -> Unit = {},
    onSaveLivePtyToDownloads: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val termBg = Color(theme.backgroundColor).copy(alpha = backgroundOpacity)
    val termFg = Color(theme.foregroundColor)
    val accent = Color(theme.accentColor)
    val cursorColor = Color(theme.cursorColor)
    val fontFamily = font.toFontFamily()

    val displayedBlocks = remember(pane.blocks, pane.searchQuery, pane.onlyPinnedFilter) {
        pane.blocks.filter { block ->
            val pinOk = !pane.onlyPinnedFilter || block.isPinned
            val queryOk = pane.searchQuery.isBlank() ||
                block.command.contains(pane.searchQuery, ignoreCase = true) ||
                block.outputLines.any { AnsiParser.stripAnsi(it).contains(pane.searchQuery, ignoreCase = true) }
            pinOk && queryOk
        }
    }

    LaunchedEffect(pane.blocks.size, pane.blocks.lastOrNull()?.outputLines?.size) {
        if (!isSshConnected && displayedBlocks.isNotEmpty() && !pane.selectionMode && pane.searchQuery.isBlank() && !pane.onlyPinnedFilter) {
            listState.animateScrollToItem(displayedBlocks.lastIndex)
        }
    }

    val borderColor = when {
        pane.selectionMode -> Color(theme.ansiColors.getOrElse(3) { 0xFFFBBF24 })
        isSplitMode && isFocused -> accent
        isSplitMode -> MaterialTheme.colorScheme.outlineVariant
        else -> Color.Transparent
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(if (isSplitMode) 14.dp else 0.dp))
            .background(termBg)
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(
                        width = if (isFocused || pane.selectionMode) 1.5.dp else 1.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(if (isSplitMode) 14.dp else 0.dp)
                    )
                } else Modifier
            )
            .clickable(enabled = isSplitMode && !isFocused) { onFocusPane() }
    ) {
        // Razor-thin Pane Header Bar (only shown in Split Mode; single-pane controls live in TermixTopBar)
        if (isSplitMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(termFg.copy(alpha = 0.035f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (pane.isRunning) Color(theme.ansiColors[3])
                                else if (isFocused) Color(theme.ansiColors[2])
                                else termFg.copy(alpha = 0.35f)
                            )
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = formattedPath,
                        color = accent,
                        fontFamily = fontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        onClick = onToggleSearch,
                        color = if (pane.isSearchVisible) accent.copy(alpha = 0.22f) else termFg.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.testTag("pane_search_toggle_${pane.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search terminal output",
                            tint = if (pane.isSearchVisible) accent else termFg.copy(alpha = 0.7f),
                            modifier = Modifier
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                .size(12.dp)
                        )
                    }
                    Surface(
                        onClick = onToggleSelectionMode,
                        color = if (pane.selectionMode) accent.copy(alpha = 0.22f) else termFg.copy(alpha = 0.06f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.testTag("pane_selection_toggle_${pane.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.SelectAll,
                            contentDescription = "Toggle text selection mode",
                            tint = if (pane.selectionMode) accent else termFg.copy(alpha = 0.7f),
                            modifier = Modifier
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                .size(12.dp)
                        )
                    }
                }
            }
        }

        // Collapsible Search & Pinned Filter Bar
        AnimatedVisibility(visible = pane.isSearchVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(termFg.copy(alpha = 0.06f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (pane.searchQuery.isEmpty()) {
                        Text(
                            text = "Filter commands & output…",
                            color = termFg.copy(alpha = 0.4f),
                            fontSize = 12.sp,
                            fontFamily = fontFamily
                        )
                    }
                    BasicTextField(
                        value = pane.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = termFg,
                            fontFamily = fontFamily,
                            fontSize = 12.sp
                        ),
                        cursorBrush = SolidColor(cursorColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pane_search_input_${pane.id}")
                    )
                }
                Text(
                    text = "${displayedBlocks.size}/${pane.blocks.size}",
                    color = termFg.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    fontFamily = fontFamily
                )
                Surface(
                    onClick = onTogglePinnedFilter,
                    color = if (pane.onlyPinnedFilter) accent.copy(alpha = 0.24f) else termFg.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(7.dp),
                    modifier = Modifier.testTag("pane_pinned_filter_${pane.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = "Filter pinned blocks",
                            tint = if (pane.onlyPinnedFilter) accent else termFg.copy(alpha = 0.65f),
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "Pinned",
                            color = if (pane.onlyPinnedFilter) accent else termFg.copy(alpha = 0.7f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                IconButton(
                    onClick = onToggleSearch,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close search",
                        tint = termFg.copy(alpha = 0.65f),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Main Terminal Output Area (2D SSH VT100 Canvas OR Local Preview Blocks)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (isSshConnected) {
                Vt2dTerminalView(
                    paneId = pane.id,
                    snapshot = ptySnapshot,
                    ptyUserInputTick = ptyUserInputTick,
                    theme = theme,
                    font = font,
                    fontSizeSp = fontSizeSp,
                    cursorStyle = cursorStyle,
                    selectionMode = pane.selectionMode,
                    searchQuery = pane.searchQuery,
                    ctrlActive = pane.ctrlActive,
                    altActive = pane.altActive,
                    isApplicationCursorKeys = isApplicationCursorKeys,
                    isBracketedPasteActive = isBracketedPasteActive,
                    onFocusPane = onFocusPane,
                    onSendInput = onSendSshInput,
                    onSendBackspace = onSendSshBackspace,
                    onSendEnter = onSendSshEnter,
                    onViewportResized = onPtyViewportResized,
                    onCopyAll = onCopyLivePty,
                    onSaveToDownloads = onSaveLivePtyToDownloads,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val listContent: @Composable () -> Unit = {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(displayedBlocks, key = { it.id }) { block ->
                            CommandBlockCard(
                                block = block,
                                searchQuery = pane.searchQuery,
                                theme = theme,
                                fontFamily = fontFamily,
                                fontSizeSp = fontSizeSp,
                                selectionMode = pane.selectionMode,
                                onCopyOutput = {
                                    val text = AnsiParser.stripAnsi(block.plainOutput).ifBlank { block.command }
                                    onCopyBlockOutput(block.id, text)
                                },
                                onCopyFinalResult = { onCopyFinalResult(block.id) },
                                onCopyErrorsOnly = { onCopyErrorsOnly(block.id) },
                                onSaveToDownloads = { onSaveBlockToDownloads(block.id) },
                                onShare = { onShareBlock(block.id) },
                                onTogglePin = { onTogglePinBlock(block.id) },
                                onCopyEntity = onCopyEntity,
                                onRerun = { onRerunCommand(block.command) },
                                onToggleCollapse = { onToggleCollapseBlock(block.id) }
                            )
                        }
                    }
                }

                if (pane.selectionMode) {
                    SelectionContainer {
                        listContent()
                    }
                } else {
                    listContent()
                }
            }
        }

        // Local Shell Input Prompt (only in Offline Preview mode; SSH PTY captures directly via 2D viewport)
        if (!isSshConnected) {
            TerminalPromptInputBar(
                pane = pane,
                formattedPath = formattedPath,
                theme = theme,
                fontFamily = fontFamily,
                fontSizeSp = fontSizeSp,
                cursorStyle = cursorStyle,
                cursorColor = cursorColor,
                onFocusPane = onFocusPane,
                onInputChanged = onInputChanged,
                onSubmitCommand = onSubmitCommand,
                onStopProcess = onStopProcess
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommandBlockCard(
    block: CommandBlock,
    searchQuery: String,
    theme: TerminalThemeProfile,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    fontSizeSp: Float,
    selectionMode: Boolean,
    onCopyOutput: () -> Unit,
    onCopyFinalResult: () -> Unit,
    onCopyErrorsOnly: () -> Unit,
    onSaveToDownloads: () -> Unit,
    onShare: () -> Unit,
    onTogglePin: () -> Unit,
    onCopyEntity: (String) -> Unit,
    onRerun: () -> Unit,
    onToggleCollapse: () -> Unit
) {
    val termFg = Color(theme.foregroundColor)
    val accent = Color(theme.accentColor)
    val green = Color(theme.ansiColors[2])
    val red = Color(theme.ansiColors[1])
    val yellow = Color(theme.ansiColors[3])
    val cardBg = if (block.isPinned) accent.copy(alpha = 0.08f) else termFg.copy(alpha = 0.045f)
    val borderCol = when {
        block.isPinned -> accent.copy(alpha = 0.55f)
        block.isRunning -> yellow.copy(alpha = 0.45f)
        block.exitCode != null && block.exitCode != 0 -> red.copy(alpha = 0.4f)
        else -> termFg.copy(alpha = 0.09f)
    }

    val isLargeBlock = block.outputLines.size > 150
    val exceedsClipboard = remember(block.outputLines.size) {
        if (block.outputLines.size > 1000) true
        else OutputExporter.exceedsClipboardLimit(block.plainOutput)
    }
    val errorCount = remember(block.outputLines.size, block.stderrLineIndices.size, block.exitCode) {
        OutputExtractor.countErrorLines(block)
    }
    val lineKinds = remember(block.outputLines.size, block.stderrLineIndices.size, block.isRunning, block.exitCode) {
        OutputExtractor.classifyLines(block)
    }
    val hasHighlightedLines = lineKinds.isNotEmpty()

    val visibleIndexedLines = remember(block.outputLines, searchQuery) {
        val indexed = block.outputLines.mapIndexed { idx, line -> idx to line }
        when {
            searchQuery.isNotBlank() -> {
                indexed.filter { (_, line) ->
                    AnsiParser.stripAnsi(line).contains(searchQuery, ignoreCase = true)
                }.take(200)
            }
            indexed.size > 150 -> {
                indexed.take(80) + indexed.takeLast(30)
            }
            else -> indexed
        }
    }

    val parsedLines = remember(visibleIndexedLines, searchQuery, theme.id, theme.foregroundColor) {
        visibleIndexedLines.map { (origIdx, line) ->
            val annotated = AnsiParser.parseLineToAnnotatedString(line, theme)
            val finalAnnotated = if (searchQuery.isBlank()) annotated else highlightSearchMatches(annotated, searchQuery, yellow)
            origIdx to finalAnnotated
        }
    }

    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(cardBg)
            .border(1.dp, borderCol, RoundedCornerShape(10.dp))
            .then(
                if (!selectionMode) {
                    Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = onCopyOutput
                    )
                } else Modifier
            )
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        // Unified Single-Row Sleek Block Header (Command + Status + Glanceable Chips + Overflow Menu)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "❯",
                color = accent,
                fontFamily = fontFamily,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = block.command,
                color = termFg,
                fontFamily = fontFamily,
                fontSize = fontSizeSp.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = if (block.isCollapsed) 1 else 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(6.dp))

            // Compact Status Badge + Primary Chips
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (block.isRunning) {
                    Surface(
                        color = yellow.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = "RUN",
                            color = yellow,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                } else if (block.exitCode != null) {
                    val ok = block.exitCode == 0
                    Surface(
                        color = (if (ok) green else red).copy(alpha = 0.13f),
                        shape = RoundedCornerShape(5.dp)
                    ) {
                        Text(
                            text = if (ok) "${block.durationMs}ms" else "ERR ${block.exitCode}",
                            color = if (ok) green else red,
                            fontSize = 9.sp,
                            fontFamily = fontFamily,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }

                if (block.outputLines.size > 1) {
                    MiniBlockAction(
                        icon = Icons.Default.FilterCenterFocus,
                        label = "Final",
                        tint = green,
                        onClick = onCopyFinalResult
                    )
                }
                if (errorCount > 0 || (block.exitCode != null && block.exitCode != 0)) {
                    MiniBlockAction(
                        icon = Icons.Default.ErrorOutline,
                        label = if (errorCount > 0) "Err $errorCount" else "Err",
                        tint = red,
                        onClick = onCopyErrorsOnly
                    )
                }

                Surface(
                    onClick = onCopyOutput,
                    color = (if (exceedsClipboard) green else termFg).copy(alpha = 0.10f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Icon(
                        imageVector = if (exceedsClipboard) Icons.Default.Download else Icons.Default.ContentCopy,
                        contentDescription = if (exceedsClipboard) "Save large output to Downloads" else "Copy output",
                        tint = if (exceedsClipboard) green else termFg.copy(alpha = 0.78f),
                        modifier = Modifier
                            .padding(5.dp)
                            .size(13.dp)
                    )
                }

                Box {
                    Surface(
                        onClick = { menuExpanded = true },
                        color = termFg.copy(alpha = 0.08f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Block actions",
                            tint = termFg.copy(alpha = 0.72f),
                            modifier = Modifier
                                .padding(5.dp)
                                .size(13.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (exceedsClipboard) "Copy (Auto-Save .txt)" else "Copy Full Output") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onCopyOutput() }
                        )
                        if (block.outputLines.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text("Copy Final Result Only") },
                                leadingIcon = { Icon(Icons.Default.FilterCenterFocus, contentDescription = null, tint = green, modifier = Modifier.size(18.dp)) },
                                onClick = { menuExpanded = false; onCopyFinalResult() }
                            )
                        }
                        if (errorCount > 0 || (block.exitCode != null && block.exitCode != 0)) {
                            DropdownMenuItem(
                                text = { Text("Copy Errors Only ($errorCount)") },
                                leadingIcon = { Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = red, modifier = Modifier.size(18.dp)) },
                                onClick = { menuExpanded = false; onCopyErrorsOnly() }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Save .txt to Downloads") },
                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onSaveToDownloads() }
                        )
                        DropdownMenuItem(
                            text = { Text("Share Output") },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onShare() }
                        )
                        DropdownMenuItem(
                            text = { Text(if (block.isPinned) "Unpin Block" else "Pin Block") },
                            leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onTogglePin() }
                        )
                        DropdownMenuItem(
                            text = { Text("Re-run Command") },
                            leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onRerun() }
                        )
                        if (block.outputLines.size > 4) {
                            DropdownMenuItem(
                                text = { Text(if (block.isCollapsed) "Expand Output" else "Fold Output") },
                                leadingIcon = {
                                    Icon(
                                        if (block.isCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = { menuExpanded = false; onToggleCollapse() }
                            )
                        }
                    }
                }
            }
        }

        // Saved-to-Downloads confirmation pill
        if (block.savedFilePath != null) {
            Surface(
                color = green.copy(alpha = 0.14f),
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = green,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Saved: ${block.savedFilePath}",
                        color = green,
                        fontFamily = fontFamily,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // ANSI Output Lines with distinct visual highlighting for Final Answers (emerald) and Errors (crimson)
        AnimatedVisibility(visible = !block.isCollapsed && parsedLines.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (isLargeBlock && searchQuery.isBlank()) {
                    parsedLines.take(80).forEach { (origIdx, line) ->
                        TerminalStyledLine(
                            annotated = line,
                            kind = lineKinds[origIdx] ?: OutputLineKind.NORMAL,
                            hasHighlightedSiblings = hasHighlightedLines,
                            termFg = termFg,
                            finalColor = green,
                            errorColor = red,
                            fontFamily = fontFamily,
                            fontSizeSp = fontSizeSp
                        )
                    }
                    Surface(
                        onClick = onSaveToDownloads,
                        color = yellow.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.padding(vertical = 6.dp)
                    ) {
                        Text(
                            text = "⋯ ${block.outputLines.size - 110} middle lines omitted (${block.outputLines.size} total) • Tap here to Save full .txt to Downloads ⋯",
                            color = yellow,
                            fontFamily = fontFamily,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                    parsedLines.drop(80).forEach { (origIdx, line) ->
                        TerminalStyledLine(
                            annotated = line,
                            kind = lineKinds[origIdx] ?: OutputLineKind.NORMAL,
                            hasHighlightedSiblings = hasHighlightedLines,
                            termFg = termFg,
                            finalColor = green,
                            errorColor = red,
                            fontFamily = fontFamily,
                            fontSizeSp = fontSizeSp
                        )
                    }
                } else {
                    parsedLines.forEach { (origIdx, line) ->
                        TerminalStyledLine(
                            annotated = line,
                            kind = lineKinds[origIdx] ?: OutputLineKind.NORMAL,
                            hasHighlightedSiblings = hasHighlightedLines,
                            termFg = termFg,
                            finalColor = green,
                            errorColor = red,
                            fontFamily = fontFamily,
                            fontSizeSp = fontSizeSp
                        )
                    }
                }
            }
        }

        // Tap-to-copy Detected Entity Chips (URLs, IPs, File Paths)
        if (!block.isCollapsed && block.detectedEntities.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                block.detectedEntities.forEach { entity ->
                    val chipColor = when (entity.type) {
                        DetectedEntityType.URL -> Color(theme.ansiColors[4])
                        DetectedEntityType.IP_ADDRESS -> Color(theme.ansiColors[6])
                        DetectedEntityType.FILE_PATH -> Color(theme.ansiColors[5])
                    }
                    Surface(
                        onClick = { onCopyEntity(entity.text) },
                        color = chipColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Link,
                                contentDescription = "Copy ${entity.type.label}",
                                tint = chipColor,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${entity.type.label}: ${entity.text.take(28)}${if (entity.text.length > 28) "…" else ""}",
                                color = chipColor,
                                fontSize = 11.sp,
                                fontFamily = fontFamily
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalStyledLine(
    annotated: AnnotatedString,
    kind: OutputLineKind,
    hasHighlightedSiblings: Boolean,
    termFg: Color,
    finalColor: Color,
    errorColor: Color,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    fontSizeSp: Float
) {
    when (kind) {
        OutputLineKind.ERROR -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(errorColor.copy(alpha = 0.13f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 3.dp, end = 6.dp)
                        .size(width = 3.dp, height = 13.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(errorColor)
                )
                Text(
                    text = buildAnnotatedString {
                        append(annotated)
                        addStyle(
                            style = SpanStyle(
                                color = errorColor,
                                fontWeight = FontWeight.Medium
                            ),
                            start = 0,
                            end = annotated.length
                        )
                    },
                    fontFamily = fontFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.42f).sp,
                    color = errorColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        OutputLineKind.FINAL_RESULT -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(finalColor.copy(alpha = 0.11f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 3.dp, end = 6.dp)
                        .size(width = 3.dp, height = 13.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(finalColor)
                )
                Text(
                    text = buildAnnotatedString {
                        append(annotated)
                        addStyle(
                            style = SpanStyle(
                                color = finalColor,
                                fontWeight = FontWeight.SemiBold
                            ),
                            start = 0,
                            end = annotated.length
                        )
                    },
                    fontFamily = fontFamily,
                    fontSize = fontSizeSp.sp,
                    lineHeight = (fontSizeSp * 1.42f).sp,
                    color = finalColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        OutputLineKind.NORMAL -> {
            Text(
                text = annotated,
                fontFamily = fontFamily,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * 1.42f).sp,
                color = if (hasHighlightedSiblings) termFg.copy(alpha = 0.80f) else termFg
            )
        }
    }
}

private fun highlightSearchMatches(
    source: AnnotatedString,
    query: String,
    highlightColor: Color
): AnnotatedString {
    val raw = source.text
    val lowerRaw = raw.lowercase()
    val lowerQ = query.lowercase()
    if (!lowerRaw.contains(lowerQ)) return source

    return buildAnnotatedString {
        append(source)
        var startIndex = 0
        while (true) {
            val found = lowerRaw.indexOf(lowerQ, startIndex)
            if (found < 0) break
            addStyle(
                style = SpanStyle(
                    background = highlightColor.copy(alpha = 0.35f),
                    fontWeight = FontWeight.Bold
                ),
                start = found,
                end = found + query.length
            )
            startIndex = found + query.length
        }
    }
}

@Composable
private fun MiniBlockAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = tint.copy(alpha = 0.10f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = label,
                color = tint,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun TerminalPromptInputBar(
    pane: TerminalPaneState,
    formattedPath: String,
    theme: TerminalThemeProfile,
    fontFamily: androidx.compose.ui.text.font.FontFamily,
    fontSizeSp: Float,
    cursorStyle: CursorStyle,
    cursorColor: Color,
    onFocusPane: () -> Unit,
    onInputChanged: (String, Int) -> Unit,
    onSubmitCommand: () -> Unit,
    onStopProcess: () -> Unit
) {
    val termFg = Color(theme.foregroundColor)
    val accent = Color(theme.accentColor)
    val red = Color(theme.ansiColors[1])

    var textFieldValue by remember(pane.id) {
        mutableStateOf(TextFieldValue(pane.inputText, TextRange(pane.inputCursor.coerceIn(0, pane.inputText.length))))
    }
    val clampedCursor = pane.inputCursor.coerceIn(0, pane.inputText.length)
    if (textFieldValue.text != pane.inputText || textFieldValue.selection.end != clampedCursor) {
        textFieldValue = if (textFieldValue.text == pane.inputText) {
            textFieldValue.copy(selection = TextRange(clampedCursor))
        } else {
            TextFieldValue(text = pane.inputText, selection = TextRange(clampedCursor))
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "cursorBlink")
    val cursorAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(650),
            repeatMode = RepeatMode.Reverse
        ),
        label = "cursorAlpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(termFg.copy(alpha = 0.055f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$formattedPath ❯",
            color = accent,
            fontFamily = fontFamily,
            fontSize = fontSizeSp.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Spacer(Modifier.width(4.dp))

        Box(
            modifier = Modifier
                .alpha(cursorAlpha)
                .then(
                    when (cursorStyle) {
                        CursorStyle.BLOCK -> Modifier
                            .size(width = 7.dp, height = 15.dp)
                            .background(cursorColor.copy(alpha = 0.85f), RoundedCornerShape(2.dp))
                        CursorStyle.BAR -> Modifier
                            .size(width = 2.dp, height = 16.dp)
                            .background(cursorColor, RoundedCornerShape(1.dp))
                        CursorStyle.UNDERLINE -> Modifier
                            .padding(top = 12.dp)
                            .size(width = 8.dp, height = 2.dp)
                            .background(cursorColor, RoundedCornerShape(1.dp))
                    }
                )
        )
        Spacer(Modifier.width(4.dp))

        Box(modifier = Modifier.weight(1f)) {
            if (pane.inputText.isEmpty()) {
                Text(
                    text = if (pane.ctrlActive) "CTRL+ (c=stop, l=clear)…" else "Type command…",
                    color = termFg.copy(alpha = 0.36f),
                    fontFamily = fontFamily,
                    fontSize = fontSizeSp.sp,
                    maxLines = 1
                )
            }
            BasicTextField(
                value = textFieldValue,
                onValueChange = { tfv ->
                    textFieldValue = tfv
                    onFocusPane()
                    onInputChanged(tfv.text, tfv.selection.end)
                },
                textStyle = TextStyle(
                    color = termFg,
                    fontFamily = fontFamily,
                    fontSize = fontSizeSp.sp
                ),
                singleLine = true,
                cursorBrush = SolidColor(cursorColor),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(
                    onSend = { onSubmitCommand() }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("terminal_input_${pane.id}")
            )
        }

        if (pane.isRunning) {
            IconButton(
                onClick = onStopProcess,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("stop_process_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Stop,
                    contentDescription = "Interrupt running process",
                    tint = red
                )
            }
        } else {
            IconButton(
                onClick = onSubmitCommand,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("run_command_button")
            ) {
                Icon(
                    imageVector = if (pane.inputText.isNotEmpty()) Icons.AutoMirrored.Filled.KeyboardReturn else Icons.Default.PlayArrow,
                    contentDescription = "Execute command",
                    tint = accent
                )
            }
        }
    }
}
