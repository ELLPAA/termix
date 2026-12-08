package dev.termix.app

import dev.termix.app.engine.MobileCommandSanitizer
import dev.termix.app.engine.ProjectContextPacker
import dev.termix.app.engine.RemotePatchFs
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.engine.SftpPatchApplier
import dev.termix.app.engine.ShellIntegrationManager
import dev.termix.app.engine.TermixBridgeParser
import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.DiffLineKind
import dev.termix.app.model.LineEndingStyle
import dev.termix.app.model.NonceValidationStatus
import dev.termix.app.model.PackedFileSnapshot
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.RemoteFileEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wo3AiBridgeTest {

    private class FakeRemotePatchFs(
        private val projectRoot: String = "/data/data/com.termux/files/home/app"
    ) : RemotePatchFs {
        data class Entry(
            var bytes: ByteArray,
            var permissions: Int = 0b110_100_100
        )

        val files = linkedMapOf<String, Entry>()
        val symlinks = linkedMapOf<String, String>()
        val dirs = linkedSetOf<String>(projectRoot)

        override suspend fun resolveCanonicalPath(remotePath: String): Result<String> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            val mapped = symlinks[clean] ?: clean
            return Result.success(mapped)
        }

        override suspend fun statFile(remotePath: String): Result<RemoteFileEntry?> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            val entry = files[clean] ?: return Result.success(null)
            return Result.success(
                RemoteFileEntry(
                    name = clean.substringAfterLast('/'),
                    path = clean,
                    isDirectory = false,
                    sizeBytes = entry.bytes.size.toLong(),
                    permissions = entry.permissions,
                    modifiedEpochSec = 1_700_000_000L
                )
            )
        }

        override suspend fun readFileBytes(remotePath: String, maxBytes: Int): Result<ByteArray> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            val entry = files[clean]
                ?: return Result.failure(IllegalStateException("No such file: $clean"))
            return Result.success(entry.bytes)
        }

        override suspend fun mkdirs(remoteDir: String): Result<Unit> {
            dirs.add(remoteDir.trimEnd('/'))
            return Result.success(Unit)
        }

        override suspend fun writeFileAtomic(
            remotePath: String,
            bytes: ByteArray,
            preserveMode: Boolean,
            explicitMode: Int?
        ): Result<Unit> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            val existingMode = files[clean]?.permissions
            val targetMode = when {
                explicitMode != null -> explicitMode
                preserveMode && existingMode != null -> existingMode
                else -> 0b110_100_100
            }
            files[clean] = Entry(bytes = bytes.copyOf(), permissions = targetMode)
            return Result.success(Unit)
        }

        override suspend fun deleteFile(remotePath: String): Result<Unit> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            files.remove(clean)
            return Result.success(Unit)
        }
    }

    @Test
    fun zshHookScript_usesAnsiCEscapeQuotingForOsc133B() {
        val script = ShellIntegrationManager.buildHookScript()
        assertTrue(script.contains("__TERMIX_Z_B_TAG=\$'%{\\033Ptmux;\\033\\033]133;B\\007\\033\\\\%}'"))
        assertTrue(script.contains("__TERMIX_Z_B_TAG=\$'%{\\033]133;B\\007%}'"))
    }

    @Test
    fun secretRedactor_threeLayerFiltering_blocksSensitiveFilesAndRedactsHighEntropyWithoutPathFalsePositives() {
        // Layer 2 sensitive file denylist
        assertNotNull(SecretRedactor.isSensitiveFilePath(".env"))
        assertNotNull(SecretRedactor.isSensitiveFilePath("config/.env.production"))
        assertNotNull(SecretRedactor.isSensitiveFilePath("keys/server.pem"))
        assertNotNull(SecretRedactor.isSensitiveFilePath(".ssh/id_ed25519"))
        assertNotNull(SecretRedactor.isSensitiveFilePath(".git/config"))
        assertNotNull(SecretRedactor.isSensitiveFilePath("app/google-services.json"))
        assertNotNull(SecretRedactor.isSensitiveFilePath("termux.properties"))
        assertNull(SecretRedactor.isSensitiveFilePath("src/main/Main.kt"))

        // Layer 3 regex + Shannon high-entropy token redaction
        val sample = """
            API_TOKEN=ghp_AbCdEfGhIjKlMnOpQrStUvWxYz123456
            Authorization: Bearer super.secret.jwt_token_value_12345
            custom_header_x: "aB9${'$'}kL2!mN7@pQ4#rS8*tU1&vW6^xY3zZ"
            endpoint_url=https://api.example.com/v2/repositories/my_org/my_project
            src_dir=/data/data/com.termux/files/home/workspace/android_app/src
        """.trimIndent()
        val redacted = SecretRedactor.redact(sample)
        assertTrue(redacted.redactionCount >= 3)
        assertFalse(redacted.redactedText.contains("ghp_AbCdEfGhIjKlMnOpQrStUvWxYz123456"))
        assertFalse(redacted.redactedText.contains("super.secret.jwt_token_value_12345"))
        assertFalse(redacted.redactedText.contains("mN7@pQ4#rS8"))
        // URLs & paths preserved cleanly
        assertTrue(redacted.redactedText.contains("https://api.example.com/v2/repositories/my_org/my_project"))
        assertTrue(redacted.redactedText.contains("/data/data/com.termux/files/home/workspace/android_app/src"))
    }

    @Test
    fun aiIgnoreRules_filterIgnoredPaths() {
        val rules = ProjectContextPacker.parseAiIgnoreRules(
            """
            # Ignore local artifacts
            *.log
            secrets_dump/
            config/local_*.json
            """.trimIndent()
        )
        assertTrue(ProjectContextPacker.matchesAiIgnore("debug.log", rules))
        assertTrue(ProjectContextPacker.matchesAiIgnore("logs/server.log", rules))
        assertTrue(ProjectContextPacker.matchesAiIgnore("secrets_dump/keys.txt", rules))
        assertTrue(ProjectContextPacker.matchesAiIgnore("config/local_dev.json", rules))
        assertFalse(ProjectContextPacker.matchesAiIgnore("src/App.kt", rules))
    }

    @Test
    fun bridgeParser_chatResilient_handlesProseMarkdownFencesAliasAndNonce() {
        val aiReply = """
            Sure! Here is the fix you asked for:

            ````markdown
            ### @@aibridge v1 session=deadbeef
            FILE: src/calc.py
            <<<<<<< SEARCH
            def add(a, b):
                return a - b
            =======
            def add(a, b):
                return a + b
            >>>>>>> REPLACE
            CREATE_FILE: tests/test_calc.py
            <<<<<<< SEARCH
            =======
            ```python
            def test_add():
                assert True
            ```
            >>>>>>> REPLACE
            TEST: pytest -q
            ````

            Let me know if pytest passes!
        """.trimIndent()

        val parsed = TermixBridgeParser.parse(aiReply, activeSessionNonce = "deadbeef")
        assertTrue(parsed.isValidHeader)
        assertTrue(parsed.nonceStatus is NonceValidationStatus.Matched)
        assertEquals(2, parsed.patches.size)
        assertEquals("src/calc.py", parsed.patches[0].relativePath)
        assertFalse(parsed.patches[0].isCreateFile)
        assertEquals(1, parsed.patches[0].hunks.size)
        assertEquals("tests/test_calc.py", parsed.patches[1].relativePath)
        assertTrue(parsed.patches[1].isCreateFile)
        assertTrue(parsed.patches[1].hunks[0].replaceText.contains("def test_add():"))
        assertEquals("pytest -q", parsed.testCommand)

        val mismatch = TermixBridgeParser.parse(aiReply, activeSessionNonce = "cafebabe")
        assertTrue(mismatch.nonceStatus is NonceValidationStatus.Mismatched)

        val offer = TermixBridgeParser.extractClipboardBridgeOffer(aiReply, expectedNonce = "deadbeef")
        assertNotNull(offer)
        assertNull(TermixBridgeParser.extractClipboardBridgeOffer(aiReply, expectedNonce = "other000"))
    }

    @Test
    fun sftpPatchApplier_gatesDiffBackupAnd1TapUndoWithConflictDetection() = runTest {
        val root = "/data/data/com.termux/files/home/app"
        val fs = FakeRemotePatchFs(root)
        val origCalc = "def add(a, b):\r\n    return a - b\r\n"
        val origBytes = origCalc.toByteArray(Charsets.UTF_8)
        fs.files["$root/src/calc.py"] = FakeRemotePatchFs.Entry(origBytes, permissions = 0b111_101_101) // 0755
        fs.files["$root/src/dup.py"] = FakeRemotePatchFs.Entry("x = 1\nx = 1\n".toByteArray(), permissions = 0b110_100_100)
        fs.symlinks["$root/escape.txt"] = "/etc/passwd"

        val session = AiBridgeSession(
            nonce = "a1b2c3d4",
            projectRoot = root,
            createdAtEpochMs = 1L,
            fileSnapshots = mapOf(
                "src/calc.py" to PackedFileSnapshot(
                    relativePath = "src/calc.py",
                    sha256 = SftpPatchApplier.sha256Hex(origBytes),
                    byteLength = origBytes.size.toLong(),
                    lineEnding = LineEndingStyle.CRLF,
                    permissions = 0b111_101_101,
                    trailingNewline = true
                )
            )
        )

        val response = """
            @@termix-bridge v1 session=a1b2c3d4
            FILE: src/calc.py
            <<<<<<< SEARCH
            def add(a, b):   
                return a - b
            =======
            def add(a, b):
                return a + b
            >>>>>>> REPLACE
            CREATE_FILE: src/helper.py
            <<<<<<< SEARCH
            =======
            def ok():
                return True
            >>>>>>> REPLACE
            FILE: ../outside.txt
            <<<<<<< SEARCH
            a
            =======
            b
            >>>>>>> REPLACE
            FILE: escape.txt
            <<<<<<< SEARCH
            a
            =======
            b
            >>>>>>> REPLACE
            FILE: .env
            <<<<<<< SEARCH
            A=1
            =======
            A=2
            >>>>>>> REPLACE
            FILE: src/dup.py
            <<<<<<< SEARCH
            x = 1
            =======
            x = 2
            >>>>>>> REPLACE
        """.trimIndent()

        val parseRes = TermixBridgeParser.parse(response, activeSessionNonce = "a1b2c3d4")
        val staged = SftpPatchApplier.stagePatches(fs, root, parseRes, session)
        assertEquals(6, staged.size)

        val calcPatch = staged[0]
        assertEquals(PatchGateStatus.READY, calcPatch.gateStatus)
        assertTrue(calcPatch.diffLines.any { it.kind == DiffLineKind.ADD && it.text.contains("return a + b") })
        assertTrue(calcPatch.diffLines.any { it.kind == DiffLineKind.DELETE && it.text.contains("return a - b") })

        val helperPatch = staged[1]
        assertEquals(PatchGateStatus.NEW_FILE, helperPatch.gateStatus)

        assertEquals(PatchGateStatus.BLOCKED_PATH_SAFETY, staged[2].gateStatus) // ../outside.txt
        assertEquals(PatchGateStatus.BLOCKED_PATH_SAFETY, staged[3].gateStatus) // symlink escape
        assertEquals(PatchGateStatus.BLOCKED_PATH_SAFETY, staged[4].gateStatus) // .env denylist
        assertEquals(PatchGateStatus.FAILED_AMBIGUOUS, staged[5].gateStatus) // dup match

        // Apply valid selected patches
        val batchRes = SftpPatchApplier.applySelectedPatches(fs, root, "a1b2c3d4", staged)
        assertTrue(batchRes.isSuccess)
        val batch = batchRes.getOrThrow()
        assertEquals(2, batch.files.size)

        // Check CRLF and 0755 mode preserved on src/calc.py, and manifest.json written
        val updatedCalc = fs.files["$root/src/calc.py"]!!
        assertEquals("def add(a, b):\r\n    return a + b\r\n", updatedCalc.bytes.toString(Charsets.UTF_8))
        assertEquals(0b111_101_101, updatedCalc.permissions)
        assertTrue(fs.files.containsKey(batch.backupManifestPath))
        assertTrue(fs.files.containsKey("$root/src/helper.py"))

        // Simulate post-patch manual edit -> Undo conflict check detects it
        fs.files["$root/src/calc.py"] = FakeRemotePatchFs.Entry(
            "def add(a, b):\r\n    return a + b + 0\r\n".toByteArray(),
            permissions = 0b111_101_101
        )
        val conflict = SftpPatchApplier.checkUndoConflicts(fs, batch)
        assertEquals(listOf("src/calc.py"), conflict.modifiedSincePatchFiles)

        // Confirm undo restores original bytes & deletes CREATE_FILE
        val undoRes = SftpPatchApplier.undoBatch(fs, batch)
        assertTrue(undoRes.isSuccess)
        assertEquals(origCalc, fs.files["$root/src/calc.py"]!!.bytes.toString(Charsets.UTF_8))
        assertFalse(fs.files.containsKey("$root/src/helper.py"))
    }

    @Test
    fun dangerousTestCommandDetection_flagsDestructiveCommands() {
        assertTrue(MobileCommandSanitizer.detectsDangerousPattern("rm -rf /data/data/com.termux/files/home"))
        assertFalse(MobileCommandSanitizer.detectsDangerousPattern("./gradlew :app:testDebugUnitTest"))
    }
}
