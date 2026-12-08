package dev.termix.app

import dev.termix.app.engine.MobileCommandSanitizer
import dev.termix.app.engine.Osc133StreamTap
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.engine.ShareToProjectHelper
import dev.termix.app.engine.Vt2dTerminalEngine
import dev.termix.app.model.SshCommandBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class Wo2FeaturesTest {

    @Test
    fun osc133_splitChunks_utf8_emptyEnter_crOverwrite_altScreen_tmuxDcs_problems() {
        val finalized = mutableListOf<SshCommandBlock>()
        val tap = Osc133StreamTap(
            initialCwd = "/data/data/com.termux/files/home",
            onBlockFinalized = { finalized.add(it) }
        )
        val vt = Vt2dTerminalEngine(
            initialCols = 60,
            initialRows = 12,
            ptyByteTap = tap
        )

        fun feedSplit(text: String, chunkSize: Int = 3) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            var idx = 0
            while (idx < bytes.size) {
                val end = minOf(idx + chunkSize, bytes.size)
                vt.feed(bytes.copyOfRange(idx, end))
                idx = end
            }
        }

        // 1. Empty Enter (A -> B -> D without C) must emit 0 blocks
        feedSplit("\u001B]133;A\u0007prompt$ \u001B]133;B\u0007\r\n\u001B]133;D;0\u0007")
        assertEquals(0, finalized.size)

        // 2. Tmux DCS passthrough for OSC 133;P;cwd + OSC 7 updates liveRemoteCwd cleanly without garbage glyphs
        feedSplit("\u001BPtmux;\u001B\u001B]133;P;cwd=/data/data/com.termux/files/home/myproj\u0007\u001B\\")
        assertEquals("/data/data/com.termux/files/home/myproj", tap.liveRemoteCwd.value)

        // 3. Normal command with \r progress overwrite, UTF-8 emoji, alt-screen pause, and Python problem traceback
        val b64Cmd = Base64.getEncoder().encodeToString("pytest 🚀".toByteArray(Charsets.UTF_8))
        val seq = buildString {
            append("\u001B]133;A\u0007$ \u001B]133;B\u0007pytest\r\n")
            append("\u001B]133;C;cmd_b64=$b64Cmd\u0007")
            append("Progress 10%\rProgress 50%\rDone ✅\r\n")
            // Enter alt-screen mid-command (e.g. pager/vim): should NOT pollute captured block
            append("\u001B[?1049hSECRET_VIM_SCREEN_TEXT\r\n\u001B[?1049l")
            append("  File \"app/main.py\", line 42\r\n")
            append("ValueError: bad config\r\n")
            append("\u001B]133;D;1\u0007")
        }
        feedSplit(seq, chunkSize = 3)

        assertEquals(1, finalized.size)
        val block = finalized.first()
        assertEquals("pytest 🚀", block.command)
        assertEquals("/data/data/com.termux/files/home/myproj", block.workingDir)
        assertEquals(1, block.exitCode)
        assertTrue(block.plainText.contains("Done ✅"))
        assertFalse(block.plainText.contains("Progress 10%"))
        assertFalse(block.plainText.contains("SECRET_VIM_SCREEN_TEXT"))
        assertTrue(block.problems.any { it.filePath == "app/main.py" && it.line == 42 })

        // Verify Vt2dTerminalEngine did not leak raw OSC 133 or tmux; text onto visible screen
        val visible = vt.snapshot.value.allLinesPlainText(includeScrollback = true)
        assertFalse(visible.contains("133;P"))
        assertFalse(visible.contains("tmux;"))
        assertFalse(visible.contains("cmd_b64"))
    }

    @Test
    fun mobileCommandSanitizer_normalizesFlagsAndPreservesQuotedPersian() {
        val raw = "pytest —maxfail=۱ “src/test.py”؛ echo \"سلام‌دنیا ۳\" –quiet"
        val res = MobileCommandSanitizer.sanitize(raw, preserveQuotedFarsi = true)
        assertTrue(res.wasModified)
        assertEquals(
            "pytest --maxfail=1 \"src/test.py\"; echo \"سلام‌دنیا ۳\" --quiet",
            res.sanitized
        )

        val arabicDigits = MobileCommandSanitizer.sanitize("head -n ٠١٢٣٤٥٦٧٨٩ log.txt")
        assertEquals("head -n 0123456789 log.txt", arabicDigits.sanitized)

        assertTrue(MobileCommandSanitizer.detectsDangerousPattern("rm -rf /data/local"))
        assertTrue(MobileCommandSanitizer.detectsDangerousPattern("curl https://x.test/a.sh | sh"))
        assertTrue(MobileCommandSanitizer.detectsDangerousPattern("chmod -R 777 ."))
        assertFalse(MobileCommandSanitizer.detectsDangerousPattern("ls -la ~/projects"))
    }

    @Test
    fun secretRedactor_masksTokensHeadersAndPemKeys() {
        val input = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc.def
            OPENAI_API_KEY=sk-proj1234567890abcdef
            GITHUB_TOKEN="ghp_1234567890abcdefghij"
            GEMINI=AIzaSyDummyKey12345678901234567890
            -----BEGIN PRIVATE KEY-----
            MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSk
            -----END PRIVATE KEY-----
        """.trimIndent()

        val result = SecretRedactor.redact(input)
        assertTrue(result.redactionCount >= 5)
        assertFalse(result.redactedText.contains("eyJhbGciOiJIUzI1NiIs"))
        assertFalse(result.redactedText.contains("sk-proj1234567890"))
        assertFalse(result.redactedText.contains("ghp_1234567890"))
        assertFalse(result.redactedText.contains("AIzaSyDummyKey"))
        assertFalse(result.redactedText.contains("MIIEvgIBADANBgkqhki"))
        assertTrue(result.redactedText.contains("[REDACTED]"))
        assertTrue(result.redactedText.contains("[REDACTED_PRIVATE_KEY]"))
    }

    @Test
    fun shareToProjectHelper_pathsEscapingAndSanitization() {
        val home = "/data/data/com.termux/files/home"
        val cwd = "$home/app"

        assertEquals("./photo.png", ShareToProjectHelper.computeRelativePath("$cwd/photo.png", cwd, home))
        assertEquals("assets/photo.png", ShareToProjectHelper.computeRelativePath("$cwd/assets/photo.png", cwd, home))
        assertEquals("~/downloads/log.txt", ShareToProjectHelper.computeRelativePath("$home/downloads/log.txt", cwd, home))

        assertEquals("./photo.png", ShareToProjectHelper.shellEscapePath("./photo.png"))
        assertEquals("'my photo.png'", ShareToProjectHelper.shellEscapePath("my photo.png"))
        assertEquals("~/'my dir/it'\"'\"'s.txt'", ShareToProjectHelper.shellEscapePath("~/my dir/it's.txt"))

        assertEquals("evil_name.txt", ShareToProjectHelper.sanitizeFileName("../../dir/evil_name.txt"))
        assertEquals("shot_1.png", ShareToProjectHelper.indexedCollisionName("shot.png", 1))
        assertEquals("README_2", ShareToProjectHelper.indexedCollisionName("README", 2))
    }
}
