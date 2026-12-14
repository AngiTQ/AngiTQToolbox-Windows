package com.angitq.toolbox.core.tools

import java.awt.Desktop
import java.io.File
import java.util.Locale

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

    fun listInstalledApps(): List<InstalledWindowsApp> {
        if (!isWindows) return emptyList()
        val psScript = """
            [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
            ${'$'}paths = @(
                @{ Path='HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='系统 (64位)' },
                @{ Path='HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='系统 (32位)' },
                @{ Path='HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*'; Scope='当前用户' }
            )
            ${'$'}out = foreach (${'$'}entry in ${'$'}paths) {
                Get-ItemProperty -Path ${'$'}entry.Path -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.DisplayName -and -not ${'$'}_.SystemComponent } | ForEach-Object {
                    ${'$'}n = ([string]${'$'}_.DisplayName) -replace '[\r\n\t]', ' '
                    ${'$'}v = ([string]${'$'}_.DisplayVersion) -replace '[\r\n\t]', ' '
                    ${'$'}p = ([string]${'$'}_.Publisher) -replace '[\r\n\t]', ' '
                    ${'$'}d = ([string]${'$'}_.InstallDate) -replace '[\r\n\t]', ' '
                    ${'$'}s = if (${'$'}_.EstimatedSize) { [int64]${'$'}_.EstimatedSize } else { 0 }
                    ${'$'}l = ([string]${'$'}_.InstallLocation) -replace '[\r\n\t]', ' '
                    ${'$'}u = ([string]${'$'}_.UninstallString) -replace '[\r\n\t]', ' '
                    ${'$'}q = ([string]${'$'}_.QuietUninstallString) -replace '[\r\n\t]', ' '
                    "${'$'}n`t${'$'}v`t${'$'}p`t${'$'}d`t${'$'}s`t${'$'}l`t${'$'}u`t${'$'}q`t${'$'}(${'$'}entry.Scope)"
                }
            }
            ${'$'}out | Write-Output
        """.trimIndent()

        return try {
            val process = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", psScript
            ).redirectErrorStream(false).start()

            val lines = process.inputStream.bufferedReader(Charsets.UTF_8).readLines()
            process.waitFor()
            val seen = HashSet<String>()
            lines.mapNotNull { line ->
                val cols = line.split('\t')
                if (cols.size < 9) return@mapNotNull null
                val name = cols[0].trim()
                if (name.isEmpty()) return@mapNotNull null
                val ver = cols[1].trim()
                val dedupKey = "${name.lowercase(Locale.ROOT)}|${ver.lowercase(Locale.ROOT)}"
                if (!seen.add(dedupKey)) return@mapNotNull null
                InstalledWindowsApp(
                    displayName = name,
                    version = ver,
                    publisher = cols[2].trim(),
                    installDate = formatInstallDate(cols[3].trim()),
                    estimatedSizeKb = cols[4].trim().toLongOrNull() ?: 0L,
                    installLocation = cols[5].trim().trim('"'),
                    uninstallString = cols[6].trim(),
                    quietUninstallString = cols[7].trim(),
                    scope = cols[8].trim()
                )
            }.sortedBy { it.displayName.lowercase(Locale.ROOT) }
        } catch (_: Throwable) {
            emptyList()
        }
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
