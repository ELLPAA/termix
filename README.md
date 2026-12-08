# TermiX

**TermiX** is a 100% Free and Open Source (FOSS) Android SSH + 2D PTY + SFTP terminal frontend designed for **Termux** (`127.0.0.1:8022`) and remote SSH hosts—with zero proprietary SDKs, zero analytics/telemetry, and zero API keys required.

## Architecture

TermiX does **not** fork or bundle Termux's bootstrap environment. Instead, it connects cleanly to your **existing Termux installation** over local loopback SSH/SFTP (`127.0.0.1:8022` via `mwiede/jsch` + BouncyCastle `Ed25519`) and authenticates with a hardware-backed Android Keystore-wrapped `ssh-ed25519` keypair. When disconnected, an isolated local preview fallback keeps tabs and themes interactive.

```text
TermiX (Jetpack Compose UI + 2D VT/ANSI Engine)
  ├── Hardware-wrapped Ed25519 key (AndroidKeyStore AES-GCM)
  ├── SSH + PTY + SFTP Transport (127.0.0.1:8022 or remote host)
  │     ├── 2D Terminal Canvas (TrueColor, Alt-Screen, Mouse, OSC 52, tmux passthrough)
  │     ├── OSC 133 Command Block Capture & >15s Background Alerts
  │     └── SFTP Atomic Diff Patcher & Share-to-Project Dropzone
  └── Termux (F-Droid / GitHub build with sshd)
```

## Key Features

- **Real 2D VT100/xterm-256color/TrueColor Terminal**: Smooth interactive rendering for `vim`, `nvim`, `htop`, `btop`, `git log`, and `tmux` (`COLORTERM=truecolor`), with soft-wrap-aware copy selection and full-size OSC 52 clipboard support (including `tmux` DCS passthrough).
- **Ed25519 Keystore Auth & TOFU Pinning**: Generates an `ssh-ed25519` keypair whose private key is wrapped at rest by Android Keystore (`AES/GCM/NoPadding`), plus Trust-On-First-Use (TOFU) host key fingerprint pinning and mismatch warnings.
- **One-Step Termux Onboarding**: Pre-fills `ssh-ed25519` key authorization, starts `sshd` on port `8022` without touching customized `sshd_config`, and supports optional `RUN_COMMAND` auto-setup when `allow-external-apps = true` is configured.
- **OSC 133 Command Blocks & Dual-Mode Composer**: Consent-based shell integration captures command exit codes, durations, live working directory (`OSC 7`), and clickable file/line errors, plus raw PTY vs. drafted multi-line command composition and background completion alerts (`>15s`).
- **Share-to-Project SFTP Dropzone**: Share files/images from any Android app straight into your Termux project folder over atomic SFTP writes (`tmp + chmod + rename`).
- **API-Free AI Coding Bridge (`@@termix-bridge v1`)**: Pack selected project files + command errors (automatically scrubbed by a 3-layer secret redactor) to share with any external AI app via Android Share Sheet or clipboard—then validate, diff-preview (`java-diff-utils`), atomically patch over SFTP, and roll back anytime with 1-tap AI Undo.

## Quick Start

1. Install **Termux** from F-Droid or GitHub Releases (do not mix Google Play and F-Droid builds).
2. Open **TermiX** and tap **Setup Termux SSH** in the top bar.
3. Tap **Copy Setup Command & Open Termux** (or **Auto-Setup via Termux** if `allow-external-apps = true` is enabled in `~/.termux/termux.properties`).
4. Paste and press Enter in Termux to authorize TermiX's Ed25519 public key and start `sshd`, then return to **TermiX** and tap **Connect**.
5. *(Optional)* Enable **Attach/create tmux session** in Termux SSH Setup for persistent sessions, and on Android 12–16 disable Phantom Process Killer (or keep a persistent `tmux` session + TermiX foreground service notification active) so long builds stay alive.

## Security & Threat Model

- **Zero Telemetry & Zero Network Calls Outside SSH**: TermiX makes no background HTTP/analytics connections and bundles no Google Play Services or Firebase libraries (`dependenciesInfo` disabled for reproducible F-Droid/IzzyOnDroid APKs).
- **Key Storage**: Your `ssh-ed25519` private key is encrypted at rest using an Android Keystore AES-256-GCM key before storage in app-private files.
- **Host Verification**: First SSH connection pins the server's host key fingerprint in DataStore preferences; any subsequent fingerprint mismatch blocks auto-connect and prompts explicit user verification.
- **3-Layer Secret Redaction**: Before packing context in the AI Coding Bridge, TermiX skips `.env`/key files, applies entropy + prefix regex redaction (API keys, private keys, JWTs, bearer tokens), and previews exact payloads before sharing.
- **Explicit Consent for Patching**: Parsed `@@termix-bridge v1` diffs are never auto-applied on focus; every hunk is SHA-256 verified against remote SFTP state, diff-previewed, and backed up in an undo stack.

## Building from Source

Requires Android SDK (API 36) and JDK 17+.

```bash
# Default build
gradle :app:assembleDebug

# F-Droid / IzzyOnDroid release applicationId build
gradle :app:assembleRelease -PTERMIX_APP_ID=dev.termix.app

# Run JVM & Robolectric unit tests
gradle :app:testDebugUnitTest
```

## License

Licensed under the **Apache License, Version 2.0**. See [LICENSE](LICENSE) for full text.
