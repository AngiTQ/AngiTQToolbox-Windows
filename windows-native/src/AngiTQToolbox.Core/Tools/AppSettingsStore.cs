using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace AngiTQToolbox.Core.Tools;

public sealed class AppSettingsData
{
    public int ThemeMode { get; set; } // 0 = System, 1 = Light, 2 = Dark
    public bool LastSystemDark { get; set; }
    public bool IsGridView { get; set; }
    public bool ShowHidden { get; set; }
    public int WindowWidth { get; set; } = 1220;
    public int WindowHeight { get; set; } = 780;
    public bool WindowMaximized { get; set; }
    public string CustomFfmpegPath { get; set; } = string.Empty;
    public bool RememberCompressPassword { get; set; }
    public string SavedCompressPasswordEnc { get; set; } = string.Empty;
    public bool RememberDecompressPassword { get; set; }
    public string SavedDecompressPasswordEnc { get; set; } = string.Empty;
    public List<string> CommonPasswordsEnc { get; set; } = [];
    public List<string> Favorites { get; set; } = [];
    public string LastVisitedDirectory { get; set; } = string.Empty;
}

[JsonSourceGenerationOptions(WriteIndented = true)]
[JsonSerializable(typeof(AppSettingsData))]
internal partial class AppSettingsJsonContext : JsonSerializerContext;

public static class AppSettingsStore
{
    private static readonly object LockObj = new();
    private static AppSettingsData? _cache;
    private static readonly byte[] AesKey = Encoding.UTF8.GetBytes("ANGITQ_WIN_PWD16");

    private static string ConfigFilePath
    {
        get
        {
            string baseDir = Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData);
            if (string.IsNullOrWhiteSpace(baseDir))
                baseDir = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            string dir = Path.Combine(baseDir, "AngiTQToolbox");
            Directory.CreateDirectory(dir);
            return Path.Combine(dir, "settings-v3.json");
        }
    }

    public static AppSettingsData Current
    {
        get
        {
            if (_cache != null) return _cache;
            lock (LockObj)
            {
                if (_cache != null) return _cache;
                try
                {
                    if (File.Exists(ConfigFilePath))
                    {
                        string json = File.ReadAllText(ConfigFilePath, Encoding.UTF8);
                        _cache = JsonSerializer.Deserialize(json, AppSettingsJsonContext.Default.AppSettingsData);
                    }
                }
                catch { }
                _cache ??= new AppSettingsData();
                return _cache;
            }
        }
    }

    public static void Update(Action<AppSettingsData> mutator)
    {
        lock (LockObj)
        {
            var data = Current;
            mutator(data);
            try
            {
                string json = JsonSerializer.Serialize(data, AppSettingsJsonContext.Default.AppSettingsData);
                File.WriteAllText(ConfigFilePath, json, Encoding.UTF8);
            }
            catch { }
        }
    }

    public static string EncryptPassword(string plain)
    {
        if (string.IsNullOrEmpty(plain)) return string.Empty;
        try
        {
            using var aes = Aes.Create();
            aes.Key = AesKey;
            aes.Mode = CipherMode.ECB;
            aes.Padding = PaddingMode.PKCS7;
            using var enc = aes.CreateEncryptor();
            byte[] plainBytes = Encoding.UTF8.GetBytes(plain);
            byte[] cipher = enc.TransformFinalBlock(plainBytes, 0, plainBytes.Length);
            return "ENC:" + Convert.ToBase64String(cipher);
        }
        catch
        {
            return "B64:" + Convert.ToBase64String(Encoding.UTF8.GetBytes(plain));
        }
    }

    public static string DecryptPassword(string encoded)
    {
        if (string.IsNullOrEmpty(encoded)) return string.Empty;
        try
        {
            if (encoded.StartsWith("ENC:", StringComparison.Ordinal))
            {
                byte[] cipher = Convert.FromBase64String(encoded[4..]);
                using var aes = Aes.Create();
                aes.Key = AesKey;
                aes.Mode = CipherMode.ECB;
                aes.Padding = PaddingMode.PKCS7;
                using var dec = aes.CreateDecryptor();
                byte[] plain = dec.TransformFinalBlock(cipher, 0, cipher.Length);
                return Encoding.UTF8.GetString(plain);
            }
            if (encoded.StartsWith("B64:", StringComparison.Ordinal))
            {
                return Encoding.UTF8.GetString(Convert.FromBase64String(encoded[4..]));
            }
            return encoded;
        }
        catch
        {
            return string.Empty;
        }
    }

    public static List<string> GetCommonPasswords() =>
        Current.CommonPasswordsEnc.Select(DecryptPassword).Where(s => !string.IsNullOrEmpty(s)).Distinct().ToList();

    public static List<string> SaveCommonPassword(string password)
    {
        string trimmed = password.Trim();
        if (string.IsNullOrEmpty(trimmed)) return GetCommonPasswords();
        var list = GetCommonPasswords();
        list.Remove(trimmed);
        list.Insert(0, trimmed);
        var limited = list.Take(20).ToList();
        Update(d => d.CommonPasswordsEnc = limited.Select(EncryptPassword).ToList());
        return limited;
    }

    public static List<string> DeleteCommonPassword(string password)
    {
        var list = GetCommonPasswords();
        list.Remove(password);
        Update(d => d.CommonPasswordsEnc = list.Select(EncryptPassword).ToList());
        return list;
    }
}
