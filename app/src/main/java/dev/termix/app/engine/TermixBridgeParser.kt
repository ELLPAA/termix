package dev.termix.app.engine

import dev.termix.app.model.BridgeParseResult
import dev.termix.app.model.ClipboardBridgeOffer
import dev.termix.app.model.NonceValidationStatus
import dev.termix.app.model.ParsedFilePatch
import dev.termix.app.model.ParsedHunk
import java.security.MessageDigest

object TermixBridgeParser {

    private val headerRegex = Regex(
        """^\s*(?:#{1,6}\s*)?(@@(?:termix-bridge|aibridge)\s+v1)(?:\s+session\s*=\s*([A-Za-z0-9_-]+))?.*$""",
        RegexOption.IGNORE_CASE
    )
    private val inlineHeaderHintRegex = Regex(
        """@@(?:termix-bridge|aibridge)\s+v1(?:\s+session\s*=\s*([A-Za-z0-9_-]+))?""",
        RegexOption.IGNORE_CASE
    )
    private val fenceOpenRegex = Regex("""^\s*(`{3,})([A-Za-z0-9_-]*)\s*$""")
    private val fileDirectiveRegex = Regex("""^FILE:\s*(.+?)\s*$""")
    private val createFileDirectiveRegex = Regex("""^CREATE_FILE:\s*(.+?)\s*$""")
    private val testDirectiveRegex = Regex("""^TEST:\s*(.+?)\s*$""")

    fun extractClipboardBridgeOffer(
        rawText: String,
        expectedNonce: String
    ): ClipboardBridgeOffer? {
        if (rawText.isBlank() || expectedNonce.isBlank()) return null
        val match = inlineHeaderHintRegex.find(rawText) ?: return null
        val foundNonce = match.groupValues.getOrNull(1)?.trim().orEmpty()
        if (!foundNonce.equals(expectedNonce, ignoreCase = true)) return null
        val sha = MessageDigest.getInstance("SHA-256")
            .digest(rawText.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return ClipboardBridgeOffer(
            sha256 = sha,
            nonce = foundNonce,
            rawText = rawText
        )
    }

    fun parse(
        rawResponse: String,
        activeSessionNonce: String? = null
    ): BridgeParseResult {
        if (rawResponse.isBlank()) {
            return BridgeParseResult(
                headerFound = false,
                nonceStatus = validateNonce(null, activeSessionNonce),
                parseErrors = listOf("Paste an AI response containing @@termix-bridge v1")
            )
        }

        val normalized = rawResponse.replace("\r\n", "\n").replace("\r", "\n")
        val allLines = normalized.split("\n")

        // Find header line (tolerant of leading prose, markdown headings, and 3/4-backtick fences)
        var headerIndex = -1
        var protocolTag = ""
        var parsedNonce: String? = null
        var enclosingFenceLen = 0

        for (i in allLines.indices) {
            val line = allLines[i]
            val fenceMatch = fenceOpenRegex.matchEntire(line)
            if (fenceMatch != null && headerIndex == -1) {
                enclosingFenceLen = fenceMatch.groupValues[1].length
                continue
            }
            val hdr = headerRegex.matchEntire(line)
            if (hdr != null) {
                headerIndex = i
                protocolTag = hdr.groupValues[1]
                parsedNonce = hdr.groupValues[2].takeIf { it.isNotBlank() }
                break
            }
        }

        if (headerIndex == -1) {
            return BridgeParseResult(
                headerFound = false,
                nonceStatus = validateNonce(null, activeSessionNonce),
                parseErrors = listOf("Missing protocol header: expected `@@termix-bridge v1 session=<nonce>`")
            )
        }

        val nonceStatus = validateNonce(parsedNonce, activeSessionNonce)
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()

        if (parsedNonce == null) {
            errors.add("Header is missing `session=<nonce>`")
        }

        val patches = mutableListOf<ParsedFilePatch>()
        var currentFile: String? = null
        var currentIsCreate = false
        var currentHunks = mutableListOf<ParsedHunk>()
        var currentFileErrors = mutableListOf<String>()

        var state = ParseState.OUTSIDE_HUNK
        val searchBuf = StringBuilder()
        val replaceBuf = StringBuilder()
        var testCommand: String? = null

        fun flushFile() {
            val path = currentFile ?: return
            if (state != ParseState.OUTSIDE_HUNK) {
                currentFileErrors.add("Unclosed SEARCH/REPLACE block for $path")
                state = ParseState.OUTSIDE_HUNK
                searchBuf.clear()
                replaceBuf.clear()
            }
            if (currentHunks.isEmpty() && currentFileErrors.isEmpty()) {
                currentFileErrors.add("No SEARCH/REPLACE blocks found under $path")
            }
            patches.add(
                ParsedFilePatch(
                    relativePath = path,
                    isCreateFile = currentIsCreate,
                    hunks = currentHunks.toList(),
                    parseErrors = currentFileErrors.toList()
                )
            )
            currentFile = null
            currentIsCreate = false
            currentHunks = mutableListOf()
            currentFileErrors = mutableListOf()
        }

        for (i in (headerIndex + 1) until allLines.size) {
            val line = allLines[i]
            val trimmed = line.trim()

            // Respect closing markdown fence ONLY outside an active hunk
            if (state == ParseState.OUTSIDE_HUNK) {
                val closingFence = fenceOpenRegex.matchEntire(line)
                if (closingFence != null) {
                    val len = closingFence.groupValues[1].length
                    if (enclosingFenceLen > 0 && len >= enclosingFenceLen && closingFence.groupValues[2].isEmpty()) {
                        break
                    }
                    // Also ignore incidental fences before/between directives if header wasn't fenced
                    if (enclosingFenceLen == 0) {
                        continue
                    }
                }
            }

            when (state) {
                ParseState.OUTSIDE_HUNK -> {
                    val fileMatch = fileDirectiveRegex.matchEntire(trimmed)
                    val createMatch = createFileDirectiveRegex.matchEntire(trimmed)
                    val testMatch = testDirectiveRegex.matchEntire(trimmed)
                    when {
                        fileMatch != null -> {
                            flushFile()
                            currentFile = unquoteDirectivePath(fileMatch.groupValues[1])
                            currentIsCreate = false
                        }
                        createMatch != null -> {
                            flushFile()
                            currentFile = unquoteDirectivePath(createMatch.groupValues[1])
                            currentIsCreate = true
                        }
                        trimmed == "<<<<<<< SEARCH" -> {
                            if (currentFile == null) {
                                warnings.add("Ignored orphan `<<<<<<< SEARCH` block before any `FILE:` header")
                            } else {
                                searchBuf.clear()
                                replaceBuf.clear()
                                state = ParseState.IN_SEARCH
                            }
                        }
                        testMatch != null -> {
                            val candidateTest = testMatch.groupValues[1].trim()
                            if (candidateTest.isNotEmpty() && testCommand == null) {
                                testCommand = candidateTest
                            }
                        }
                        else -> {
                            // Ignore conversational prose outside hunks cleanly
                        }
                    }
                }

                ParseState.IN_SEARCH -> {
                    if (trimmed == "=======") {
                        state = ParseState.IN_REPLACE
                    } else {
                        if (searchBuf.isNotEmpty()) searchBuf.append('\n')
                        searchBuf.append(line)
                    }
                }

                ParseState.IN_REPLACE -> {
                    if (trimmed == ">>>>>>> REPLACE") {
                        currentHunks.add(
                            ParsedHunk(
                                searchText = searchBuf.toString(),
                                replaceText = replaceBuf.toString()
                            )
                        )
                        searchBuf.clear()
                        replaceBuf.clear()
                        state = ParseState.OUTSIDE_HUNK
                    } else {
                        if (replaceBuf.isNotEmpty()) replaceBuf.append('\n')
                        replaceBuf.append(line)
                    }
                }
            }
        }

        flushFile()

        if (patches.isEmpty() && testCommand == null) {
            errors.add("No `FILE:` or `CREATE_FILE:` patch blocks found")
        }

        return BridgeParseResult(
            headerFound = true,
            protocolTag = protocolTag,
            sessionNonce = parsedNonce,
            nonceStatus = nonceStatus,
            patches = patches,
            testCommand = testCommand,
            parseWarnings = warnings,
            parseErrors = errors
        )
    }

    private fun validateNonce(actual: String?, expected: String?): NonceValidationStatus {
        return when {
            expected.isNullOrBlank() -> NonceValidationStatus.NoActiveSession(actual)
            actual != null && actual.equals(expected, ignoreCase = true) ->
                NonceValidationStatus.Matched(actual)
            else -> NonceValidationStatus.Mismatched(expected = expected, actual = actual)
        }
    }

    private fun unquoteDirectivePath(raw: String): String {
        return raw.trim()
            .removeSurrounding("`")
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .trim()
    }

    private enum class ParseState {
        OUTSIDE_HUNK,
        IN_SEARCH,
        IN_REPLACE
    }
}
