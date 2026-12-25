using System.Text;

namespace AngiTQToolbox.Core.Tools;

public sealed record TextChunkResult(string Text, int PageIndex, int TotalPages, long TotalBytes, string EncodingName, bool IsTruncatedForEdit);

public static class TextViewerEngine
{
    public const int DefaultChunkBytes = 256 * 1024;
    public const long MaxEditableFileBytes = 2L * 1024 * 1024;
    public static readonly string[] SupportedEncodings = ["UTF-8", "GBK (CP936)", "GB18030", "UTF-16 LE", "Shift-JIS", "Big5"];

    static TextViewerEngine() { Encoding.RegisterProvider(CodePagesEncodingProvider.Instance); }

    public static Encoding ResolveEncoding(string? encodingName) => (encodingName ?? "UTF-8") switch
    {
        "GBK (CP936)" or "GBK" => Encoding.GetEncoding(936),
        "GB18030" => Encoding.GetEncoding(54936),
        "UTF-16 LE" => Encoding.Unicode,
        "Shift-JIS" => Encoding.GetEncoding(932),
        "Big5" => Encoding.GetEncoding(950),
        _ => new UTF8Encoding(encoderShouldEmitUTF8Identifier: false)
    };

    public static TextChunkResult ReadTextChunk(string filePath, int pageIndex = 0, string encodingName = "UTF-8", int chunkBytes = DefaultChunkBytes)
    {
        var fi = new FileInfo(filePath);
        long total = fi.Exists ? fi.Length : 0;
        int safeChunk = Math.Clamp(chunkBytes, 4096, 1024 * 1024);
        int totalPages = Math.Max(1, (int)((total + safeChunk - 1) / safeChunk));
        int clampedPage = Math.Clamp(pageIndex, 0, totalPages - 1);
        if (total == 0) return new TextChunkResult(string.Empty, 0, 1, 0, encodingName, false);
        long offset = (long)clampedPage * safeChunk;
        int toRead = (int)Math.Min(safeChunk, total - offset);
        byte[] buf = new byte[toRead];
        using (var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
        {
            fs.Seek(offset, SeekOrigin.Begin);
            int got = fs.Read(buf, 0, toRead);
            if (got < toRead) Array.Resize(ref buf, got);
        }
        int start = (clampedPage == 0 && encodingName == "UTF-8" && buf.Length >= 3 && buf[0] == 0xEF && buf[1] == 0xBB && buf[2] == 0xBF) ? 3 : 0;
        return new TextChunkResult(ResolveEncoding(encodingName).GetString(buf, start, buf.Length - start), clampedPage, totalPages, total, encodingName, total > MaxEditableFileBytes);
    }

    public static TextChunkResult ReadHexChunk(string filePath, int pageIndex = 0, int chunkBytes = 16 * 1024)
    {
        var fi = new FileInfo(filePath);
        long total = fi.Exists ? fi.Length : 0;
        int totalPages = Math.Max(1, (int)((total + chunkBytes - 1) / chunkBytes));
        int clampedPage = Math.Clamp(pageIndex, 0, totalPages - 1);
        long offset = (long)clampedPage * chunkBytes;
        int toRead = (int)Math.Min(chunkBytes, Math.Max(0, total - offset));
        byte[] buf = new byte[toRead];
        if (toRead > 0)
        {
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            fs.Seek(offset, SeekOrigin.Begin);
            int got = fs.Read(buf, 0, toRead);
            if (got < toRead) Array.Resize(ref buf, got);
        }
        var sb = new StringBuilder(buf.Length * 4);
        for (int i = 0; i < buf.Length; i += 16)
        {
            sb.Append($"{offset + i:X8}  ");
            for (int j = 0; j < 16; j++) { sb.Append(i + j < buf.Length ? $"{buf[i + j]:X2} " : "   "); if (j == 7) sb.Append(' '); }
            sb.Append(" |");
            for (int j = 0; j < 16 && i + j < buf.Length; j++) { byte b = buf[i + j]; sb.Append(b >= 32 && b < 127 ? (char)b : '.'); }
            sb.AppendLine("|");
        }
        return new TextChunkResult(sb.ToString(), clampedPage, totalPages, total, "HEX", true);
    }

    public static (int MatchCount, int FirstPageIndex, string PreviewSnippet) SearchInFile(string filePath, string keyword, string encodingName = "UTF-8", int chunkBytes = DefaultChunkBytes)
    {
        if (string.IsNullOrEmpty(keyword) || !File.Exists(filePath)) return (0, -1, string.Empty);
        int totalPages = Math.Max(1, (int)((new FileInfo(filePath).Length + chunkBytes - 1) / chunkBytes));
        int matches = 0, firstPage = -1; string snippet = string.Empty;
        for (int p = 0; p < totalPages; p++)
        {
            var chunk = ReadTextChunk(filePath, p, encodingName, chunkBytes);
            int idx = 0;
            while ((idx = chunk.Text.IndexOf(keyword, idx, StringComparison.OrdinalIgnoreCase)) >= 0)
            {
                matches++;
                if (firstPage < 0)
                {
                    firstPage = p;
                    int s = Math.Max(0, idx - 24);
                    snippet = chunk.Text.Substring(s, Math.Min(chunk.Text.Length - s, keyword.Length + 48)).Replace('\r', ' ').Replace('\n', ' ');
                }
                idx += Math.Max(1, keyword.Length);
            }
        }
        return (matches, firstPage, snippet);
    }

    public static void SaveTextFile(string filePath, string content, string encodingName = "UTF-8")
    {
        string tmp = filePath + ".angitq_tmp";
        File.WriteAllBytes(tmp, ResolveEncoding(encodingName).GetBytes(content));
        File.Move(tmp, filePath, overwrite: true);
    }
}
