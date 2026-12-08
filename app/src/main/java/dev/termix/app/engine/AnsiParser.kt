package dev.termix.app.engine

import android.util.Base64
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import dev.termix.app.model.DetectedEntity
import dev.termix.app.model.DetectedEntityType
import dev.termix.app.model.TerminalThemeProfile

object AnsiParser {
    private val sgrRegex = Regex("\u001B\\[([0-9;]*)m")
    private val osc52Regex = Regex("\u001B\\]52;[^;]*;([A-Za-z0-9+/=]+)(?:\u0007|\u001B\\\\)")
    private val otherEscapeRegex = Regex("\u001B(?:\\[[0-9;?]*[A-Za-z]|\\][^\\u0007\\u001B]*(?:\u0007|\u001B\\\\))")

    private val urlRegex = Regex("""https?://[^\s"'<>\]\)]+""")
    private val ipv4Regex = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\b""")
    private val pathRegex = Regex("""(?<!\w)(?:~|/data|/sdcard|/system|/storage|\./)[A-Za-z0-9._\-/]+""")

    fun extractOsc52ClipboardPayloads(rawLine: String): List<String> {
        return osc52Regex.findAll(rawLine).mapNotNull { match ->
            val b64 = match.groupValues[1]
            runCatching {
                String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()
        }.toList()
    }

    fun stripAnsi(raw: String): String {
        val withoutOsc = osc52Regex.replace(raw, "")
        val withoutSgr = sgrRegex.replace(withoutOsc, "")
        return otherEscapeRegex.replace(withoutSgr, "")
    }

    fun extractEntities(lines: List<String>): List<DetectedEntity> {
        val plain = stripAnsi(lines.joinToString("\n"))
        val results = linkedMapOf<String, DetectedEntity>()

        urlRegex.findAll(plain).take(6).forEach { match ->
            val v = match.value.trimEnd('.', ',', ';')
            results.putIfAbsent(v, DetectedEntity(v, DetectedEntityType.URL))
        }
        ipv4Regex.findAll(plain).take(6).forEach { match ->
            val v = match.value
            results.putIfAbsent(v, DetectedEntity(v, DetectedEntityType.IP_ADDRESS))
        }
        pathRegex.findAll(plain).take(8).forEach { match ->
            val v = match.value.trimEnd('.', ',', ':', ';')
            if (v.length > 2 && !v.startsWith("//")) {
                results.putIfAbsent(v, DetectedEntity(v, DetectedEntityType.FILE_PATH))
            }
        }
        return results.values.toList()
    }

    fun parseLineToAnnotatedString(
        rawLine: String,
        theme: TerminalThemeProfile
    ): AnnotatedString {
        // Handle carriage return simulation (e.g. progress bars overwriting line)
        val effectiveLine = if (rawLine.contains('\r')) {
            rawLine.substringAfterLast('\r')
        } else {
            rawLine
        }
        val cleanedOsc = osc52Regex.replace(effectiveLine, "")
        val defaultFg = Color(theme.foregroundColor)
        val defaultBg = Color.Transparent

        var fgColor = defaultFg
        var bgColor = defaultBg
        var isBold = false
        var isDim = false
        var isItalic = false
        var isUnderline = false
        var isStrike = false
        var isInverse = false

        return buildAnnotatedString {
            var lastIndex = 0
            val matches = sgrRegex.findAll(cleanedOsc)
            for (match in matches) {
                val segment = otherEscapeRegex.replace(cleanedOsc.substring(lastIndex, match.range.first), "")
                if (segment.isNotEmpty()) {
                    appendStyled(
                        text = segment,
                        fg = if (isInverse) Color(theme.backgroundColor) else fgColor,
                        bg = if (isInverse) fgColor else bgColor,
                        bold = isBold,
                        dim = isDim,
                        italic = isItalic,
                        underline = isUnderline,
                        strike = isStrike
                    )
                }

                val paramsStr = match.groupValues[1]
                val codes = if (paramsStr.isEmpty()) listOf(0) else paramsStr.split(';').mapNotNull { it.toIntOrNull() }
                var i = 0
                while (i < codes.size) {
                    when (val code = codes[i]) {
                        0 -> {
                            fgColor = defaultFg
                            bgColor = defaultBg
                            isBold = false
                            isDim = false
                            isItalic = false
                            isUnderline = false
                            isStrike = false
                            isInverse = false
                        }
                        1 -> isBold = true
                        2 -> isDim = true
                        3 -> isItalic = true
                        4 -> isUnderline = true
                        7 -> isInverse = true
                        9 -> isStrike = true
                        22 -> { isBold = false; isDim = false }
                        23 -> isItalic = false
                        24 -> isUnderline = false
                        27 -> isInverse = false
                        29 -> isStrike = false
                        in 30..37 -> fgColor = Color(theme.ansiColors[code - 30])
                        39 -> fgColor = defaultFg
                        in 40..47 -> bgColor = Color(theme.ansiColors[code - 40])
                        49 -> bgColor = defaultBg
                        in 90..97 -> fgColor = Color(theme.ansiColors[code - 90 + 8])
                        in 100..107 -> bgColor = Color(theme.ansiColors[code - 100 + 8])
                        38 -> {
                            if (i + 2 < codes.size && codes[i + 1] == 5) {
                                fgColor = xterm256Color(codes[i + 2], theme)
                                i += 2
                            } else if (i + 4 < codes.size && codes[i + 1] == 2) {
                                fgColor = Color(
                                    codes[i + 2].coerceIn(0, 255),
                                    codes[i + 3].coerceIn(0, 255),
                                    codes[i + 4].coerceIn(0, 255)
                                )
                                i += 4
                            }
                        }
                        48 -> {
                            if (i + 2 < codes.size && codes[i + 1] == 5) {
                                bgColor = xterm256Color(codes[i + 2], theme)
                                i += 2
                            } else if (i + 4 < codes.size && codes[i + 1] == 2) {
                                bgColor = Color(
                                    codes[i + 2].coerceIn(0, 255),
                                    codes[i + 3].coerceIn(0, 255),
                                    codes[i + 4].coerceIn(0, 255)
                                )
                                i += 4
                            }
                        }
                    }
                    i++
                }
                lastIndex = match.range.last + 1
            }

            if (lastIndex < cleanedOsc.length) {
                val tail = otherEscapeRegex.replace(cleanedOsc.substring(lastIndex), "")
                if (tail.isNotEmpty()) {
                    appendStyled(
                        text = tail,
                        fg = if (isInverse) Color(theme.backgroundColor) else fgColor,
                        bg = if (isInverse) fgColor else bgColor,
                        bold = isBold,
                        dim = isDim,
                        italic = isItalic,
                        underline = isUnderline,
                        strike = isStrike
                    )
                }
            }
        }
    }

    private fun AnnotatedString.Builder.appendStyled(
        text: String,
        fg: Color,
        bg: Color,
        bold: Boolean,
        dim: Boolean,
        italic: Boolean,
        underline: Boolean,
        strike: Boolean
    ) {
        val effectiveFg = if (dim) fg.copy(alpha = 0.62f) else fg
        val decoration = when {
            underline && strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            underline -> TextDecoration.Underline
            strike -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        pushStyle(
            SpanStyle(
                color = effectiveFg,
                background = bg,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = decoration
            )
        )
        append(text)
        pop()
    }

    private fun xterm256Color(index: Int, theme: TerminalThemeProfile): Color {
        val clamped = index.coerceIn(0, 255)
        if (clamped < 16) return Color(theme.ansiColors[clamped])
        if (clamped in 16..231) {
            val v = clamped - 16
            val r = v / 36
            val g = (v % 36) / 6
            val b = v % 6
            val steps = intArrayOf(0, 95, 135, 175, 215, 255)
            return Color(steps[r], steps[g], steps[b])
        }
        val gray = 8 + (clamped - 232) * 10
        return Color(gray, gray, gray)
    }
}
