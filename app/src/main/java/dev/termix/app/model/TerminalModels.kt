package dev.termix.app.model

import org.json.JSONObject
import java.util.UUID

enum class DetectedEntityType(val label: String) {
    URL("URL"),
    IP_ADDRESS("IP"),
    FILE_PATH("PATH")
}

data class DetectedEntity(
    val text: String,
    val type: DetectedEntityType
)

data class CommandBlock(
    val id: String = UUID.randomUUID().toString(),
    val command: String,
    val workingDir: String,
    val timestamp: Long = System.currentTimeMillis(),
    val outputLines: List<String> = emptyList(),
    val exitCode: Int? = null,
    val durationMs: Long = 0L,
    val isRunning: Boolean = true,
    val detectedEntities: List<DetectedEntity> = emptyList(),
    val isCollapsed: Boolean = false,
    val isPinned: Boolean = false,
    val savedFilePath: String? = null,
    val stderrLineIndices: Set<Int> = emptySet()
) {
    val plainOutput: String
        get() = outputLines.joinToString("\n")
}

data class TerminalPaneState(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "bash",
    val workingDir: String,
    val blocks: List<CommandBlock> = emptyList(),
    val inputText: String = "",
    val inputCursor: Int = 0,
    val commandHistory: List<String> = emptyList(),
    val historyIndex: Int = -1,
    val isRunning: Boolean = false,
    val selectionMode: Boolean = false,
    val isSearchVisible: Boolean = false,
    val searchQuery: String = "",
    val onlyPinnedFilter: Boolean = false,
    val ctrlActive: Boolean = false,
    val altActive: Boolean = false,
    val envVars: Map<String, String> = emptyMap(),
    val aliases: Map<String, String> = emptyMap()
)

data class TerminalTab(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val primaryPane: TerminalPaneState,
    val secondaryPane: TerminalPaneState? = null,
    val isSplitVertical: Boolean = true, // top/bottom split fits mobile portrait naturally
    val focusedPaneId: String = primaryPane.id
) {
    val isSplit: Boolean get() = secondaryPane != null
    val activePane: TerminalPaneState
        get() = if (secondaryPane != null && secondaryPane.id == focusedPaneId) {
            secondaryPane
        } else {
            primaryPane
        }
}

enum class ClipboardSource(val label: String) {
    BLOCK_COPY("Block"),
    FINAL_RESULT("Final Result"),
    ERRORS_ONLY("Errors Only"),
    ENTITY_TAP("Entity"),
    OSC_52("OSC 52"),
    USER_COPY("Selection"),
    SYSTEM("System")
}

data class ClipboardEntry(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val source: ClipboardSource,
    val isPinned: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("text", text)
        put("timestamp", timestamp)
        put("source", source.name)
        put("isPinned", isPinned)
    }

    companion object {
        fun fromJson(obj: JSONObject): ClipboardEntry = ClipboardEntry(
            id = obj.getString("id"),
            text = obj.getString("text"),
            timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
            source = runCatching { ClipboardSource.valueOf(obj.getString("source")) }
                .getOrDefault(ClipboardSource.SYSTEM),
            isPinned = obj.optBoolean("isPinned", false)
        )
    }
}

data class CommandSnippet(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String,
    val commandTemplate: String,
    val category: String,
    val isFavorite: Boolean = false
) {
    fun extractPlaceholders(): List<String> {
        val regex = Regex("\\{\\{([a-zA-Z0-9_]+)\\}\\}")
        return regex.findAll(commandTemplate).map { it.groupValues[1] }.distinct().toList()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("description", description)
        put("commandTemplate", commandTemplate)
        put("category", category)
        put("isFavorite", isFavorite)
    }

    companion object {
        fun fromJson(obj: JSONObject): CommandSnippet = CommandSnippet(
            id = obj.getString("id"),
            name = obj.getString("name"),
            description = obj.optString("description", ""),
            commandTemplate = obj.getString("commandTemplate"),
            category = obj.optString("category", "General"),
            isFavorite = obj.optBoolean("isFavorite", false)
        )
    }
}

data class TermuxPackageInfo(
    val name: String,
    val version: String,
    val description: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("version", version)
        put("description", description)
    }

    companion object {
        fun fromJson(obj: JSONObject): TermuxPackageInfo = TermuxPackageInfo(
            name = obj.getString("name"),
            version = obj.optString("version", ""),
            description = obj.optString("description", "")
        )
    }
}

data class TermuxImportSummary(
    val sourceLabel: String,
    val homeFilesCount: Int,
    val configsFound: List<String>,
    val packagesDetected: List<TermuxPackageInfo>,
    val importedThemeName: String? = null,
    val importedAt: Long = System.currentTimeMillis(),
    val notes: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sourceLabel", sourceLabel)
        put("homeFilesCount", homeFilesCount)
        put("configsFound", org.json.JSONArray(configsFound))
        put("packagesDetected", org.json.JSONArray().apply {
            packagesDetected.forEach { put(it.toJson()) }
        })
        put("importedThemeName", importedThemeName ?: "")
        put("importedAt", importedAt)
        put("notes", notes)
    }

    companion object {
        fun fromJson(obj: JSONObject): TermuxImportSummary {
            val configsArr = obj.optJSONArray("configsFound")
            val configs = buildList {
                if (configsArr != null) {
                    for (i in 0 until configsArr.length()) add(configsArr.getString(i))
                }
            }
            val pkgArr = obj.optJSONArray("packagesDetected")
            val pkgs = buildList {
                if (pkgArr != null) {
                    for (i in 0 until pkgArr.length()) {
                        add(TermuxPackageInfo.fromJson(pkgArr.getJSONObject(i)))
                    }
                }
            }
            val themeName = obj.optString("importedThemeName", "").ifBlank { null }
            return TermuxImportSummary(
                sourceLabel = obj.getString("sourceLabel"),
                homeFilesCount = obj.optInt("homeFilesCount", 0),
                configsFound = configs,
                packagesDetected = pkgs,
                importedThemeName = themeName,
                importedAt = obj.optLong("importedAt", System.currentTimeMillis()),
                notes = obj.optString("notes", "")
            )
        }
    }
}

data class SafePasteRequest(
    val text: String,
    val targetPaneId: String,
    val lineCount: Int,
    val hasDangerousPattern: Boolean
)

data class HomeFileItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val isHidden: Boolean
)
