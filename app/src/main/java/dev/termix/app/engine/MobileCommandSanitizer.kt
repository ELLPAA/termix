package dev.termix.app.engine

data class SanitizeResult(
    val sanitized: String,
    val changes: List<String>,
    val wasModified: Boolean
)

/**
 * Context-aware normalizer for mobile keyboards, voice typing, and Persian/Arabic IME glitches.
 */
object MobileCommandSanitizer {

    private val dangerousRegexes = listOf(
        Regex("""(?i)\brm\s+[^\n]*-[^\s]*r[^\s]*f|\brm\s+[^\n]*-[^\s]*f[^\s]*r"""),
        Regex("""(?i)\bmkfs(?:\.[a-z0-9]+)?\b"""),
        Regex("""(?i)\bdd\s+[^\n]*\bif="""),
        Regex("""(?i)(?:curl|wget)\s+[^|\n]+\|\s*(?:ba)?sh\b"""),
        Regex("""(?i)\bchmod\s+-R\s+777\b"""),
        Regex("""(?i):\s*\(\s*\)\s*\{""")
    )

    fun detectsDangerousPattern(command: String): Boolean {
        return dangerousRegexes.any { it.containsMatchIn(command) }
    }

    fun sanitize(raw: String, preserveQuotedFarsi: Boolean = true): SanitizeResult {
        if (raw.isEmpty()) return SanitizeResult(raw, emptyList(), false)

        val out = StringBuilder(raw.length + 8)
        val changes = linkedSetOf<String>()

        var activeQuote: Char? = null // '\'' or '"'
        var escaped = false
        var i = 0

        // Pre-scan quote segments to know whether a quoted segment contains Persian/Arabic letters
        val persianQuoteRanges = if (preserveQuotedFarsi) computePersianQuotedRanges(raw) else emptyList()

        fun isInsidePersianQuote(index: Int): Boolean {
            return persianQuoteRanges.any { index in it }
        }

        while (i < raw.length) {
            val ch = raw[i]
            val normalizedQuote = when (ch) {
                '“', '”', '„' -> '"'
                '‘', '’', '‚' -> '\''
                else -> ch
            }
            if (normalizedQuote != ch) {
                changes.add("$ch→$normalizedQuote")
            }

            if (escaped) {
                out.append(normalizedQuote)
                escaped = false
                i++
                continue
            }

            if (normalizedQuote == '\\' && activeQuote != '\'') {
                out.append('\\')
                escaped = true
                i++
                continue
            }

            if (normalizedQuote == '"' || normalizedQuote == '\'') {
                if (activeQuote == null) {
                    activeQuote = normalizedQuote
                } else if (activeQuote == normalizedQuote) {
                    activeQuote = null
                }
                out.append(normalizedQuote)
                i++
                continue
            }

            val preserveThisSpan = activeQuote != null && isInsidePersianQuote(i)
            if (preserveThisSpan) {
                out.append(ch)
                i++
                continue
            }

            when (ch) {
                in '۰'..'۹' -> {
                    val ascii = ('0'.code + (ch.code - '۰'.code)).toChar()
                    out.append(ascii)
                    changes.add("$ch→$ascii")
                }
                in '٠'..'٩' -> {
                    val ascii = ('0'.code + (ch.code - '٠'.code)).toChar()
                    out.append(ascii)
                    changes.add("$ch→$ascii")
                }
                '—', '–' -> {
                    val prev = if (out.isEmpty()) ' ' else out[out.length - 1]
                    val next = raw.getOrNull(i + 1) ?: ' '
                    val atBoundary = prev.isWhitespace() || prev == '=' || prev == ';' ||
                        prev == '|' || prev == '&' || prev == '(' || prev == '['
                    if (atBoundary || next.isLetterOrDigit()) {
                        out.append("--")
                        changes.add("$ch→--")
                    } else {
                        out.append('-')
                        changes.add("$ch→-")
                    }
                }
                '\u200C', '\u200B', '\uFEFF' -> {
                    changes.add("ZWNJ stripped")
                }
                '؛' -> {
                    out.append(';')
                    changes.add("؛→;")
                }
                else -> out.append(ch)
            }
            i++
        }

        val sanitized = out.toString()
        val changeList = changes.toList()
        return SanitizeResult(
            sanitized = sanitized,
            changes = changeList,
            wasModified = sanitized != raw
        )
    }

    private fun computePersianQuotedRanges(raw: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var quoteChar: Char? = null
        var quoteStart = -1
        var escaped = false

        for (i in raw.indices) {
            val rawCh = raw[i]
            val qCh = when (rawCh) {
                '“', '”', '„' -> '"'
                '‘', '’', '‚' -> '\''
                else -> rawCh
            }
            if (escaped) {
                escaped = false
                continue
            }
            if (qCh == '\\' && quoteChar != '\'') {
                escaped = true
                continue
            }
            if (qCh == '"' || qCh == '\'') {
                if (quoteChar == null) {
                    quoteChar = qCh
                    quoteStart = i + 1
                } else if (quoteChar == qCh) {
                    val inner = raw.substring(quoteStart, i)
                    if (containsPersianOrArabicLetter(inner)) {
                        ranges.add(quoteStart until i)
                    }
                    quoteChar = null
                    quoteStart = -1
                }
            }
        }
        return ranges
    }

    private fun containsPersianOrArabicLetter(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            // Arabic/Persian block letters excluding digits ۰-۹ (06F0..06F9) and ٠-٩ (0660..0669)
            val isLetter = (code in 0x0621..0x065F) || (code in 0x0670..0x06EF) || (code in 0x06FA..0x06FF) ||
                (code in 0xFB50..0xFDFF) || (code in 0xFE70..0xFEFF)
            if (isLetter) return true
        }
        return false
    }
}
