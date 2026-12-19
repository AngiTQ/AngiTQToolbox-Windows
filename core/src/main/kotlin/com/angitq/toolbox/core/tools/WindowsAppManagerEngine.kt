package com.angitq.toolbox.core.tools

import com.angitq.toolbox.core.archive.NativeArchiveBridge
import java.awt.Desktop
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
    val displayIcon: String = "",
    val registryKeyName: String = ""
)

object WindowsAppManagerEngine {
    val isWindows: Boolean = System.getProperty("os.name", "").lowercase(Locale.ROOT).contains("win")

    private val SCOPE_MAP = mapOf(
        "HKLM64" to "系统 (64位)",
        "HKLM32" to "系统 (32位)",
        "HKCU" to "当前用户"
    )

    // Supplemental icon indexes refreshed on each listInstalledApps() scan
    private val msiProductIconByNormName = ConcurrentHashMap<String, String>()
    private val appPathExeByNormName = ConcurrentHashMap<String, String>()
    private val startMenuShortcuts = ConcurrentHashMap<String, File>()
    @Volatile
    private var startMenuIndexed = false

    fun listInstalledApps(): List<InstalledWindowsApp> {
        if (!isWindows) return emptyList()
        startMenuIndexed = false
        val psList = runCatching { queryViaPowerShellEncoded() }.getOrElse { emptyList() }
        if (psList.isNotEmpty()) return psList
        return runCatching { queryViaRegExe() }.getOrElse { emptyList() }
    }

    private fun resolvePowerShellExecutable(): String {
        val sysRoot = System.getenv("SystemRoot") ?: "C:\\Windows"
        val full = File(sysRoot, "System32\\WindowsPowerShell\\v1.0\\powershell.exe")
        if (full.exists()) return full.absolutePath
        return "powershell.exe"
    }

    private fun queryViaPowerShellEncoded(): List<InstalledWindowsApp> {
        // Pure ASCII script encoded as UTF-16LE Base64 so CreateProcess quoting & console codepages can NEVER break it.
        // Captures Uninstall apps + MSI Installer ProductIcons + App Paths in a single fast PowerShell invocation!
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
                    ${'$'}kn = ([string]${'$'}it.PSChildName) -replace '[\r\n\t]', ' '
                    [Console]::Out.WriteLine("APP`t${'$'}n`t${'$'}v`t${'$'}p`t${'$'}d`t${'$'}s`t${'$'}l`t${'$'}u`t${'$'}q`t${'$'}sc`t${'$'}ic`t${'$'}kn")
                }
            }
            ${'$'}msiRoots = @(
                'HKLM:\SOFTWARE\Classes\Installer\Products\*',
                'HKCU:\SOFTWARE\Microsoft\Installer\Products\*'
            )
            foreach (${'$'}mr in ${'$'}msiRoots) {
                ${'$'}mitems = Get-ItemProperty -Path ${'$'}mr -ErrorAction SilentlyContinue
                foreach (${'$'}m in ${'$'}mitems) {
                    if (${'$'}m.ProductName -and ${'$'}m.ProductIcon) {
                        ${'$'}mn = ([string]${'$'}m.ProductName) -replace '[\r\n\t]', ' '
                        ${'$'}mi = ([string]${'$'}m.ProductIcon) -replace '[\r\n\t]', ' '
                        [Console]::Out.WriteLine("MSIICON`t${'$'}mn`t${'$'}mi")
                    }
                }
            }
            ${'$'}apRoots = @(
                'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\*',
                'HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\*'
            )
            foreach (${'$'}ar in ${'$'}apRoots) {
                ${'$'}aitems = Get-ItemProperty -Path ${'$'}ar -ErrorAction SilentlyContinue
                foreach (${'$'}a in ${'$'}aitems) {
                    ${'$'}ap = ([string]${'$'}a.'(default)') -replace '[\r\n\t]', ' '
                    ${'$'}ak = ([string]${'$'}a.PSChildName) -replace '[\r\n\t]', ' '
                    if (${'$'}ak -and ${'$'}ap) {
                        [Console]::Out.WriteLine("APPPATH`t${'$'}ak`t${'$'}ap")
                    }
                }
            }
        """.trimIndent()

        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
        val pb = ProcessBuilder(
            resolvePowerShellExecutable(),
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy", "Bypass",
            "-EncodedCommand", encoded,
        )
        pb.redirectErrorStream(false)
        val proc = pb.start()
        val errThread = Thread { runCatching { proc.errorStream.bufferedReader().readText() } }.apply {
            isDaemon = true
            start()
        }
        val lines = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readLines()
        proc.waitFor(25, TimeUnit.SECONDS)
        runCatching { errThread.join(1000) }
        return deduplicateAndSort(parseTabLines(lines))
    }

    internal fun normalizeAppName(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("""\b(x64|x86|64-bit|32-bit|64bit|32bit|win64|win32|version|ver|v?\d+(\.\d+)+)\b"""), "")
            .replace(Regex("""[^a-z0-9\u4e00-\u9fa5]"""), "")
    }

    private fun parseTabLines(lines: List<String>): List<InstalledWindowsApp> {
        msiProductIconByNormName.clear()
        appPathExeByNormName.clear()
        val apps = mutableListOf<InstalledWindowsApp>()
        for (line in lines) {
            val cols = line.split('\t')
            when {
                cols.size >= 3 && cols[0] == "MSIICON" -> {
                    val norm = normalizeAppName(cols[1])
                    val iconVal = cols[2].trim()
                    if (norm.isNotEmpty() && iconVal.isNotEmpty()) {
                        msiProductIconByNormName.putIfAbsent(norm, iconVal)
                    }
                }
                cols.size >= 3 && cols[0] == "APPPATH" -> {
                    val stem = cols[1].trim().substringBeforeLast('.')
                    val norm = normalizeAppName(stem)
                    val exeVal = cols[2].trim().trim('"')
                    if (norm.isNotEmpty() && exeVal.isNotEmpty()) {
                        appPathExeByNormName.putIfAbsent(norm, exeVal)
                    }
                }
                cols.size >= 10 && cols[0] == "APP" -> {
                    val name = cols[1].trim()
                    if (name.isEmpty()) continue
                    apps.add(
                        InstalledWindowsApp(
                            displayName = name,
                            version = cols[2].trim(),
                            publisher = cols[3].trim(),
                            installDate = formatInstallDate(cols[4].trim()),
                            estimatedSizeKb = cols[5].trim().toLongOrNull() ?: 0L,
                            installLocation = cols[6].trim().trim('"'),
                            uninstallString = cols[7].trim(),
                            quietUninstallString = cols[8].trim(),
                            scope = SCOPE_MAP[cols[9].trim()] ?: cols[9].trim(),
                            displayIcon = cols.getOrNull(10)?.trim().orEmpty(),
                            registryKeyName = cols.getOrNull(11)?.trim().orEmpty()
                        )
                    )
                }
                cols.size >= 9 && cols[0] != "APP" -> {
                    // Backwards-compatible parser if untagged tab line
                    val name = cols[0].trim()
                    if (name.isEmpty()) continue
                    apps.add(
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
                    )
                }
            }
        }
        return apps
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
        var currentKeyName = ""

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
                        displayIcon = current["DisplayIcon"]?.trim().orEmpty(),
                        registryKeyName = currentKeyName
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
                currentKeyName = line.substringAfterLast('\\').trim()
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

    private val GENERIC_SYSTEM_DIRS = setOf("system32", "syswow64", "windows", "program files", "program files (x86)", "programdata")

    private fun isGenericSystemDir(dir: File): Boolean {
        val name = dir.name.lowercase(Locale.ROOT)
        return name in GENERIC_SYSTEM_DIRS || dir.parentFile == null
    }

    fun resolveInstallDirectory(app: InstalledWindowsApp): File? {
        if (app.installLocation.isNotBlank()) {
            val f = File(expandEnvVars(app.installLocation.trim().trim('"')))
            if (f.exists() && f.isDirectory) return f
        }
        for (rawCmd in listOf(app.uninstallString, app.quietUninstallString)) {
            val exe = extractExecutableFromCommand(rawCmd)
            val parent = exe?.parentFile
            if (parent != null && parent.isDirectory && !isGenericSystemDir(parent)) {
                return parent
            }
        }
        parseDisplayIconSpec(app.displayIcon)?.let { (pathStr, _) ->
            val iconFile = File(pathStr)
            val parent = iconFile.parentFile
            if (iconFile.exists() && parent != null && parent.isDirectory && !isGenericSystemDir(parent)) {
                return parent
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
    private val GENERIC_UNINSTALLERS = setOf("msiexec.exe", "rundll32.exe", "cmd.exe", "powershell.exe", "wscript.exe", "cscript.exe", "explorer.exe")
    private val IGNORED_SHORTCUT_KEYWORDS = listOf("uninstall", "uninst", "卸载", "删除", "help", "帮助", "readme", "官网", "website", "manual", "文档", "license", "update", "更新")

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
        // Handle unquoted path with trailing CLI arguments (e.g. "C:\App\foo.exe --icon")
        val lower = trimmed.lowercase(Locale.ROOT)
        for (ext in listOf(".exe", ".ico", ".dll", ".png", ".cpl")) {
            val pos = lower.indexOf(ext)
            if (pos > 0 && (pos + ext.length == trimmed.length || trimmed[pos + ext.length].isWhitespace())) {
                return trimmed.substring(0, pos + ext.length).trim('"') to 0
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

    private fun ensureStartMenuIndexed() {
        if (!isWindows || startMenuIndexed) return
        synchronized(startMenuShortcuts) {
            if (startMenuIndexed) return
            startMenuShortcuts.clear()
            val roots = buildList {
                System.getenv("ProgramData")?.let { add(File(it, "Microsoft\\Windows\\Start Menu\\Programs")) }
                System.getenv("APPDATA")?.let { add(File(it, "Microsoft\\Windows\\Start Menu\\Programs")) }
                System.getenv("USERPROFILE")?.let { add(File(it, "Desktop")) }
                System.getenv("PUBLIC")?.let { add(File(it, "Desktop")) }
            }
            for (root in roots) {
                if (!root.exists() || !root.isDirectory) continue
                runCatching {
                    root.walkTopDown().maxDepth(4).forEach { f ->
                        if (f.isFile && f.extension.equals("lnk", ignoreCase = true)) {
                            val baseLower = f.nameWithoutExtension.lowercase(Locale.ROOT)
                            if (IGNORED_SHORTCUT_KEYWORDS.any { baseLower.contains(it) }) return@forEach
                            val norm = normalizeAppName(f.nameWithoutExtension)
                            if (norm.length >= 2) {
                                startMenuShortcuts.putIfAbsent(norm, f)
                            }
                        }
                    }
                }
            }
            startMenuIndexed = true
        }
    }

    private fun findBestStartMenuShortcut(app: InstalledWindowsApp): File? {
        ensureStartMenuIndexed()
        if (startMenuShortcuts.isEmpty()) return null
        val appNorm = normalizeAppName(app.displayName)
        val keyNorm = normalizeAppName(app.registryKeyName)
        if (appNorm.isNotEmpty()) {
            startMenuShortcuts[appNorm]?.let { return it }
        }
        if (keyNorm.length >= 3) {
            startMenuShortcuts[keyNorm]?.let { return it }
        }
        if (appNorm.length >= 4) {
            var best: File? = null
            var bestScore = Int.MAX_VALUE
            for ((norm, lnk) in startMenuShortcuts) {
                if (norm.length < 3) continue
                if (appNorm.contains(norm) || norm.contains(appNorm)) {
                    val diff = kotlin.math.abs(appNorm.length - norm.length)
                    if (diff < bestScore) {
                        bestScore = diff
                        best = lnk
                    }
                }
            }
            if (best != null) return best
        }
        return null
    }

    private fun resolveExistingIconSpec(rawSpec: String, installDir: File?): Pair<File, Int>? {
        val (pathStr, idx) = parseDisplayIconSpec(rawSpec) ?: return null
        if (pathStr.isBlank()) return null
        val direct = File(pathStr)
        if (direct.exists() && direct.isFile) return direct to idx

        // Relative filename inside InstallLocation (e.g. "app.ico" or "bin\\app.exe")
        if (!direct.isAbsolute && installDir != null) {
            val rel = File(installDir, pathStr)
            if (rel.exists() && rel.isFile) return rel to idx
        }
        // Program Files <-> Program Files (x86) <-> Program Files (Arm) cross-check
        val lower = pathStr.lowercase(Locale.ROOT)
        if (lower.contains("\\program files (x86)\\")) {
            for (replacement in listOf("Program Files", "Program Files (Arm)")) {
                val alt = File(pathStr.replace("Program Files (x86)", replacement, ignoreCase = true))
                if (alt.exists() && alt.isFile) return alt to idx
            }
        } else if (lower.contains("\\program files (arm)\\")) {
            for (replacement in listOf("Program Files", "Program Files (x86)")) {
                val alt = File(pathStr.replace("Program Files (Arm)", replacement, ignoreCase = true))
                if (alt.exists() && alt.isFile) return alt to idx
            }
        } else if (lower.contains("\\program files\\")) {
            for (replacement in listOf("Program Files (Arm)", "Program Files (x86)")) {
                val alt = File(pathStr.replace("Program Files", replacement, ignoreCase = true))
                if (alt.exists() && alt.isFile) return alt to idx
            }
        }
        return null
    }

    private fun scanDirectoryForIcons(dir: File, appNameNorm: String): List<Pair<File, Int>> {
        if (!dir.exists() || !dir.isDirectory || isGenericSystemDir(dir)) return emptyList()
        val foundExes = mutableListOf<File>()
        val foundIcos = mutableListOf<File>()

        fun collectDir(d: File, depth: Int) {
            val children = d.listFiles() ?: return
            for (c in children) {
                if (c.isFile) {
                    when (c.extension.lowercase(Locale.ROOT)) {
                        "exe" -> foundExes.add(c)
                        "ico" -> foundIcos.add(c)
                    }
                } else if (c.isDirectory && depth < 2) {
                    val dn = c.name.lowercase(Locale.ROOT)
                    if (dn !in setOf("node_modules", "locales", "cache", "logs", "temp", "tmp", "shaders", "docs", "help", "__pycache__")) {
                        collectDir(c, depth + 1)
                    }
                }
            }
        }
        runCatching { collectDir(dir, 0) }

        val results = mutableListOf<Pair<File, Int>>()
        // Prioritize .exe matching app name (excluding uninstallers/updaters/helpers)
        val cleanExes = foundExes.filterNot { exe ->
            val n = exe.nameWithoutExtension.lowercase(Locale.ROOT)
            n.contains("unins") || n.contains("setup") || n.contains("crash") ||
                n.contains("helper") || n.contains("elevat") || n.contains("reporter") ||
                n.contains("updater") || n.contains("squirrel")
        }
        val nameMatchedExes = cleanExes.filter { exe ->
            val n = normalizeAppName(exe.nameWithoutExtension)
            n.length >= 2 && appNameNorm.isNotEmpty() && (appNameNorm.contains(n) || n.contains(appNameNorm.take(6)))
        }.sortedByDescending { it.length() }

        nameMatchedExes.take(2).forEach { results.add(it to 0) }
        foundIcos.filterNot { it.nameWithoutExtension.lowercase(Locale.ROOT).contains("unins") }
            .sortedByDescending { it.length() }
            .take(2)
            .forEach { results.add(it to 0) }
        cleanExes.filterNot { it in nameMatchedExes }
            .sortedByDescending { it.length() }
            .take(2)
            .forEach { results.add(it to 0) }
        return results
    }

    /**
     * Resolves an ordered list of candidate icon sources for an installed Windows application
     * across 7 layers: DisplayIcon -> MSI ProductIcon -> %WINDIR%\Installer\{GUID} ->
     * Start Menu/Desktop .lnk -> Depth-2 InstallLocation scan -> App Paths -> UninstallString exe.
     */
    fun resolveIconCandidates(app: InstalledWindowsApp): List<Pair<File, Int>> {
        val candidates = mutableListOf<Pair<File, Int>>()
        val seen = HashSet<String>()
        fun addUnique(f: File, idx: Int) {
            if (!f.exists() || !f.isFile) return
            val k = "${f.absolutePath.lowercase(Locale.ROOT)}|$idx"
            if (seen.add(k)) candidates.add(f to idx)
        }

        val installDir = resolveInstallDirectory(app)
        val appNameNorm = normalizeAppName(app.displayName)

        // 1. Registry DisplayIcon (highest priority)
        resolveExistingIconSpec(app.displayIcon, installDir)?.let { addUnique(it.first, it.second) }

        // 2. MSI Installer ProductIcon (matched by ProductName)
        if (appNameNorm.isNotEmpty()) {
            msiProductIconByNormName[appNameNorm]?.let { spec ->
                resolveExistingIconSpec(spec, installDir)?.let { addUnique(it.first, it.second) }
            }
        }

        // 3. %WINDIR%\Installer\{GUID}\* icon files when registryKeyName is an MSI GUID
        if (isWindows && app.registryKeyName.startsWith("{") && app.registryKeyName.endsWith("}")) {
            val winDir = System.getenv("SystemRoot") ?: "C:\\Windows"
            val msiCacheDir = File(winDir, "Installer\\${app.registryKeyName}")
            if (msiCacheDir.exists() && msiCacheDir.isDirectory) {
                msiCacheDir.listFiles().orEmpty()
                    .filter { it.isFile && it.length() in 256L..(2L * 1024 * 1024) }
                    .sortedByDescending {
                        val n = it.name.lowercase(Locale.ROOT)
                        when {
                            n.contains("arpproducticon") -> 3
                            n.endsWith(".ico") -> 2
                            n.contains("icon") -> 1
                            else -> 0
                        }
                    }
                    .take(3)
                    .forEach { addUnique(it, 0) }
            }
        }

        // 4. Start Menu & Desktop .lnk shortcut (most reliable for Electron/WeChat/QQ/Chrome/Steam/WPS!)
        findBestStartMenuShortcut(app)?.let { addUnique(it, 0) }

        // 5. Depth-2 scan inside InstallLocation (handles Electron app-x.y.z\, WeChat version dirs, bin\, Application\)
        if (installDir != null) {
            scanDirectoryForIcons(installDir, appNameNorm).forEach { addUnique(it.first, it.second) }
        }

        // 6. Registry App Paths match
        if (appNameNorm.isNotEmpty()) {
            val apMatch = appPathExeByNormName[appNameNorm]
                ?: appPathExeByNormName.entries.firstOrNull { (k, _) ->
                    k.length >= 4 && (appNameNorm.contains(k) || k.contains(appNameNorm))
                }?.value
            if (apMatch != null) {
                val f = File(expandEnvVars(apMatch))
                if (f.exists() && f.isFile) addUnique(f, 0)
            }
        }

        // 7. UninstallString / QuietUninstallString executable (non-generic)
        extractExecutableFromCommand(app.uninstallString)?.let { addUnique(it, 0) }
        extractExecutableFromCommand(app.quietUninstallString)?.let { addUnique(it, 0) }

        return candidates
    }

    fun resolveIconSource(app: InstalledWindowsApp): Pair<File, Int>? {
        return resolveIconCandidates(app).firstOrNull()
    }

    /**
     * Extracts a crisp ARGB icon BufferedImage directly from a Windows executable (.exe),
     * shortcut (.lnk), icon (.ico), library (.dll), or installer resource via native Win32 APIs,
     * with Swing FileSystemView fallback.
     */
    fun extractIconFromFile(iconFile: File, iconIndex: Int = 0, size: Int = 64): BufferedImage? {
        if (!iconFile.exists() || !iconFile.isFile) return null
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

    /**
     * Loads a crisp high-DPI ARGB icon BufferedImage for an installed Windows application,
     * trying each resolved candidate in priority order until a valid non-blank icon is extracted.
     */
    fun loadAppIconBufferedImage(app: InstalledWindowsApp, size: Int = 64): BufferedImage? {
        val candidates = resolveIconCandidates(app)
        for ((iconFile, iconIndex) in candidates) {
            val img = extractIconFromFile(iconFile, iconIndex, size)
            if (img != null) return img
        }
        return null
    }

    private fun formatInstallDate(raw: String): String {
        return if (raw.length == 8 && raw.all { it.isDigit() }) {
            "${raw.substring(0, 4)}-${raw.substring(4, 6)}-${raw.substring(6, 8)}"
        } else raw
    }
}
