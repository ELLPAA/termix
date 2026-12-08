package dev.termix.app.engine

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dev.termix.app.model.SshdConfigMode

object TermuxBootstrapHelper {

    const val TERMUX_PACKAGE = "com.termux"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    private const val TERMUX_RUN_COMMAND_ACTION = "com.termux.RUN_COMMAND"
    private const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"

    sealed interface RunCommandResult {
        data object Sent : RunCommandResult
        data object MissingRuntimePermission : RunCommandResult
        data class Failed(val reason: String) : RunCommandResult
    }

    fun isTermuxInstalled(context: Context): Boolean {
        return runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun hasRunCommandPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            PERMISSION_RUN_COMMAND
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun buildBootstrapCommand(
        publicKeyLine: String,
        port: Int,
        mode: SshdConfigMode
    ): String {
        val safeKey = publicKeyLine.trim().replace("'", "'\"'\"'")
        val coreSteps = buildString {
            append("(command -v sshd >/dev/null 2>&1 || pkg install -y openssh) && ")
            append("mkdir -p ~/.ssh && chmod 700 ~/.ssh && ")
            append("(grep -qxF '$safeKey' ~/.ssh/authorized_keys 2>/dev/null || ")
            append("printf '%s\\n' '$safeKey' >> ~/.ssh/authorized_keys) && ")
            append("chmod 600 ~/.ssh/authorized_keys && ")
            append("(command -v tmux >/dev/null 2>&1 || pkg install -y tmux >/dev/null 2>&1 || true)")
        }

        return when (mode) {
            SshdConfigMode.PRESERVE_EXISTING -> buildString {
                append(coreSteps)
                append(" && ")
                append("(pgrep -x sshd >/dev/null || sshd) && ")
                append("echo 'TermiX key added & sshd active (existing sshd_config preserved)'")
            }

            SshdConfigMode.LOCALHOST_HARDENED -> buildString {
                append(coreSteps)
                append(" && ")
                append("CFG=\"\$PREFIX/etc/ssh/sshd_config\" && touch \"\$CFG\" && ")
                append("sed -i '/^ListenAddress /d;/^PasswordAuthentication /d;/^PubkeyAuthentication /d;/^Port /d' \"\$CFG\" && ")
                append("printf '\\nPort $port\\nListenAddress 127.0.0.1\\nPubkeyAuthentication yes\\nPasswordAuthentication no\\n' >> \"\$CFG\" && ")
                append("(pkill -x sshd 2>/dev/null || true) && ")
                append("sshd && ")
                append("echo 'TermiX SSH hardened & running on 127.0.0.1:$port'")
            }
        }
    }

    fun copyAndOpenTermux(context: Context, command: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("TermiX Termux Setup", command))

        val launchIntent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return false

        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    fun tryAutoSetupViaRunCommand(context: Context, command: String): RunCommandResult {
        if (!isTermuxInstalled(context)) {
            return RunCommandResult.Failed("Termux is not installed on this device.")
        }
        if (!hasRunCommandPermission(context)) {
            return RunCommandResult.MissingRuntimePermission
        }

        val intent = Intent(TERMUX_RUN_COMMAND_ACTION).apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }

        return try {
            ContextCompat.startForegroundService(context, intent)
            RunCommandResult.Sent
        } catch (sec: SecurityException) {
            RunCommandResult.Failed(
                "Permission denied (${sec.message ?: "RUN_COMMAND"}). Add allow-external-apps=true to ~/.termux/termux.properties or use 'Copy Setup Command & Open Termux'."
            )
        } catch (illegal: IllegalStateException) {
            RunCommandResult.Failed(
                "Android blocked foreground service start (${illegal.message ?: "IllegalStateException"}). Use 'Copy Setup Command & Open Termux'."
            )
        } catch (notFound: ActivityNotFoundException) {
            RunCommandResult.Failed(
                "Termux RunCommandService component not found (${notFound.message}). Use 'Copy Setup Command & Open Termux'."
            )
        } catch (e: Exception) {
            RunCommandResult.Failed(e.message ?: "Unable to dispatch RUN_COMMAND")
        }
    }
}
