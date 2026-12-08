package dev.termix.app

import dev.termix.app.engine.HostKeyPinStore
import dev.termix.app.engine.ProjectContextPacker
import dev.termix.app.engine.RemotePatchFs
import dev.termix.app.engine.SecretRedactor
import dev.termix.app.engine.SftpPatchApplier
import dev.termix.app.engine.SshTransport
import dev.termix.app.engine.TermixBridgeParser
import dev.termix.app.engine.Vt2dTerminalEngine
import dev.termix.app.model.ExecResult
import dev.termix.app.model.PatchGateStatus
import dev.termix.app.model.RemoteFileEntry
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshConnectionState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

class Wo41DeviceBugFixesTest {

    private class FakeAiBridgeSshTransport(
        private val root: String,
        private val isGit: Boolean = false
    ) : SshTransport {
        override val connectionState: StateFlow<SshConnectionState> =
            MutableStateFlow(SshConnectionState.Connected("127.0.0.1", 8022, "SHA256:test", false))
        override val ptyRawBytes: SharedFlow<ByteArray> = MutableSharedFlow()

        val files = linkedMapOf<String, ByteArray>()

        override suspend fun connect(
            config: SshConnectionConfig,
            cols: Int,
            rows: Int,
            widthPx: Int,
            heightPx: Int
        ): Result<Unit> = Result.success(Unit)

        override suspend fun disconnect() = Unit
        override fun enqueueStdin(bytes: ByteArray) = Unit
        override fun enqueueText(text: String) = Unit
        override suspend fun writeStdin(bytes: ByteArray) = Unit
        override suspend fun writeText(text: String) = Unit
        override fun resizePty(cols: Int, rows: Int, widthPx: Int, heightPx: Int) = Unit

        override suspend fun execBackground(command: String, timeoutMs: Long): Result<ExecResult> {
            return when {
                command.contains("rev-parse --is-inside-work-tree") ->
                    Result.success(ExecResult(stdout = if (isGit) "true\n" else "false\n", stderr = "", exitCode = if (isGit) 0 else 1))
                command.contains("ls-files") -> {
                    val rels = files.keys
                        .filter { it.startsWith("$root/") }
                        .joinToString("\u0000") { it.removePrefix("$root/") }
                    Result.success(ExecResult(stdout = rels, stderr = "", exitCode = 0))
                }
                command.contains("find .") -> {
                    val rels = files.keys
                        .filter { it.startsWith("$root/") }
                        .joinToString("\n") { "./${it.removePrefix("$root/")}" }
                    Result.success(ExecResult(stdout = rels, stderr = "", exitCode = 0))
                }
                command.contains("stat -c '%s\t%n'") -> {
                    val lines = files.entries
                        .filter { it.key.startsWith("$root/") }
                        .joinToString("\n") { (abs, bytes) ->
                            "${bytes.size}\t${abs.removePrefix("$root/")}"
                        }
                    Result.success(ExecResult(stdout = lines, stderr = "", exitCode = 0))
                }
                else -> Result.success(ExecResult(stdout = "", stderr = "", exitCode = 0))
            }
        }

        override suspend fun listFiles(remotePath: String): Result<List<RemoteFileEntry>> = Result.success(emptyList())
        override suspend fun getHomeDirectory(): Result<String> = Result.success(root)
        override suspend fun remoteFileExists(remotePath: String): Result<Boolean> =
            Result.success(files.containsKey(remotePath))

        override suspend fun mkdirs(remoteDir: String): Result<Unit> = Result.success(Unit)

        override suspend fun readFileBytes(remotePath: String, maxBytes: Int): Result<ByteArray> {
            val clean = remotePath.replace(Regex("/+"), "/")
            val data = files[clean] ?: return Result.failure(IllegalStateException("Missing: $clean"))
            return Result.success(data.copyOf(minOf(data.size, maxBytes)))
        }

        override suspend fun uploadStream(
            inputStream: InputStream,
            remoteDestPath: String,
            onBytesTransferred: (Long) -> Unit
        ): Result<Unit> = Result.success(Unit)

        override suspend fun deleteFile(remotePath: String): Result<Unit> = Result.success(Unit)

        override suspend fun statFile(remotePath: String): Result<RemoteFileEntry?> {
            val clean = remotePath.replace(Regex("/+"), "/")
            val data = files[clean] ?: return Result.success(null)
            return Result.success(
                RemoteFileEntry(
                    name = clean.substringAfterLast('/'),
                    path = clean,
                    isDirectory = false,
                    sizeBytes = data.size.toLong(),
                    permissions = 0b110_100_100,
                    modifiedEpochSec = 1_700_000_000L
                )
            )
        }

        override suspend fun resolveCanonicalPath(remotePath: String): Result<String> =
            Result.success(remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" })

        override suspend fun writeFileAtomic(
            remotePath: String,
            bytes: ByteArray,
            preserveMode: Boolean,
            explicitMode: Int?
        ): Result<Unit> {
            files[remotePath] = bytes.copyOf()
            return Result.success(Unit)
        }
    }

    private class FakePatchFs(private val root: String) : RemotePatchFs {
        val files = linkedMapOf<String, ByteArray>()

        override suspend fun resolveCanonicalPath(remotePath: String): Result<String> =
            Result.success(remotePath.replace(Regex("/+"), "/").trimEnd('/').ifEmpty { "/" })

        override suspend fun statFile(remotePath: String): Result<RemoteFileEntry?> {
            val bytes = files[remotePath] ?: return Result.success(null)
            return Result.success(
                RemoteFileEntry(
                    name = remotePath.substringAfterLast('/'),
                    path = remotePath,
                    isDirectory = false,
                    sizeBytes = bytes.size.toLong(),
                    permissions = 0b110_100_100,
                    modifiedEpochSec = 1_700_000_000L
                )
            )
        }

        override suspend fun readFileBytes(remotePath: String, maxBytes: Int): Result<ByteArray> =
            files[remotePath]?.let { Result.success(it) }
                ?: Result.failure(IllegalStateException("Not found"))

        override suspend fun mkdirs(remoteDir: String): Result<Unit> = Result.success(Unit)
        override suspend fun writeFileAtomic(
            remotePath: String,
            bytes: ByteArray,
            preserveMode: Boolean,
            explicitMode: Int?
        ): Result<Unit> {
            files[remotePath] = bytes.copyOf()
            return Result.success(Unit)
        }

        override suspend fun deleteFile(remotePath: String): Result<Unit> {
            files.remove(remotePath)
            return Result.success(Unit)
        }
    }

    @Test
    fun bug2_layer2Denylist_blocksAllAdbHistoriesCredentialStoresAndNormalizedPaths() = runTest {
        val blockedPaths = listOf(
            ".android/adbkey",
            ".android/adbkey.pub",
            "././.android/adbkey_custom",
            ".android/adb.5037",
            ".bash_history",
            ".zsh_history",
            ".sh_history",
            ".ash_history",
            ".python_history",
            ".node_repl_history",
            ".psql_history",
            ".mysql_history",
            ".lesshst",
            ".wget-hsts",
            ".netrc",
            ".npmrc",
            ".pypirc",
            ".docker/config.json",
            ".kube/config",
            ".aws/credentials",
            ".aws/config",
            ".gnupg/secring.gpg",
            ".ssh/id_ed25519",
            ".git/config",
            "termux.properties",
            ".env",
            "config/.env.production",
            "certs/prod.pem",
            "certs/signing.keystore",
            "id_rsa",
            "google-services.json",
            "local.properties",
            "my_secrets_dump.txt",
            "subdir\\CREDENTIALS.json"
        )

        blockedPaths.forEach { path ->
            assertNotNull("Expected denylist block for $path", ProjectContextPacker.checkSensitiveDenylist(path))
        }
        assertNull(ProjectContextPacker.checkSensitiveDenylist("src/main/Main.kt"))
        assertNull(ProjectContextPacker.checkSensitiveDenylist("README.md"))

        val root = "/data/data/com.termux/files/home"
        val transport = FakeAiBridgeSshTransport(root)
        blockedPaths.forEach { rel ->
            val clean = rel.replace('\\', '/').removePrefix("./").removePrefix("./")
            transport.files["$root/$clean"] = "SECRET_STUFF".toByteArray()
        }
        transport.files["$root/src/App.kt"] = "fun main() = println(\"hi\")\n".toByteArray()

        val scan = ProjectContextPacker.scanProject(transport, root).getOrThrow()
        val eligible = ProjectContextPacker.selectAllEligiblePaths(scan.candidateFiles)
        assertEquals(setOf("src/App.kt"), eligible)

        scan.candidateFiles.filter { it.relativePath != "src/App.kt" }.forEach { candidate ->
            assertTrue("${candidate.relativePath} must be blocked", candidate.isBlockedSensitive)
        }

        val pack = ProjectContextPacker.packContext(
            sshTransport = transport,
            projectRoot = root,
            selectedRelativePaths = listOf(".android/adbkey", ".wget-hsts", ".bash_history", "src/App.kt"),
            taskInstruction = "Check"
        ).getOrThrow()
        assertEquals(1, pack.packedFileCount)
        assertEquals(3, pack.skippedFiles.size)

        // SftpPatchApplier Gate 1 also blocks patches targeting denylisted files
        val fs = FakePatchFs(root)
        val patchPayload = buildString {
            appendLine("@@termix-bridge v1 session=deadbeef")
            listOf(
                ".android/adbkey",
                ".android/adb.5037",
                ".wget-hsts",
                ".bash_history",
                ".docker/config.json",
                ".kube/config",
                ".aws/credentials",
                ".gnupg/trustdb.gpg",
                ".netrc",
                "termux.properties"
            ).forEach { target ->
                appendLine("CREATE_FILE: $target")
                appendLine("<<<<<<< SEARCH")
                appendLine("=======")
                appendLine("pwned")
                appendLine(">>>>>>> REPLACE")
            }
        }
        val parsed = TermixBridgeParser.parse(patchPayload, activeSessionNonce = "deadbeef")
        val staged = SftpPatchApplier.stagePatches(fs, root, parsed, activeSession = null)
        assertEquals(10, staged.size)
        staged.forEach { s ->
            assertEquals(
                "Expected BLOCKED_PATH_SAFETY for ${s.relativePath}",
                PatchGateStatus.BLOCKED_PATH_SAFETY,
                s.gateStatus
            )
        }
    }

    @Test
    fun bug7_nonCodeAndHeavyFilesExcludedFromSelectAll_andProtocolFooterProtected() = runTest {
        val nonCodeExamples = listOf(
            "assets/film.cube", "assets/grade.3dl", "meshes/hero.obj", "meshes/hero.mtl",
            "meshes/part.stl", "meshes/rig.fbx", "meshes/scene.glb", "meshes/scene.gltf",
            "meshes/scene.blend", "meshes/cloud.ply", "env/sky.exr", "env/sky.hdr",
            "art/ui.psd", "art/scan.tif", "art/scan.tiff", "pkg/core.wasm",
            "fonts/mono.ttf", "fonts/mono.otf", "fonts/mono.woff", "fonts/mono.woff2",
            "__pycache__/m.pyc", "__pycache__/m.pyo", "out/Main.class",
            "lib/native.o", "lib/native.a", "bin/app.dll", "bin/app.exe",
            "data/raw.bin", "data/raw.dat", "db/app.sqlite", "db/app.sqlite3",
            "dist/app.js.map", "dist/app.min.js", "dist/app.min.css",
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml"
        )
        nonCodeExamples.forEach { path ->
            assertTrue("Expected non-code exclusion for $path", ProjectContextPacker.isBinaryOrNonCodeFile(path))
        }
        assertFalse(ProjectContextPacker.isBinaryOrNonCodeFile("src/main.kt"))
        assertFalse(ProjectContextPacker.isBinaryOrNonCodeFile("web/index.js"))

        val root = "/data/data/com.termux/files/home/project"
        val transport = FakeAiBridgeSshTransport(root, isGit = true)
        transport.files["$root/src/Main.kt"] = "fun main() = Unit\n".toByteArray()
        transport.files["$root/lut/cinema.cube"] = "LUT_3D_SIZE 32\n".toByteArray()
        transport.files["$root/web/bundle.min.js"] = "console.log(1);".toByteArray()
        transport.files["$root/package-lock.json"] = "{\"lockfileVersion\":3}".toByteArray()
        transport.files["$root/src/HugeGenerated.kt"] = ("// line\n".repeat(12_000)).toByteArray() // > 64 KB

        val scan = ProjectContextPacker.scanProject(transport, root).getOrThrow()
        // Binary .cube filtered from scan candidate list, while .min.js / package-lock.json / >64KB flagged
        assertFalse(scan.candidateFiles.any { it.relativePath == "lut/cinema.cube" })
        val minJs = scan.candidateFiles.first { it.relativePath == "web/bundle.min.js" }
        val lock = scan.candidateFiles.first { it.relativePath == "package-lock.json" }
        val huge = scan.candidateFiles.first { it.relativePath == "src/HugeGenerated.kt" }
        assertTrue(minJs.isExcludedFromSelectAll)
        assertTrue(lock.isExcludedFromSelectAll)
        assertTrue(huge.isExcludedFromSelectAll)

        val selectAll = ProjectContextPacker.selectAllEligiblePaths(scan.candidateFiles)
        assertEquals(setOf("src/Main.kt"), selectAll)

        // Protocol footer protection: pack an oversized 180 KB file + small file with strict prompt budget
        transport.files["$root/src/Giant.kt"] = ("val rowData12345 = \"abcdef\"\n".repeat(7_000)).toByteArray()
        val bundle = ProjectContextPacker.packContext(
            sshTransport = transport,
            projectRoot = root,
            selectedRelativePaths = listOf("src/Main.kt", "src/Giant.kt"),
            taskInstruction = "Fix bug cleanly",
            maxPromptChars = 24_000
        ).getOrThrow()

        assertTrue(bundle.promptText.contains("@@termix-bridge v1 session=${bundle.session.nonce}"))
        assertTrue(bundle.promptText.contains("Never modify files outside the project root."))
        assertTrue(bundle.promptText.contains("fun main() = Unit"))
        assertTrue(bundle.promptText.contains("bytes omitted to preserve bridge contract"))
        assertTrue(
            "Expected prompt length (${bundle.promptText.length}) <= 24100",
            bundle.promptText.length <= 24_100
        )
    }

    @Test
    fun bug6_secretRedactor_preservesHealthyCodeAndRedactsRealSecrets() {
        val healthy = """
            token=None
            max_tokens=4096
            ctx = {}
            FFMPEG_BIN = "/usr/bin/ffmpeg"
        """.trimIndent()
        val healthyRes = SecretRedactor.redact(healthy)
        assertEquals("Healthy code snippets must not trigger redactions", 0, healthyRes.redactionCount)
        assertEquals(healthy, healthyRes.redactedText)

        val risky = """
            OPENAI=sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz1234
            GITHUB=ghp_AbCdEfGhIjKlMnOpQrStUvWxYz123456
            FIREBASE_KEY=AIzaSyDaB1234567890abcdefghijklmnop
            API_TOKEN=actual_secret_value_987654
            -----BEGIN RSA PRIVATE KEY-----
            MIIEpAIBAAKCAQEAt0estKeyMaterial
            -----END RSA PRIVATE KEY-----
        """.trimIndent()
        val riskyRes = SecretRedactor.redact(risky)
        assertTrue(riskyRes.redactionCount >= 5)
        assertFalse(riskyRes.redactedText.contains("sk-proj-AbCdEf"))
        assertFalse(riskyRes.redactedText.contains("ghp_AbCdEf"))
        assertFalse(riskyRes.redactedText.contains("AIzaSyDaB"))
        assertFalse(riskyRes.redactedText.contains("actual_secret_value_987654"))
        assertFalse(riskyRes.redactedText.contains("MIIEpAIBAAKCAQEAt0estKeyMaterial"))
    }

    @Test
    fun bug3_vt2dResize_25To5To15_preservesMiddleRowsViaScrollbackRing() {
        val engine = Vt2dTerminalEngine(initialCols = 80, initialRows = 25)
        for (i in 1..22) {
            engine.feedText("line-$i\r\n")
        }
        engine.feedText("prompt> ")

        // Shrink to 5 rows (simulating soft keyboard opening)
        engine.resize(80, 5)
        val smallSnap = engine.snapshot.value
        assertEquals(5, smallSnap.rows)
        assertTrue(smallSnap.scrollback.isNotEmpty())
        assertTrue(smallSnap.cursorRow in 0 until 5)

        // Grow back to 15 rows (keyboard dismissed) -> earlier lines restored from scrollback without middle loss
        engine.resize(80, 15)
        val restoredSnap = engine.snapshot.value
        assertEquals(15, restoredSnap.rows)
        val fullText = restoredSnap.allLinesPlainText(includeScrollback = true)
        for (i in 1..22) {
            assertTrue("Missing line-$i after 25->5->15 resize", fullText.contains("line-$i"))
        }
        assertTrue(fullText.contains("prompt>"))
    }
}
