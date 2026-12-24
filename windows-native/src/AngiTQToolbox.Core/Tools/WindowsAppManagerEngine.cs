using System.Collections.Concurrent;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using SkiaSharp;
using AngiTQToolbox.Core.Native;

namespace AngiTQToolbox.Core.Tools;

public sealed record InstalledWindowsApp(
    string DisplayName,
    string DisplayVersion,
    string Publisher,
    string InstallLocation,
    string UninstallString,
    string DisplayIcon,
    string Scope,
    string InstallDate = "",
    long EstimatedSizeKb = 0,
    string QuietUninstallString = "",
    string RegistryKeyName = "");

public static unsafe partial class WindowsAppManagerEngine
{
    private const nuint HKEY_LOCAL_MACHINE = 0x80000002;
    private const nuint HKEY_CURRENT_USER = 0x80000001;
    private const uint KEY_READ = 0x20019;
    private const uint KEY_WOW64_64KEY = 0x0100;
    private const uint KEY_WOW64_32KEY = 0x0200;

    private static readonly ConcurrentDictionary<string, string> MsiProductIcons = new(StringComparer.OrdinalIgnoreCase);
    private static readonly ConcurrentDictionary<string, string> AppPathExes = new(StringComparer.OrdinalIgnoreCase);
    private static readonly ConcurrentDictionary<string, byte[]?> IconPngCache = new(StringComparer.OrdinalIgnoreCase);
    private static List<string>? _cachedShortcuts;
    private static readonly object ShortcutLock = new();

    [LibraryImport("advapi32.dll", EntryPoint = "RegOpenKeyExW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int RegOpenKeyExW(nuint hKey, string subKey, uint ulOptions, uint samDesired, out nuint phkResult);

    [LibraryImport("advapi32.dll", EntryPoint = "RegEnumKeyExW")]
    private static partial int RegEnumKeyExW(nuint hKey, uint dwIndex, char* lpName, ref uint lpcchName, nint lpReserved, nint lpClass, nint lpchClass, nint lpftLastWriteTime);

    [LibraryImport("advapi32.dll", EntryPoint = "RegQueryValueExW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int RegQueryValueExW(nuint hKey, string? valueName, nint reserved, out uint type, byte* lpData, ref uint lpcbData);

    [LibraryImport("advapi32.dll", EntryPoint = "RegCloseKey")]
    private static partial int RegCloseKey(nuint hKey);

    public static void ClearIconCache()
    {
        IconPngCache.Clear();
        lock (ShortcutLock) _cachedShortcuts = null;
    }

    public static Task<List<InstalledWindowsApp>> ScanInstalledAppsAsync(CancellationToken ct = default) => Task.Run(() =>
    {
        var list = new List<InstalledWindowsApp>();
        if (!OperatingSystem.IsWindows()) return list;

        MsiProductIcons.Clear();
        AppPathExes.Clear();
        lock (ShortcutLock) _cachedShortcuts = null;

        ScanMsiProductIcons(HKEY_LOCAL_MACHINE, @"SOFTWARE\Classes\Installer\Products", KEY_READ | KEY_WOW64_64KEY, ct);
        ScanMsiProductIcons(HKEY_CURRENT_USER, @"SOFTWARE\Microsoft\Installer\Products", KEY_READ, ct);
        ScanAppPaths(HKEY_LOCAL_MACHINE, @"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths", KEY_READ | KEY_WOW64_64KEY, ct);
        ScanAppPaths(HKEY_CURRENT_USER, @"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths", KEY_READ, ct);

        const string subKey = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall";
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        ScanRoot(HKEY_LOCAL_MACHINE, subKey, KEY_READ | KEY_WOW64_64KEY, "系统 (64位)", seen, list, ct);
        ScanRoot(HKEY_LOCAL_MACHINE, subKey, KEY_READ | KEY_WOW64_32KEY, "系统 (32位)", seen, list, ct);
        ScanRoot(HKEY_CURRENT_USER, subKey, KEY_READ, "当前用户", seen, list, ct);

        list.Sort((a, b) => string.Compare(a.DisplayName, b.DisplayName, StringComparison.OrdinalIgnoreCase));
        return list;
    }, ct);

    private static void ScanRoot(nuint root, string subKey, uint sam, string scope, HashSet<string> seen, List<InstalledWindowsApp> output, CancellationToken ct)
    {
        if (RegOpenKeyExW(root, subKey, 0, sam, out nuint hRoot) != 0) return;
        try
        {
            char* nameBuf = stackalloc char[256];
            for (uint i = 0; ; i++)
            {
                ct.ThrowIfCancellationRequested();
                uint len = 256;
                if (RegEnumKeyExW(hRoot, i, nameBuf, ref len, 0, 0, 0, 0) != 0) break;
                string childName = new string(nameBuf, 0, (int)len);
                if (RegOpenKeyExW(hRoot, childName, 0, sam, out nuint hChild) != 0) continue;
                try
                {
                    if (ReadRegDword(hChild, "SystemComponent") == 1) continue;
                    string displayName = ReadRegString(hChild, "DisplayName").Trim();
                    if (string.IsNullOrWhiteSpace(displayName)) continue;

                    string uninstall = ReadRegString(hChild, "UninstallString").Trim();
                    string quietUninstall = ReadRegString(hChild, "QuietUninstallString").Trim();
                    if (string.IsNullOrWhiteSpace(uninstall) && string.IsNullOrWhiteSpace(quietUninstall)) continue;

                    string version = ReadRegString(hChild, "DisplayVersion").Trim();
                    string key = $"{displayName}|{version}";
                    if (!seen.Add(key)) continue;

                    output.Add(new InstalledWindowsApp(
                        DisplayName: displayName,
                        DisplayVersion: version,
                        Publisher: ReadRegString(hChild, "Publisher").Trim(),
                        InstallLocation: ReadRegString(hChild, "InstallLocation").Trim().Trim('"'),
                        UninstallString: uninstall,
                        DisplayIcon: ReadRegString(hChild, "DisplayIcon").Trim(),
                        Scope: scope,
                        InstallDate: FormatInstallDate(ReadRegString(hChild, "InstallDate").Trim()),
                        EstimatedSizeKb: ReadRegDword(hChild, "EstimatedSize"),
                        QuietUninstallString: quietUninstall,
                        RegistryKeyName: childName));
                }
                finally { RegCloseKey(hChild); }
            }
        }
        finally { RegCloseKey(hRoot); }
    }

    private static void ScanMsiProductIcons(nuint root, string subKey, uint sam, CancellationToken ct)
    {
        if (RegOpenKeyExW(root, subKey, 0, sam, out nuint hRoot) != 0) return;
        try
        {
            char* nameBuf = stackalloc char[256];
            for (uint i = 0; ; i++)
            {
                ct.ThrowIfCancellationRequested();
                uint len = 256;
                if (RegEnumKeyExW(hRoot, i, nameBuf, ref len, 0, 0, 0, 0) != 0) break;
                string childName = new string(nameBuf, 0, (int)len);
                if (RegOpenKeyExW(hRoot, childName, 0, sam, out nuint hChild) != 0) continue;
                try
                {
                    string prodName = ReadRegString(hChild, "ProductName").Trim();
                    string prodIcon = ReadRegString(hChild, "ProductIcon").Trim();
                    string norm = NormalizeAppName(prodName);
                    if (!string.IsNullOrEmpty(norm) && !string.IsNullOrEmpty(prodIcon))
                        MsiProductIcons.TryAdd(norm, prodIcon);
                }
                finally { RegCloseKey(hChild); }
            }
        }
        finally { RegCloseKey(hRoot); }
    }

    private static void ScanAppPaths(nuint root, string subKey, uint sam, CancellationToken ct)
    {
        if (RegOpenKeyExW(root, subKey, 0, sam, out nuint hRoot) != 0) return;
        try
        {
            char* nameBuf = stackalloc char[256];
            for (uint i = 0; ; i++)
            {
                ct.ThrowIfCancellationRequested();
                uint len = 256;
                if (RegEnumKeyExW(hRoot, i, nameBuf, ref len, 0, 0, 0, 0) != 0) break;
                string childName = new string(nameBuf, 0, (int)len);
                if (RegOpenKeyExW(hRoot, childName, 0, sam, out nuint hChild) != 0) continue;
                try
                {
                    string exeVal = ReadRegString(hChild, "").Trim().Trim('"');
                    string stem = Path.GetFileNameWithoutExtension(childName);
                    string norm = NormalizeAppName(stem);
                    if (!string.IsNullOrEmpty(norm) && !string.IsNullOrEmpty(exeVal))
                        AppPathExes.TryAdd(norm, exeVal);
                }
                finally { RegCloseKey(hChild); }
            }
        }
        finally { RegCloseKey(hRoot); }
    }

    private static string ReadRegString(nuint hKey, string valueName)
    {
        uint size = 2048;
        byte* buf = stackalloc byte[2048];
        if (RegQueryValueExW(hKey, valueName, 0, out uint type, buf, ref size) != 0) return string.Empty;
        if (type != 1 && type != 2) return string.Empty;
        int charCount = (int)(size / 2);
        return new string((char*)buf, 0, charCount).TrimEnd('\0');
    }

    private static long ReadRegDword(nuint hKey, string valueName)
    {
        uint size = 8;
        byte* buf = stackalloc byte[8];
        if (RegQueryValueExW(hKey, valueName, 0, out uint type, buf, ref size) != 0) return 0;
        if (type == 4 && size >= 4) return *(uint*)buf;
        if (type == 11 && size >= 8) return *(long*)buf;
        return 0;
    }

    public static string NormalizeAppName(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return string.Empty;
        string lower = raw.ToLowerInvariant();
        lower = VersionTokenRegex().Replace(lower, "");
        return NonAlnumCjkRegex().Replace(lower, "");
    }

    [GeneratedRegex(@"\b(x64|x86|64-bit|32-bit|64bit|32bit|win64|win32|version|ver|v?\d+(\.\d+)+)\b")]
    private static partial Regex VersionTokenRegex();

    [GeneratedRegex(@"[^a-z0-9\u4e00-\u9fa5]")]
    private static partial Regex NonAlnumCjkRegex();

    private static string FormatInstallDate(string raw)
    {
        if (raw.Length == 8 && raw.All(char.IsDigit))
            return $"{raw[..4]}-{raw[4..6]}-{raw[6..8]}";
        return raw;
    }

    public static string? ResolveInstallDirectory(InstalledWindowsApp app)
    {
        if (!string.IsNullOrWhiteSpace(app.InstallLocation))
        {
            string expanded = Environment.ExpandEnvironmentVariables(app.InstallLocation.Trim().Trim('"'));
            if (Directory.Exists(expanded)) return expanded;
        }
        var iconExe = ResolveExistingIconSpec(app.DisplayIcon, null)?.Path;
        if (!string.IsNullOrEmpty(iconExe))
        {
            string? dir = Path.GetDirectoryName(iconExe);
            if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir) && !IsSystemGenericDir(dir))
                return dir;
        }
        var uninsExe = ExtractExecutableFromCommand(app.UninstallString) ?? ExtractExecutableFromCommand(app.QuietUninstallString);
        if (!string.IsNullOrEmpty(uninsExe))
        {
            string? dir = Path.GetDirectoryName(uninsExe);
            if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir) && !IsSystemGenericDir(dir))
                return dir;
        }
        return null;
    }

    private static bool IsSystemGenericDir(string dir)
    {
        string l = dir.ToLowerInvariant();
        return l.Contains(@"\windows\system32") || l.Contains(@"\windows\syswow64") || l.Contains(@"\windows\installer");
    }

    private static (string Path, int Index)? ResolveExistingIconSpec(string spec, string? installDir)
    {
        if (string.IsNullOrWhiteSpace(spec)) return null;
        string cleaned = spec.Trim();
        int iconIndex = 0;

        int lastComma = cleaned.LastIndexOf(',');
        if (lastComma > 0)
        {
            string tail = cleaned[(lastComma + 1)..].Trim().Trim('"');
            if (int.TryParse(tail, out int parsed))
            {
                iconIndex = parsed;
                cleaned = cleaned[..lastComma].Trim();
            }
        }

        cleaned = Environment.ExpandEnvironmentVariables(cleaned.Trim('"').Trim());
        if (File.Exists(cleaned)) return (cleaned, iconIndex);

        if (!string.IsNullOrEmpty(installDir))
        {
            string combined = Path.Combine(installDir, cleaned);
            if (File.Exists(combined)) return (combined, iconIndex);
        }
        return null;
    }

    private static string? ExtractExecutableFromCommand(string cmd)
    {
        if (string.IsNullOrWhiteSpace(cmd)) return null;
        string trimmed = Environment.ExpandEnvironmentVariables(cmd.Trim());
        string candidate;
        if (trimmed.StartsWith('"'))
        {
            int endQuote = trimmed.IndexOf('"', 1);
            candidate = endQuote > 1 ? trimmed[1..endQuote] : trimmed.Trim('"');
        }
        else
        {
            int exeIdx = trimmed.IndexOf(".exe", StringComparison.OrdinalIgnoreCase);
            candidate = exeIdx > 0 ? trimmed[..(exeIdx + 4)] : trimmed.Split(' ', 2)[0];
        }
        candidate = candidate.Trim().Trim('"');
        if (!File.Exists(candidate)) return null;
        string name = Path.GetFileName(candidate).ToLowerInvariant();
        if (name is "msiexec.exe" or "cmd.exe" or "powershell.exe" or "rundll32.exe" or "wscript.exe" or "cscript.exe")
            return null;
        return candidate;
    }

    private static List<string> GetAllShortcuts()
    {
        lock (ShortcutLock)
        {
            if (_cachedShortcuts != null) return _cachedShortcuts;
            var res = new List<string>();
            string[] roots =
            [
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonStartMenu), "Programs"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.StartMenu), "Programs"),
                Environment.GetFolderPath(Environment.SpecialFolder.CommonDesktopDirectory),
                Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory)
            ];
            foreach (string root in roots)
            {
                if (!Directory.Exists(root)) continue;
                try
                {
                    foreach (string lnk in Directory.EnumerateFiles(root, "*.lnk", SearchOption.AllDirectories))
                        res.Add(lnk);
                }
                catch { }
            }
            _cachedShortcuts = res;
            return res;
        }
    }

    private static string? FindBestStartMenuShortcut(InstalledWindowsApp app)
    {
        string appNorm = NormalizeAppName(app.DisplayName);
        if (appNorm.Length < 2) return null;
        string? best = null;
        int bestScore = 0;

        foreach (string lnk in GetAllShortcuts())
        {
            string stem = Path.GetFileNameWithoutExtension(lnk);
            string l = stem.ToLowerInvariant();
            if (l.Contains("uninstall") || l.Contains("卸载") || l.Contains("help") || l.Contains("readme") || l.Contains("website"))
                continue;
            string norm = NormalizeAppName(stem);
            if (norm.Length < 2) continue;

            int score = 0;
            if (norm == appNorm) score = 100;
            else if (appNorm.Contains(norm) && norm.Length >= 3) score = 60 + norm.Length;
            else if (norm.Contains(appNorm) && appNorm.Length >= 3) score = 55 + appNorm.Length;

            if (score > bestScore)
            {
                bestScore = score;
                best = lnk;
            }
        }
        return best;
    }

    private static List<(string Path, int Index)> ScanDirectoryForIcons(string installDir, string appNameNorm)
    {
        var exes = new List<FileInfo>();
        var icos = new List<FileInfo>();

        void Collect(string dir, int depth)
        {
            if (depth > 2) return;
            try
            {
                foreach (string f in Directory.EnumerateFiles(dir))
                {
                    string ext = Path.GetExtension(f).ToLowerInvariant();
                    if (ext == ".exe") exes.Add(new FileInfo(f));
                    else if (ext == ".ico") icos.Add(new FileInfo(f));
                }
                if (depth < 2)
                {
                    foreach (string sub in Directory.EnumerateDirectories(dir))
                        Collect(sub, depth + 1);
                }
            }
            catch { }
        }

        Collect(installDir, 0);

        var cleanExes = exes.Where(e =>
        {
            string n = Path.GetFileNameWithoutExtension(e.Name).ToLowerInvariant();
            return !n.Contains("unins") && !n.Contains("setup") && !n.Contains("crash") &&
                   !n.Contains("helper") && !n.Contains("elevat") && !n.Contains("reporter") &&
                   !n.Contains("updater") && !n.Contains("squirrel");
        }).ToList();

        var results = new List<(string, int)>();
        var matched = cleanExes.Where(e =>
        {
            string n = NormalizeAppName(Path.GetFileNameWithoutExtension(e.Name));
            return n.Length >= 2 && appNameNorm.Length > 0 &&
                   (appNameNorm.Contains(n) || n.Contains(appNameNorm[..Math.Min(6, appNameNorm.Length)]));
        }).OrderByDescending(e => e.Length).ToList();

        foreach (var e in matched.Take(2)) results.Add((e.FullName, 0));
        foreach (var ico in icos.Where(i => !i.Name.Contains("unins", StringComparison.OrdinalIgnoreCase)).OrderByDescending(i => i.Length).Take(2))
            results.Add((ico.FullName, 0));
        foreach (var e in cleanExes.Except(matched).OrderByDescending(e => e.Length).Take(2))
            results.Add((e.FullName, 0));

        return results;
    }

    /// <summary>
    /// 7-layer Windows app icon candidate resolver (exact parity with v2.0.11):
    /// 1. DisplayIcon -> 2. MSI ProductIcon -> 3. %WINDIR%\Installer\{GUID} ->
    /// 4. Start Menu/Desktop .lnk -> 5. Depth-2 InstallLocation scan ->
    /// 6. Registry App Paths -> 7. UninstallString / QuietUninstallString exe.
    /// </summary>
    public static List<(string Path, int Index)> ResolveIconCandidates(InstalledWindowsApp app)
    {
        var candidates = new List<(string Path, int Index)>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void AddUnique(string path, int idx)
        {
            if (string.IsNullOrWhiteSpace(path) || !File.Exists(path)) return;
            if (seen.Add($"{path}|{idx}")) candidates.Add((path, idx));
        }

        string? installDir = ResolveInstallDirectory(app);
        string appNorm = NormalizeAppName(app.DisplayName);

        // Layer 1: Registry DisplayIcon
        if (ResolveExistingIconSpec(app.DisplayIcon, installDir) is { } l1)
            AddUnique(l1.Path, l1.Index);

        // Layer 2: MSI Installer ProductIcon
        if (!string.IsNullOrEmpty(appNorm) && MsiProductIcons.TryGetValue(appNorm, out string? msiSpec))
        {
            if (ResolveExistingIconSpec(msiSpec, installDir) is { } l2)
                AddUnique(l2.Path, l2.Index);
        }

        // Layer 3: %WINDIR%\Installer\{GUID}\*
        if (OperatingSystem.IsWindows() && app.RegistryKeyName.StartsWith('{') && app.RegistryKeyName.EndsWith('}'))
        {
            string winDir = Environment.GetEnvironmentVariable("SystemRoot") ?? @"C:\Windows";
            string msiDir = Path.Combine(winDir, "Installer", app.RegistryKeyName);
            if (Directory.Exists(msiDir))
            {
                try
                {
                    var files = Directory.EnumerateFiles(msiDir)
                        .Select(f => new FileInfo(f))
                        .Where(fi => fi.Length is >= 256 and <= 2 * 1024 * 1024)
                        .OrderByDescending(fi =>
                        {
                            string n = fi.Name.ToLowerInvariant();
                            return n.Contains("arpproducticon") ? 3 : n.EndsWith(".ico") ? 2 : n.Contains("icon") ? 1 : 0;
                        })
                        .Take(3);
                    foreach (var fi in files) AddUnique(fi.FullName, 0);
                }
                catch { }
            }
        }

        // Layer 4: Start Menu & Desktop .lnk shortcut
        if (FindBestStartMenuShortcut(app) is { } lnk)
            AddUnique(lnk, 0);

        // Layer 5: Depth-2 InstallLocation scan
        if (!string.IsNullOrEmpty(installDir))
        {
            foreach (var c in ScanDirectoryForIcons(installDir, appNorm))
                AddUnique(c.Path, c.Index);
        }

        // Layer 6: Registry App Paths
        if (!string.IsNullOrEmpty(appNorm))
        {
            string? match = AppPathExes.TryGetValue(appNorm, out string? exact)
                ? exact
                : AppPathExes.FirstOrDefault(kv => kv.Key.Length >= 4 && (appNorm.Contains(kv.Key) || kv.Key.Contains(appNorm))).Value;
            if (!string.IsNullOrEmpty(match))
                AddUnique(Environment.ExpandEnvironmentVariables(match), 0);
        }

        // Layer 7: UninstallString / QuietUninstallString executable
        if (ExtractExecutableFromCommand(app.UninstallString) is { } u1) AddUnique(u1, 0);
        if (ExtractExecutableFromCommand(app.QuietUninstallString) is { } u2) AddUnique(u2, 0);

        return candidates;
    }

    public static Task<byte[]?> ExtractAppIconPngAsync(InstalledWindowsApp app, int size = 64) => Task.Run(() =>
    {
        string cacheKey = $"{app.DisplayName}|{app.DisplayVersion}|{app.DisplayIcon}|{size}";
        if (IconPngCache.TryGetValue(cacheKey, out byte[]? cached)) return cached;

        byte[]? result = null;
        foreach (var (path, idx) in ResolveIconCandidates(app))
        {
            result = ExtractSingleIconPng(path, idx, size);
            if (result is { Length: > 0 }) break;
        }
        if (IconPngCache.Count >= 256) IconPngCache.Clear();
        IconPngCache[cacheKey] = result;
        return result;
    });

    private static byte[]? ExtractSingleIconPng(string filePath, int iconIndex, int size)
    {
        try
        {
            string ext = Path.GetExtension(filePath).ToLowerInvariant();
            if (ext is ".png" or ".jpg" or ".jpeg" or ".bmp" or ".webp" or ".gif")
            {
                using var bmp = SKBitmap.Decode(filePath);
                if (bmp == null) return null;
                using var resized = bmp.Resize(new SKImageInfo(size, size), new SKSamplingOptions(SKFilterMode.Linear, SKMipmapMode.Linear)) ?? bmp;
                using var img = SKImage.FromBitmap(resized);
                using var data = img.Encode(SKEncodedImageFormat.Png, 92);
                return data?.ToArray();
            }

            if (OperatingSystem.IsWindows() && NativeCoreBridge.EnsureLoaded())
            {
                uint[]? pixels = NativeCoreBridge.ExtractWindowsIconArgb(filePath, iconIndex, size);
                if (pixels is { Length: > 0 } && pixels.Length == size * size)
                {
                    // Reject completely transparent/blank icons so we fall through to the next layer!
                    bool hasVisiblePixel = false;
                    for (int i = 0; i < pixels.Length; i++)
                    {
                        if ((pixels[i] >> 24) > 12) { hasVisiblePixel = true; break; }
                    }
                    if (!hasVisiblePixel) return null;

                    using var bmp = new SKBitmap(new SKImageInfo(size, size, SKColorType.Bgra8888, SKAlphaType.Unpremul));
                    fixed (uint* src = pixels)
                    {
                        Buffer.MemoryCopy(src, (void*)bmp.GetPixels(), pixels.Length * 4L, pixels.Length * 4L);
                    }
                    using var img = SKImage.FromBitmap(bmp);
                    using var data = img.Encode(SKEncodedImageFormat.Png, 95);
                    return data?.ToArray();
                }
            }
        }
        catch { }
        return null;
    }

    public static bool LaunchUninstaller(string uninstallString)
    {
        if (string.IsNullOrWhiteSpace(uninstallString)) return false;
        try
        {
            Process.Start(new ProcessStartInfo("cmd.exe", $"/c start \"\" {uninstallString}")
            {
                UseShellExecute = false,
                CreateNoWindow = true
            });
            return true;
        }
        catch
        {
            return false;
        }
    }
}
