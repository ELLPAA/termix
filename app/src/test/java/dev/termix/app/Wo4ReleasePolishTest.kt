package dev.termix.app

import android.app.Application
import android.content.Intent
import android.util.Base64
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import dev.termix.app.engine.AiBridgeShareHelper
import dev.termix.app.engine.RemotePatchFs
import dev.termix.app.engine.SftpPatchApplier
import dev.termix.app.engine.ShellIntegrationManager
import dev.termix.app.engine.TermixBridgeParser
import dev.termix.app.engine.TermuxBootstrapHelper
import dev.termix.app.engine.Vt2dTerminalEngine
import dev.termix.app.model.AiBridgeSession
import dev.termix.app.model.AiUndoBatch
import dev.termix.app.model.AiUndoFileRecord
import dev.termix.app.model.LineEndingStyle
import dev.termix.app.model.PackedFileSnapshot
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.SshdConfigMode
import dev.termix.app.ui.AiBridgeDelegate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Wo4ReleasePolishTest {

    private class FakeRemotePatchFs(
        private val projectRoot: String = "/data/data/com.termux/files/home/app"
    ) : RemotePatchFs {
        data class Entry(
            var bytes: ByteArray,
            var permissions: Int = 0b110_100_100
        )

        val files = linkedMapOf<String, Entry>()
        val dirs = linkedSetOf<String>(projectRoot)

        override suspend fun resolveCanonicalPath(remotePath: String): Result<String> {
            val clean = remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" }
            return Result.success(clean)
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
    fun vt2d_softWrappedLines_joinWithoutFakeNewline_andHardNewlinesStayIntact() {
        val engine = Vt2dTerminalEngine(initialCols = 56, initialRows = 8)
        val longToken = "a".repeat(52) + "XYZ_" + "b".repeat(24) // 80 chars across 56-col wrap
        engine.feed("$longToken\r\nsecond_line_here".toByteArray(Charsets.UTF_8))

        val snap = engine.snapshot.value
        assertTrue(snap.activeRows[0].isSoftWrapped)
        assertFalse(snap.activeRows[1].isSoftWrapped)
        assertEquals(
            "$longToken\nsecond_line_here",
            snap.allLinesPlainText()
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun vt2d_osc52LargeAndTmuxPassthrough_decodeAndEmitClipboardEvents() = runTest {
        val engine = Vt2dTerminalEngine(initialCols = 80, initialRows = 24)
        val captured = mutableListOf<String>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            engine.clipboardEvents.collect { captured.add(it) }
        }

        // > 2 KB direct OSC 52 payload (~4.1 KB)
        val largePayload = "LARGE_" + "0123456789abcdef".repeat(256)
        val largeB64 = Base64.encodeToString(largePayload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        engine.feed("\u001B]52;c;$largeB64\u0007".toByteArray(Charsets.UTF_8))

        // tmux DCS passthrough wrapped OSC 52 payload
        val tmuxPayload = "TMUX_PASSTHROUGH_OK"
        val tmuxB64 = Base64.encodeToString(tmuxPayload.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val dcsSeq = "\u001BPtmux;\u001B\u001B]52;c;$tmuxB64\u0007\u001B\\"
        engine.feed(dcsSeq.toByteArray(Charsets.UTF_8))

        assertEquals(listOf(largePayload, tmuxPayload), captured)
        // Raw DCS passthrough control content must never pollute the 2D terminal screen
        assertEquals("", engine.snapshot.value.allLinesPlainText())
        job.cancel()
    }

    @Test
    fun bootstrapCommand_isIdempotentMirrorTolerantAndPreservesExistingSshdConfig() {
        val preserveCmd = TermuxBootstrapHelper.buildBootstrapCommand(
            publicKeyLine = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAITest termix@android",
            port = 8022,
            mode = SshdConfigMode.PRESERVE_EXISTING
        )
        assertTrue(preserveCmd.contains("(command -v sshd >/dev/null 2>&1 || pkg install -y openssh)"))
        assertTrue(preserveCmd.contains("(command -v tmux >/dev/null 2>&1 || pkg install -y tmux >/dev/null 2>&1 || true)"))
        // Ensure authorized_keys setup happens BEFORE optional tmux install
        val authIdx = preserveCmd.indexOf("authorized_keys")
        val tmuxIdx = preserveCmd.indexOf("pkg install -y tmux")
        assertTrue(authIdx in 0 until tmuxIdx)
        // PRESERVE_EXISTING must not mutate sshd_config or restart an active sshd
        assertFalse(preserveCmd.contains("CFG="))
        assertFalse(preserveCmd.contains("sed -i"))
        assertFalse(preserveCmd.contains("PasswordAuthentication"))
        assertTrue(preserveCmd.contains("existing sshd_config preserved"))
    }

    @Test
    fun shellHookScript_exportsTruecolorAndUsesSafeZshEscaping() {
        val script = ShellIntegrationManager.buildHookScript()
        assertTrue(script.contains("export COLORTERM=\"\${COLORTERM:-truecolor}\""))
        assertTrue(script.contains("__TERMIX_Z_B_TAG=\$'%{\\033]133;B\\007%}'"))
    }

    @Test
    fun aiBridgeShareIntent_setsClipDataAndReadUriPermissionWhenSendingFile() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val result = AiBridgeShareHelper.launchShareIntent(
            context = app,
            promptText = "context payload for external AI",
            sessionNonce = "c0ffee12",
            forceFile = true
        )
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow())

        val chooserIntent = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(chooserIntent)
        val innerIntent = IntentCompat.getParcelableExtra(
            chooserIntent,
            Intent.EXTRA_INTENT,
            Intent::class.java
        )
        assertNotNull(innerIntent)
        assertEquals(Intent.ACTION_SEND, innerIntent!!.action)
        assertNotNull(innerIntent.clipData)
        assertEquals(1, innerIntent.clipData!!.itemCount)
        assertTrue((innerIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun sftpPatchApplier_allowsFileWithEmptySearchForNewFiles_andBlocksOnExistingFiles() = runTest {
        val root = "/data/data/com.termux/files/home/app"
        val fs = FakeRemotePatchFs(root)
        fs.files["$root/src/existing.py"] = FakeRemotePatchFs.Entry("print('old')\n".toByteArray())

        val response = """
            @@termix-bridge v1 session=abcd1234
            FILE: src/brand_new.py
            <<<<<<< SEARCH
            =======
            print('brand new')
            >>>>>>> REPLACE
            FILE: src/existing.py
            <<<<<<< SEARCH
            =======
            print('overwrite')
            >>>>>>> REPLACE
        """.trimIndent()

        val parsed = TermixBridgeParser.parse(response, activeSessionNonce = "abcd1234")
        val staged = SftpPatchApplier.stagePatches(fs, root, parsed, activeSession = null)
        assertEquals(2, staged.size)
        assertEquals(PatchGateStatus.NEW_FILE, staged[0].gateStatus)
        assertTrue(staged[0].isSelected)
        assertEquals(PatchGateStatus.FAILED_EMPTY_SEARCH_ON_EXISTING, staged[1].gateStatus)
        assertFalse(staged[1].isSelected)

        val applyRes = SftpPatchApplier.applySelectedPatches(fs, root, "abcd1234", staged)
        assertTrue(applyRes.isSuccess)
        assertEquals(
            "print('brand new')\n",
            fs.files["$root/src/brand_new.py"]?.bytes?.toString(Charsets.UTF_8)
        )
    }

    @Test
    fun restoreSessionAfterUndo_restoresOriginalShaAndAllowsFollowUpPatchWithoutStaleError() = runTest {
        val root = "/data/data/com.termux/files/home/app"
        val origText = "val x = 1\n"
        val origBytes = origText.toByteArray()
        val origSha = SftpPatchApplier.sha256Hex(origBytes)
        val patchedSha = SftpPatchApplier.sha256Hex("val x = 2\n".toByteArray())

        val patchedSession = AiBridgeSession(
            nonce = "feed1234",
            projectRoot = root,
            createdAtEpochMs = 1L,
            fileSnapshots = mapOf(
                "Main.kt" to PackedFileSnapshot(
                    relativePath = "Main.kt",
                    sha256 = patchedSha,
                    byteLength = 10L,
                    lineEnding = LineEndingStyle.LF,
                    permissions = 0b110_100_100,
                    trailingNewline = true
                ),
                "Created.kt" to PackedFileSnapshot(
                    relativePath = "Created.kt",
                    sha256 = "abc",
                    byteLength = 5L,
                    lineEnding = LineEndingStyle.LF,
                    permissions = 0b110_100_100,
                    trailingNewline = true
                )
            )
        )

        val undoBatch = AiUndoBatch(
            batchId = "batch_1",
            createdAtEpochMs = 2L,
            projectRoot = root,
            sessionNonce = "feed1234",
            backupManifestPath = "$root/.termix_backups/batch_1/manifest.json",
            files = listOf(
                AiUndoFileRecord(
                    relativePath = "Main.kt",
                    existedBefore = true,
                    backupPath = "$root/.termix_backups/batch_1/Main.kt.bak",
                    originalSha256 = origSha,
                    patchedSha256 = patchedSha,
                    originalPermissions = 0b110_100_100
                ),
                AiUndoFileRecord(
                    relativePath = "Created.kt",
                    existedBefore = false,
                    backupPath = null,
                    originalSha256 = null,
                    patchedSha256 = "abc",
                    originalPermissions = null
                )
            )
        )

        val restoredSession = AiBridgeDelegate.restoreSessionAfterUndo(patchedSession, undoBatch)
        assertEquals(origSha, restoredSession.fileSnapshots["Main.kt"]?.sha256)
        assertFalse(restoredSession.fileSnapshots.containsKey("Created.kt"))

        // Re-staging a follow-up patch on restored disk contents must succeed with READY (not STALE)
        val fs = FakeRemotePatchFs(root)
        fs.files["$root/Main.kt"] = FakeRemotePatchFs.Entry(origBytes)
        val nextResponse = """
            @@termix-bridge v1 session=feed1234
            FILE: Main.kt
            <<<<<<< SEARCH
            val x = 1
            =======
            val x = 3
            >>>>>>> REPLACE
        """.trimIndent()
        val parsed = TermixBridgeParser.parse(nextResponse, activeSessionNonce = "feed1234")
        val staged = SftpPatchApplier.stagePatches(fs, root, parsed, restoredSession)
        assertEquals(PatchGateStatus.READY, staged.single().gateStatus)
    }
}
