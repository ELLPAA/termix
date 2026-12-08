package dev.termix.app.engine

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import java.io.File

object AiBridgeShareHelper {

    const val MAX_INLINE_TEXT_BYTES = 80_000

    fun utf8ByteSize(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    fun estimateTokens(text: String): Int = (text.length + 3) / 4

    fun copyPromptSensitive(
        context: Context,
        clipboardManager: ClipboardManager,
        promptText: String
    ) {
        val clip = ClipData.newPlainText("TermiX AI Context", promptText).apply {
            description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        clipboardManager.setPrimaryClip(clip)
    }

    /**
     * Shares prompt via ACTION_SEND:
     * - <= 80 KB (unless forceFile == true): inline text/plain EXTRA_TEXT
     * - > 80 KB or forceFile == true: FileProvider URI from cacheDir/ai_bridge/
     */
    fun launchShareIntent(
        context: Context,
        promptText: String,
        sessionNonce: String,
        forceFile: Boolean = false
    ): Result<Boolean> = runCatching {
        val byteSize = utf8ByteSize(promptText)
        val useFileStream = forceFile || byteSize > MAX_INLINE_TEXT_BYTES

        val sendIntent = if (!useFileStream) {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "TermiX Context (session=$sessionNonce)")
                putExtra(Intent.EXTRA_TEXT, promptText)
            }
        } else {
            val dir = File(context.cacheDir, "ai_bridge").apply { mkdirs() }
            // Prune stale bridge context files older than 24 hours
            val cutoff = System.currentTimeMillis() - 86_400_000L
            dir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) runCatching { f.delete() }
            }
            val file = File(dir, "termix_context_${sessionNonce}.txt")
            file.writeText(promptText, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "TermiX Context (session=$sessionNonce)")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Attached TermiX context pack (session=$sessionNonce). Reply inside a single code block starting with: @@termix-bridge v1 session=$sessionNonce"
                )
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("TermiX Context", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }

        val chooser = Intent.createChooser(sendIntent, "Send Project Context to AI").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        useFileStream
    }
}
