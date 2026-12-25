using System.Security.Cryptography;
using AngiTQToolbox.Core.Archive;

namespace AngiTQToolbox.Core.Tools;

public enum ShredPassMode { SinglePassRandom = 1, ThreePassDoD = 3 }

public static class SecureShredderEngine
{
    public static Task<OperationResult> ShredPathsAsync(
        IReadOnlyList<string> paths, ShredPassMode passMode = ShredPassMode.SinglePassRandom,
        Action<float, string>? onProgress = null, CancellationToken ct = default) => Task.Run(() =>
    {
        if (paths.Count == 0) return new OperationResult(false, "请先选择要物理粉碎的文件或文件夹");
        var filesToShred = new List<string>();
        var dirsToDelete = new List<string>();
        foreach (string p in paths)
        {
            if (File.Exists(p)) filesToShred.Add(p);
            else if (Directory.Exists(p)) { filesToShred.AddRange(Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories)); dirsToDelete.Add(p); }
        }
        int passes = passMode == ShredPassMode.ThreePassDoD ? 3 : 1, ok = 0, failed = 0;
        byte[] buffer = new byte[256 * 1024];
        for (int i = 0; i < filesToShred.Count; i++)
        {
            ct.ThrowIfCancellationRequested();
            string file = filesToShred[i];
            try { ShredSingleFile(file, passes, buffer, ct); ok++; }
            catch (Exception ex) { failed++; TroubleshootLogEngine.Error("Shredder", $"粉碎失败 ({Path.GetFileName(file)}): {ex.Message}"); }
            onProgress?.Invoke((float)(i + 1) / Math.Max(1, filesToShred.Count), $"正在粉碎 ({i + 1}/{filesToShred.Count}): {Path.GetFileName(file)}");
        }
        foreach (string dir in dirsToDelete) try { if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true); } catch { }
        onProgress?.Invoke(1.0f, "粉碎完成");
        TroubleshootLogEngine.Info("Shredder", $"物理安全粉碎完成：{passes} 遍覆写，成功 {ok} 个，失败 {failed} 个");
        return new OperationResult(ok > 0 || dirsToDelete.Count > 0, failed == 0 ? $"物理粉碎完成：已不可恢复地销毁 {ok} 个文件（{passes} 遍覆写）" : $"粉碎完成：成功 {ok} 个，失败 {failed} 个");
    }, ct);

    private static void ShredSingleFile(string path, int passes, byte[] buffer, CancellationToken ct)
    {
        var attrs = File.GetAttributes(path);
        if ((attrs & FileAttributes.ReadOnly) != 0) File.SetAttributes(path, attrs & ~FileAttributes.ReadOnly);
        long length = new FileInfo(path).Length;
        using (var fs = new FileStream(path, FileMode.Open, FileAccess.Write, FileShare.None, buffer.Length, FileOptions.WriteThrough))
        {
            for (int pass = 0; pass < passes; pass++)
            {
                ct.ThrowIfCancellationRequested();
                fs.Seek(0, SeekOrigin.Begin);
                long remaining = length;
                while (remaining > 0)
                {
                    int chunk = (int)Math.Min(buffer.Length, remaining);
                    if (passes == 3 && pass == 0) Array.Clear(buffer, 0, chunk);
                    else if (passes == 3 && pass == 1) Array.Fill(buffer, (byte)0xFF, 0, chunk);
                    else RandomNumberGenerator.Fill(buffer.AsSpan(0, chunk));
                    fs.Write(buffer, 0, chunk);
                    remaining -= chunk;
                }
                fs.Flush(flushToDisk: true);
            }
            fs.SetLength(0);
            fs.Flush(flushToDisk: true);
        }
        string scrambled = Path.Combine(Path.GetDirectoryName(path) ?? ".", $".shred_{Guid.NewGuid():N}.tmp");
        try { File.Move(path, scrambled, overwrite: true); File.Delete(scrambled); } catch { File.Delete(path); }
    }
}
