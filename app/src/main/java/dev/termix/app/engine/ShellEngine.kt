package dev.termix.app.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

class ShellEngine(private val context: Context) {

    val homeDir: File = File(context.filesDir, "home")
    val termuxUsrDir: File = File(context.filesDir, "termux-usr")

    private val runningProcesses = ConcurrentHashMap<String, Process>()

    init {
        ensureHomeSeeded()
    }

    fun ensureHomeSeeded() {
        if (!homeDir.exists()) {
            homeDir.mkdirs()
        }
        val scriptsDir = File(homeDir, "scripts")
        if (!scriptsDir.exists()) scriptsDir.mkdirs()
        val projectsDir = File(homeDir, "projects")
        if (!projectsDir.exists()) projectsDir.mkdirs()
        if (projectsDir.listFiles().isNullOrEmpty()) {
            val starter = File(projectsDir, "hello_sh").apply { mkdirs() }
            File(starter, "app.sh").apply {
                writeText(
                    """
                    #!/system/bin/sh
                    echo "TermiX Project Runner v1.0"
                    echo "PWD: ${'$'}(pwd)"
                    echo "Files in project:"
                    ls -la
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }
            File(starter, "README.md").writeText(
                "# Starter Project\n\nRun `sh app.sh` in the terminal or use TermiX AI Bridge to pack & patch scripts here.\n"
            )
        }

        val bashrc = File(homeDir, ".bashrc")
        if (!bashrc.exists()) {
            bashrc.writeText(
                """
                # TermiX default .bashrc
                export EDITOR="nano"
                export TERM="xterm-256color"
                alias ll="ls -la"
                alias la="ls -A"
                alias gs="git status"
                """.trimIndent() + "\n"
            )
        }

        val sysInfoScript = File(scriptsDir, "sysinfo.sh")
        if (!sysInfoScript.exists()) {
            sysInfoScript.writeText(
                """
                #!/system/bin/sh
                echo "\033[1;36m=== Device & Kernel Info ===\033[0m"
                uname -a
                echo "\033[1;32mHome:\033[0m ${'$'}HOME"
                echo "\033[1;32mCurrent Dir:\033[0m ${'$'}PWD"
                df -h "${'$'}HOME" 2>/dev/null || df "${'$'}HOME"
                """.trimIndent() + "\n"
            )
            sysInfoScript.setExecutable(true)
        }

        val ansiDemoScript = File(scriptsDir, "ansi_demo.sh")
        if (!ansiDemoScript.exists()) {
            ansiDemoScript.writeText(
                """
                #!/system/bin/sh
                printf "\033[1;36mTermiX 24-bit TrueColor & ANSI Palette Test\033[0m\n"
                printf "\033[30mBLK\033[0m \033[31mRED\033[0m \033[32mGRN\033[0m \033[33mYLW\033[0m \033[34mBLU\033[0m \033[35mMAG\033[0m \033[36mCYN\033[0m \033[37mWHT\033[0m\n"
                printf "\033[1;91mBright\033[0m \033[4mUnderline\033[0m \033[3mItalic\033[0m \033[38;2;56;189;248mTrueColor Cyan\033[0m\n"
                printf "Detected URL: https://github.com/termux/termux-app\n"
                printf "Sample Host IP: 192.168.1.100\n"
                """.trimIndent() + "\n"
            )
            ansiDemoScript.setExecutable(true)
        }
    }

    fun parseRcEnvironment(): Pair<Map<String, String>, Map<String, String>> {
        val envs = mutableMapOf<String, String>()
        val aliases = mutableMapOf<String, String>()
        listOf(".bashrc", ".zshrc", ".profile").forEach { rcName ->
            val file = File(homeDir, rcName)
            if (file.exists() && file.canRead()) {
                runCatching {
                    file.readLines().forEach { raw ->
                        val line = raw.trim()
                        if (line.startsWith("#") || line.isEmpty()) return@forEach
                        if (line.startsWith("export ")) {
                            val body = line.removePrefix("export ").trim()
                            if (body.contains('=')) {
                                val k = body.substringBefore('=').trim()
                                val v = body.substringAfter('=').trim().trim('"', '\'')
                                if (k.isNotEmpty()) envs[k] = v
                            }
                        } else if (line.startsWith("alias ")) {
                            val body = line.removePrefix("alias ").trim()
                            if (body.contains('=')) {
                                val k = body.substringBefore('=').trim()
                                val v = body.substringAfter('=').trim().trim('"', '\'')
                                if (k.isNotEmpty()) aliases[k] = v
                            }
                        }
                    }
                }
            }
        }
        return envs to aliases
    }

    fun resolvePath(rawPath: String, currentWorkingDir: String): File {
        val expanded = when {
            rawPath == "~" -> homeDir.absolutePath
            rawPath.startsWith("~/") -> File(homeDir, rawPath.removePrefix("~/")).absolutePath
            rawPath.startsWith("/") -> rawPath
            else -> File(currentWorkingDir, rawPath).absolutePath
        }
        return File(expanded).canonicalFile
    }

    fun formatPromptPath(workingDir: String): String {
        val homePath = homeDir.canonicalPath
        val current = runCatching { File(workingDir).canonicalPath }.getOrDefault(workingDir)
        return when {
            current == homePath -> "~"
            current.startsWith("$homePath/") -> "~/${current.removePrefix("$homePath/")}"
            else -> current
        }
    }

    fun killProcess(paneId: String) {
        runningProcesses.remove(paneId)?.let { proc ->
            runCatching { proc.destroyForcibly() }
        }
    }

    suspend fun executeExternalCommand(
        paneId: String,
        command: String,
        workingDir: String,
        envVars: Map<String, String>,
        onLine: suspend (line: String, isStderr: Boolean) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val dir = File(workingDir).takeIf { it.exists() && it.isDirectory } ?: homeDir
        val pb = ProcessBuilder("/system/bin/sh", "-c", command)
        pb.directory(dir)
        pb.redirectErrorStream(false)

        val env = pb.environment()
        env["HOME"] = homeDir.absolutePath
        env["PWD"] = dir.absolutePath
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["LANG"] = "en_US.UTF-8"
        val defaultPath = env["PATH"] ?: "/system/bin:/system/xbin:/vendor/bin"
        val customBin = File(homeDir, "bin").absolutePath
        env["PATH"] = "$customBin:$defaultPath"
        envVars.forEach { (k, v) -> env[k] = v }

        val process = pb.start()
        runningProcesses[paneId] = process
        val emitMutex = Mutex()
        try {
            coroutineScope {
                val stdoutJob = launch {
                    BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            emitMutex.lock()
                            try {
                                onLine(line, false)
                            } finally {
                                emitMutex.unlock()
                            }
                        }
                    }
                }
                val stderrJob = launch {
                    BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { reader ->
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            emitMutex.lock()
                            try {
                                val styled = if (line.contains("\u001B[")) line else "\u001B[31m$line\u001B[0m"
                                onLine(styled, true)
                            } finally {
                                emitMutex.unlock()
                            }
                        }
                    }
                }
                stdoutJob.join()
                stderrJob.join()
            }
            process.waitFor()
        } catch (e: Exception) {
            onLine("\u001B[31mProcess error: ${e.message ?: "Terminated"}\u001B[0m", true)
            1
        } finally {
            runningProcesses.remove(paneId)
            runCatching { process.destroy() }
        }
    }
}
