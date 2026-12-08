package dev.termix.app.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import dev.termix.app.model.PendingShareItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface IncomingIntentAction {
    data object None : IncomingIntentAction
    data class AiBridgePayload(val rawText: String) : IncomingIntentAction
    data class ShareItems(val items: List<PendingShareItem>) : IncomingIntentAction
    data class StageAiBlock(val blockId: String) : IncomingIntentAction
}

object ShareToProjectHelper {

    fun sanitizeFileName(rawName: String?, fallbackPrefix: String = "shared_file"): String {
        val raw = rawName.orEmpty()
            .replace('\u0000', ' ')
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        val cleaned = raw
            .replace(Regex("""\.\.+"""), ".")
            .replace(Regex("""[\p{Cntrl}]"""), "")
            .trim('.')
            .trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            "${fallbackPrefix}_$stamp"
        } else {
            cleaned.take(180)
        }
    }

    fun indexedCollisionName(fileName: String, index: Int): String {
        val clean = sanitizeFileName(fileName)
        val dot = clean.lastIndexOf('.')
        return if (dot > 0 && dot < clean.length - 1) {
            val stem = clean.substring(0, dot)
            val ext = clean.substring(dot)
            "${stem}_${index}$ext"
        } else {
            "${clean}_${index}"
        }
    }

    fun computeRelativePath(
        remoteFullPath: String,
        remoteCwd: String,
        homeDir: String = Osc133StreamTap.DEFAULT_TERMUX_HOME
    ): String {
        val normFull = normalizePosixPath(remoteFullPath, homeDir)
        val normCwd = normalizePosixPath(remoteCwd, homeDir)
        val normHome = normalizePosixPath(homeDir, homeDir)

        if (normCwd.isNotEmpty()) {
            val prefix = if (normCwd == "/") "/" else "$normCwd/"
            if (normFull.startsWith(prefix)) {
                val rel = normFull.removePrefix(prefix)
                return if (!rel.contains('/')) "./$rel" else rel
            }
        }

        if (normHome.isNotEmpty() && normFull.startsWith("$normHome/")) {
            return "~/${normFull.removePrefix("$normHome/")}"
        }
        if (normFull == normHome && normHome.isNotEmpty()) {
            return "~"
        }
        return normFull
    }

    fun shellEscapePath(path: String): String {
        if (path.isEmpty()) return "''"
        val safeUnquoted = Regex("""^[A-Za-z0-9._/~+-]+$""")
        if (safeUnquoted.matches(path)) return path
        if (path.startsWith("~/")) {
            val tail = path.removePrefix("~/")
            return "~/'${tail.replace("'", "'\"'\"'")}'"
        }
        return "'${path.replace("'", "'\"'\"'")}'"
    }

    private fun normalizePosixPath(path: String, homeDir: String): String {
        val trimmed = path.trim()
        val expanded = when {
            trimmed == "~" -> homeDir
            trimmed.startsWith("~/") -> "${homeDir.trimEnd('/')}/${trimmed.removePrefix("~/")}"
            else -> trimmed
        }
        if (expanded == "/") return "/"
        return expanded.replace(Regex("/+"), "/").trimEnd('/')
    }

    fun resolvePendingItemsFromUris(context: Context, uris: List<Uri>): List<PendingShareItem> {
        return uris.mapNotNull { uri ->
            resolveUriItem(context, uri)
        }
    }

    fun parseIncomingIntent(context: Context, intent: Intent?): IncomingIntentAction {
        if (intent == null) return IncomingIntentAction.None

        val stageBlockId = intent.getStringExtra(CommandAlertNotifier.EXTRA_STAGE_AI_BLOCK_ID)
        if (!stageBlockId.isNullOrBlank()) {
            return IncomingIntentAction.StageAiBlock(stageBlockId)
        }

        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (streamUri != null) {
                    val item = resolveUriItem(context, streamUri)
                    if (item != null) IncomingIntentAction.ShareItems(listOf(item))
                    else IncomingIntentAction.None
                } else {
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (!text.isNullOrBlank()) {
                        if (text.contains("@@termix-bridge") || text.contains("@@aibridge")) {
                            IncomingIntentAction.AiBridgePayload(text)
                        } else {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.take(40)
                            val rawName = if (!subject.isNullOrBlank()) "${sanitizeFileName(subject)}.txt" else "snippet_$stamp.txt"
                            IncomingIntentAction.ShareItems(
                                listOf(
                                    PendingShareItem(
                                        inlineText = text,
                                        fileName = sanitizeFileName(rawName),
                                        mimeType = intent.type ?: "text/plain",
                                        sizeBytes = text.toByteArray(Charsets.UTF_8).size.toLong()
                                    )
                                )
                            )
                        }
                    } else {
                        IncomingIntentAction.None
                    }
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: extractClipDataUris(intent)
                val items = resolvePendingItemsFromUris(context, uris)
                if (items.isNotEmpty()) IncomingIntentAction.ShareItems(items) else IncomingIntentAction.None
            }

            else -> IncomingIntentAction.None
        }
    }

    private fun extractClipDataUris(intent: Intent): List<Uri> {
        val clip = intent.clipData ?: return emptyList()
        return buildList {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { add(it) }
            }
        }
    }

    private fun resolveUriItem(context: Context, uri: Uri): PendingShareItem? {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        var displayName: String? = null
        var size = -1L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }

        val fallbackName = uri.lastPathSegment?.substringAfterLast('/') ?: "shared_file"
        val cleanName = sanitizeFileName(displayName ?: fallbackName)

        return PendingShareItem(
            uriString = uri.toString(),
            fileName = cleanName,
            mimeType = mime,
            sizeBytes = size.coerceAtLeast(0L)
        )
    }
}
