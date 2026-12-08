package dev.termix.app.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.termix.app.model.CursorStyle
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalThemeProfile
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThemeStudioSheet(
    activeTheme: TerminalThemeProfile,
    allThemes: List<TerminalThemeProfile>,
    activeFont: TerminalFont,
    fontSizeSp: Float,
    cursorStyle: CursorStyle,
    backgroundOpacity: Float,
    onSelectTheme: (String) -> Unit,
    onSelectFont: (TerminalFont) -> Unit,
    onChangeFontSize: (Float) -> Unit,
    onSelectCursorStyle: (CursorStyle) -> Unit,
    onChangeOpacity: (Float) -> Unit,
    onImportPropertiesText: (String, String) -> Unit,
    onImportPropertiesUri: (android.net.Uri) -> Unit,
    onSaveCustomTheme: (TerminalThemeProfile) -> Unit,
    onDeleteCustomTheme: (String) -> Unit,
    onExportThemeProperties: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showPasteProperties by remember { mutableStateOf(false) }
    var showCustomBuilder by remember { mutableStateOf(false) }
    var pastedProperties by remember {
        mutableStateOf(
            "background=#16161e\nforeground=#a9b1d6\ncursor=#7aa2f7\ncolor1=#f7768e\ncolor2=#9ece6a\ncolor4=#7aa2f7\ncolor6=#7dcfff"
        )
    }
    var pastedThemeName by remember { mutableStateOf("My Termux Colors") }

    val propertiesPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportPropertiesUri(uri)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("Theme Studio", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Hot-reloads terminal & UI palette",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                TextButton(
                    onClick = { onExportThemeProperties(activeTheme.toTermuxColorsProperties()) },
                    modifier = Modifier.testTag("export_theme_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export")
                }
            }

            // Live Mini Preview Card
            val previewBg = Color(activeTheme.backgroundColor).copy(alpha = backgroundOpacity)
            val previewFg = Color(activeTheme.foregroundColor)
            val previewAccent = Color(activeTheme.accentColor)
            val mono = activeFont.toFontFamily()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(previewBg)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "~/projects ❯ ",
                        color = previewAccent,
                        fontFamily = mono,
                        fontSize = fontSizeSp.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "git status --short",
                        color = previewFg,
                        fontFamily = mono,
                        fontSize = fontSizeSp.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(" M ", color = Color(activeTheme.ansiColors[3]), fontFamily = mono, fontSize = fontSizeSp.sp)
                    Text("main.kt", color = previewFg, fontFamily = mono, fontSize = fontSizeSp.sp)
                    Text(" +42", color = Color(activeTheme.ansiColors[2]), fontFamily = mono, fontSize = fontSizeSp.sp)
                    Text(" -8", color = Color(activeTheme.ansiColors[1]), fontFamily = mono, fontSize = fontSizeSp.sp)
                }
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    activeTheme.ansiColors.take(8).forEach { col ->
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(Color(col))
                        )
                    }
                }
            }

            // Preset & Imported Theme Cards
            Text("Color Presets", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                allThemes.forEach { profile ->
                    val selected = profile.id == activeTheme.id
                    Surface(
                        onClick = { onSelectTheme(profile.id) },
                        shape = RoundedCornerShape(14.dp),
                        color = Color(profile.backgroundColor),
                        modifier = Modifier
                            .width(142.dp)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) Color(profile.accentColor) else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(14.dp)
                            )
                            .testTag("theme_card_${profile.id}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = profile.name,
                                    color = Color(profile.foregroundColor),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = Color(profile.accentColor),
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else if (!profile.isBuiltIn) {
                                    IconButton(
                                        onClick = { onDeleteCustomTheme(profile.id) },
                                        modifier = Modifier.size(20.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete custom theme",
                                            tint = Color(profile.ansiColors[1]),
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                listOf(1, 2, 3, 4, 5, 6).forEach { idx ->
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(Color(profile.ansiColors[idx]))
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Font Family
            Text("Monospace Font", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TerminalFont.entries.forEach { fontOption ->
                    FilterChip(
                        selected = fontOption == activeFont,
                        onClick = { onSelectFont(fontOption) },
                        label = {
                            Text(
                                text = fontOption.displayName,
                                fontFamily = fontOption.toFontFamily(),
                                fontSize = 12.sp
                            )
                        },
                        modifier = Modifier.testTag("font_chip_${fontOption.name}")
                    )
                }
            }

            // Font Size Slider
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Font Size", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${fontSizeSp.roundToInt()} sp",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = fontSizeSp,
                    onValueChange = onChangeFontSize,
                    valueRange = 10f..22f,
                    modifier = Modifier.testTag("font_size_slider")
                )
            }

            // Cursor Style (Connected Segmented Control)
            Text("Cursor Style", style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                CursorStyle.entries.forEachIndexed { index, style ->
                    SegmentedButton(
                        selected = style == cursorStyle,
                        onClick = { onSelectCursorStyle(style) },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = CursorStyle.entries.size
                        ),
                        modifier = Modifier.testTag("cursor_chip_${style.name}")
                    ) {
                        Text(style.displayName, fontSize = 12.sp)
                    }
                }
            }

            // Opacity Slider
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Canvas Opacity", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${(backgroundOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = backgroundOpacity,
                    onValueChange = onChangeOpacity,
                    valueRange = 0.72f..1.0f
                )
            }

            // Termux colors.properties Import & Custom Builder
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { propertiesPicker.launch(arrayOf("*/*")) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("pick_colors_properties_btn")
                ) {
                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Import",
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = {
                        showPasteProperties = !showPasteProperties
                        showCustomBuilder = false
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("paste_colors_properties_btn")
                ) {
                    Text(
                        text = "Paste",
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = {
                        showCustomBuilder = !showCustomBuilder
                        showPasteProperties = false
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("custom_theme_builder_btn")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Custom",
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (showPasteProperties) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = pastedThemeName,
                            onValueChange = { pastedThemeName = it },
                            label = { Text("Theme Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = pastedProperties,
                            onValueChange = { pastedProperties = it },
                            label = { Text("Termux colors.properties") },
                            minLines = 4,
                            maxLines = 7,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                onImportPropertiesText(pastedProperties, pastedThemeName)
                                showPasteProperties = false
                            },
                            modifier = Modifier
                                .align(Alignment.End)
                                .testTag("apply_pasted_theme_btn")
                        ) {
                            Text("Apply Theme")
                        }
                    }
                }
            }

            if (showCustomBuilder) {
                CustomThemeQuickBuilder(
                    baseTheme = activeTheme,
                    onSave = {
                        onSaveCustomTheme(it)
                        showCustomBuilder = false
                    }
                )
            }
        }
    }
}

@Composable
private fun CustomThemeQuickBuilder(
    baseTheme: TerminalThemeProfile,
    onSave: (TerminalThemeProfile) -> Unit
) {
    var name by remember { mutableStateOf("Custom Studio") }
    var bg by remember { mutableStateOf(baseTheme.backgroundColor) }
    var fg by remember { mutableStateOf(baseTheme.foregroundColor) }
    var accent by remember { mutableStateOf(baseTheme.accentColor) }

    val bgOptions = listOf(0xFF0B0F17L, 0xFF14111CL, 0xFF0A1914L, 0xFF1A1612L, 0xFFFAF8F5L)
    val fgOptions = listOf(0xFFE6EDF7L, 0xFFF8F8F2L, 0xFFD1FAE5L, 0xFFFDE68AL, 0xFF1E293BL)
    val accentOptions = listOf(0xFF38BDF8L, 0xFF34D399L, 0xFFF472B6L, 0xFFFBBF24L, 0xFFA78BFAL, 0xFFFB7185L)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Custom Theme Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            ColorSwatchRow("Background", bgOptions, bg) { bg = it }
            ColorSwatchRow("Text Color", fgOptions, fg) { fg = it }
            ColorSwatchRow("Prompt Accent", accentOptions, accent) { accent = it }

            Button(
                onClick = {
                    onSave(
                        baseTheme.copy(
                            id = "custom_${System.currentTimeMillis()}",
                            name = name.ifBlank { "Custom Theme" },
                            isBuiltIn = false,
                            backgroundColor = bg,
                            foregroundColor = fg,
                            cursorColor = accent,
                            accentColor = accent,
                            selectionColor = (accent and 0x00FFFFFFL) or 0x55000000L
                        )
                    )
                },
                modifier = Modifier.align(Alignment.End)
            ) {
                Text("Save & Apply")
            }
        }
    }
}

@Composable
private fun ColorSwatchRow(
    label: String,
    options: List<Long>,
    selected: Long,
    onSelect: (Long) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { col ->
                val isSelected = col == selected
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(col))
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            shape = CircleShape
                        )
                        .clickable { onSelect(col) }
                )
            }
        }
    }
}
