package dev.termix.app.engine

import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.LineEndingStyle
import dev.termix.app.model.PackedAiBundle
import dev.termix.app.model.PackedFileSnapshot
import dev.termix.app.model.ProjectCandidateFile
import dev.termix.app.model.SshCommandBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom

data class ProjectScanResult(
    val projectRoot: String,
    val isGitRepo: Boolean,
    val gitStatusShort: String,
    val candidateFiles: List<ProjectCandidateFile>,
    val aiIgnoreRulesCount: Int
)

object ProjectContextPacker {

    private const val MAX_FALLBACK_FILES = 1500
    private const val MAX_FILE_BYTES = 262_144 // 256 KB per packed file
    private const val MAX_TREE_LINES = 80
    const val MAX_SELECT_ALL_BYTES = 64L * 1024L // 64 KB cap for Select All auto-inclusion
    const val MAX_PROMPT_CHARS = 120_000

    private val binaryExtensions = setOf(
        // Media & archives
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico",
        "mp4", "mov", "avi", "mkv", "mp3", "wav", "ogg", "flac",
        "zip", "tar", "gz", "bz2", "xz", "7z", "rar",
        "jar", "apk", "aab", "so", "dll", "exe", "o", "a",
        "pdf", "db", "sqlite", "sqlite3", "bin", "dat",
        // 3D models, LUTs, raster graphics, fonts, bytecode, wasm
        "cube", "3dl", "obj", "mtl", "stl", "fbx", "glb", "gltf", "blend", "ply",
        "exr", "hdr", "psd", "tif", "tiff",
        "wasm", "ttf", "otf", "woff", "woff2",
        "pyc", "pyo", "class"
    )

    private val textNonCodeExtensions = setOf("map")
    private val nonCodeExactNames = setOf("package-lock.json", "yarn.lock", "pnpm-lock.yaml")
    private val nonCodeCompoundSuffixes = listOf(".min.js", ".min.css")

    private val sensitiveExactNames = setOf(
        ".env",
        "google-services.json",
        "local.properties",
        "termux.properties",
        ".termux_authinfo",
        ".netrc",
        ".npmrc",
        ".pypirc",
        ".lesshst",
        ".wget-hsts",
        ".bash_history",
        ".zsh_history",
        ".sh_history",
        ".ash_history",
        ".python_history",
        ".node_repl_history",
        ".psql_history",
        ".mysql_history"
    )

    private val sensitiveDirectorySegments = mapOf(
        ".ssh" to "SSH directory (.ssh/*)",
        ".android" to "Android ADB/keystore directory (.android/*)",
        ".gnupg" to "GPG keyring directory (.gnupg/*)",
        ".aws" to "AWS credentials directory (.aws/*)",
        ".kube" to "Kubernetes config directory (.kube/*)",
        ".docker" to "Docker credentials directory (.docker/*)"
    )

    private val sensitiveExtensions = setOf(
        "pem", "key", "p12", "pfx", "jks", "keystore"
    )

    private val ignoredDirs = setOf(
        ".git", "node_modules", "build", ".gradle", ".venv", "venv",
        "__pycache__", "target", "dist", ".termix", ".aibridge"
    )

    private val secureRandom = SecureRandom()

    fun generateNonce(): String {
        val bytes = ByteArray(4)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    internal fun normalizeRelativePath(rawPath: String): String {
        var norm = rawPath
            .replace('\\', '/')
            .trim()
            .replace(Regex("/+"), "/")
        while (norm.startsWith("./")) {
            norm = norm.removePrefix("./")
        }
        return norm.trimStart('/')
    }

    /**
     * Hardened Layer-2 sensitive file/path denylist shared by ProjectContextPacker and SftpPatchApplier.
     * Always normalizes slashes/repeated `./` and performs case-insensitive segment and filename checks.
     */
    fun checkSensitiveDenylist(relativePath: String): String? {
        val norm = normalizeRelativePath(relativePath).lowercase()
        if (norm.isEmpty()) return null

        val segments = norm.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return null
        val fileName = segments.last()

        for (seg in segments) {
            sensitiveDirectorySegments[seg]?.let { return it }
        }
        if (norm == ".docker/config.json" || norm.endsWith("/.docker/config.json")) {
            return "Docker credentials config (.docker/config.json)"
        }
        if (norm == ".kube/config" || norm.endsWith("/.kube/config")) {
            return "Kubernetes config (.kube/config)"
        }
        if (norm == ".config/gh" || norm.startsWith(".config/gh/") || norm.contains("/.config/gh/")) {
            return "GitHub CLI auth directory (.config/gh/*)"
        }
        if (norm == ".git/config" || norm.endsWith("/.git/config")) {
            return "Git credentials config (.git/config)"
        }
        if (fileName == ".env" || fileName.startsWith(".env.")) {
            return "Environment file ($fileName)"
        }
        if (fileName in sensitiveExactNames) {
            return "Sensitive config/history ($fileName)"
        }
        if (fileName.startsWith(".git-credentials")) {
            return "Git credentials store ($fileName)"
        }
        if (fileName.startsWith("id_rsa") || fileName.startsWith("id_ed25519") || fileName.startsWith("id_ecdsa")) {
            return "SSH private/identity key ($fileName)"
        }
        if (fileName.startsWith("adbkey") || fileName.contains("adbkey") ||
            (fileName.startsWith("adb.") && segments.any { it == ".android" })
        ) {
            return "Android ADB key/state ($fileName)"
        }
        val ext = fileName.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext in sensitiveExtensions) {
            return "Private key / keystore (*.$ext)"
        }
        if (fileName.contains("secret") || fileName.contains("credentials")) {
            return "Credential file ($fileName)"
        }
        if (fileName.startsWith(".") && fileName.endsWith("_history")) {
            return "Shell/REPL history ($fileName)"
        }
        return SecretRedactor.isSensitiveFilePath(norm)
    }

    fun nonCodeOrHeavyReason(relativePath: String, sizeBytes: Long = 0L): String? {
        val norm = normalizeRelativePath(relativePath).lowercase()
        val fileName = norm.substringAfterLast('/')
        if (fileName in nonCodeExactNames) {
            return "Lockfile ($fileName)"
        }
        if (nonCodeCompoundSuffixes.any { fileName.endsWith(it) }) {
            return "Minified bundle"
        }
        val ext = fileName.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext in binaryExtensions) {
            return "Binary/asset (*.$ext)"
        }
        if (ext.isNotEmpty() && ext in textNonCodeExtensions) {
            return "Sourcemap (*.$ext)"
        }
        if (sizeBytes > MAX_SELECT_ALL_BYTES) {
            val kb = (sizeBytes + 1023L) / 1024L
            return "Oversized (${kb} KB > 64 KB)"
        }
        return null
    }

    fun isBinaryOrNonCodeFile(relativePath: String): Boolean {
        return nonCodeOrHeavyReason(relativePath, sizeBytes = 0L) != null
    }

    fun selectAllEligiblePaths(
        candidates: List<ProjectCandidateFile>,
        maxCount: Int = 40
    ): Set<String> {
        return candidates.asSequence()
            .filter { candidate ->
                !candidate.isBlockedSensitive &&
                    !candidate.isExcludedFromSelectAll &&
                    checkSensitiveDenylist(candidate.relativePath) == null &&
                    nonCodeOrHeavyReason(candidate.relativePath, candidate.sizeBytes) == null
            }
            .take(maxCount)
            .map { it.relativePath }
            .toSet()
    }

    suspend fun scanProject(
        sshTransport: SshTransport,
        projectRoot: String,
        attachedBlock: SshCommandBlock? = null
    ): Result<ProjectScanResult> = withContext(Dispatchers.IO) {
        val cleanRoot = sshTransport.resolveCanonicalPath(projectRoot)
            .getOrElse { normalizeFallbackPath(projectRoot) }
        val escapedRoot = ShareToProjectHelper.shellEscapePath(cleanRoot)

        val gitCheck = sshTransport.execBackground(
            "git -C $escapedRoot rev-parse --is-inside-work-tree 2>/dev/null",
            timeoutMs = 10_000L
        ).getOrNull()
        val isGitRepo = gitCheck?.exitCode == 0 && gitCheck.stdout.trim() == "true"

        val rawPaths: List<String>
        val gitStatusShort: String
        if (isGitRepo) {
            val lsRes = sshTransport.execBackground(
                "git -C $escapedRoot ls-files --cached --others --exclude-standard -z",
                timeoutMs = 15_000L
            )
            if (lsRes.isFailure) {
                return@withContext Result.failure(
                    lsRes.exceptionOrNull() ?: IllegalStateException("git ls-files failed")
                )
            }
            val stdout = lsRes.getOrThrow().stdout
            rawPaths = stdout.split('\u0000')
                .map { normalizeRelativePath(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_FALLBACK_FILES)

            val stRes = sshTransport.execBackground(
                "git -C $escapedRoot status --short 2>/dev/null",
                timeoutMs = 10_000L
            ).getOrNull()
            gitStatusShort = stRes?.stdout?.trimEnd().orEmpty()
        } else {
            val findCmd = "cd $escapedRoot && find . -maxdepth 6 " +
                "\\( -name .git -o -name node_modules -o -name build -o -name .gradle " +
                "-o -name .venv -o -name venv -o -name __pycache__ -o -name target " +
                "-o -name dist -o -name .termix -o -name .aibridge \\) -prune " +
                "-o -type f -print 2>/dev/null"
            val findRes = sshTransport.execBackground(findCmd, timeoutMs = 15_000L)
            if (findRes.isFailure) {
                return@withContext Result.failure(
                    findRes.exceptionOrNull() ?: IllegalStateException("Project scan failed")
                )
            }
            rawPaths = findRes.getOrThrow().stdout.lineSequence()
                .map { normalizeRelativePath(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_FALLBACK_FILES)
                .toList()
            gitStatusShort = ""
        }

        // Layer 1: Read optional <projectRoot>/.aiignore
        val aiIgnorePath = "${cleanRoot.trimEnd('/')}/.aiignore"
        val aiIgnoreRules = sshTransport.readFileBytes(aiIgnorePath, maxBytes = 65_536)
            .getOrNull()
            ?.toString(Charsets.UTF_8)
            ?.let(::parseAiIgnoreRules)
            ?: emptyList()

        val mentionedFiles = extractMentionedRelativePaths(cleanRoot, attachedBlock)

        val visiblePaths = rawPaths
            .asSequence()
            .filterNot { path -> hasIgnoredDirectorySegment(path) }
            .filterNot { path -> isBinaryExtension(path) }
            .filterNot { path -> matchesAiIgnore(path, aiIgnoreRules) }
            .sorted()
            .toList()

        val sizeByPath = fetchFileSizesBestEffort(
            sshTransport = sshTransport,
            escapedRoot = escapedRoot,
            relativePaths = visiblePaths.filter { checkSensitiveDenylist(it) == null }
        )

        val candidates = visiblePaths
            .map { rel ->
                val sensitiveReason = checkSensitiveDenylist(rel)
                val sizeBytes = sizeByPath[rel] ?: 0L
                val exclusionReason = if (sensitiveReason == null) {
                    nonCodeOrHeavyReason(rel, sizeBytes)
                } else null
                val mentioned = mentionedFiles.any { m ->
                    rel == m || rel.endsWith("/$m") || m.endsWith("/$rel")
                }
                ProjectCandidateFile(
                    relativePath = rel,
                    sizeBytes = sizeBytes,
                    isBlockedSensitive = sensitiveReason != null,
                    sensitiveReason = sensitiveReason,
                    isMentionedInError = mentioned,
                    isExcludedFromSelectAll = exclusionReason != null,
                    exclusionReason = exclusionReason
                )
            }
            .sortedWith(
                compareByDescending<ProjectCandidateFile> { it.isMentionedInError }
                    .thenBy { it.isBlockedSensitive }
                    .thenBy { it.isExcludedFromSelectAll }
                    .thenBy { it.relativePath }
            )

        Result.success(
            ProjectScanResult(
                projectRoot = cleanRoot,
                isGitRepo = isGitRepo,
                gitStatusShort = gitStatusShort,
                candidateFiles = candidates,
                aiIgnoreRulesCount = aiIgnoreRules.size
            )
        )
    }

    private suspend fun fetchFileSizesBestEffort(
        sshTransport: SshTransport,
        escapedRoot: String,
        relativePaths: List<String>
    ): Map<String, Long> {
        if (relativePaths.isEmpty()) return emptyMap()
        val result = hashMapOf<String, Long>()
        for (chunk in relativePaths.chunked(120)) {
            val args = chunk.joinToString(" ") { ShareToProjectHelper.shellEscapePath(it) }
            val out = sshTransport.execBackground(
                "cd $escapedRoot && stat -c '%s\t%n' -- $args 2>/dev/null",
                timeoutMs = 8_000L
            ).getOrNull()?.stdout.orEmpty()
            if (out.isBlank()) break
            out.lineSequence().forEach { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) {
                    val size = line.substring(0, tab).trim().toLongOrNull()
                    val path = normalizeRelativePath(line.substring(tab + 1))
                    if (size != null && path.isNotEmpty()) {
                        result[path] = size
                    }
                }
            }
        }
        return result
    }

    suspend fun packContext(
        sshTransport: SshTransport,
        projectRoot: String,
        selectedRelativePaths: List<String>,
        taskInstruction: String,
        attachedBlock: SshCommandBlock? = null,
        includeGitDiff: Boolean = false,
        gitStatusShort: String = "",
        allTreePaths: List<String> = emptyList(),
        existingNonce: String? = null,
        maxPromptChars: Int = MAX_PROMPT_CHARS
    ): Result<PackedAiBundle> = withContext(Dispatchers.IO) {
        val cleanRoot = sshTransport.resolveCanonicalPath(projectRoot)
            .getOrElse { normalizeFallbackPath(projectRoot) }
        val escapedRoot = ShareToProjectHelper.shellEscapePath(cleanRoot)
        val nonce = existingNonce?.takeIf { it.isNotBlank() } ?: generateNonce()

        data class PackedEntry(
            val relativePath: String,
            val rawByteSize: Int,
            val redactedBody: String
        )

        val snapshots = linkedMapOf<String, PackedFileSnapshot>()
        val packedEntries = mutableListOf<PackedEntry>()
        val skippedFiles = mutableListOf<String>()
        var totalRedactions = 0

        for (rawRel in selectedRelativePaths.distinct()) {
            val rawNormalized = rawRel.replace('\\', '/').trim()
            if (rawNormalized.contains("..")) {
                skippedFiles.add("$rawRel (invalid path)")
                continue
            }
            val rel = normalizeRelativePath(rawNormalized)
            if (rel.isEmpty() || rel.split('/').any { it == ".." || it == "." || it.isEmpty() }) {
                skippedFiles.add("$rawRel (invalid path)")
                continue
            }
            val sensitiveReason = checkSensitiveDenylist(rel)
            if (sensitiveReason != null) {
                skippedFiles.add("$rel (blocked: $sensitiveReason)")
                continue
            }

            val fullPath = "${cleanRoot.trimEnd('/')}/$rel"
            val bytesResult = sshTransport.readFileBytes(fullPath, maxBytes = MAX_FILE_BYTES)
            if (bytesResult.isFailure) {
                skippedFiles.add("$rel (${bytesResult.exceptionOrNull()?.message ?: "read error"})")
                continue
            }
            val rawBytes = bytesResult.getOrThrow()
            if (looksBinary(rawBytes)) {
                skippedFiles.add("$rel (binary content)")
                continue
            }

            val stat = sshTransport.statFile(fullPath).getOrNull()
            val perms = stat?.permissions ?: 0b110_100_100 // 0644
            val rawText = rawBytes.toString(Charsets.UTF_8)
            val lineEnding = if (rawText.contains("\r\n")) LineEndingStyle.CRLF else LineEndingStyle.LF
            val trailingNl = rawText.endsWith("\n")

            snapshots[rel] = PackedFileSnapshot(
                relativePath = rel,
                sha256 = sha256Hex(rawBytes),
                byteLength = rawBytes.size.toLong(),
                lineEnding = lineEnding,
                permissions = perms,
                trailingNewline = trailingNl
            )

            val redacted = SecretRedactor.redact(rawText)
            totalRedactions += redacted.redactionCount
            packedEntries.add(
                PackedEntry(
                    relativePath = rel,
                    rawByteSize = rawBytes.size,
                    redactedBody = redacted.redactedText.trimEnd('\r', '\n')
                )
            )
        }

        val redactedGitStatus = if (gitStatusShort.isNotBlank()) {
            val r = SecretRedactor.redact(gitStatusShort)
            totalRedactions += r.redactionCount
            r.redactedText
        } else ""

        val redactedGitDiff = if (includeGitDiff) {
            val diffOut = sshTransport.execBackground(
                "git -C $escapedRoot diff 2>/dev/null",
                timeoutMs = 10_000L
            ).getOrNull()?.stdout.orEmpty()
            if (diffOut.isNotBlank()) {
                val clipped = diffOut.take(32_000)
                val r = SecretRedactor.redact(clipped)
                totalRedactions += r.redactionCount
                r.redactedText
            } else ""
        } else ""

        val redactedBlockText = if (attachedBlock != null) {
            val tail = attachedBlock.plainText.lines().takeLast(120).joinToString("\n")
            val rawErr = buildString {
                appendLine("Command: ${attachedBlock.command}")
                appendLine("Working Dir: ${attachedBlock.workingDir}")
                appendLine("Exit Code: ${attachedBlock.exitCode} (${attachedBlock.durationMs}ms)")
                if (attachedBlock.problems.isNotEmpty()) {
                    appendLine("Parsed Problem Locations:")
                    attachedBlock.problems.forEach { appendLine("- ${it.locationLabel}: ${it.message}") }
                }
                appendLine("Output Tail:")
                appendLine(tail)
            }
            val r = SecretRedactor.redact(rawErr)
            totalRedactions += r.redactionCount
            r.redactedText
        } else ""

        val cleanTask = SecretRedactor.redact(taskInstruction.trim()).also {
            totalRedactions += it.redactionCount
        }.redactedText

        val treeSection = if (allTreePaths.isNotEmpty()) {
            val visible = allTreePaths.take(MAX_TREE_LINES)
            val suffix = if (allTreePaths.size > MAX_TREE_LINES) {
                "\n... (+${allTreePaths.size - MAX_TREE_LINES} more files)"
            } else ""
            visible.joinToString("\n") + suffix
        } else {
            snapshots.keys.joinToString("\n")
        }

        // Reserve exact budget for header, task, attached block, tree, git sections, and trailing output contract FIRST.
        val fixedPrefix = buildString {
            appendLine("# TermiX AI Bridge Context Pack")
            appendLine("Project Root: $cleanRoot")
            appendLine("Session Nonce: $nonce")
            appendLine()
            if (cleanTask.isNotBlank()) {
                appendLine("## Task")
                appendLine(cleanTask)
                appendLine()
            }
            if (redactedBlockText.isNotBlank()) {
                appendLine("## Attached Terminal / Test Result")
                appendLine("```text")
                appendLine(redactedBlockText.trimEnd())
                appendLine("```")
                appendLine()
            }
            if (treeSection.isNotBlank()) {
                appendLine("## Project Structure")
                appendLine("```text")
                appendLine(treeSection.trimEnd())
                appendLine("```")
                appendLine()
            }
            if (redactedGitStatus.isNotBlank()) {
                appendLine("## Git Status")
                appendLine("```text")
                appendLine(redactedGitStatus.trimEnd())
                appendLine("```")
                appendLine()
            }
            if (redactedGitDiff.isNotBlank()) {
                appendLine("## Working Tree Diff")
                appendLine("```diff")
                appendLine(redactedGitDiff.trimEnd())
                appendLine("```")
                appendLine()
            }
        }

        val contractFooter = buildString {
            appendLine("## STRICT OUTPUT CONTRACT (READ CAREFULLY)")
            appendLine("Reply ONLY with a single fenced code block starting with the exact header line:")
            appendLine("````text")
            appendLine("@@termix-bridge v1 session=$nonce")
            appendLine("FILE: relative/path/to/existing_file.ext")
            appendLine("<<<<<<< SEARCH")
            appendLine("<exact contiguous lines from the file above>")
            appendLine("=======")
            appendLine("<replacement lines>")
            appendLine(">>>>>>> REPLACE")
            appendLine("CREATE_FILE: relative/path/to/new_file.ext")
            appendLine("<<<<<<< SEARCH")
            appendLine("=======")
            appendLine("<full new file content>")
            appendLine(">>>>>>> REPLACE")
            appendLine("TEST: <optional single-line test command to verify>")
            appendLine("````")
            appendLine("Rules:")
            appendLine("- Keep `session=$nonce` verbatim on line 1 inside the code block.")
            appendLine("- Every `SEARCH` block for an existing file MUST match an exact unique section verbatim.")
            appendLine("- Never modify files outside the project root.")
        }

        val filesSectionText = if (packedEntries.isEmpty()) {
            ""
        } else {
            val sectionHeader = "## Selected Source Files (${packedEntries.size})\n"
            val headersPerFile = packedEntries.map { entry ->
                "--- FILE: ${entry.relativePath} (${entry.rawByteSize} B) ---\n"
            }
            val wrapperOverhead = sectionHeader.length + headersPerFile.sumOf { it.length + 2 }
            val remainingForBodies = (maxPromptChars - fixedPrefix.length - contractFooter.length - wrapperOverhead)
                .coerceAtLeast(0)

            val totalBodyChars = packedEntries.sumOf { it.redactedBody.length }
            val bodyAllocations = IntArray(packedEntries.size) { idx ->
                packedEntries[idx].redactedBody.length
            }
            if (totalBodyChars > remainingForBodies) {
                val sortedByLen = packedEntries.indices.sortedBy { packedEntries[it].redactedBody.length }
                var budgetLeft = remainingForBodies
                for ((pos, idx) in sortedByLen.withIndex()) {
                    val filesLeft = sortedByLen.size - pos
                    val fairShare = budgetLeft / filesLeft
                    val take = minOf(packedEntries[idx].redactedBody.length, fairShare)
                    bodyAllocations[idx] = take
                    budgetLeft -= take
                }
            }

            buildString {
                append(sectionHeader)
                packedEntries.forEachIndexed { idx, entry ->
                    append(headersPerFile[idx])
                    val body = entry.redactedBody
                    val allowed = bodyAllocations[idx]
                    if (body.length <= allowed) {
                        appendLine(body)
                    } else {
                        val approxMarkerLen = 84
                        val keepChars = (allowed - approxMarkerLen).coerceAtLeast(0)
                        val keptPrefix = body.take(keepChars).trimEnd('\r', '\n')
                        val omittedBytes = body.substring(keptPrefix.length).toByteArray(Charsets.UTF_8).size
                        append(keptPrefix)
                        append("\n... [TRUNCATED: $omittedBytes bytes omitted to preserve bridge contract] ...\n")
                        appendLine()
                    }
                    appendLine()
                }
            }
        }

        val promptText = fixedPrefix + filesSectionText + contractFooter

        val session = AiBridgeSession(
            nonce = nonce,
            projectRoot = cleanRoot,
            createdAtEpochMs = System.currentTimeMillis(),
            fileSnapshots = snapshots,
            redactionCount = totalRedactions
        )
        val utf8Bytes = promptText.toByteArray(Charsets.UTF_8).size
        val estimatedTokens = (promptText.length + 3) / 4

        Result.success(
            PackedAiBundle(
                session = session,
                promptText = promptText,
                utf8Bytes = utf8Bytes,
                estimatedTokens = estimatedTokens,
                packedFileCount = snapshots.size,
                skippedFiles = skippedFiles,
                totalRedactions = totalRedactions
            )
        )
    }

    internal fun parseAiIgnoreRules(content: String): List<Regex> {
        return content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { rule ->
                runCatching { globToRegex(rule.trimStart('/')) }.getOrNull()
            }
            .toList()
    }

    internal fun matchesAiIgnore(relativePath: String, rules: List<Regex>): Boolean {
        val norm = relativePath.replace('\\', '/').trimStart('/')
        return rules.any { it.containsMatchIn(norm) }
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        val clean = glob.trimEnd('/')
        if (!clean.contains('/')) {
            sb.append("""(^|/)""")
        } else {
            sb.append("^")
        }
        var i = 0
        while (i < clean.length) {
            val c = clean[i]
            when {
                c == '*' && i + 1 < clean.length && clean[i + 1] == '*' -> {
                    sb.append(".*")
                    i += 2
                    if (i < clean.length && clean[i] == '/') i++
                }
                c == '*' -> {
                    sb.append("[^/]*")
                    i++
                }
                c == '?' -> {
                    sb.append("[^/]")
                    i++
                }
                c in ".+()|^$\\[]{}" -> {
                    sb.append('\\').append(c)
                    i++
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        if (glob.endsWith("/")) {
            sb.append("""(/|$)""")
        } else {
            sb.append("""($|/)""")
        }
        return Regex(sb.toString())
    }

    private fun hasIgnoredDirectorySegment(relativePath: String): Boolean {
        val segments = relativePath.split('/').filter { it.isNotEmpty() }
        // Check parent segments (everything before filename) plus exact dir matches
        return segments.dropLast(1).any { it in ignoredDirs }
    }

    private fun isBinaryExtension(relativePath: String): Boolean {
        val ext = relativePath.substringAfterLast('.', "").lowercase()
        return ext.isNotEmpty() && ext in binaryExtensions
    }

    private fun looksBinary(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 4096)
        for (i in 0 until sampleLen) {
            if (bytes[i].toInt() == 0) return true
        }
        return false
    }

    private fun normalizeFallbackPath(path: String): String {
        val trimmed = path.trim()
        if (trimmed == "~") return Osc133StreamTap.DEFAULT_TERMUX_HOME
        if (trimmed.startsWith("~/")) {
            return "${Osc133StreamTap.DEFAULT_TERMUX_HOME}/${trimmed.removePrefix("~/")}"
        }
        return trimmed.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
    }

    private fun extractMentionedRelativePaths(
        cleanRoot: String,
        block: SshCommandBlock?
    ): Set<String> {
        if (block == null) return emptySet()
        val out = linkedSetOf<String>()
        val rootPrefix = cleanRoot.trimEnd('/') + "/"
        block.problems.forEach { p ->
            val fp = p.filePath.replace('\\', '/').trim()
            val rel = if (fp.startsWith(rootPrefix)) fp.removePrefix(rootPrefix) else fp.removePrefix("./")
            if (rel.isNotEmpty()) out.add(rel)
        }
        val pathRegex = Regex("""([A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)+(?:\.[A-Za-z0-9]{1,10})?)""")
        pathRegex.findAll(block.plainText).forEach { m ->
            val candidate = m.groupValues[1].removePrefix("./")
            if (candidate.startsWith(rootPrefix.removePrefix("/"))) return@forEach
            if (!candidate.startsWith("http")) out.add(candidate)
        }
        return out
    }
}
