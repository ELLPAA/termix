package dev.termix.app.engine

import dev.termix.app.model.ShellIntegrationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Consent-based OSC 133 + OSC 7 shell integration installer for Termux Bash & Zsh.
 *
 * Never modifies shell rc files automatically; installs only on explicit user action.
 */
class ShellIntegrationManager(private val sshTransport: SshTransport) {

    companion object {
        const val HOOK_REMOTE_PATH = "~/.config/termix/shell_integration.sh"
        const val MARKER = "TERMIX_OSC133"
        const val SOURCE_LINE =
            "[ -f \"\$HOME/.config/termix/shell_integration.sh\" ] && . \"\$HOME/.config/termix/shell_integration.sh\" # TERMIX_OSC133"

        fun buildHookScript(): String = """
# TermiX OSC 133 + live CWD shell integration (Bash & Zsh)
if [ -n "${'$'}__TERMIX_OSC133_LOADED" ]; then
  return 0 2>/dev/null || true
fi
__TERMIX_OSC133_LOADED=1
export COLORTERM="${'$'}{COLORTERM:-truecolor}"

__termix_osc() {
  if [ -n "${'$'}TMUX" ]; then
    printf '\033Ptmux;\033\033]%s\007\033\\' "${'$'}1"
  else
    printf '\033]%s\007' "${'$'}1"
  fi
}

if [ -n "${'$'}TMUX" ]; then
  tmux set -g allow-passthrough on 2>/dev/null || true
fi

__termix_prompt_open=0

if [ -n "${'$'}BASH_VERSION" ]; then
  if [ -n "${'$'}TMUX" ]; then
    __TERMIX_B_TAG='\[\033Ptmux;\033\033]133;B\007\033\\\]'
    __TERMIX_C_SEQ=${'$'}'\033Ptmux;\033\033]133;C\007\033\\'
  else
    __TERMIX_B_TAG='\[\033]133;B\007\]'
    __TERMIX_C_SEQ=${'$'}'\033]133;C\007'
  fi

  case "${'$'}PS0" in
    *"133;C"*) ;;
    *) PS0="${'$'}{PS0}${'$'}__TERMIX_C_SEQ" ;;
  esac

  __termix_bash_precmd() {
    local __termix_ec=${'$'}?
    if [ "${'$'}__termix_prompt_open" = "1" ]; then
      __termix_osc "133;D;${'$'}__termix_ec"
    fi
    __termix_prompt_open=1
    __termix_osc "133;P;cwd=${'$'}PWD"
    __termix_osc "133;A"
    case "${'$'}PS1" in
      *"133;B"*) ;;
      *) PS1="${'$'}{PS1}${'$'}__TERMIX_B_TAG" ;;
    esac
  }

  case ";${'$'}PROMPT_COMMAND;" in
    *";__termix_bash_precmd;"*) ;;
    ";;") PROMPT_COMMAND="__termix_bash_precmd" ;;
    *) PROMPT_COMMAND="__termix_bash_precmd;${'$'}PROMPT_COMMAND" ;;
  esac
elif [ -n "${'$'}ZSH_VERSION" ]; then
  autoload -Uz add-zsh-hook 2>/dev/null || true
  if [ -n "${'$'}TMUX" ]; then
    __TERMIX_Z_B_TAG=${'$'}'%{\033Ptmux;\033\033]133;B\007\033\\%}'
  else
    __TERMIX_Z_B_TAG=${'$'}'%{\033]133;B\007%}'
  fi

  __termix_zsh_precmd() {
    local __termix_ec=${'$'}?
    if [ "${'$'}__termix_prompt_open" = "1" ]; then
      __termix_osc "133;D;${'$'}__termix_ec"
    fi
    __termix_prompt_open=1
    __termix_osc "133;P;cwd=${'$'}PWD"
    __termix_osc "133;A"
    case "${'$'}PROMPT" in
      *"133;B"*) ;;
      *) PROMPT="${'$'}{PROMPT}${'$'}__TERMIX_Z_B_TAG" ;;
    esac
  }

  __termix_zsh_preexec() {
    local __termix_b64
    __termix_b64=${'$'}(printf '%s' "${'$'}1" | base64 | tr -d '\r\n')
    __termix_osc "133;C;cmd_b64=${'$'}__termix_b64"
  }

  if typeset -f add-zsh-hook >/dev/null 2>&1; then
    add-zsh-hook precmd __termix_zsh_precmd
    add-zsh-hook preexec __termix_zsh_preexec
  fi
fi
""".trimStart()
    }

    suspend fun checkStatus(): ShellIntegrationStatus = withContext(Dispatchers.IO) {
        val cmd = """
            if [ -s "${'$'}HOME/.config/termix/shell_integration.sh" ]; then echo "TERMIX_FILE_OK"; fi
            if grep -q "$MARKER" "${'$'}HOME/.bashrc" 2>/dev/null || grep -q "$MARKER" "${'$'}HOME/.zshrc" 2>/dev/null; then echo "TERMIX_RC_OK"; fi
            true
        """.trimIndent()
        val result = sshTransport.execBackground(cmd, timeoutMs = 8_000L)
        result.fold(
            onSuccess = { exec ->
                if (exec.exitCode != 0) {
                    ShellIntegrationStatus.ERROR
                } else {
                    val tokens = exec.stdout.lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .toSet()
                    val hasFile = "TERMIX_FILE_OK" in tokens
                    val hasRc = "TERMIX_RC_OK" in tokens
                    when {
                        hasFile && hasRc -> ShellIntegrationStatus.INSTALLED
                        hasFile || hasRc -> ShellIntegrationStatus.PARTIALLY_INSTALLED
                        else -> ShellIntegrationStatus.NOT_INSTALLED
                    }
                }
            },
            onFailure = { ShellIntegrationStatus.ERROR }
        )
    }

    suspend fun install(): Result<Unit> = withContext(Dispatchers.IO) {
        val mkRes = sshTransport.execBackground(
            "mkdir -p \"${'$'}HOME/.config/termix\"",
            timeoutMs = 8_000L
        )
        if (mkRes.isFailure) {
            return@withContext Result.failure(
                mkRes.exceptionOrNull() ?: IllegalStateException("Failed to create ~/.config/termix")
            )
        }
        val mkExec = mkRes.getOrThrow()
        if (mkExec.exitCode != 0) {
            return@withContext Result.failure(
                IllegalStateException(mkExec.stderr.ifBlank { "mkdir ~/.config/termix exited with ${mkExec.exitCode}" })
            )
        }

        val scriptBytes = buildHookScript().toByteArray(Charsets.UTF_8)
        val writeRes = sshTransport.writeFileAtomic(
            remotePath = HOOK_REMOTE_PATH,
            bytes = scriptBytes,
            preserveMode = false,
            explicitMode = 0b110_100_100
        )
        if (writeRes.isFailure) return@withContext writeRes

        val rcCmd = """
            chmod 644 "${'$'}HOME/.config/termix/shell_integration.sh" &&
            touch "${'$'}HOME/.bashrc" &&
            (grep -q "$MARKER" "${'$'}HOME/.bashrc" || printf '\n%s\n' '$SOURCE_LINE' >> "${'$'}HOME/.bashrc") &&
            if [ -f "${'$'}HOME/.zshrc" ] || command -v zsh >/dev/null 2>&1; then
              touch "${'$'}HOME/.zshrc" &&
              (grep -q "$MARKER" "${'$'}HOME/.zshrc" || printf '\n%s\n' '$SOURCE_LINE' >> "${'$'}HOME/.zshrc")
            fi
        """.trimIndent()

        val rcExecRes = sshTransport.execBackground(rcCmd, timeoutMs = 10_000L)
        if (rcExecRes.isFailure) {
            return@withContext Result.failure(
                rcExecRes.exceptionOrNull() ?: IllegalStateException("Failed to update shell RC file")
            )
        }
        val exec = rcExecRes.getOrThrow()
        if (exec.exitCode != 0) {
            return@withContext Result.failure(
                IllegalStateException(exec.stderr.ifBlank { "Shell RC update exited with ${exec.exitCode}" })
            )
        }

        // Verify actual disk state immediately after install
        val verified = checkStatus()
        if (verified != ShellIntegrationStatus.INSTALLED) {
            return@withContext Result.failure(
                IllegalStateException("Hook verification failed after install (status=$verified)")
            )
        }
        Result.success(Unit)
    }

    suspend fun uninstall(): Result<Unit> = withContext(Dispatchers.IO) {
        val cmd = """
            if [ -f "${'$'}HOME/.bashrc" ]; then
              grep -v "$MARKER" "${'$'}HOME/.bashrc" > "${'$'}HOME/.bashrc.termix_tmp" && mv "${'$'}HOME/.bashrc.termix_tmp" "${'$'}HOME/.bashrc"
            fi &&
            if [ -f "${'$'}HOME/.zshrc" ]; then
              grep -v "$MARKER" "${'$'}HOME/.zshrc" > "${'$'}HOME/.zshrc.termix_tmp" && mv "${'$'}HOME/.zshrc.termix_tmp" "${'$'}HOME/.zshrc"
            fi &&
            rm -f "${'$'}HOME/.config/termix/shell_integration.sh"
        """.trimIndent()

        sshTransport.execBackground(cmd, timeoutMs = 10_000L).mapCatching { exec ->
            if (exec.exitCode != 0) {
                throw IllegalStateException(exec.stderr.ifBlank { "Uninstall failed with exit ${exec.exitCode}" })
            }
            Unit
        }
    }
}
