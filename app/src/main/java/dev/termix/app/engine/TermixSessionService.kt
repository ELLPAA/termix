package dev.termix.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.termix.app.MainActivity
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

private const val TAG = "TermixSessionService"
private const val CHANNEL_ID = "termix_ssh_session"
private const val NOTIFICATION_ID = 4022

class TermixSessionService : Service() {

    companion object {
        const val ACTION_START = "dev.termix.app.termix.action.START_SSH_SERVICE"
        const val ACTION_STOP = "dev.termix.app.termix.action.STOP_SSH_SERVICE"
        const val ACTION_DISCONNECT = "dev.termix.app.termix.action.DISCONNECT_SSH"
        const val EXTRA_HOST_PORT = "extra_host_port"

        private val _disconnectRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val disconnectRequests: SharedFlow<Unit> = _disconnectRequests.asSharedFlow()

        fun start(context: Context, hostPort: String) {
            val intent = Intent(context, TermixSessionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_HOST_PORT, hostPort)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to start foreground service: ${err.message}")
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, TermixSessionService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.stopService(intent)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            ACTION_DISCONNECT -> {
                _disconnectRequests.tryEmit(Unit)
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
            else -> {
                val hostPort = intent?.getStringExtra(EXTRA_HOST_PORT).orEmpty().ifBlank { "127.0.0.1:8022" }
                promoteToForeground(hostPort)
                return START_STICKY
            }
        }
    }

    private fun promoteToForeground(hostPort: String) {
        ensureNotificationChannel()
        val notification = buildNotification(hostPort)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { err ->
            Log.w(TAG, "startForeground failed (notifications may be restricted): ${err.message}")
        }
    }

    private fun stopForegroundAndSelf() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "TermiX SSH Session",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Keeps active local Termux SSH/PTY session alive across app switches"
                    setShowBadge(false)
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(hostPort: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, TermixSessionService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPendingIntent = PendingIntent.getService(
            this,
            101,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth) // fallback safe system icon, replaced below if needed
            .setSmallIcon(dev.termix.app.R.mipmap.ic_launcher_round)
            .setContentTitle("TermiX SSH active — $hostPort")
            .setContentText("Persistent PTY & SFTP link to Termux")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Disconnect", disconnectPendingIntent)
            .build()
    }
}
