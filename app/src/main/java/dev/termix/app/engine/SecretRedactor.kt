package dev.termix.app.engine

import kotlin.math.log2

data class RedactionResult(
    val redactedText: String,
    val redactionCount: Int
)

/**
 * 3-layer secret redactor:
 * - Regex matchers (PEM, Bearer, sk-/ghp_/github_pat_/AIza/AKIA/xox*, KEY=VALUE)
 * - Shannon high-entropy scanner (>= 4.2 on >= 24 char assignment/header tokens)
 * - Layer-2 sensitive file denylist helper
 */
object SecretRedactor {

    private const val MASK = "[REDACTED]"
    private const val MIN_ENTROPY_BITS = 4.2
    private const val MIN_ENTROPY_TOKEN_LEN = 24

    private val pemBlockRegex = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"""
    )
    private val authBearerRegex = Regex(
        """(?i)(Authorization\s*:\s*Bearer\s+)([^\s,;]+)"""
    )
    private val standaloneBearerRegex = Regex(
        """(?i)\b(Bearer\s+)([A-Za-z0-9._~+/=-]{16,})"""
    )
    private val tokenPrefixRegex = Regex(
        """\b(?:sk-[A-Za-z0-9_-]{12,}|ghp_[A-Za-z0-9]{16,}|github_pat_[A-Za-z0-9_]{16,}|AIza[0-9A-Za-z_-]{20,}|AKIA[0-9A-Z]{12,}|xox[baprs]-[A-Za-z0-9-]{10,})\b"""
    )
    private val envAssignRegex = Regex(
        """(?i)\b([A-Z0-9_]*(?:TOKEN|SECRET|PASSWORD|PASSWD|API_KEY|ACCESS_KEY|PRIVATE_KEY|AUTH_KEY|CLIENT_SECRET)[A-Z0-9_]*\s*=\s*)("[^"]*"|'[^']*'|[^\s"']+)"""
    )
    private val headerOrAssignTokenRegex = Regex(
        """(?i)((?:[A-Za-z0-9_.-]{2,64})\s*[:=]\s*["']?)([^\s"';,]{24,})(["']?)"""
    )

    private val sensitiveExactNames = setOf(
        ".env",
        "google-services.json",
        "local.properties",
        "termux.properties",
        ".termux_authinfo",
        ".netrc",
        ".npmrc",
        ".pypirc",
        ".lesshst"
    )

    private val sensitiveDirectories = mapOf(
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

    fun isSensitiveFilePath(relativePath: String): String? {
        val norm = relativePath
            .replace('\\', '/')
            .trim()
            .trimStart('/')
            .lowercase()
        if (norm.isEmpty()) return null

        val segments = norm.split('/').filter { it.isNotEmpty() }
        val fileName = segments.lastOrNull() ?: return null

        for (seg in segments) {
            sensitiveDirectories[seg]?.let { return it }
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
            return "Sensitive config ($fileName)"
        }
        if (fileName.startsWith(".git-credentials")) {
            return "Git credentials store ($fileName)"
        }
        if (fileName.startsWith("id_rsa") || fileName.startsWith("id_ed25519") || fileName.startsWith("id_ecdsa")) {
            return "SSH private/identity key ($fileName)"
        }
        if (fileName.contains("adbkey")) {
            return "ADB private/public key ($fileName)"
        }
        val ext = fileName.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext in sensitiveExtensions) {
            return "Private key / keystore (*.$ext)"
        }
        if (fileName.contains("secret") || fileName.contains("credentials")) {
            return "Credential file ($fileName)"
        }
        if (fileName.startsWith(".") && fileName.endsWith("_history")) {
            return "Shell/command history ($fileName)"
        }
        return null
    }

    fun redact(input: String): RedactionResult {
        if (input.isEmpty()) return RedactionResult("", 0)
        var text = input
        var count = 0

        text = pemBlockRegex.replace(text) {
            count++
            "[REDACTED_PRIVATE_KEY]"
        }
        text = authBearerRegex.replace(text) { m ->
            count++
            "${m.groupValues[1]}$MASK"
        }
        text = standaloneBearerRegex.replace(text) { m ->
            if (m.groupValues[2] == MASK) m.value
            else {
                count++
                "${m.groupValues[1]}$MASK"
            }
        }
        text = tokenPrefixRegex.replace(text) {
            count++
            MASK
        }
        text = envAssignRegex.replace(text) { m ->
            val keyPart = m.groupValues[1].substringBefore('=').trim().uppercase()
            val v = m.groupValues[2]
            val unquoted = v.trim().removeSurrounding("\"").removeSurrounding("'")
            val isBenignKey = keyPart == "MAX_TOKENS" ||
                keyPart.endsWith("_TOKENS") ||
                keyPart.endsWith("_COUNT") ||
                keyPart.endsWith("_LIMIT") ||
                keyPart.endsWith("_LENGTH") ||
                keyPart.endsWith("_SIZE") ||
                keyPart.endsWith("_ENABLED")
            val isBenignValue = unquoted.isEmpty() ||
                unquoted.equals("none", ignoreCase = true) ||
                unquoted.equals("null", ignoreCase = true) ||
                unquoted.equals("nil", ignoreCase = true) ||
                unquoted.equals("undefined", ignoreCase = true) ||
                unquoted.equals("true", ignoreCase = true) ||
                unquoted.equals("false", ignoreCase = true) ||
                unquoted == "{}" ||
                unquoted == "[]" ||
                unquoted.all { it.isDigit() } ||
                unquoted.startsWith("[REDACTED") ||
                unquoted.startsWith("\$") ||
                (unquoted.startsWith("<") && unquoted.endsWith(">"))
            if (isBenignKey || isBenignValue) {
                m.value
            } else {
                count++
                "${m.groupValues[1]}$MASK"
            }
        }
        text = headerOrAssignTokenRegex.replace(text) { m ->
            val prefix = m.groupValues[1]
            val candidate = m.groupValues[2]
            val suffix = m.groupValues[3]
            if (shouldRedactHighEntropyToken(candidate)) {
                count++
                "$prefix$MASK$suffix"
            } else {
                m.value
            }
        }

        return RedactionResult(redactedText = text, redactionCount = count)
    }

    internal fun shouldRedactHighEntropyToken(token: String): Boolean {
        if (token.length < MIN_ENTROPY_TOKEN_LEN) return false
        if (token.contains(MASK)) return false

        // Skip URLs and filesystem paths to minimize false positives
        val lower = token.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) return false
        if (token.startsWith("/") || token.startsWith("./") || token.startsWith("../") || token.startsWith("~/")) {
            return false
        }
        val slashCount = token.count { it == '/' }
        if (slashCount >= 3 && !token.contains('=') && !token.contains('+')) {
            return false
        }

        val hasUpper = token.any { it in 'A'..'Z' }
        val hasLower = token.any { it in 'a'..'z' }
        val hasDigit = token.any { it in '0'..'9' }
        val hasSymbol = token.any { !it.isLetterOrDigit() }

        val mixedCaseAndDigitOrSymbol = hasUpper && hasLower && (hasDigit || hasSymbol)
        val hexLikeHighEntropy = token.length >= 32 && hasDigit && (hasUpper || hasLower) && token.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F'
        }
        if (!mixedCaseAndDigitOrSymbol && !hexLikeHighEntropy) return false

        return shannonEntropyBitsPerChar(token) >= MIN_ENTROPY_BITS
    }

    internal fun shannonEntropyBitsPerChar(s: String): Double {
        if (s.isEmpty()) return 0.0
        val counts = HashMap<Char, Int>()
        for (ch in s) {
            counts[ch] = (counts[ch] ?: 0) + 1
        }
        val len = s.length.toDouble()
        var entropy = 0.0
        for (freq in counts.values) {
            val p = freq / len
            entropy -= p * log2(p)
        }
        return entropy
    }
}

