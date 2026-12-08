package dev.termix.app.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.termix.app.MainActivity
import dev.termix.app.model.SshCommandBlock
import java.util.Locale

/**
 * Posts redacted completion alerts when a long-running (>15s) SSH command finishes
 * while TermiX is in the background.
 */
object CommandAlertNotifier {

    const val CHANNEL_ID = "termix_command_alerts"
    const val EXTRA_STAGE_AI_BLOCK_ID = "dev.termix.app.termix.EXTRA_STAGE_AI_BLOCK_ID"
    private const val MIN_ALERT_DURATION_MS = 15_000L

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Long Command Alerts",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notifies when SSH commands running >=15s finish while TermiX is in background"
                }
                mgr.createNotificationChannel(ch)
            }
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    fun maybeNotifyCommandFinished(
        context: Context,
        block: SshCommandBlock,
        isAppInBackground: Boolean
    ) {
        if (!isAppInBackground) return
        if (block.durationMs < MIN_ALERT_DURATION_MS) return
        if (!hasNotificationPermission(context)) return

        ensureChannel(context)
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return

        val durationSec = String.format(Locale.US, "%.1fs", block.durationMs / 1000.0)
        val redactedCmd = SecretRedactor.redact(block.command).redactedText
            .replace('\n', ' ')
            .take(72)

        val isFailure = block.exitCode != 0 || block.problems.isNotEmpty()
        val title = if (block.exitCode == 0) {
            "✓ Completed ($durationSec): $redactedCmd"
        } else {
            "✗ Failed • Exit ${block.exitCode} ($durationSec): $redactedCmd"
        }

        val lastMeaningfulLine = block.problems.firstOrNull()?.let {
            "${it.locationLabel} ${it.message}"
        } ?: block.plainText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .lastOrNull()
            .orEmpty()

        val redactedSnippet = SecretRedactor.redact(lastMeaningfulLine).redactedText
            .take(180)
            .ifBlank { "Working dir: ${block.workingDir}" }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            block.id.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(dev.termix.app.R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(redactedSnippet)
            .setStyle(NotificationCompat.BigTextStyle().bigText(redactedSnippet))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "Open Terminal", openPending)

        if (isFailure) {
            val aiIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_STAGE_AI_BLOCK_ID, block.id)
            }
            val aiPending = PendingIntent.getActivity(
                context,
                block.id.hashCode() xor 0x5A5A,
                aiIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Pack Error for AI", aiPending)
        }

        mgr.notify(5100 + (block.id.hashCode() and 0x0FFF), builder.build())
    }
}
