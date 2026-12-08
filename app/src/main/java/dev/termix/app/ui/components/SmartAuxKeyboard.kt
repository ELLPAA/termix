package dev.termix.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalPaneState
import dev.termix.app.model.TerminalThemeProfile

@Composable
fun SmartAuxKeyboard(
    pane: TerminalPaneState,
    theme: TerminalThemeProfile,
    font: TerminalFont,
    clipboardCount: Int,
    isSshConnected: Boolean = false,
    isApplicationCursorKeys: Boolean = false,
    onInsertToken: (String) -> Unit,
    onSendRawSequence: (String) -> Unit = onInsertToken,
    onRunQuickCommand: (String) -> Unit,
    onTabComplete: () -> Unit,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onHistoryOlder: () -> Unit,
    onHistoryNewer: () -> Unit,
    onMoveCursorLeft: () -> Unit,
    onMoveCursorRight: () -> Unit,
    onToggleSelectionMode: () -> Unit,
    onPasteClick: () -> Unit,
    onOpenClipboardHistory: () -> Unit,
    onOpenSnippets: () -> Unit,
    onOpenFileBrowser: () -> Unit,
    onToggleSearch: () -> Unit,
    onExportSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = Color(theme.accentColor)
    val mono = font.toFontFamily()
    val barBg = MaterialTheme.colorScheme.surfaceContainerLow
    var keysExpanded by remember { mutableStateOf(true) }
    var toolsMenuExpanded by remember { mutableStateOf(false) }

    val contextSuggestions = remember(pane.inputText, isSshConnected) {
        if (isSshConnected) {
            emptyList()
        } else {
            val text = pane.inputText.trim()
            when {
                text.isEmpty() -> listOf("ls -la", "gen-log 5500", "save-last", "sh ~/scripts/ansi_demo.sh", "help", "clear")
                text.startsWith("git") -> listOf("status", "log --oneline -5", "branch", "diff")
                text.startsWith("cd") -> listOf("~", "~/scripts", "~/projects", "..")
                text.startsWith("clip") -> listOf("\"Hello from TermiX\"")
                text.startsWith("theme") -> listOf("dracula", "tokyo_night", "nord_frost", "solarized_light")
                else -> listOf("| grep ", "> out.txt", "&& ")
            }
        }
    }

    val modifierKeys = listOf(
        Triple("ESC", false) { onSendRawSequence("\u001B") },
        Triple("TAB", false, onTabComplete),
        Triple("CTRL", pane.ctrlActive, onToggleCtrl),
        Triple("ALT", pane.altActive, onToggleAlt)
    )

    val cursorKeys = listOf(
        Triple("←", false, onMoveCursorLeft),
        Triple("↑", false, onHistoryOlder),
        Triple("↓", false, onHistoryNewer),
        Triple("→", false, onMoveCursorRight)
    )

    val navKeys = listOf(
        Triple("Home", false) {
            onSendRawSequence(if (isApplicationCursorKeys) "\u001BOH" else "\u001B[H")
        },
        Triple("End", false) {
            onSendRawSequence(if (isApplicationCursorKeys) "\u001BOF" else "\u001B[F")
        },
        Triple("PgUp", false) { onSendRawSequence("\u001B[5~") },
        Triple("PgDn", false) { onSendRawSequence("\u001B[6~") }
    )

    val ctrlCombos = listOf(
        "C-c" to { onSendRawSequence("\u0003") },
        "C-d" to { onSendRawSequence("\u0004") },
        "C-z" to { onSendRawSequence("\u001A") },
        "C-l" to { onSendRawSequence("\u000C") }
    )

    val symbolKeys = if (isSshConnected) {
        listOf(
            "|" to { onSendRawSequence("|") },
            "/" to { onSendRawSequence("/") },
            "-" to { onSendRawSequence("-") },
            "~" to { onSendRawSequence("~") },
            "\"" to { onSendRawSequence("\"") },
            "$" to { onSendRawSequence("$") },
            ">" to { onSendRawSequence(">") }
        )
    } else {
        listOf(
            "|" to { onInsertToken("| ") },
            "/" to { onInsertToken("/") },
            "-" to { onInsertToken("-") },
            "~" to { onInsertToken("~/") },
            "&&" to { onInsertToken(" && ") },
            "\"" to { onInsertToken("\"") },
            "$" to { onInsertToken("$") },
            ">" to { onInsertToken(" > ") }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(barBg)
    ) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        )

        // Row 1: Compact Action Strip + Quick Combos (SSH) or Smart Suggestions (Local) + Collapse Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AuxUtilityChip(
                    icon = Icons.Default.ContentPaste,
                    label = "Paste",
                    isActive = false,
                    accent = accent,
                    testTag = "aux_safe_paste",
                    onClick = onPasteClick
                )
                AuxUtilityChip(
                    icon = Icons.Default.History,
                    label = if (clipboardCount > 0) "Clip ($clipboardCount)" else "Clip",
                    isActive = false,
                    accent = accent,
                    testTag = "aux_clipboard_history",
                    onClick = onOpenClipboardHistory
                )

                Box {
                    AuxUtilityChip(
                        icon = Icons.Default.MoreHoriz,
                        label = "Tools",
                        isActive = pane.isSearchVisible || pane.selectionMode || toolsMenuExpanded,
                        accent = accent,
                        testTag = "aux_tools_menu",
                        onClick = { toolsMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = toolsMenuExpanded,
                        onDismissRequest = { toolsMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Workflows & Snippets", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Bolt, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("aux_snippets"),
                            onClick = {
                                toolsMenuExpanded = false
                                onOpenSnippets()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Home Files & Editor", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("aux_file_browser"),
                            onClick = {
                                toolsMenuExpanded = false
                                onOpenFileBrowser()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (pane.selectionMode) "Exit Selection Mode" else "Select Text Mode", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.SelectAll, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("aux_select_mode"),
                            onClick = {
                                toolsMenuExpanded = false
                                onToggleSelectionMode()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (pane.isSearchVisible) "Hide Search" else "Find in Output", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("aux_find"),
                            onClick = {
                                toolsMenuExpanded = false
                                onToggleSearch()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Save Session Log (.txt)", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.testTag("aux_export_session"),
                            onClick = {
                                toolsMenuExpanded = false
                                onExportSession()
                            }
                        )
                    }
                }

                if (isSshConnected) {
                    ctrlCombos.forEach { (label, action) ->
                        Surface(
                            onClick = action,
                            color = accent.copy(alpha = 0.13f),
                            shape = RoundedCornerShape(7.dp),
                            modifier = Modifier
                                .height(26.dp)
                                .testTag("aux_combo_$label")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = accent,
                                    fontFamily = mono,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                // Smart Context Suggestions (Local Preview mode)
                contextSuggestions.forEach { suggestion ->
                    Surface(
                        onClick = {
                            if (pane.inputText.isBlank()) {
                                onRunQuickCommand(suggestion)
                            } else {
                                onInsertToken(if (pane.inputText.endsWith(" ")) suggestion else " $suggestion")
                            }
                        },
                        color = accent.copy(alpha = 0.11f),
                        shape = RoundedCornerShape(7.dp),
                        modifier = Modifier.height(26.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = suggestion,
                                color = accent,
                                fontFamily = mono,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(4.dp))

            // Compact Collapse/Expand Keycaps Toggle
            Surface(
                onClick = { keysExpanded = !keysExpanded },
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(7.dp),
                modifier = Modifier
                    .height(26.dp)
                    .testTag("aux_toggle_keys")
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (keysExpanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        contentDescription = if (keysExpanded) "Collapse keys" else "Expand keys",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Row 2: Connected Key Clusters (Modifiers + Joined Cursor Arrows + Home/End/PgUp/PgDn + Symbols)
        AnimatedVisibility(
            visible = keysExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 6.dp, end = 6.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Connected Modifiers Cluster (ESC | TAB | CTRL | ALT)
                ConnectedKeyCluster(
                    keys = modifierKeys,
                    accent = accent,
                    mono = mono
                )

                // Connected Cursor Cluster (← | ↑ | ↓ | →) stuck together & DECCKM-aware
                ConnectedKeyCluster(
                    keys = cursorKeys,
                    accent = accent,
                    mono = mono
                )

                // Connected Page/Line Navigation Cluster (Home | End | PgUp | PgDn)
                ConnectedKeyCluster(
                    keys = navKeys,
                    accent = accent,
                    mono = mono
                )

                // Tightly Spaced Symbol Keys
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    symbolKeys.forEach { (label, action) ->
                        Surface(
                            onClick = action,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .height(29.dp)
                                .border(
                                    width = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .testTag("aux_key_$label")
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontFamily = mono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedKeyCluster(
    keys: List<Triple<String, Boolean, () -> Unit>>,
    accent: Color,
    mono: FontFamily
) {
    Row(
        modifier = Modifier
            .height(29.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(7.dp)
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        keys.forEachIndexed { idx, (label, isActive, action) ->
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(if (isActive) accent else Color.Transparent)
                    .clickable(onClick = action)
                    .padding(horizontal = 9.dp)
                    .testTag("aux_key_$label"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    fontFamily = mono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (idx < keys.lastIndex) {
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
            }
        }
    }
}

@Composable
private fun AuxUtilityChip(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    accent: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (isActive) accent else MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(7.dp),
        modifier = Modifier
            .height(26.dp)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                color = if (isActive) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
