package dev.termix.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.termix.app.model.BuiltInThemes
import dev.termix.app.model.ClipboardEntry
import dev.termix.app.model.CommandSnippet
import dev.termix.app.model.CursorStyle
import dev.termix.app.model.SshConnectionConfig
import dev.termix.app.model.SshdConfigMode
import dev.termix.app.model.TerminalFont
import dev.termix.app.model.TerminalThemeProfile
import dev.termix.app.model.TermuxImportSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.termixDataStore by preferencesDataStore(name = "termix_prefs")

data class TermixPreferencesSnapshot(
    val activeThemeId: String = BuiltInThemes.first().id,
    val customThemes: List<TerminalThemeProfile> = emptyList(),
    val font: TerminalFont = TerminalFont.JETBRAINS_MONO,
    val fontSizeSp: Float = 13.5f,
    val cursorStyle: CursorStyle = CursorStyle.BLOCK,
    val backgroundOpacity: Float = 1.0f,
    val clipboardHistory: List<ClipboardEntry> = emptyList(),
    val snippets: List<CommandSnippet> = DefaultSnippets,
    val lastTermuxImport: TermuxImportSummary? = null,
    val sshConfig: SshConnectionConfig = SshConnectionConfig(),
    val pinnedHostKeys: Map<String, String> = emptyMap()
)

val DefaultSnippets = listOf(
    CommandSnippet(
        id = "snip_sysinfo",
        name = "Device & Storage Info",
        description = "Inspect kernel, architecture, and free storage",
        commandTemplate = "sh ~/scripts/sysinfo.sh",
        category = "System",
        isFavorite = true
    ),
    CommandSnippet(
        id = "snip_ansi_test",
        name = "ANSI TrueColor Test",
        description = "Verify 16-color + 24-bit palette & link tap-to-copy",
        commandTemplate = "sh ~/scripts/ansi_demo.sh",
        category = "Appearance",
        isFavorite = true
    ),
    CommandSnippet(
        id = "snip_find_large",
        name = "Find Files by Name",
        description = "Search recursively inside a directory",
        commandTemplate = "find {{dir}} -name \"*{{pattern}}*\"",
        category = "Files"
    ),
    CommandSnippet(
        id = "snip_ping",
        name = "Ping Host",
        description = "Check latency and packet loss",
        commandTemplate = "ping -c {{count}} {{host}}",
        category = "Network"
    ),
    CommandSnippet(
        id = "snip_osc52",
        name = "Copy via OSC 52",
        description = "Sync text directly to Android clipboard via escape code",
        commandTemplate = "clip \"{{text}}\"",
        category = "Clipboard"
    ),
    CommandSnippet(
        id = "snip_termux_backup",
        name = "Termux Backup Command",
        description = "Run inside Termux to archive home & dpkg package list",
        commandTemplate = "tar -zcf /sdcard/Download/termux-backup.tar.gz -C /data/data/com.termux/files ./home ./usr/var/lib/dpkg",
        category = "Termux"
    ),
    CommandSnippet(
        id = "snip_save_last",
        name = "Save Last Output to Downloads",
        description = "Export previous command output as a .txt file in Downloads/TermiX",
        commandTemplate = "save-last {{filename}}",
        category = "Export"
    ),
    CommandSnippet(
        id = "snip_gen_log",
        name = "Large Output Overflow Test",
        description = "Generate ~380KB log output to test Search & Auto-Save to Downloads",
        commandTemplate = "gen-log 5500",
        category = "Export"
    )
)

class TermixPreferencesRepository(private val context: Context) {

    private object Keys {
        val ACTIVE_THEME_ID = stringPreferencesKey("active_theme_id")
        val CUSTOM_THEMES = stringPreferencesKey("custom_themes_json")
        val FONT_FAMILY = stringPreferencesKey("font_family")
        val FONT_SIZE_SP = floatPreferencesKey("font_size_sp")
        val CURSOR_STYLE = stringPreferencesKey("cursor_style")
        val BG_OPACITY = floatPreferencesKey("bg_opacity")
        val CLIPBOARD_HISTORY = stringPreferencesKey("clipboard_history_json")
        val SNIPPETS = stringPreferencesKey("snippets_json")
        val LAST_TERMUX_IMPORT = stringPreferencesKey("last_termux_import_json")
        val SSH_CONFIG_JSON = stringPreferencesKey("ssh_config_json")
        val PINNED_HOST_KEYS_JSON = stringPreferencesKey("pinned_host_keys_json")
    }

    val preferencesFlow: Flow<TermixPreferencesSnapshot> = context.termixDataStore.data.map { prefs ->
        val customThemes = prefs[Keys.CUSTOM_THEMES]?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { TerminalThemeProfile.fromJson(arr.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        } ?: emptyList()

        val clipboard = prefs[Keys.CLIPBOARD_HISTORY]?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { ClipboardEntry.fromJson(arr.getJSONObject(it)) }
            }.getOrDefault(emptyList())
        } ?: emptyList()

        val snippets = prefs[Keys.SNIPPETS]?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { CommandSnippet.fromJson(arr.getJSONObject(it)) }
            }.getOrNull()
        } ?: DefaultSnippets

        val lastImport = prefs[Keys.LAST_TERMUX_IMPORT]?.let { raw ->
            runCatching { TermuxImportSummary.fromJson(JSONObject(raw)) }.getOrNull()
        }

        val font = prefs[Keys.FONT_FAMILY]?.let {
            runCatching { TerminalFont.valueOf(it) }.getOrNull()
        } ?: TerminalFont.JETBRAINS_MONO

        val cursorStyle = prefs[Keys.CURSOR_STYLE]?.let {
            runCatching { CursorStyle.valueOf(it) }.getOrNull()
        } ?: CursorStyle.BLOCK

        val sshConfig = prefs[Keys.SSH_CONFIG_JSON]?.let { raw ->
            runCatching {
                val obj = JSONObject(raw)
                val mode = runCatching {
                    SshdConfigMode.valueOf(obj.optString("sshdConfigMode", SshdConfigMode.PRESERVE_EXISTING.name))
                }.getOrDefault(SshdConfigMode.PRESERVE_EXISTING)
                SshConnectionConfig(
                    host = obj.optString("host", "127.0.0.1"),
                    port = obj.optInt("port", 8022),
                    username = obj.optString("username", "termux"),
                    sshdConfigMode = mode,
                    useTmuxSession = obj.optBoolean("useTmuxSession", false),
                    autoReconnect = obj.optBoolean("autoReconnect", true)
                )
            }.getOrNull()
        } ?: SshConnectionConfig()

        val pinnedKeys = prefs[Keys.PINNED_HOST_KEYS_JSON]?.let { raw ->
            runCatching {
                val obj = JSONObject(raw)
                buildMap {
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.optString(k, "")
                        if (v.isNotBlank()) put(k, v)
                    }
                }
            }.getOrNull()
        } ?: emptyMap()

        TermixPreferencesSnapshot(
            activeThemeId = prefs[Keys.ACTIVE_THEME_ID] ?: BuiltInThemes.first().id,
            customThemes = customThemes,
            font = font,
            fontSizeSp = prefs[Keys.FONT_SIZE_SP] ?: 13.5f,
            cursorStyle = cursorStyle,
            backgroundOpacity = prefs[Keys.BG_OPACITY] ?: 1.0f,
            clipboardHistory = clipboard,
            snippets = snippets,
            lastTermuxImport = lastImport,
            sshConfig = sshConfig,
            pinnedHostKeys = pinnedKeys
        )
    }

    suspend fun setActiveThemeId(id: String) {
        context.termixDataStore.edit { it[Keys.ACTIVE_THEME_ID] = id }
    }

    suspend fun saveCustomThemes(themes: List<TerminalThemeProfile>) {
        val arr = JSONArray().apply { themes.forEach { put(it.toJson()) } }
        context.termixDataStore.edit { it[Keys.CUSTOM_THEMES] = arr.toString() }
    }

    suspend fun setFont(font: TerminalFont) {
        context.termixDataStore.edit { it[Keys.FONT_FAMILY] = font.name }
    }

    suspend fun setFontSize(sizeSp: Float) {
        context.termixDataStore.edit { it[Keys.FONT_SIZE_SP] = sizeSp.coerceIn(10f, 24f) }
    }

    suspend fun setCursorStyle(style: CursorStyle) {
        context.termixDataStore.edit { it[Keys.CURSOR_STYLE] = style.name }
    }

    suspend fun setBackgroundOpacity(opacity: Float) {
        context.termixDataStore.edit { it[Keys.BG_OPACITY] = opacity.coerceIn(0.65f, 1.0f) }
    }

    suspend fun saveClipboardHistory(entries: List<ClipboardEntry>) {
        val arr = JSONArray().apply { entries.take(50).forEach { put(it.toJson()) } }
        context.termixDataStore.edit { it[Keys.CLIPBOARD_HISTORY] = arr.toString() }
    }

    suspend fun saveSnippets(snippets: List<CommandSnippet>) {
        val arr = JSONArray().apply { snippets.forEach { put(it.toJson()) } }
        context.termixDataStore.edit { it[Keys.SNIPPETS] = arr.toString() }
    }

    suspend fun saveLastTermuxImport(summary: TermuxImportSummary) {
        context.termixDataStore.edit { it[Keys.LAST_TERMUX_IMPORT] = summary.toJson().toString() }
    }

    suspend fun saveSshConfig(config: SshConnectionConfig) {
        val obj = JSONObject().apply {
            put("host", config.host.trim().ifBlank { "127.0.0.1" })
            put("port", config.port.coerceIn(1, 65535))
            put("username", config.username.trim().ifBlank { "termux" })
            put("sshdConfigMode", config.sshdConfigMode.name)
            put("useTmuxSession", config.useTmuxSession)
            put("autoReconnect", config.autoReconnect)
        }
        context.termixDataStore.edit { it[Keys.SSH_CONFIG_JSON] = obj.toString() }
    }

    suspend fun getPinnedHostKey(hostPort: String): String? {
        val prefs = context.termixDataStore.data.first()
        val raw = prefs[Keys.PINNED_HOST_KEYS_JSON] ?: return null
        return runCatching {
            JSONObject(raw).optString(hostPort, "").ifBlank { null }
        }.getOrNull()
    }

    suspend fun savePinnedHostKey(hostPort: String, fingerprint: String) {
        context.termixDataStore.edit { prefs ->
            val obj = prefs[Keys.PINNED_HOST_KEYS_JSON]?.let {
                runCatching { JSONObject(it) }.getOrNull()
            } ?: JSONObject()
            obj.put(hostPort, fingerprint)
            prefs[Keys.PINNED_HOST_KEYS_JSON] = obj.toString()
        }
    }

    suspend fun clearPinnedHostKey(hostPort: String) {
        context.termixDataStore.edit { prefs ->
            val obj = prefs[Keys.PINNED_HOST_KEYS_JSON]?.let {
                runCatching { JSONObject(it) }.getOrNull()
            } ?: return@edit
            obj.remove(hostPort)
            prefs[Keys.PINNED_HOST_KEYS_JSON] = obj.toString()
        }
    }
}
