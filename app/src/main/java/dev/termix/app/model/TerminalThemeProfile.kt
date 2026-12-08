package dev.termix.app.model

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import dev.termix.app.ui.theme.FiraCodeFontFamily
import dev.termix.app.ui.theme.JetBrainsMonoFontFamily
import dev.termix.app.ui.theme.SourceCodeProFontFamily
import org.json.JSONArray
import org.json.JSONObject

enum class TerminalFont(val displayName: String) {
    JETBRAINS_MONO("JetBrains Mono"),
    FIRA_CODE("Fira Code"),
    SOURCE_CODE_PRO("Source Code Pro");

    fun toFontFamily(): FontFamily = when (this) {
        JETBRAINS_MONO -> JetBrainsMonoFontFamily
        FIRA_CODE -> FiraCodeFontFamily
        SOURCE_CODE_PRO -> SourceCodeProFontFamily
    }
}

enum class CursorStyle(val displayName: String) {
    BLOCK("Block"),
    BAR("Bar"),
    UNDERLINE("Underline")
}

data class TerminalThemeProfile(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean = true,
    val backgroundColor: Long,
    val foregroundColor: Long,
    val cursorColor: Long,
    val selectionColor: Long,
    val accentColor: Long,
    val ansiColors: List<Long> // 16 colors: 0..7 normal, 8..15 bright
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("isBuiltIn", isBuiltIn)
        put("backgroundColor", backgroundColor)
        put("foregroundColor", foregroundColor)
        put("cursorColor", cursorColor)
        put("selectionColor", selectionColor)
        put("accentColor", accentColor)
        put("ansiColors", JSONArray().apply { ansiColors.forEach { put(it) } })
    }

    fun toTermuxColorsProperties(): String = buildString {
        appendLine("# TermiX exported theme: $name")
        appendLine("background=${colorHex(backgroundColor)}")
        appendLine("foreground=${colorHex(foregroundColor)}")
        appendLine("cursor=${colorHex(cursorColor)}")
        ansiColors.forEachIndexed { index, color ->
            appendLine("color$index=${colorHex(color)}")
        }
    }

    companion object {
        private fun colorHex(argb: Long): String {
            val rgb = argb and 0xFFFFFFL
            return "#%06X".format(rgb)
        }

        fun fromJson(obj: JSONObject): TerminalThemeProfile {
            val ansiArray = obj.optJSONArray("ansiColors")
            val ansiList = mutableListOf<Long>()
            if (ansiArray != null) {
                for (i in 0 until ansiArray.length()) {
                    ansiList.add(ansiArray.getLong(i))
                }
            }
            val fallback = BuiltInThemes.first().ansiColors
            while (ansiList.size < 16) {
                ansiList.add(fallback[ansiList.size])
            }
            return TerminalThemeProfile(
                id = obj.getString("id"),
                name = obj.getString("name"),
                isBuiltIn = obj.optBoolean("isBuiltIn", false),
                backgroundColor = obj.getLong("backgroundColor"),
                foregroundColor = obj.getLong("foregroundColor"),
                cursorColor = obj.getLong("cursorColor"),
                selectionColor = obj.optLong("selectionColor", 0x5538BDF8L),
                accentColor = obj.optLong("accentColor", ansiList[4]),
                ansiColors = ansiList.take(16)
            )
        }
    }
}

object TermuxPropertiesParser {
    fun parseColorsProperties(
        rawText: String,
        themeName: String = "Termux Imported",
        id: String = "custom_${System.currentTimeMillis()}"
    ): TerminalThemeProfile? {
        val props = mutableMapOf<String, Long>()
        rawText.lineSequence().forEach { line ->
            val cleaned = line.substringBefore('#').trim()
            if (cleaned.isEmpty() || !cleaned.contains('=')) return@forEach
            val key = cleaned.substringBefore('=').trim().lowercase()
            val value = cleaned.substringAfter('=').trim()
            parseColorHex(value)?.let { props[key] = it }
        }
        if (props.isEmpty()) return null

        val base = BuiltInThemes.first()
        val bg = props["background"] ?: base.backgroundColor
        val fg = props["foreground"] ?: base.foregroundColor
        val cursor = props["cursor"] ?: props["color6"] ?: base.cursorColor
        val ansi = (0..15).map { idx ->
            props["color$idx"] ?: base.ansiColors[idx]
        }
        val accent = props["color4"] ?: props["color6"] ?: cursor
        val selection = (accent and 0x00FFFFFFL) or 0x55000000L

        return TerminalThemeProfile(
            id = id,
            name = themeName,
            isBuiltIn = false,
            backgroundColor = bg,
            foregroundColor = fg,
            cursorColor = cursor,
            selectionColor = selection,
            accentColor = accent,
            ansiColors = ansi
        )
    }

    private fun parseColorHex(raw: String): Long? {
        val hex = raw.removePrefix("#").removePrefix("0x").removePrefix("0X").trim()
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { 0xFF000000L or it }
            8 -> hex.toLongOrNull(16)
            else -> null
        }
    }
}

val BuiltInThemes: List<TerminalThemeProfile> = listOf(
    TerminalThemeProfile(
        id = "tokyo_night",
        name = "Tokyo Night",
        backgroundColor = 0xFF1A1B26,
        foregroundColor = 0xFFC0CAF5,
        cursorColor = 0xFF7AA2F7,
        selectionColor = 0x553D59A1,
        accentColor = 0xFF7AA2F7,
        ansiColors = listOf(
            0xFF15161E, 0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68,
            0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFFA9B1D6,
            0xFF414868, 0xFFF7768E, 0xFF9ECE6A, 0xFFE0AF68,
            0xFF7AA2F7, 0xFFBB9AF7, 0xFF7DCFFF, 0xFFC0CAF5
        )
    ),
    TerminalThemeProfile(
        id = "cyber_obsidian",
        name = "Cyber Obsidian",
        backgroundColor = 0xFF0B0F17,
        foregroundColor = 0xFFE6EDF7,
        cursorColor = 0xFF38BDF8,
        selectionColor = 0x5538BDF8,
        accentColor = 0xFF38BDF8,
        ansiColors = listOf(
            0xFF151C28, 0xFFFB7185, 0xFF34D399, 0xFFFBBF24,
            0xFF38BDF8, 0xFFC084FC, 0xFF22D3EE, 0xFFCBD5E1,
            0xFF475569, 0xFFFDA4AF, 0xFF6EE7B7, 0xFFFDE68A,
            0xFF7DD3FC, 0xFFD8B4FE, 0xFF67E8F9, 0xFFF8FAFC
        )
    ),
    TerminalThemeProfile(
        id = "dracula",
        name = "Dracula",
        backgroundColor = 0xFF282A36,
        foregroundColor = 0xFFF8F8F2,
        cursorColor = 0xFFFF79C6,
        selectionColor = 0x5544475A,
        accentColor = 0xFFBD93F9,
        ansiColors = listOf(
            0xFF21222C, 0xFFFF5555, 0xFF50FA7B, 0xFFF1FA8C,
            0xFFBD93F9, 0xFFFF79C6, 0xFF8BE9FD, 0xFFF8F8F2,
            0xFF6272A4, 0xFFFF6E6E, 0xFF69FF94, 0xFFFFFFA5,
            0xFFD6ACFF, 0xFFFF92DF, 0xFFA4FFFF, 0xFFFFFFFF
        )
    ),
    TerminalThemeProfile(
        id = "catppuccin_mocha",
        name = "Catppuccin Mocha",
        backgroundColor = 0xFF1E1E2E,
        foregroundColor = 0xFFCDD6F4,
        cursorColor = 0xFFF5E0DC,
        selectionColor = 0x55585B70,
        accentColor = 0xFFCBA6F7,
        ansiColors = listOf(
            0xFF45475A, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF,
            0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFBAC2DE,
            0xFF585B70, 0xFFF38BA8, 0xFFA6E3A1, 0xFFF9E2AF,
            0xFF89B4FA, 0xFFF5C2E7, 0xFF94E2D5, 0xFFA6ADC8
        )
    ),
    TerminalThemeProfile(
        id = "nord_frost",
        name = "Nord Frost",
        backgroundColor = 0xFF2E3440,
        foregroundColor = 0xFFD8DEE9,
        cursorColor = 0xFF88C0D0,
        selectionColor = 0x554C566A,
        accentColor = 0xFF88C0D0,
        ansiColors = listOf(
            0xFF3B4252, 0xFFBF616A, 0xFFA3BE8C, 0xFFEBCB8B,
            0xFF81A1C1, 0xFFB48EAD, 0xFF88C0D0, 0xFFE5E9F0,
            0xFF4C566A, 0xFFBF616A, 0xFFA3BE8C, 0xFFEBCB8B,
            0xFF81A1C1, 0xFFB48EAD, 0xFF8FBCBB, 0xFFECEFF4
        )
    ),
    TerminalThemeProfile(
        id = "gruvbox_dark",
        name = "Gruvbox Dark",
        backgroundColor = 0xFF282828,
        foregroundColor = 0xFFEBDBB2,
        cursorColor = 0xFFFABD2F,
        selectionColor = 0x55504945,
        accentColor = 0xFFFE8019,
        ansiColors = listOf(
            0xFF282828, 0xFFCC241D, 0xFF98971A, 0xFFD79921,
            0xFF458588, 0xFFB16286, 0xFF689D6A, 0xFFA89984,
            0xFF928374, 0xFFFB4934, 0xFFB8BB26, 0xFFFABD2F,
            0xFF83A598, 0xFFD3869B, 0xFF8EC07C, 0xFFEBDBB2
        )
    ),
    TerminalThemeProfile(
        id = "monokai_pro",
        name = "Monokai Pro",
        backgroundColor = 0xFF2D2A2E,
        foregroundColor = 0xFFFCFCFA,
        cursorColor = 0xFFFFD866,
        selectionColor = 0x555B595C,
        accentColor = 0xFFFF6188,
        ansiColors = listOf(
            0xFF403E41, 0xFFFF6188, 0xFFA9DC76, 0xFFFFD866,
            0xFFFC9867, 0xFFAB9DF2, 0xFF78DCE8, 0xFFFCFCFA,
            0xFF727072, 0xFFFF6188, 0xFFA9DC76, 0xFFFFD866,
            0xFFFC9867, 0xFFAB9DF2, 0xFF78DCE8, 0xFFFFFFFF
        )
    ),
    TerminalThemeProfile(
        id = "solarized_light",
        name = "Solarized Light",
        backgroundColor = 0xFFFDF6E3,
        foregroundColor = 0xFF586E75,
        cursorColor = 0xFF268BD2,
        selectionColor = 0x4493A1A1,
        accentColor = 0xFF268BD2,
        ansiColors = listOf(
            0xFF073642, 0xFFDC322F, 0xFF859900, 0xFFB58900,
            0xFF268BD2, 0xFFD33682, 0xFF2AA198, 0xFFEEE8D5,
            0xFF002B36, 0xFFCB4B16, 0xFF586E75, 0xFF657B83,
            0xFF839496, 0xFF6C71C4, 0xFF93A1A1, 0xFFFDF6E3
        )
    )
)

fun Color.toArgbLong(): Long {
    val a = (alpha * 255).toInt() and 0xFF
    val r = (red * 255).toInt() and 0xFF
    val g = (green * 255).toInt() and 0xFF
    val b = (blue * 255).toInt() and 0xFF
    return ((a.toLong() shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong())
}
