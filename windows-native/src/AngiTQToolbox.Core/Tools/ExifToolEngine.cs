using System.Buffers.Binary;
using System.Text;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public sealed record ExifSummary(
    bool IsJpeg,
    bool HasExif,
    bool HasGps,
    int MetadataSegmentCount,
    long MetadataBytes,
    Dictionary<string, string> Tags);

public static class ExifToolEngine
{
    public static ExifSummary InspectJpeg(string filePath)
    {
        var tags = new Dictionary<string, string>();
        if (!File.Exists(filePath)) return new ExifSummary(false, false, false, 0, 0, tags);

        using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read);
        if (fs.Length < 4 || fs.ReadByte() != 0xFF || fs.ReadByte() != 0xD8)
            return new ExifSummary(false, false, false, 0, 0, tags);

        bool hasExif = false, hasGps = false;
        int metaSegments = 0;
        long metaBytes = 0;

        while (fs.Position < fs.Length - 2)
        {
            int b = fs.ReadByte();
            if (b != 0xFF) break;
            int marker = fs.ReadByte();
            while (marker == 0xFF) marker = fs.ReadByte();
            if (marker == 0xDA || marker == 0xD9 || marker < 0) break; // SOS / EOI

            byte[] lenBytes = new byte[2];
            if (fs.Read(lenBytes, 0, 2) < 2) break;
            int segLen = BinaryPrimitives.ReadUInt16BigEndian(lenBytes);
            if (segLen < 2) break;
            int payloadLen = segLen - 2;

            bool isMeta = (marker >= 0xE1 && marker <= 0xEF) || marker == 0xFE;
            if (isMeta)
            {
                metaSegments++;
                metaBytes += segLen + 2;
                if (marker == 0xE1 && payloadLen >= 6 && payloadLen <= 256 * 1024)
                {
                    byte[] payload = new byte[payloadLen];
                    if (fs.Read(payload, 0, payloadLen) == payloadLen &&
                        payload[0] == 'E' && payload[1] == 'x' && payload[2] == 'i' && payload[3] == 'f')
                    {
                        hasExif = true;
                        ParseTiffExif(payload.AsSpan(6), tags, out bool gpsFound);
                        if (gpsFound) hasGps = true;
                    }
                    continue;
                }
            }
            fs.Seek(payloadLen, SeekOrigin.Current);
        }

        return new ExifSummary(true, hasExif, hasGps, metaSegments, metaBytes, tags);
    }

    private static void ParseTiffExif(ReadOnlySpan<byte> tiff, Dictionary<string, string> tags, out bool hasGps)
    {
        hasGps = false;
        if (tiff.Length < 8) return;
        bool le = tiff[0] == (byte)'I' && tiff[1] == (byte)'I';
        bool be = tiff[0] == (byte)'M' && tiff[1] == (byte)'M';
        if (!le && !be) return;

        static ushort ReadU16(ReadOnlySpan<byte> buf, int off, bool littleEndian) => littleEndian ? BinaryPrimitives.ReadUInt16LittleEndian(buf.Slice(off, 2)) : BinaryPrimitives.ReadUInt16BigEndian(buf.Slice(off, 2));
        static uint ReadU32(ReadOnlySpan<byte> buf, int off, bool littleEndian) => littleEndian ? BinaryPrimitives.ReadUInt32LittleEndian(buf.Slice(off, 4)) : BinaryPrimitives.ReadUInt32BigEndian(buf.Slice(off, 4));

        int ifdOffset = (int)ReadU32(tiff, 4, le);
        if (ifdOffset < 8 || ifdOffset + 2 > tiff.Length) return;
        ushort entryCount = ReadU16(tiff, ifdOffset, le);
        for (int i = 0; i < entryCount; i++)
        {
            int pos = ifdOffset + 2 + i * 12;
            if (pos + 12 > tiff.Length) break;
            ushort tag = ReadU16(tiff, pos, le);
            ushort type = ReadU16(tiff, pos + 2, le);
            uint count = ReadU32(tiff, pos + 4, le);
            if (tag == 0x8825) { hasGps = true; tags["GPS 定位信息"] = "存在敏感经纬度标签 (GPS IFD)"; continue; }
            if (tag == 0x8769)
            {
                int subOff = (int)ReadU32(tiff, pos + 8, le);
                if (subOff >= 8 && subOff + 2 <= tiff.Length)
                {
                    ushort subCount = ReadU16(tiff, subOff, le);
                    for (int j = 0; j < subCount; j++)
                    {
                        int sp = subOff + 2 + j * 12;
                        if (sp + 12 > tiff.Length) break;
                        ushort sTag = ReadU16(tiff, sp, le);
                        ushort sType = ReadU16(tiff, sp + 2, le);
                        uint sCnt = ReadU32(tiff, sp + 4, le);
                        if (sTag == 0x9003 && sType == 2 && sCnt > 0 && sCnt < 64)
                        {
                            int sValOff = sCnt <= 4 ? sp + 8 : (int)ReadU32(tiff, sp + 8, le);
                            if (sValOff >= 0 && sValOff + sCnt <= tiff.Length)
                            {
                                string sVal = Encoding.ASCII.GetString(tiff.Slice(sValOff, (int)sCnt)).TrimEnd('\0', ' ');
                                if (!string.IsNullOrEmpty(sVal)) tags["拍摄时间 (DateTimeOriginal)"] = sVal;
                            }
                        }
                    }
                }
                continue;
            }
            if (type == 2 && count > 0 && count < 256)
            {
                int valOff = count <= 4 ? pos + 8 : (int)ReadU32(tiff, pos + 8, le);
                if (valOff >= 0 && valOff + count <= tiff.Length)
                {
                    string val = Encoding.ASCII.GetString(tiff.Slice(valOff, (int)count)).TrimEnd('\0', ' ');
                    string? label = tag switch
                    {
                        0x010F => "设备品牌 (Make)",
                        0x0110 => "设备型号 (Model)",
                        0x0131 => "处理软件 (Software)",
                        0x0132 => "拍摄/修改时间",
                        0x013B => "作者 (Artist)",
                        _ => null
                    };
                    if (label != null && !string.IsNullOrEmpty(val)) tags[label] = val;
                }
            }
        }
    }

    /// <summary>
    /// Losslessly removes all EXIF / GPS / XMP / Comment metadata segments from a JPEG without re-encoding image pixels.
    /// </summary>
    public static OperationResult StripJpegMetadataLossless(string inputPath, string outputPath)
    {
        try
        {
            byte[] data = File.ReadAllBytes(inputPath);
            if (data.Length < 4 || data[0] != 0xFF || data[1] != 0xD8)
                return new OperationResult(false, "仅支持无损清理标准 JPEG 图片元数据");

            string? outDir = Path.GetDirectoryName(outputPath);
            if (!string.IsNullOrEmpty(outDir)) Directory.CreateDirectory(outDir);

            using var outMs = new MemoryStream(data.Length);
            outMs.WriteByte(0xFF);
            outMs.WriteByte(0xD8);

            int pos = 2;
            int strippedCount = 0;
            while (pos < data.Length - 1)
            {
                if (data[pos] != 0xFF) break;
                int markerStart = pos;
                pos++;
                while (pos < data.Length && data[pos] == 0xFF) pos++;
                if (pos >= data.Length) break;
                byte marker = data[pos++];

                if (marker == 0xDA) // SOS -> copy rest of compressed scan data verbatim
                {
                    outMs.Write(data, markerStart, data.Length - markerStart);
                    break;
                }
                if (marker == 0xD9)
                {
                    outMs.WriteByte(0xFF);
                    outMs.WriteByte(0xD9);
                    break;
                }
                if (pos + 2 > data.Length) break;
                int segLen = BinaryPrimitives.ReadUInt16BigEndian(data.AsSpan(pos, 2));
                int nextPos = pos + segLen;
                if (segLen < 2 || nextPos > data.Length) break;

                bool dropSegment = (marker >= 0xE1 && marker <= 0xEF) || marker == 0xFE;
                if (dropSegment)
                {
                    strippedCount++;
                }
                else
                {
                    outMs.Write(data, markerStart, nextPos - markerStart);
                }
                pos = nextPos;
            }

            File.WriteAllBytes(outputPath, outMs.ToArray());
            return new OperationResult(true, $"已无损清除 {strippedCount} 个 EXIF/GPS 隐私段：{outputPath}");
        }
        catch (Exception ex)
        {
            return new OperationResult(false, ex.Message);
        }
    }

    public static OperationResult EditJpegExifLossless(
        string inputPath,
        string outputPath,
        string? dateTimeOriginal,
        string? make,
        string? model,
        string? software)
    {
        if (!File.Exists(inputPath)) return new OperationResult(false, "输入文件不存在");
        byte[] raw = File.ReadAllBytes(inputPath);
        if (raw.Length < 4 || raw[0] != 0xFF || raw[1] != 0xD8)
            return new OperationResult(false, "仅 JPEG 图片支持无损写入 EXIF");

        byte[] app1 = BuildMinimalExifApp1(dateTimeOriginal, make, model, software);
        string? dir = Path.GetDirectoryName(outputPath);
        if (!string.IsNullOrEmpty(dir)) Directory.CreateDirectory(dir);

        string tempOut = outputPath + ".tmp";
        using (var outFs = new FileStream(tempOut, FileMode.Create, FileAccess.Write, FileShare.None))
        {
            outFs.WriteByte(0xFF);
            outFs.WriteByte(0xD8);
            outFs.Write(app1, 0, app1.Length);

            int pos = 2;
            while (pos < raw.Length - 1)
            {
                if (raw[pos] != 0xFF)
                {
                    outFs.Write(raw, pos, raw.Length - pos);
                    break;
                }
                int markerPos = pos;
                pos++;
                while (pos < raw.Length && raw[pos] == 0xFF) pos++;
                if (pos >= raw.Length) break;
                byte marker = raw[pos++];

                if (marker == 0xDA || marker == 0xD9)
                {
                    outFs.Write(raw, markerPos, raw.Length - markerPos);
                    break;
                }
                if (pos + 2 > raw.Length) break;
                int segLen = (raw[pos] << 8) | raw[pos + 1];
                int segEnd = pos + segLen;
                if (segLen < 2 || segEnd > raw.Length)
                {
                    outFs.Write(raw, markerPos, raw.Length - markerPos);
                    break;
                }
                // Replace existing APP1 Exif segment only; preserve ICC/JFIF/DQT/DHT/SOF
                bool isOldExif = marker == 0xE1 && segLen >= 8 &&
                                 raw[pos + 2] == 'E' && raw[pos + 3] == 'x' && raw[pos + 4] == 'i' && raw[pos + 5] == 'f';
                if (!isOldExif)
                    outFs.Write(raw, markerPos, segEnd - markerPos);
                pos = segEnd;
            }
        }
        File.Move(tempOut, outputPath, overwrite: true);
        return new OperationResult(true, $"已无损保存 EXIF 信息：{Path.GetFileName(outputPath)}");
    }

    private static string? PickTag(Dictionary<string, string> tags, params string[] keys)
    {
        foreach (string k in keys) if (tags.TryGetValue(k, out string? v) && !string.IsNullOrWhiteSpace(v)) return v.Trim();
        return null;
    }

    public static DateTime? TryGetExifDateTime(string jpegPath)
    {
        var summary = InspectJpeg(jpegPath);
        string? raw = PickTag(summary.Tags, "拍摄时间 (DateTimeOriginal)", "DateTimeOriginal", "拍摄/修改时间", "DateTime");
        return !string.IsNullOrWhiteSpace(raw) && DateTime.TryParseExact(raw.Trim(), "yyyy:MM:dd HH:mm:ss", null, System.Globalization.DateTimeStyles.AssumeLocal, out var parsed) ? parsed : null;
    }

    public static string? TryGetCameraLabel(string jpegPath)
    {
        var summary = InspectJpeg(jpegPath);
        string? make = PickTag(summary.Tags, "设备品牌 (Make)", "Make"), model = PickTag(summary.Tags, "设备型号 (Model)", "Model");
        if (string.IsNullOrWhiteSpace(make) && string.IsNullOrWhiteSpace(model)) return null;
        if (string.IsNullOrWhiteSpace(make)) return model;
        if (string.IsNullOrWhiteSpace(model)) return make;
        return model.StartsWith(make, StringComparison.OrdinalIgnoreCase) ? model : $"{make} {model}";
    }

    public static OperationResult CloneExifFromReference(string referenceJpeg, string targetJpeg)
    {
        var refSummary = InspectJpeg(referenceJpeg);
        if (!refSummary.IsJpeg) return new OperationResult(false, "来源参考文件不是有效 JPEG");
        return EditJpegExifLossless(targetJpeg, targetJpeg,
            PickTag(refSummary.Tags, "拍摄时间 (DateTimeOriginal)", "DateTimeOriginal", "拍摄/修改时间", "DateTime"),
            PickTag(refSummary.Tags, "设备品牌 (Make)", "Make"),
            PickTag(refSummary.Tags, "设备型号 (Model)", "Model"),
            PickTag(refSummary.Tags, "处理软件 (Software)", "Software"));
    }

    public static OperationResult SyncExifDateFromFileMtime(string jpegPath)
    {
        if (!File.Exists(jpegPath)) return new OperationResult(false, "照片文件不存在");
        var summary = InspectJpeg(jpegPath);
        if (!summary.IsJpeg) return new OperationResult(false, "仅支持 JPEG 图片同步 EXIF 时间");
        return EditJpegExifLossless(jpegPath, jpegPath, File.GetLastWriteTime(jpegPath).ToString("yyyy:MM:dd HH:mm:ss"),
            PickTag(summary.Tags, "设备品牌 (Make)", "Make"),
            PickTag(summary.Tags, "设备型号 (Model)", "Model"),
            PickTag(summary.Tags, "处理软件 (Software)", "Software"));
    }

    public static OperationResult SyncFileDateFromExif(string jpegPath)
    {
        var summary = InspectJpeg(jpegPath);
        string? rawDt = PickTag(summary.Tags, "拍摄时间 (DateTimeOriginal)", "DateTimeOriginal", "拍摄/修改时间", "DateTime");
        if (string.IsNullOrWhiteSpace(rawDt))
            return new OperationResult(false, "该照片未包含 EXIF 拍摄时间标签");

        if (DateTime.TryParseExact(rawDt.Trim(), "yyyy:MM:dd HH:mm:ss", null, System.Globalization.DateTimeStyles.AssumeLocal, out var parsed))
        {
            File.SetLastWriteTime(jpegPath, parsed);
            File.SetCreationTime(jpegPath, parsed);
            return new OperationResult(true, $"已将文件时间修复为 EXIF 拍摄时间：{parsed:yyyy-MM-dd HH:mm:ss}");
        }
        return new OperationResult(false, $"无法解析 EXIF 时间格式：{rawDt}");
    }

    public static OperationResult WriteFileDateToExif(string jpegPath)
    {
        if (!File.Exists(jpegPath)) return new OperationResult(false, "文件不存在");
        var dt = File.GetLastWriteTime(jpegPath);
        var summary = InspectJpeg(jpegPath);
        summary.Tags.TryGetValue("Make", out string? make);
        summary.Tags.TryGetValue("Model", out string? model);
        summary.Tags.TryGetValue("Software", out string? sw);
        return EditJpegExifLossless(jpegPath, jpegPath, dt.ToString("yyyy:MM:dd HH:mm:ss"), make, model, sw);
    }

    private static byte[] BuildMinimalExifApp1(string? dateTime, string? make, string? model, string? software)
    {
        var entries = new List<(ushort Tag, byte[] Data)>();
        void AddAscii(ushort tag, string? val)
        {
            if (string.IsNullOrWhiteSpace(val)) return;
            byte[] bytes = Encoding.UTF8.GetBytes(val.Trim() + "\0");
            entries.Add((tag, bytes));
        }

        AddAscii(0x010F, make);
        AddAscii(0x0110, model);
        AddAscii(0x0131, software);
        AddAscii(0x0132, dateTime);
        entries.Sort((a, b) => a.Tag.CompareTo(b.Tag));

        using var tiff = new MemoryStream();
        using var bw = new BinaryWriter(tiff);
        // Little-endian TIFF header ("II", 42, IFD0 offset = 8)
        bw.Write((byte)'I'); bw.Write((byte)'I');
        bw.Write((ushort)42);
        bw.Write((uint)8);

        // IFD0 count + entries + next IFD offset (0)
        bw.Write((ushort)entries.Count);
        uint dataOffset = (uint)(8 + 2 + entries.Count * 12 + 4);
        var overflow = new List<byte[]>();

        foreach (var (tag, data) in entries)
        {
            bw.Write(tag);
            bw.Write((ushort)2); // ASCII
            bw.Write((uint)data.Length);
            if (data.Length <= 4)
            {
                byte[] inline = new byte[4];
                Array.Copy(data, inline, data.Length);
                bw.Write(inline);
            }
            else
            {
                bw.Write(dataOffset);
                dataOffset += (uint)data.Length;
                overflow.Add(data);
            }
        }
        bw.Write((uint)0); // Next IFD = 0
        foreach (byte[] chunk in overflow) bw.Write(chunk);

        byte[] tiffBytes = tiff.ToArray();
        int totalLen = 2 + 6 + tiffBytes.Length; // length field + "Exif\0\0" + TIFF
        byte[] app1 = new byte[2 + totalLen];
        app1[0] = 0xFF;
        app1[1] = 0xE1;
        app1[2] = (byte)(totalLen >> 8);
        app1[3] = (byte)(totalLen & 0xFF);
        app1[4] = (byte)'E'; app1[5] = (byte)'x'; app1[6] = (byte)'i'; app1[7] = (byte)'f';
        app1[8] = 0; app1[9] = 0;
        Array.Copy(tiffBytes, 0, app1, 10, tiffBytes.Length);
        return app1;
    }
}
