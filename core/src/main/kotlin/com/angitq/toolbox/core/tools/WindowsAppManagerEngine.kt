package com.angitq.toolbox.core.tools

import java.awt.Desktop
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

data class InstalledWindowsApp(
    val displayName: String,
    val version: String,
    val publisher: String,
    val installDate: String,
    val estimatedSizeKb: Long,
    val installLocation: String,
    val uninstallString: String,
    val quietUninstallString: String,
    val scope: String
)

object WindowsAppManagerEngine {
    val isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")

    private val SCOPE_MAP = mapOf(
        "HKLM64" to "系统 (64位)",
        "HKLM32" to "系统 (32位)",
        "HKCU" to "当前用户"
    )

    /**
     * Lists installed Windows programs using:
     * 1. Primary: PowerShell with UTF-16LE Base64 -EncodedCommand (zero quoting/encoding bugs)
     * 2. Fallback: Native reg.exe query (works even if PowerShell is restricted by Group Policy)
     */
    fun listInstalledApps(): List<InstalledWindowsApp> {
        if (!isWindows) return emptyList()
        val fromPs = runCatching { queryViaPowerShellEncoded() }.getOrDefault(emptyList())
        if (fromPs.isNotEmpty()) return fromPs
        return runCatching { queryViaRegExe() }.getOrDefault(emptyList())
    }

    private fun resolvePowerShellExecutable(): String {
        val sysRoot = System.getenv("SystemRoot") ?: System.getenv("WINDIR") ?: "C:\\Windows"
        val winPs = File(sysRoot, "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
        if (winPs.exists()) return winPs.absolutePath
        return "powershell.exe"
    }

    private fun queryViaPowerShellEncoded(): List<InstalledWindowsApp> {
        // Pure ASCII script encoded as UTF-16LE Base64 so CreateProcess quoting & console codepages can NEVER break it.
        val script = """
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            ${'$'}OutputEncoding = [System.Text.Encoding]::UTF8
            ${'$'}entries = @(
                @{ Path='HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='HKLM64' },
                @{ Path='HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='HKLM32' },
                @{ Path='HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='HKCU' }
            )
            foreach (${'$'}e in ${'$'}entries) {
                ${'$'}items = Get-ItemProperty -Path ${'$'}e.Path -ErrorAction SilentlyContinue
                foreach (${'$'}it in ${'$'}items) {
                    if (-not ${'$'}it.DisplayName) { continue }
                    if (${'$'}it.SystemComponent -eq 1) { continue }
                    ${'$'}n = ([string]${'$'}it.DisplayName) -replace '[\r\n\t]', ' '
                    ${'$'}v = ([string]${'$'}it.DisplayVersion) -replace '[\r\n\t]', ' '
                    ${'$'}p = ([string]${'$'}it.Publisher) -replace '[\r\n\t]', ' '
                    ${'$'}d = ([string]${'$'}it.InstallDate) -replace '[\r\n\t]', ' '
                    ${'$'}s = 0
                    if (${'$'}it.EstimatedSize) { try { ${'$'}s = [int64]${'$'}it.EstimatedSize } catch { ${'$'}s = 0 } }
                    ${'$'}l = ([string]${'$'}it.InstallLocation) -replace '[\r\n\t]', ' '
                    ${'$'}u = ([string]${'$'}it.UninstallString) -replace '[\r\n\t]', ' '
                    ${'$'}q = ([string]${'$'}it.QuietUninstallString) -replace '[\r\n\t]', ' '
                    ${'$'}sc = ${'$'}e.Scope
                    [Console]::Out.WriteLine("${'$'}n`t${'$'}v`t${'$'}p`t${'$'}d`t${'$'}s`t${'$'}l`t${'$'}u`t${'$'}q`t${'$'}sc")
                }
            }
        """.trimIndent()

        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
        val pb = ProcessBuilder(
            resolvePowerShellExecutable(),
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-EncodedCommand", encoded
        )
        pb.redirectErrorStream(false)
        val proc = pb.start()
        // Drain stderr asynchronously to prevent pipe buffer deadlock
        val errThread = Thread { runCatching { proc.errorStream.bufferedReader().readText() } }.apply {
            isDaemon = true
            start()
        }
        val lines = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readLines()
        proc.waitFor(20, TimeUnit.SECONDS)
        runCatching { errThread.join(1000) }
        return deduplicateAndSort(parseTabLines(lines))
    }

    private fun parseTabLines(lines: List<String>): List<InstalledWindowsApp> {
        return lines.mapNotNull { line ->
            val cols = line.split('\t')
            if (cols.size < 9) return@mapNotNull null
            val name = cols[0].trim()
            if (name.isEmpty()) return@mapNotNull null
            InstalledWindowsApp(
                displayName = name,
                version = cols[1].trim(),
                publisher = cols[2].trim(),
                installDate = formatInstallDate(cols[3].trim()),
                estimatedSizeKb = cols[4].trim().toLongOrNull() ?: 0L,
                installLocation = cols[5].trim().trim('"'),
                uninstallString = cols[6].trim(),
                quietUninstallString = cols[7].trim(),
                scope = SCOPE_MAP[cols[8].trim()] ?: cols[8].trim()
            )
        }
    }

    private fun queryViaRegExe(): List<InstalledWindowsApp> {
        val hives = listOf(
            "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall" to "系统 (64位)",
            "HKLM\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall" to "系统 (32位)",
            "HKCU\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall" to "当前用户"
        )
        val allApps = mutableListOf<InstalledWindowsApp>()
        for ((hive, scopeLabel) in hives) {
            val pb = ProcessBuilder(
                "cmd.exe", "/c", "chcp 65001 >nul & reg.exe query \"$hive\" /s"
            )
            pb.redirectErrorStream(true)
            val proc = pb.start()
            val lines = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readLines()
            proc.waitFor(20, TimeUnit.SECONDS)
            allApps.addAll(parseRegQueryOutput(lines, scopeLabel))
        }
        return deduplicateAndSort(allApps)
    }

    internal fun parseRegQueryOutput(lines: List<String>, scopeLabel: String): List<InstalledWindowsApp> {
        val result = mutableListOf<InstalledWindowsApp>()
        val current = HashMap<String, String>()

        fun flushBlock() {
            val name = current["DisplayName"]?.trim().orEmpty()
            val sysComp = current["SystemComponent"]?.trim().orEmpty()
            val isSystem = sysComp == "0x1" || sysComp == "1"
            if (name.isNotEmpty() && !isSystem) {
                val rawSize = current["EstimatedSize"]?.trim().orEmpty()
                val sizeKb = when {
                    rawSize.startsWith("0x", ignoreCase = true) -> rawSize.substring(2).toLongOrNull(16) ?: 0L
                    else -> rawSize.toLongOrNull() ?: 0L
                }
                result.add(
                    InstalledWindowsApp(
                        displayName = name,
                        version = current["DisplayVersion"]?.trim().orEmpty(),
                        publisher = current["Publisher"]?.trim().orEmpty(),
                        installDate = formatInstallDate(current["InstallDate"]?.trim().orEmpty()),
                        estimatedSizeKb = sizeKb,
                        installLocation = current["InstallLocation"]?.trim()?.trim('"').orEmpty(),
                        uninstallString = current["UninstallString"]?.trim().orEmpty(),
                        quietUninstallString = current["QuietUninstallString"]?.trim().orEmpty(),
                        scope = scopeLabel
                    )
                )
            }
            current.clear()
        }

        val valueRegex = Regex("""^\s{2,}(\S+)\s+REG_\w+\s+(.*)$""")
        for (rawLine in lines) {
            val line = rawLine.trimEnd('\r', '\n')
            if (line.startsWith("HKEY_")) {
                flushBlock()
            } else {
                val m = valueRegex.matchEntire(line)
                if (m != null) {
                    current[m.groupValues[1]] = m.groupValues[2].trim()
                }
            }
        }
        flushBlock()
        return result
    }

    private fun deduplicateAndSort(list: List<InstalledWindowsApp>): List<InstalledWindowsApp> {
        val seen = HashSet<String>()
        return list.filter { app ->
            val key = "${app.displayName.lowercase(Locale.ROOT)}|${app.version.lowercase(Locale.ROOT)}|${app.scope}"
            seen.add(key)
        }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }

    fun resolveInstallDirectory(app: InstalledWindowsApp): File? {
        if (app.installLocation.isNotBlank()) {
            val f = File(app.installLocation)
            if (f.exists() && f.isDirectory) return f
        }
        val raw = app.uninstallString.trim()
        if (raw.isNotBlank()) {
            val exePath = if (raw.startsWith("\"")) {
                raw.substring(1).substringBefore("\"")
            } else {
                raw.substringBefore(" ")
            }
            val exeFile = File(exePath)
            if (exeFile.exists() && exeFile.parentFile?.isDirectory == true) {
                return exeFile.parentFile
            }
        }
        return null
    }

    fun openInstallDirectory(app: InstalledWindowsApp): Boolean {
        val dir = resolveInstallDirectory(app) ?: return false
        return runCatching {
            if (isWindows) {
                ProcessBuilder("explorer.exe", dir.absolutePath).start()
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir)
            }
            true
        }.getOrDefault(false)
    }

    fun launchUninstaller(app: InstalledWindowsApp): Boolean {
        val cmd = app.uninstallString.trim()
        if (cmd.isBlank() || !isWindows) return false
        return runCatching {
            ProcessBuilder("cmd.exe", "/c", "start", "", cmd).start()
            true
        }.getOrDefault(false)
    }

    private fun formatInstallDate(raw: String): String {
        return if (raw.length == 8 && raw.all { it.isDigit() }) {
            "${raw.substring(0, 4)}-${raw.substring(4, 6)}-${raw.substring(6, 8)}"
        } else raw
    }
}
