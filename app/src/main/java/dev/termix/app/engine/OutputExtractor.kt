package dev.termix.app.engine

import dev.termix.app.model.CommandBlock

enum class OutputLineKind {
    NORMAL,
    FINAL_RESULT,
    ERROR
}

object OutputExtractor {

    private val ansiRedRegex = Regex("\u001B\\[(?:[0-9;]*;)?(?:31|91|38;5;1|38;5;9)(?:;[0-9;]*)?m")
    private val errorPatternRegex = Regex(
        """(?i)(?:\b(?:error|err|fatal|critical|panic|exception|traceback|failed|failure|aborted|denied|cannot|unable\s+to|not\s+found|no\s+such\s+file|syntax\s+error|segmentation\s+fault|timed\s+out|unrecognized|invalid)\b|^E/|^ERR!|\[ERROR\]|Caused by:|Exception in)"""
    )
    private val stackFrameRegex = Regex("""^\s+(?:at\s+[A-Za-z0-9_.$]+\(|File\s+"[^"]+",\s+line\s+\d+)""")

    private val noiseLineRegex = Regex(
        """(?i)^(?:\[[^\]]*]\s*(?:INFO|DEBUG|TRACE)\b|(?:INFO|DEBUG|TRACE)\s*[:|\]]|\s*[-=*_]{4,}\s*$|\s*\d+%\s*\[[#=\->.\s]+])"""
    )
    private val summaryAnchorRegex = Regex(
        """(?i)(?:\b(?:summary|result|results|total|answer|conclusion|output|done|passed|completed|generated|saved|built|success)\b|✓|BUILD\s+SUCCESSFUL)"""
    )

    fun extractErrorLineIndices(block: CommandBlock): Set<Int> {
        val indices = linkedSetOf<Int>()
        var inStackTrace = false

        block.outputLines.forEachIndexed { idx, raw ->
            val clean = AnsiParser.stripAnsi(raw).trimEnd()
            if (clean.isBlank()) {
                inStackTrace = false
                return@forEachIndexed
            }

            val isStderr = idx in block.stderrLineIndices
            val isAnsiRed = ansiRedRegex.containsMatchIn(raw)
            val matchesKeyword = errorPatternRegex.containsMatchIn(clean)
            val isStackFrame = inStackTrace && stackFrameRegex.containsMatchIn(clean)

            if (isStderr || isAnsiRed || matchesKeyword || isStackFrame) {
                indices.add(idx)
                inStackTrace = clean.contains("Traceback", ignoreCase = true) ||
                    clean.contains("Exception", ignoreCase = true) ||
                    clean.contains("Caused by:", ignoreCase = true) ||
                    isStackFrame
            } else {
                inStackTrace = false
            }
        }
        return indices
    }

    fun extractErrorLines(block: CommandBlock): List<String> {
        val errorIndices = extractErrorLineIndices(block)
        return errorIndices.mapNotNull { idx ->
            block.outputLines.getOrNull(idx)?.let { AnsiParser.stripAnsi(it).trimEnd() }
        }
    }

    fun countErrorLines(block: CommandBlock): Int = extractErrorLineIndices(block).size

    fun extractErrorsText(block: CommandBlock): String {
        val errors = extractErrorLines(block)
        if (errors.isNotEmpty()) return errors.joinToString("\n")
        if (block.exitCode != null && block.exitCode != 0) {
            val tail = block.outputLines
                .map { AnsiParser.stripAnsi(it).trimEnd() }
                .filter { it.isNotBlank() }
                .takeLast(5)
            return buildString {
                if (tail.isNotEmpty()) appendLine(tail.joinToString("\n"))
                append("Exit code: ${block.exitCode}")
            }.trim()
        }
        return ""
    }

    fun extractFinalResultLineIndices(block: CommandBlock): Set<Int> {
        if (block.isRunning || block.outputLines.isEmpty()) return emptySet()

        val errorIndices = extractErrorLineIndices(block)
        val nonBlank = block.outputLines.mapIndexedNotNull { idx, raw ->
            if (idx in errorIndices) return@mapIndexedNotNull null
            val clean = AnsiParser.stripAnsi(raw).trimEnd()
            if (clean.isBlank()) null else idx to clean
        }
        if (nonBlank.isEmpty()) return emptySet()

        val meaningful = nonBlank.filterNot { (_, line) ->
            noiseLineRegex.containsMatchIn(line)
        }
        val pool = if (meaningful.isNotEmpty()) meaningful else nonBlank

        val halfStart = (pool.size / 2).coerceAtLeast(0)
        var anchorPos = -1
        for (i in halfStart until pool.size) {
            if (summaryAnchorRegex.containsMatchIn(pool[i].second)) {
                anchorPos = i
                break
            }
        }

        val selected = when {
            anchorPos >= 0 && pool.size > 4 -> {
                pool.subList(anchorPos, pool.size).take(12)
            }
            else -> {
                val jsonTailPos = pool.indexOfLast {
                    val t = it.second.trimStart()
                    t.startsWith("{") || t.startsWith("[")
                }
                if (jsonTailPos >= 0 && pool.size - jsonTailPos <= 20 && pool.size > 6) {
                    pool.subList(jsonTailPos, pool.size)
                } else if (pool.size > 6) {
                    pool.takeLast(4)
                } else {
                    pool
                }
            }
        }
        return selected.map { it.first }.toSet()
    }

    fun classifyLines(block: CommandBlock): Map<Int, OutputLineKind> {
        val errorIndices = extractErrorLineIndices(block)
        val finalIndices = extractFinalResultLineIndices(block)
        val map = HashMap<Int, OutputLineKind>(errorIndices.size + finalIndices.size)
        finalIndices.forEach { map[it] = OutputLineKind.FINAL_RESULT }
        errorIndices.forEach { map[it] = OutputLineKind.ERROR }
        return map
    }

    fun extractFinalResult(block: CommandBlock): String {
        val finalIndices = extractFinalResultLineIndices(block)
        if (finalIndices.isNotEmpty()) {
            return finalIndices.sorted().mapNotNull { idx ->
                block.outputLines.getOrNull(idx)?.let { AnsiParser.stripAnsi(it).trimEnd() }
            }.joinToString("\n")
        }
        val cleaned = block.outputLines
            .map { AnsiParser.stripAnsi(it).trimEnd() }
            .filter { it.isNotBlank() }
        return if (cleaned.isEmpty()) block.command else cleaned.takeLast(5).joinToString("\n")
    }
}
