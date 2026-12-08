package dev.termix.app.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dev.termix.app.model.CommandBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportedFileResult(
    val fileName: String,
    val displayLocation: String,
    val uri: Uri?,
    val byteSize: Int
)

object OutputExporter {
    // Android Binder transaction limit is ~1MB across all IPCs; keep clipboard safe under 256KB
    const val SAFE_CLIPBOARD_BYTES = 256 * 1024

    fun exceedsClipboardLimit(text: String): Boolean {
        return text.toByteArray(Charsets.UTF_8).size > SAFE_CLIPBOARD_BYTES
    }

    fun formatBlockForExport(block: CommandBlock): String = buildString {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        appendLine("# TermiX Command Output")
        appendLine("# Command : ${block.command}")
        appendLine("# Dir     : ${block.workingDir}")
        appendLine("# Time    : ${fmt.format(Date(block.timestamp))}")
        appendLine("# Exit    : ${block.exitCode ?: "running"} (${block.durationMs}ms)")
        appendLine("# ----------------------------------------")
        appendLine(AnsiParser.stripAnsi(block.plainOutput))
    }

    fun formatSessionForExport(tabTitle: String, blocks: List<CommandBlock>): String = buildString {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        appendLine("# TermiX Session Transcript: $tabTitle")
        appendLine("# Exported: ${fmt.format(Date())}")
        appendLine("# Blocks  : ${blocks.size}")
        appendLine("==========================================")
        appendLine()
        blocks.forEach { block ->
            appendLine("[${block.workingDir}] $ ${block.command}  (exit=${block.exitCode ?: "?"}, ${block.durationMs}ms)")
            val clean = AnsiParser.stripAnsi(block.plainOutput)
            if (clean.isNotBlank()) {
                appendLine(clean)
            }
            appendLine("------------------------------------------")
        }
    }

    suspend fun saveTextToDownloads(
        context: Context,
        content: String,
        prefix: String = "output",
        customFileName: String? = null
    ): ExportedFileResult = withContext(Dispatchers.IO) {
        val safePrefix = prefix
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trim('_')
            .take(28)
            .ifBlank { "output" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val rawName = customFileName?.trim()?.takeIf { it.isNotBlank() }
            ?: "termix_${safePrefix}_$stamp.txt"
        val fileName = if (rawName.endsWith(".txt", ignoreCase = true) || rawName.endsWith(".log", ignoreCase = true)) {
            rawName
        } else {
            "$rawName.txt"
        }

        val bytes = content.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TermiX")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create file in Downloads/TermiX")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                } ?: throw IllegalStateException("Unable to open output stream for $fileName")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
            ExportedFileResult(
                fileName = fileName,
                displayLocation = "Downloads/TermiX/$fileName",
                uri = uri,
                byteSize = bytes.size
            )
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "TermiX"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, fileName)
            outFile.writeBytes(bytes)
            val uri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            }.getOrNull()
            ExportedFileResult(
                fileName = fileName,
                displayLocation = outFile.absolutePath,
                uri = uri,
                byteSize = bytes.size
            )
        }
    }

    fun shareTextOrFile(
        context: Context,
        title: String,
        plainText: String,
        exportedUri: Uri? = null
    ) {
        val intent = if (exportedUri != null || exceedsClipboardLimit(plainText)) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                if (exportedUri != null) {
                    putExtra(Intent.EXTRA_STREAM, exportedUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    putExtra(Intent.EXTRA_TEXT, plainText.take(64_000))
                }
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, plainText)
            }
        }
        val chooser = Intent.createChooser(intent, "Share Terminal Output").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun formatByteSize(bytes: Int): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
    }
}
