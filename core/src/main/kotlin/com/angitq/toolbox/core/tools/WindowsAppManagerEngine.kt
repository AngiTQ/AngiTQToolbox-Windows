package com.angitq.toolbox.core.tools

import com.angitq.toolbox.core.archive.NativeArchiveBridge
import java.awt.Desktop
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.swing.filechooser.FileSystemView

data class InstalledWindowsApp(
    val displayName: String,
    val version: String,
    val publisher: String,
    val installDate: String,
    val estimatedSizeKb: Long,
    val installLocation: String,
    val uninstallString: String,
    val quietUninstallString: String,
    val scope: String,
    val displayIcon: String = ""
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
                    ${'$'}ic = ([string]${'$'}it.DisplayIcon) -replace '[\r\n\t]', ' '
                    [Console]::Out.WriteLine("${'$'}n`t${'$'}v`t${'$'}p`t${'$'}d`t${'$'}s`t${'$'}l`t${'$'}u`t${'$'}q`t${'$'}sc`t${'$'}ic")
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
                scope = SCOPE_MAP[cols[8].trim()] ?: cols[8].trim(),
                displayIcon = cols.getOrNull(9)?.trim().orEmpty()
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
                        scope = scopeLabel,
                        displayIcon = current["DisplayIcon"]?.trim().orEmpty()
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

    private val ENV_VAR_REGEX = Regex("%([^%]+)%")
    private val GENERIC_UNINSTALLERS = setOf("msiexec.exe", "rundll32.exe", "cmd.exe", "powershell.exe", "wscript.exe", "cscript.exe")

    internal fun expandEnvVars(raw: String): String {
        if (!raw.contains('%')) return raw
        return ENV_VAR_REGEX.replace(raw) { m ->
            val key = m.groupValues[1]
            System.getenv(key) ?: System.getenv(key.uppercase(Locale.ROOT)) ?: m.value
        }
    }

    internal fun parseDisplayIconSpec(raw: String): Pair<String, Int>? {
        val trimmed = expandEnvVars(raw.trim())
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("\"")) {
            val endQuote = trimmed.indexOf('"', 1)
            if (endQuote > 1) {
                val path = trimmed.substring(1, endQuote).trim()
                val rest = trimmed.substring(endQuote + 1).trim()
                val idx = if (rest.startsWith(",")) rest.substring(1).trim().toIntOrNull() ?: 0 else 0
                return path to idx
            }
        }
        val lastComma = trimmed.lastIndexOf(',')
        if (lastComma > 0) {
            val maybeIdx = trimmed.substring(lastComma + 1).trim().toIntOrNull()
            if (maybeIdx != null) {
                return trimmed.substring(0, lastComma).trim().trim('"') to maybeIdx
            }
        }
        return trimmed.trim('"') to 0
    }

    private fun extractExecutableFromCommand(rawCmd: String): File? {
        val cmd = expandEnvVars(rawCmd.trim())
        if (cmd.isBlank()) return null
        val candidate = if (cmd.startsWith("\"")) {
            cmd.substring(1).substringBefore("\"")
        } else {
            val exeIdx = cmd.lowercase(Locale.ROOT).indexOf(".exe")
            if (exeIdx > 0) cmd.substring(0, exeIdx + 4) else cmd.substringBefore(" ")
        }.trim()
        val f = File(candidate)
        if (!f.exists() || !f.isFile) return null
        if (f.name.lowercase(Locale.ROOT) in GENERIC_UNINSTALLERS) return null
        return f
    }

    /**
     * Resolves the best Windows icon source file + icon index for an installed application.
     */
    fun resolveIconSource(app: InstalledWindowsApp): Pair<File, Int>? {
        parseDisplayIconSpec(app.displayIcon)?.let { (pathStr, idx) ->
            val f = File(pathStr)
            if (f.exists() && f.isFile) return f to idx
        }
        val installDir = resolveInstallDirectory(app)
        if (installDir != null && installDir.isDirectory) {
            val children = installDir.listFiles().orEmpty()
            val exes = children.filter { it.isFile && it.extension.equals("exe", ignoreCase = true) }
            val nameNorm = app.displayName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]"), "")
            val preferredExe = exes.firstOrNull { exe ->
                val n = exe.nameWithoutExtension.lowercase(Locale.ROOT)
                !n.contains("unins") && !n.contains("setup") && !n.contains("update") &&
                    (nameNorm.isNotEmpty() && (nameNorm.contains(n) || n.contains(nameNorm.take(6))))
            } ?: exes.filterNot {
                val n = it.nameWithoutExtension.lowercase(Locale.ROOT)
                n.contains("unins") || n.contains("crash") || n.contains("helper")
            }.maxByOrNull { it.length() }
            if (preferredExe != null) return preferredExe to 0

            val ico = children.firstOrNull { it.isFile && it.extension.equals("ico", ignoreCase = true) }
            if (ico != null) return ico to 0
        }
        extractExecutableFromCommand(app.uninstallString)?.let { return it to 0 }
        extractExecutableFromCommand(app.quietUninstallString)?.let { return it to 0 }
        return null
    }

    /**
     * Loads a crisp high-DPI ARGB icon BufferedImage for an installed Windows application.
     * Priority: direct PNG/JPG -> Native Win32 PrivateExtractIconsW (64x64) -> JDK 21 FileSystemView.getSystemIcon.
     */
    fun loadAppIconBufferedImage(app: InstalledWindowsApp, size: Int = 64): BufferedImage? {
        val (iconFile, iconIndex) = resolveIconSource(app) ?: return null
        val ext = iconFile.extension.lowercase(Locale.ROOT)
        if (ext in setOf("png", "jpg", "jpeg", "bmp", "gif")) {
            return runCatching { ImageIO.read(iconFile) }.getOrNull()
        }
        if (isWindows && NativeArchiveBridge.isNativeLoaded) {
            val pixels = runCatching {
                NativeArchiveBridge.extractWindowsIconArgbNative(iconFile.absolutePath, iconIndex, size)
            }.getOrNull()
            if (pixels != null && pixels.size == size * size) {
                val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
                img.setRGB(0, 0, size, size, pixels, 0, size)
                return img
            }
        }
        return runCatching {
            val fsv = FileSystemView.getFileSystemView()
            val swingIcon = runCatching { fsv.getSystemIcon(iconFile, size, size) }.getOrNull()
                ?: fsv.getSystemIcon(iconFile)
                ?: return null
            val w = swingIcon.iconWidth.coerceAtLeast(16)
            val h = swingIcon.iconHeight.coerceAtLeast(16)
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            swingIcon.paintIcon(null, g, 0, 0)
            g.dispose()
            img
        }.getOrNull()
    }

    private fun formatInstallDate(raw: String): String {
        return if (raw.length == 8 && raw.all { it.isDigit() }) {
            "${raw.substring(0, 4)}-${raw.substring(4, 6)}-${raw.substring(6, 8)}"
        } else raw
    }
}
