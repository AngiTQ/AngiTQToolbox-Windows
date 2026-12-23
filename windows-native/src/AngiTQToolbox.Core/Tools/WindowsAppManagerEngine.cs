using System.Diagnostics;
using System.Runtime.InteropServices;

namespace AngiTQToolbox.Core.Tools;

public sealed record InstalledWindowsApp(
    string DisplayName,
    string DisplayVersion,
    string Publisher,
    string InstallLocation,
    string UninstallString,
    string DisplayIcon,
    string Scope);

public static unsafe partial class WindowsAppManagerEngine
{
    private const nuint HKEY_LOCAL_MACHINE = 0x80000002;
    private const nuint HKEY_CURRENT_USER = 0x80000001;
    private const uint KEY_READ = 0x20019;
    private const uint KEY_WOW64_64KEY = 0x0100;
    private const uint KEY_WOW64_32KEY = 0x0200;

    [LibraryImport("advapi32.dll", EntryPoint = "RegOpenKeyExW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int RegOpenKeyExW(nuint hKey, string subKey, uint ulOptions, uint samDesired, out nuint phkResult);

    [LibraryImport("advapi32.dll", EntryPoint = "RegEnumKeyExW")]
    private static partial int RegEnumKeyExW(nuint hKey, uint dwIndex, char* lpName, ref uint lpcchName, nint lpReserved, nint lpClass, nint lpcchClass, nint lpftLastWriteTime);

    [LibraryImport("advapi32.dll", EntryPoint = "RegQueryValueExW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int RegQueryValueExW(nuint hKey, string valueName, nint reserved, out uint type, byte* lpData, ref uint lpcbData);

    [LibraryImport("advapi32.dll", EntryPoint = "RegCloseKey")]
    private static partial int RegCloseKey(nuint hKey);

    public static Task<List<InstalledWindowsApp>> ScanInstalledAppsAsync(CancellationToken ct = default) => Task.Run(() =>
    {
        var list = new List<InstalledWindowsApp>();
        if (!OperatingSystem.IsWindows()) return list;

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
                int rc = RegEnumKeyExW(hRoot, i, nameBuf, ref len, 0, 0, 0, 0);
                if (rc != 0) break;
                string childName = new string(nameBuf, 0, (int)len);
                if (RegOpenKeyExW(hRoot, childName, 0, sam, out nuint hChild) != 0) continue;
                try
                {
                    string displayName = ReadRegString(hChild, "DisplayName");
                    if (string.IsNullOrWhiteSpace(displayName)) continue;
                    string uninstall = ReadRegString(hChild, "UninstallString");
                    if (string.IsNullOrWhiteSpace(uninstall)) continue;
                    string key = $"{displayName}|{ReadRegString(hChild, "DisplayVersion")}";
                    if (!seen.Add(key)) continue;

                    output.Add(new InstalledWindowsApp(
                        displayName.Trim(),
                        ReadRegString(hChild, "DisplayVersion").Trim(),
                        ReadRegString(hChild, "Publisher").Trim(),
                        ReadRegString(hChild, "InstallLocation").Trim(),
                        uninstall.Trim(),
                        ReadRegString(hChild, "DisplayIcon").Trim(),
                        scope));
                }
                finally
                {
                    RegCloseKey(hChild);
                }
            }
        }
        finally
        {
            RegCloseKey(hRoot);
        }
    }

    private static string ReadRegString(nuint hKey, string valueName)
    {
        uint size = 1024;
        byte* buf = stackalloc byte[1024];
        if (RegQueryValueExW(hKey, valueName, 0, out uint type, buf, ref size) != 0) return string.Empty;
        if (type != 1 && type != 2) return string.Empty; // REG_SZ / REG_EXPAND_SZ
        int charCount = (int)(size / 2);
        return new string((char*)buf, 0, charCount).TrimEnd('\0');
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
        catch { return false; }
    }
}
