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
}
