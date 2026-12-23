using System.Buffers.Binary;
using System.IO.Compression;
using System.Text;

namespace AngiTQToolbox.Core.Tools;

public sealed record ApkPackageInfo(
    string FileName,
    long FileSize,
    string PackageName,
    string VersionName,
    string VersionCode,
    string MinSdk,
    string TargetSdk,
    List<string> Permissions,
    byte[]? IconBytes);

public static class ApkAnalyzerEngine
{
    public static ApkPackageInfo Analyze(string apkPath)
    {
        var fi = new FileInfo(apkPath);
        string pkg = "未知", verName = "未知", verCode = "未知", minSdk = "未知", targetSdk = "未知";
        var perms = new List<string>();
        byte[]? iconBytes = null;

        try
        {
            using var zip = ZipFile.OpenRead(apkPath);
            var manifest = zip.GetEntry("AndroidManifest.xml");
            if (manifest != null)
            {
                using var ms = new MemoryStream();
                using (var s = manifest.Open()) s.CopyTo(ms);
                ParseAxml(ms.ToArray(), ref pkg, ref verName, ref verCode, ref minSdk, ref targetSdk, perms);
            }

            // Pick best PNG/WebP launcher icon inside APK
            var iconEntry = zip.Entries
                .Where(e => e.FullName.StartsWith("res/", StringComparison.OrdinalIgnoreCase) &&
                            (e.FullName.Contains("ic_launcher", StringComparison.OrdinalIgnoreCase) || e.FullName.Contains("app_icon", StringComparison.OrdinalIgnoreCase)) &&
                            (e.FullName.EndsWith(".png", StringComparison.OrdinalIgnoreCase) || e.FullName.EndsWith(".webp", StringComparison.OrdinalIgnoreCase)) &&
                            !e.FullName.Contains("foreground") && !e.FullName.Contains("background"))
                .OrderByDescending(e => e.Length)
                .FirstOrDefault();

            if (iconEntry != null && iconEntry.Length is > 0 and < 2 * 1024 * 1024)
            {
                using var ms = new MemoryStream();
                using var s = iconEntry.Open();
                s.CopyTo(ms);
                iconBytes = ms.ToArray();
            }
        }
        catch { }

        return new ApkPackageInfo(fi.Name, fi.Exists ? fi.Length : 0, pkg, verName, verCode, minSdk, targetSdk, perms, iconBytes);
    }

    private static void ParseAxml(
        byte[] data,
        ref string pkg,
        ref string verName,
        ref string verCode,
        ref string minSdk,
        ref string targetSdk,
        List<string> perms)
    {
        if (data.Length < 8) return;
        ushort rootType = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(0, 2));
        if (rootType != 0x0003) return; // RES_XML_TYPE

        string[] strings = [];
        int pos = 8;
        while (pos + 8 <= data.Length)
        {
            ushort chunkType = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(pos, 2));
            ushort hdrSize = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(pos + 2, 2));
            int chunkSize = (int)BinaryPrimitives.ReadUInt32LittleEndian(data.AsSpan(pos + 4, 4));
            if (chunkSize < 8 || pos + chunkSize > data.Length) break;

            if (chunkType == 0x0001) // RES_STRING_POOL_TYPE
            {
                strings = ReadStringPool(data.AsSpan(pos, chunkSize));
            }
            else if (chunkType == 0x0102 && strings.Length > 0 && pos + 36 <= data.Length) // START_ELEMENT
            {
                int elemNameIdx = (int)BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(pos + 20, 4));
                string elemName = (uint)elemNameIdx < (uint)strings.Length ? strings[elemNameIdx] : string.Empty;
                ushort attrCount = BinaryPrimitives.ReadUInt16LittleEndian(data.AsSpan(pos + 28, 2));
                int attrOff = pos + 36;
                for (int i = 0; i < attrCount && attrOff + 20 <= pos + chunkSize; i++, attrOff += 20)
                {
                    int nameIdx = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(attrOff + 4, 4));
                    int rawValIdx = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(attrOff + 8, 4));
                    byte valType = data[attrOff + 15];
                    int valData = BinaryPrimitives.ReadInt32LittleEndian(data.AsSpan(attrOff + 16, 4));
                    string attrName = (uint)nameIdx < (uint)strings.Length ? strings[nameIdx] : string.Empty;
                    string strVal = (uint)rawValIdx < (uint)strings.Length
                        ? strings[rawValIdx]
                        : (valType == 0x03 && (uint)valData < (uint)strings.Length ? strings[valData] : valData.ToString());

                    if (elemName == "manifest")
                    {
                        if (attrName == "package") pkg = strVal;
                        else if (attrName == "versionName") verName = strVal;
                        else if (attrName == "versionCode") verCode = valData.ToString();
                    }
                    else if (elemName == "uses-sdk")
                    {
                        if (attrName == "minSdkVersion") minSdk = valData.ToString();
                        else if (attrName == "targetSdkVersion") targetSdk = valData.ToString();
                    }
                    else if (elemName == "uses-permission" && attrName == "name" && !string.IsNullOrWhiteSpace(strVal))
                    {
                        if (!perms.Contains(strVal)) perms.Add(strVal);
                    }
                }
            }
            pos += chunkSize;
        }
    }

    private static string[] ReadStringPool(ReadOnlySpan<byte> chunk)
    {
        if (chunk.Length < 28) return [];
        int strCount = (int)BinaryPrimitives.ReadUInt32LittleEndian(chunk.Slice(8, 4));
        uint flags = BinaryPrimitives.ReadUInt32LittleEndian(chunk.Slice(16, 4));
        int stringsStart = (int)BinaryPrimitives.ReadUInt32LittleEndian(chunk.Slice(20, 4));
        bool isUtf8 = (flags & (1u << 8)) != 0;
        if (strCount <= 0 || strCount > 200_000) return [];

        var result = new string[strCount];
        for (int i = 0; i < strCount; i++)
        {
            int idxOff = 28 + i * 4;
            if (idxOff + 4 > chunk.Length) break;
            int relOff = (int)BinaryPrimitives.ReadUInt32LittleEndian(chunk.Slice(idxOff, 4));
            int strPos = stringsStart + relOff;
            if (strPos < 0 || strPos >= chunk.Length) { result[i] = string.Empty; continue; }

            if (isUtf8)
            {
                // Skip char length (1 or 2 bytes), read byte length (1 or 2 bytes)
                int p = strPos;
                if ((chunk[p++] & 0x80) != 0 && p < chunk.Length) p++;
                if (p >= chunk.Length) { result[i] = string.Empty; continue; }
                int byteLen = chunk[p++];
                if ((byteLen & 0x80) != 0 && p < chunk.Length) byteLen = ((byteLen & 0x7F) << 8) | chunk[p++];
                if (p + byteLen <= chunk.Length)
                    result[i] = Encoding.UTF8.GetString(chunk.Slice(p, byteLen));
                else
                    result[i] = string.Empty;
            }
            else
            {
                if (strPos + 2 > chunk.Length) { result[i] = string.Empty; continue; }
                int charLen = BinaryPrimitives.ReadUInt16LittleEndian(chunk.Slice(strPos, 2));
                int p = strPos + 2;
                if ((charLen & 0x8000) != 0 && p + 2 <= chunk.Length)
                {
                    charLen = ((charLen & 0x7FFF) << 16) | BinaryPrimitives.ReadUInt16LittleEndian(chunk.Slice(p, 2));
                    p += 2;
                }
                int byteLen = charLen * 2;
                result[i] = p + byteLen <= chunk.Length
                    ? Encoding.Unicode.GetString(chunk.Slice(p, byteLen))
                    : string.Empty;
            }
        }
        return result;
    }
}
