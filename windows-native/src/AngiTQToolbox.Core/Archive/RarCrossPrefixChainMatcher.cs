using System.Text;
using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Archive;

public static partial class RarCrossPrefixChainMatcher
{
    private static readonly byte[] Rar5Sig = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00];
    private static readonly byte[] Rar4Sig = [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00];

    [GeneratedRegex(@"^r\d{2,4}$", RegexOptions.IgnoreCase)]
    private static partial Regex LegacyRExtRegex();

    [GeneratedRegex(@"(?:^|[^a-zA-Z0-9])part[._-]?(\d+)", RegexOptions.IgnoreCase)]
    private static partial Regex PartNumRegex();

    [GeneratedRegex(@"^(.*?)(?:\.part|[-_]part)(\d+).*$", RegexOptions.IgnoreCase)]
    private static partial Regex PartPrefixRegex();

    private sealed record SplitFileDescriptor(string RawNameKey, long UnpackedSize, long Mtime, int CompressionMethod, bool IsDirectory)
    {
        public bool MatchesContinuation(SplitFileDescriptor next)
        {
            if (IsDirectory != next.IsDirectory) return false;
            if (!string.Equals(RawNameKey, next.RawNameKey, StringComparison.Ordinal)) return false;
            if (UnpackedSize >= 0 && next.UnpackedSize >= 0 && UnpackedSize != next.UnpackedSize) return false;
            if (Mtime != 0 && next.Mtime != 0 && Mtime != next.Mtime) return false;
            if (CompressionMethod >= 0 && next.CompressionMethod >= 0 && CompressionMethod != next.CompressionMethod) return false;
            return true;
        }
    }

    private sealed record RarChainNode(
        string FilePath, bool IsRar5, bool IsMultiVolume, bool? IsNewNaming, bool IsHeaderEncrypted,
        string? CryptProfile, int? HeaderVolumeNumber, int ResolvedSeq, bool? HasNextVolume,
        SplitFileDescriptor? LeadingSplitFile, SplitFileDescriptor? TrailingSplitFile, long FileSize);

    private enum LinkStrength { Incompatible, FallbackCompatible, StrongSplitMatch }

    public static List<string> AugmentRarSplitVolumes(
        string anchorFile, IReadOnlyList<string> samePrefixParts, IReadOnlyList<string> siblingFiles,
        Func<string, int>? fallbackSeqProvider = null)
    {
        if (!File.Exists(anchorFile) || siblingFiles.Count <= 1) return [.. samePrefixParts];
        fallbackSeqProvider ??= ResolveFilenameRarSeq;
        var anchorNode = InspectRarChainNode(anchorFile, fallbackSeqProvider);
        if (anchorNode == null || !anchorNode.IsMultiVolume) return [.. samePrefixParts];

        var chainBySeq = new Dictionary<int, RarChainNode>();
        var usedPaths = new HashSet<string>(StringComparer.OrdinalIgnoreCase);

        void AddSamePrefix(string path)
        {
            var node = string.Equals(path, anchorFile, StringComparison.OrdinalIgnoreCase) ? anchorNode : InspectRarChainNode(path, fallbackSeqProvider);
            if (node == null || !node.IsMultiVolume || node.ResolvedSeq <= 0 || node.ResolvedSeq == int.MaxValue) return;
            if (!chainBySeq.ContainsKey(node.ResolvedSeq)) { chainBySeq[node.ResolvedSeq] = node; usedPaths.Add(node.FilePath); }
        }

        AddSamePrefix(anchorFile);
        foreach (string p in samePrefixParts) AddSamePrefix(p);
        if (IsChainAlreadyComplete(chainBySeq)) return [.. samePrefixParts];

        string anchorPrefix = GetRarPrefixGroupKey(anchorFile);
        var allRarNodes = new List<RarChainNode>();
        foreach (string sib in siblingFiles)
        {
            if (!File.Exists(sib)) continue;
            var node = string.Equals(sib, anchorFile, StringComparison.OrdinalIgnoreCase) ? anchorNode : InspectRarChainNode(sib, fallbackSeqProvider);
            if (node is { IsMultiVolume: true } && node.ResolvedSeq > 0 && node.ResolvedSeq != int.MaxValue) allRarNodes.Add(node);
        }

        var protectedPaths = FindProtectedCompleteArchivePaths(allRarNodes, anchorPrefix);
        var candidatePool = allRarNodes.Where(n => !usedPaths.Contains(n.FilePath) && !protectedPaths.Contains(n.FilePath)).ToList();
        if (candidatePool.Count == 0) return [.. samePrefixParts];

        bool progressed = true;
        while (progressed)
        {
            progressed = false;
            foreach (int seq in chainBySeq.Keys.OrderBy(k => k).ToList())
            {
                var curr = chainBySeq[seq];
                if (curr.HasNextVolume == false) continue;
                int nextSeq = seq + 1;
                if (chainBySeq.ContainsKey(nextSeq)) continue;
                chainBySeq.TryGetValue(nextSeq + 1, out var afterNext);
                var nextNode = SelectBestAdjacentCandidate(curr, afterNext, nextSeq, candidatePool, usedPaths);
                if (nextNode != null) { chainBySeq[nextSeq] = nextNode; usedPaths.Add(nextNode.FilePath); progressed = true; }
            }
            foreach (int seq in chainBySeq.Keys.OrderByDescending(k => k).ToList())
            {
                var curr = chainBySeq[seq];
                int prevSeq = seq - 1;
                if (prevSeq < 1 || chainBySeq.ContainsKey(prevSeq)) continue;
                chainBySeq.TryGetValue(prevSeq - 1, out var beforePrev);
                var prevNode = SelectBestAdjacentCandidate(beforePrev, curr, prevSeq, candidatePool, usedPaths);
                if (prevNode != null) { chainBySeq[prevSeq] = prevNode; usedPaths.Add(prevNode.FilePath); progressed = true; }
            }
        }

        if (chainBySeq.Count <= samePrefixParts.Count) return [.. samePrefixParts];
        return chainBySeq.OrderBy(kv => kv.Key).Select(kv => kv.Value.FilePath).ToList();
    }

    public static bool HasCrossPrefixParts(IReadOnlyList<string> parts)
    {
        if (parts.Count <= 1) return false;
        string firstKey = GetRarPrefixGroupKey(parts[0]);
        return parts.Any(p => !string.Equals(GetRarPrefixGroupKey(p), firstKey, StringComparison.OrdinalIgnoreCase));
    }

    private static bool IsChainAlreadyComplete(Dictionary<int, RarChainNode> chainBySeq)
    {
        if (chainBySeq.Count <= 1) return false;
        var keys = chainBySeq.Keys.OrderBy(k => k).ToList();
        if (keys[0] != 1) return false;
        for (int i = 1; i < keys.Count; i++) if (keys[i] != keys[i - 1] + 1) return false;
        return chainBySeq[keys[^1]].HasNextVolume == false;
    }

    private static HashSet<string> FindProtectedCompleteArchivePaths(List<RarChainNode> allNodes, string anchorPrefix)
    {
        var protectedSet = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var grp in allNodes.GroupBy(n => GetRarPrefixGroupKey(n.FilePath), StringComparer.OrdinalIgnoreCase))
        {
            if (string.Equals(grp.Key, anchorPrefix, StringComparison.OrdinalIgnoreCase)) continue;
            var nodes = grp.ToList();
            if (nodes.Count < 2) continue;
            var bySeq = new Dictionary<int, RarChainNode>();
            foreach (var n in nodes) bySeq.TryAdd(n.ResolvedSeq, n);
            if (IsChainAlreadyComplete(bySeq)) foreach (var n in nodes) protectedSet.Add(n.FilePath);
        }
        return protectedSet;
    }

    private static LinkStrength EvaluateLink(RarChainNode left, RarChainNode right)
    {
        if (left.ResolvedSeq + 1 != right.ResolvedSeq) return LinkStrength.Incompatible;
        if (left.IsRar5 != right.IsRar5) return LinkStrength.Incompatible;
        if (left.HasNextVolume == false) return LinkStrength.Incompatible;
        if (left.IsHeaderEncrypted != right.IsHeaderEncrypted) return LinkStrength.Incompatible;
        if (left.IsNewNaming.HasValue && right.IsNewNaming.HasValue && left.IsNewNaming != right.IsNewNaming) return LinkStrength.Incompatible;

        if (left.IsHeaderEncrypted && right.IsHeaderEncrypted)
        {
            if (left.CryptProfile != null && right.CryptProfile != null && left.CryptProfile != right.CryptProfile) return LinkStrength.Incompatible;
            return IsSizeConsistentForFallback(left, right) ? LinkStrength.FallbackCompatible : LinkStrength.Incompatible;
        }
        var leftTrail = left.TrailingSplitFile;
        var rightLead = right.LeadingSplitFile;
        if (leftTrail != null || rightLead != null)
            return (leftTrail != null && rightLead != null && leftTrail.MatchesContinuation(rightLead)) ? LinkStrength.StrongSplitMatch : LinkStrength.Incompatible;
        return IsSizeConsistentForFallback(left, right) ? LinkStrength.FallbackCompatible : LinkStrength.Incompatible;
    }

    private static bool IsSizeConsistentForFallback(RarChainNode left, RarChainNode right)
    {
        if (left.FileSize <= 0 || right.FileSize <= 0) return false;
        long maxSize = Math.Max(left.FileSize, right.FileSize);
        long tolerance = Math.Max(65_536L, (long)(maxSize * 0.05));
        return right.HasNextVolume == true ? Math.Abs(left.FileSize - right.FileSize) <= tolerance : right.FileSize <= left.FileSize + tolerance;
    }

    private static RarChainNode? SelectBestAdjacentCandidate(
        RarChainNode? left, RarChainNode? right, int targetSeq, List<RarChainNode> candidatePool, HashSet<string> usedPaths)
    {
        var strong = new List<RarChainNode>();
        var fallback = new List<RarChainNode>();
        foreach (var cand in candidatePool)
        {
            if (cand.ResolvedSeq != targetSeq || usedPaths.Contains(cand.FilePath)) continue;
            LinkStrength? ls = left != null ? EvaluateLink(left, cand) : null;
            LinkStrength? rs = right != null ? EvaluateLink(cand, right) : null;
            if (ls == LinkStrength.Incompatible || rs == LinkStrength.Incompatible) continue;
            if (ls == LinkStrength.StrongSplitMatch || rs == LinkStrength.StrongSplitMatch) strong.Add(cand);
            else if (ls == LinkStrength.FallbackCompatible || rs == LinkStrength.FallbackCompatible) fallback.Add(cand);
        }
        if (strong.Count == 1) return strong[0];
        if (strong.Count > 1)
        {
            long refSize = left?.FileSize ?? right?.FileSize ?? 0;
            var sorted = strong.OrderBy(c => Math.Abs(c.FileSize - refSize)).ToList();
            return Math.Abs(sorted[0].FileSize - refSize) < Math.Abs(sorted[1].FileSize - refSize) ? sorted[0] : null;
        }
        if (fallback.Count == 1) return fallback[0];
        return null;
    }

    private static RarChainNode? InspectRarChainNode(string filePath, Func<string, int> fallbackSeqProvider)
    {
        try
        {
            var fi = new FileInfo(filePath);
            if (!fi.Exists || fi.Length < 16) return null;
            long fileLen = fi.Length;
            using var fs = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            var sig = FindRarSignature(fs, fileLen);
            if (sig == null) return null;
            return sig.Value.IsRar5
                ? ParseRar5Node(fs, filePath, sig.Value.Offset, fileLen, fallbackSeqProvider)
                : ParseRar4Node(fs, filePath, sig.Value.Offset, fileLen, fallbackSeqProvider);
        }
        catch { return null; }
    }

    private static (long Offset, bool IsRar5)? FindRarSignature(FileStream fs, long fileLen)
    {
        int headLen = (int)Math.Min(fileLen, 64L);
        byte[] head = new byte[headLen];
        fs.Seek(0, SeekOrigin.Begin);
        int r = fs.Read(head, 0, headLen);
        if (r >= 8 && head.AsSpan(0, 8).SequenceEqual(Rar5Sig)) return (0L, true);
        if (r >= 7 && head.AsSpan(0, 7).SequenceEqual(Rar4Sig)) return (0L, false);
        return null;
    }

    private static RarChainNode ParseRar5Node(FileStream fs, string filePath, long sigOffset, long fileLen, Func<string, int> fallbackSeqProvider)
    {
        bool isMultiVolume = false, isHeaderEncrypted = false;
        string? cryptProfile = null;
        int? headerVolNum = null;
        bool? hasNextVolume = null;
        SplitFileDescriptor? leadingSplit = null, trailingSplit = null;
        long pos = sigOffset + 8L;
        int blocks = 0;
        while (pos + 7 < fileLen && blocks < 15_000)
        {
            blocks++;
            fs.Seek(pos + 4, SeekOrigin.Begin);
            if (!TryReadVint(fs, out ulong headerSize) || headerSize == 0 || headerSize > 8 * 1024 * 1024) break;
            long headerStart = fs.Position, headerEnd = headerStart + (long)headerSize;
            if (headerEnd > fileLen) break;
            if (!TryReadVint(fs, out ulong hType) || !TryReadVint(fs, out ulong hFlags)) break;
            if ((hFlags & 0x0001) != 0 && !TryReadVint(fs, out _)) break;
            ulong dataSize = 0;
            if ((hFlags & 0x0002) != 0 && !TryReadVint(fs, out dataSize)) break;
            switch (hType)
            {
                case 1:
                    if (TryReadVint(fs, out ulong arcFlags))
                    {
                        isMultiVolume = (arcFlags & 0x0001) != 0;
                        if (isMultiVolume)
                            headerVolNum = ((arcFlags & 0x0002) != 0 && TryReadVint(fs, out ulong v0)) ? (int)v0 + 1 : 1;
                    }
                    break;
                case 4:
                    isHeaderEncrypted = true;
                    cryptProfile = (TryReadVint(fs, out ulong ev) && TryReadVint(fs, out ulong ef)) ? $"rar5:{ev}:{ef}:{fs.ReadByte()}" : "rar5:hp";
                    goto DoneRar5;
                case 2:
                    bool sb = (hFlags & 0x0008) != 0, sa = (hFlags & 0x0010) != 0;
                    if (sb || sa)
                    {
                        var desc = ParseRar5FileDescriptor(fs, headerEnd);
                        if (desc != null) { if (sb && leadingSplit == null) leadingSplit = desc; if (sa) trailingSplit = desc; }
                    }
                    break;
                case 5:
                    if (TryReadVint(fs, out ulong endFlags)) hasNextVolume = (endFlags & 0x0001) != 0;
                    goto DoneRar5;
            }
            long nextPos = headerEnd + (long)dataSize;
            if (nextPos <= pos || nextPos > fileLen) break;
            pos = nextPos;
        }
    DoneRar5:
        int resolvedSeq = headerVolNum ?? fallbackSeqProvider(filePath);
        if (!isMultiVolume && IsExplicitRarSplitFileName(Path.GetFileName(filePath))) isMultiVolume = true;
        return new RarChainNode(filePath, true, isMultiVolume, true, isHeaderEncrypted, cryptProfile, headerVolNum, resolvedSeq, hasNextVolume, leadingSplit, trailingSplit, fileLen);
    }

    private static SplitFileDescriptor? ParseRar5FileDescriptor(FileStream fs, long headerEnd)
    {
        if (!TryReadVint(fs, out ulong fileFlags) || !TryReadVint(fs, out ulong unpSize) || !TryReadVint(fs, out _)) return null;
        long mtime = (fileFlags & 0x0002) != 0 ? ReadLeU32(fs) : 0;
        if ((fileFlags & 0x0004) != 0) _ = ReadLeU32(fs);
        if (!TryReadVint(fs, out ulong compInfo) || !TryReadVint(fs, out _) || !TryReadVint(fs, out ulong nameLen) || nameLen == 0 || nameLen > 8192) return null;
        if (fs.Position + (long)nameLen > headerEnd) return null;
        byte[] nameBytes = new byte[nameLen];
        if (fs.Read(nameBytes, 0, (int)nameLen) != (int)nameLen) return null;
        return new SplitFileDescriptor(Encoding.Latin1.GetString(nameBytes), (long)unpSize, mtime, (int)((compInfo >> 7) & 0x07), (fileFlags & 0x0001) != 0);
    }

    private static RarChainNode ParseRar4Node(FileStream fs, string filePath, long sigOffset, long fileLen, Func<string, int> fallbackSeqProvider)
    {
        bool isMultiVolume = false, isHeaderEncrypted = false;
        bool? isNewNaming = null, hasNextVolume = null;
        int? headerVolNum = null;
        SplitFileDescriptor? leadingSplit = null, trailingSplit = null;
        long pos = sigOffset + 7L;
        int blocks = 0;
        while (pos + 7 <= fileLen && blocks < 15_000)
        {
            blocks++;
            fs.Seek(pos, SeekOrigin.Begin);
            byte[] hdr = new byte[7];
            if (fs.Read(hdr, 0, 7) < 7) break;
            int headType = hdr[2], headFlags = hdr[3] | (hdr[4] << 8), headSize = hdr[5] | (hdr[6] << 8);
            if (headSize < 7 || pos + headSize > fileLen) break;
            long addSize = ((headFlags & 0x8000) != 0 || headType == 0x74) && headSize >= 11 ? ReadLeU32(fs) : 0;
            switch (headType)
            {
                case 0x73:
                    isMultiVolume = (headFlags & 0x0001) != 0;
                    isNewNaming = (headFlags & 0x0010) != 0;
                    isHeaderEncrypted = (headFlags & 0x0080) != 0;
                    if ((headFlags & 0x0100) != 0) headerVolNum = 1;
                    if (isHeaderEncrypted) goto DoneRar4;
                    break;
                case 0x74:
                    bool isLarge = (headFlags & 0x0100) != 0;
                    if (isLarge && headSize >= 40) { fs.Seek(pos + 32L, SeekOrigin.Begin); addSize |= ReadLeU32(fs) << 32; }
                    bool sb = (headFlags & 0x0001) != 0, sa = (headFlags & 0x0002) != 0;
                    if ((sb || sa) && headSize >= 32)
                    {
                        var desc = ParseRar4FileDescriptor(fs, pos, headFlags, headSize, isLarge);
                        if (desc != null) { if (sb && leadingSplit == null) leadingSplit = desc; if (sa) trailingSplit = desc; }
                    }
                    break;
                case 0x7B:
                    hasNextVolume = (headFlags & 0x0001) != 0;
                    if ((headFlags & 0x0008) != 0)
                    {
                        long cursor = pos + 7L + ((headFlags & 0x0002) != 0 ? 4L : 0L);
                        if (cursor + 2 <= pos + headSize)
                        {
                            fs.Seek(cursor, SeekOrigin.Begin);
                            int b0 = fs.ReadByte(), b1 = fs.ReadByte();
                            if (b0 >= 0 && b1 >= 0) headerVolNum = (b0 | (b1 << 8)) + 1;
                        }
                    }
                    goto DoneRar4;
            }
            long nextPos = pos + headSize + addSize;
            if (nextPos <= pos || nextPos > fileLen) break;
            pos = nextPos;
        }
    DoneRar4:
        int resolvedSeq = headerVolNum ?? fallbackSeqProvider(filePath);
        return new RarChainNode(filePath, false, isMultiVolume, isNewNaming ?? InferNamingStyleFromFileName(Path.GetFileName(filePath)), isHeaderEncrypted, isHeaderEncrypted ? "rar4:hp" : null, headerVolNum, resolvedSeq, hasNextVolume, leadingSplit, trailingSplit, fileLen);
    }

    private static SplitFileDescriptor? ParseRar4FileDescriptor(FileStream fs, long blockStart, int headFlags, int headSize, bool isLarge)
    {
        fs.Seek(blockStart + 11L, SeekOrigin.Begin); long unpLow = ReadLeU32(fs);
        fs.Seek(blockStart + 20L, SeekOrigin.Begin); long mtime = ReadLeU32(fs);
        fs.Seek(blockStart + 25L, SeekOrigin.Begin);
        int method = fs.ReadByte(), n0 = fs.ReadByte(), n1 = fs.ReadByte();
        if (method < 0 || n0 < 0 || n1 < 0) return null;
        int nameLen = n0 | (n1 << 8);
        if (nameLen <= 0 || nameLen > 8192) return null;
        long unpackedSize = unpLow;
        if (isLarge && headSize >= 40) { fs.Seek(blockStart + 36L, SeekOrigin.Begin); unpackedSize |= ReadLeU32(fs) << 32; }
        int nameOffset = isLarge ? 40 : 32, avail = headSize - nameOffset;
        if (avail <= 0) return null;
        int toRead = Math.Min(nameLen, avail);
        fs.Seek(blockStart + nameOffset, SeekOrigin.Begin);
        byte[] nameBytes = new byte[toRead];
        if (fs.Read(nameBytes, 0, toRead) < toRead) return null;
        return new SplitFileDescriptor(Encoding.Latin1.GetString(nameBytes), unpackedSize, mtime, method, (headFlags & 0x00E0) == 0x00E0);
    }

    private static bool IsExplicitRarSplitFileName(string fileName)
    {
        string norm = SplitArchiveNameUtils.NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = Path.GetExtension(norm).TrimStart('.');
        return LegacyRExtRegex().IsMatch(ext) || PartNumRegex().IsMatch(norm);
    }

    private static bool? InferNamingStyleFromFileName(string fileName)
    {
        string norm = SplitArchiveNameUtils.NormalizeArchiveFileName(fileName).ToLowerInvariant();
        string ext = Path.GetExtension(norm).TrimStart('.');
        if (PartNumRegex().IsMatch(norm)) return true;
        if (LegacyRExtRegex().IsMatch(ext)) return false;
        return null;
    }

    private static int ResolveFilenameRarSeq(string filePath)
    {
        string norm = SplitArchiveNameUtils.NormalizeArchiveFileName(Path.GetFileName(filePath)).ToLowerInvariant();
        string ext = Path.GetExtension(norm).TrimStart('.');
        var pm = PartNumRegex().Match(norm);
        if (pm.Success && int.TryParse(pm.Groups[1].Value, out int pNum)) return pNum;
        if (ext is "rar" or "rar5") return 1;
        if (LegacyRExtRegex().IsMatch(ext) && int.TryParse(ext[1..], out int rNum)) return rNum + 2;
        return int.MaxValue;
    }

    private static string GetRarPrefixGroupKey(string filePath)
    {
        string norm = SplitArchiveNameUtils.NormalizeArchiveFileName(Path.GetFileName(filePath));
        string ext = Path.GetExtension(norm).TrimStart('.').ToLowerInvariant();
        var pm = PartPrefixRegex().Match(norm);
        if (pm.Success) return pm.Groups[1].Value.ToLowerInvariant();
        if (ext is "rar" or "rar5" || LegacyRExtRegex().IsMatch(ext)) return Path.GetFileNameWithoutExtension(norm).ToLowerInvariant();
        return norm.ToLowerInvariant();
    }

    private static bool TryReadVint(FileStream fs, out ulong result)
    {
        result = 0; int shift = 0;
        for (int i = 0; i < 10; i++)
        {
            int b = fs.ReadByte();
            if (b < 0) return false;
            result |= (ulong)(b & 0x7F) << shift;
            if ((b & 0x80) == 0) return true;
            shift += 7;
        }
        return true;
    }

    private static long ReadLeU32(FileStream fs)
    {
        int b0 = fs.ReadByte(), b1 = fs.ReadByte(), b2 = fs.ReadByte(), b3 = fs.ReadByte();
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) return 0;
        return (uint)(b0 | (b1 << 8) | (b2 << 16) | (b3 << 24));
    }
}
