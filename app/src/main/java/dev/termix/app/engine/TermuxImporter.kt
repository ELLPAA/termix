package dev.termix.app.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.model.TermuxImportSummary
import dev.termix.app.model.TermuxPackageInfo
import dev.termix.app.model.TermuxPropertiesParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class TermuxImportResult(
    val summary: TermuxImportSummary,
    val importedTheme: TerminalThemeProfile?
)

class TermuxImporter(
    private val context: Context,
    private val homeDir: File
) {
    private val recognizedConfigs = setOf(
        ".bashrc", ".zshrc", ".profile", ".bash_profile",
        ".gitconfig", ".vimrc", ".tmux.conf",
        ".termux/colors.properties", ".termux/termux.properties",
        "colors.properties", ".ssh/config", ".ssh/id_ed25519", ".ssh/id_rsa"
    )

    suspend fun importFromDocumentTree(treeUri: Uri): TermuxImportResult = withContext(Dispatchers.IO) {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val configsFound = mutableSetOf<String>()
        var filesCount = 0
        var importedTheme: TerminalThemeProfile? = null
        var packages = emptyList<TermuxPackageInfo>()

        fun traverse(docId: String, relativePrefix: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idIdx)
                    val name = cursor.getString(nameIdx) ?: continue
                    val mime = cursor.getString(mimeIdx) ?: ""
                    val safeName = sanitizeSegment(name) ?: continue
                    val relPath = if (relativePrefix.isEmpty()) safeName else "$relativePrefix/$safeName"

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        // Avoid descending into huge caches
                        if (safeName != ".cache" && safeName != "node_modules") {
                            traverse(childId, relPath)
                        }
                    } else {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val normalizedHomeRel = normalizeHomeRelativePath(relPath)

                        if (relPath.endsWith("dpkg/status")) {
                            context.contentResolver.openInputStream(fileUri)?.use { stream ->
                                packages = parseDpkgStatus(stream.bufferedReader().readText())
                            }
                        } else if (normalizedHomeRel != null) {
                            val target = safeResolve(homeDir, normalizedHomeRel)
                            if (target != null) {
                                target.parentFile?.mkdirs()
                                context.contentResolver.openInputStream(fileUri)?.use { input ->
                                    target.outputStream().use { output -> input.copyTo(output) }
                                }
                                filesCount++
                                if (recognizedConfigs.any { normalizedHomeRel == it || normalizedHomeRel.endsWith("/$it") }) {
                                    configsFound.add(normalizedHomeRel)
                                }
                                if (normalizedHomeRel.endsWith("colors.properties")) {
                                    val propsText = runCatching { target.readText() }.getOrNull()
                                    if (!propsText.isNullOrBlank()) {
                                        importedTheme = TermuxPropertiesParser.parseColorsProperties(
                                            rawText = propsText,
                                            themeName = "Termux Colors"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        traverse(rootDocId, "")

        val summary = TermuxImportSummary(
            sourceLabel = "Termux SAF Folder",
            homeFilesCount = filesCount,
            configsFound = configsFound.sorted(),
            packagesDetected = packages,
            importedThemeName = importedTheme?.name,
            notes = if (filesCount > 0) {
                "Imported $filesCount files into TermiX \$HOME."
            } else {
                "Selected folder had no files to import."
            }
        )
        TermuxImportResult(summary, importedTheme)
    }

    suspend fun importFromFileUri(uri: Uri): TermuxImportResult = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(uri) ?: "termux_import"
        val lower = displayName.lowercase()

        if (lower.endsWith(".properties")) {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
            val theme = TermuxPropertiesParser.parseColorsProperties(
                rawText = raw,
                themeName = displayName.removeSuffix(".properties").ifBlank { "Termux Colors" }
            )
            val summary = TermuxImportSummary(
                sourceLabel = displayName,
                homeFilesCount = if (theme != null) 1 else 0,
                configsFound = if (theme != null) listOf(".termux/colors.properties") else emptyList(),
                packagesDetected = emptyList(),
                importedThemeName = theme?.name,
                notes = if (theme != null) "Imported colors.properties theme." else "Could not parse valid color keys."
            )
            if (theme != null) {
                val dest = File(homeDir, ".termux/colors.properties")
                dest.parentFile?.mkdirs()
                dest.writeText(raw)
            }
            return@withContext TermuxImportResult(summary, theme)
        }

        if (lower.endsWith(".zip")) {
            return@withContext importFromZip(uri, displayName)
        }

        // Default to tar / tar.gz / tgz
        return@withContext importFromTarStream(uri, displayName, isGzip = lower.endsWith(".gz") || lower.endsWith(".tgz"))
    }

    private fun importFromZip(uri: Uri, sourceLabel: String): TermuxImportResult {
        var filesCount = 0
        val configsFound = mutableSetOf<String>()
        var importedTheme: TerminalThemeProfile? = null
        var packages = emptyList<TermuxPackageInfo>()

        context.contentResolver.openInputStream(uri)?.use { rawIn ->
            ZipInputStream(BufferedInputStream(rawIn)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val name = entry.name.trimStart('.', '/')
                        if (name.endsWith("dpkg/status")) {
                            packages = parseDpkgStatus(zip.readBytes().toString(Charsets.UTF_8))
                        } else {
                            val rel = normalizeHomeRelativePath(name)
                            if (rel != null) {
                                val target = safeResolve(homeDir, rel)
                                if (target != null) {
                                    target.parentFile?.mkdirs()
                                    target.outputStream().use { out -> zip.copyTo(out) }
                                    filesCount++
                                    if (recognizedConfigs.any { rel == it || rel.endsWith("/$it") }) {
                                        configsFound.add(rel)
                                    }
                                    if (rel.endsWith("colors.properties")) {
                                        val propsText = runCatching { target.readText() }.getOrNull()
                                        if (!propsText.isNullOrBlank()) {
                                            importedTheme = TermuxPropertiesParser.parseColorsProperties(
                                                rawText = propsText,
                                                themeName = "Termux Backup Theme"
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }

        val summary = TermuxImportSummary(
            sourceLabel = sourceLabel,
            homeFilesCount = filesCount,
            configsFound = configsFound.sorted(),
            packagesDetected = packages,
            importedThemeName = importedTheme?.name,
            notes = "Extracted $filesCount files from ZIP backup."
        )
        return TermuxImportResult(summary, importedTheme)
    }

    private fun importFromTarStream(uri: Uri, sourceLabel: String, isGzip: Boolean): TermuxImportResult {
        var filesCount = 0
        val configsFound = mutableSetOf<String>()
        var importedTheme: TerminalThemeProfile? = null
        var packages = emptyList<TermuxPackageInfo>()

        context.contentResolver.openInputStream(uri)?.use { rawIn ->
            val buffered = BufferedInputStream(rawIn)
            // Sniff gzip magic bytes 1F 8B just in case filename lacked .gz
            buffered.mark(2)
            val b0 = buffered.read()
            val b1 = buffered.read()
            buffered.reset()
            val actualGzip = isGzip || (b0 == 0x1F && b1 == 0x8B)
            val tarStream: InputStream = if (actualGzip) GZIPInputStream(buffered) else buffered

            tarStream.use { stream ->
                val header = ByteArray(512)
                while (readFully(stream, header) == 512) {
                    if (header.all { it == 0.toByte() }) break
                    val rawName = extractAscii(header, 0, 100)
                    val prefix = extractAscii(header, 345, 155)
                    val fullName = (if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName)
                        .trimStart('.', '/')
                    val sizeOctal = extractAscii(header, 124, 12).trim()
                    val fileSize = sizeOctal.toLongOrNull(8) ?: 0L
                    val typeFlag = header[156].toInt().toChar()
                    val modeOctal = extractAscii(header, 100, 8).trim().toIntOrNull(8) ?: 0

                    val isRegularFile = typeFlag == '0' || typeFlag == '\u0000'
                    if (isRegularFile && fileSize >= 0) {
                        val content = readExactBytes(stream, fileSize)
                        val remainder = (fileSize % 512L).toInt()
                        if (remainder != 0) {
                            skipExact(stream, (512 - remainder).toLong())
                        }

                        if (fullName.endsWith("dpkg/status")) {
                            packages = parseDpkgStatus(content.toString(Charsets.UTF_8))
                        } else {
                            val rel = normalizeHomeRelativePath(fullName)
                            if (rel != null) {
                                val target = safeResolve(homeDir, rel)
                                if (target != null) {
                                    target.parentFile?.mkdirs()
                                    target.writeBytes(content)
                                    if ((modeOctal and 0x49) != 0) {
                                        target.setExecutable(true)
                                    }
                                    filesCount++
                                    if (recognizedConfigs.any { rel == it || rel.endsWith("/$it") }) {
                                        configsFound.add(rel)
                                    }
                                    if (rel.endsWith("colors.properties")) {
                                        val propsText = content.toString(Charsets.UTF_8)
                                        importedTheme = TermuxPropertiesParser.parseColorsProperties(
                                            rawText = propsText,
                                            themeName = "Termux Backup Theme"
                                        )
                                    }
                                }
                            }
                        }
                    } else if (fileSize > 0) {
                        val padded = ((fileSize + 511L) / 512L) * 512L
                        skipExact(stream, padded)
                    }
                }
            }
        }

        val summary = TermuxImportSummary(
            sourceLabel = sourceLabel,
            homeFilesCount = filesCount,
            configsFound = configsFound.sorted(),
            packagesDetected = packages,
            importedThemeName = importedTheme?.name,
            notes = "Extracted $filesCount \$HOME files${if (packages.isNotEmpty()) " & ${packages.size} Termux packages cataloged" else ""}."
        )
        return TermuxImportResult(summary, importedTheme)
    }

    fun parseDpkgStatus(rawStatus: String): List<TermuxPackageInfo> {
        val packages = mutableListOf<TermuxPackageInfo>()
        var name = ""
        var version = ""
        var status = ""
        var desc = ""

        fun flush() {
            if (name.isNotBlank() && status.contains("installed")) {
                packages.add(TermuxPackageInfo(name = name, version = version, description = desc))
            }
            name = ""
            version = ""
            status = ""
            desc = ""
        }

        rawStatus.lineSequence().forEach { line ->
            when {
                line.isBlank() -> flush()
                line.startsWith("Package:") -> name = line.removePrefix("Package:").trim()
                line.startsWith("Version:") -> version = line.removePrefix("Version:").trim()
                line.startsWith("Status:") -> status = line.removePrefix("Status:").trim()
                line.startsWith("Description:") -> desc = line.removePrefix("Description:").trim()
            }
        }
        flush()
        return packages.sortedBy { it.name }
    }

    private fun normalizeHomeRelativePath(raw: String): String? {
        val clean = raw.replace('\\', '/').trimStart('/')
        if (clean.isEmpty() || clean.contains("..")) return null
        return when {
            clean.startsWith("data/data/com.termux/files/home/") -> clean.removePrefix("data/data/com.termux/files/home/")
            clean.startsWith("files/home/") -> clean.removePrefix("files/home/")
            clean.startsWith("home/") -> clean.removePrefix("home/")
            clean.startsWith("usr/") || clean.startsWith("files/usr/") || clean.startsWith("data/data/com.termux/files/usr/") -> null
            else -> clean
        }?.takeIf { it.isNotBlank() }
    }

    private fun safeResolve(root: File, relativePath: String): File? {
        val target = File(root, relativePath).canonicalFile
        val rootCanonical = root.canonicalFile
        return if (target.path.startsWith(rootCanonical.path)) target else null
    }

    private fun sanitizeSegment(segment: String): String? {
        if (segment.isBlank() || segment == "." || segment == ".." || segment.contains('/')) return null
        return segment
    }

    private fun resolveDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = stream.read(buffer, total, buffer.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun readExactBytes(stream: InputStream, count: Long): ByteArray {
        val safeCount = count.coerceAtMost(32L * 1024L * 1024L).toInt()
        val buf = ByteArray(safeCount)
        var offset = 0
        while (offset < safeCount) {
            val r = stream.read(buf, offset, safeCount - offset)
            if (r <= 0) break
            offset += r
        }
        return if (offset == safeCount) buf else buf.copyOf(offset)
    }

    private fun skipExact(stream: InputStream, bytes: Long) {
        var remaining = bytes
        val scratch = ByteArray(4096)
        while (remaining > 0) {
            val chunk = remaining.coerceAtMost(scratch.size.toLong()).toInt()
            val r = stream.read(scratch, 0, chunk)
            if (r <= 0) break
            remaining -= r
        }
    }

    private fun extractAscii(bytes: ByteArray, offset: Int, length: Int): String {
        val end = (offset + length).coerceAtMost(bytes.size)
        var actualEnd = offset
        while (actualEnd < end && bytes[actualEnd] != 0.toByte()) {
            actualEnd++
        }
        return String(bytes, offset, actualEnd - offset, Charsets.US_ASCII)
    }
}
