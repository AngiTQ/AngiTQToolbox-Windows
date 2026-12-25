using System.Globalization;
using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Tools;

public enum RenameCaseMode
{
    Keep = 0,
    Upper = 1,
    Lower = 2,
    Title = 3
}

public sealed record RenamePlanItem(string OriginalPath, string NewPath, bool HasConflict = false)
{
    public string OldName => Path.GetFileName(OriginalPath);
    public string NewName => Path.GetFileName(NewPath);
    public bool Changed => !string.Equals(OriginalPath, NewPath, StringComparison.OrdinalIgnoreCase);
}

public sealed record BatchRenameOptions(
    string Prefix = "",
    string Suffix = "",
    string FindText = "",
    string ReplaceText = "",
    bool UseRegex = false,
    bool AddNumbering = false,
    int StartNumber = 1,
    int Step = 1,
    int PaddingDigits = 3,
    string NewExtension = "",
    string Template = "{name}",
    RenameCaseMode CaseMode = RenameCaseMode.Keep,
    bool ApplyToExt = false);

public static class BatchRenameEngine
{
    public static List<RenamePlanItem> BuildPlan(IReadOnlyList<string> filePaths, BatchRenameOptions options)
    {
        var raw = new List<(string Original, string Target)>(filePaths.Count);
        int idx = options.StartNumber;
        int step = Math.Max(1, options.Step);
        string today = DateTime.Now.ToString("yyyyMMdd");

        foreach (string path in filePaths)
        {
            string dir = Path.GetDirectoryName(path) ?? ".";
            string parentName = Path.GetFileName(dir.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
            string stem = Path.GetFileNameWithoutExtension(path);
            string ext = Path.GetExtension(path);
            string extNoDot = ext.TrimStart('.');

            string tpl = string.IsNullOrWhiteSpace(options.Template) ? "{name}" : options.Template;
            string numStr = idx.ToString($"D{Math.Max(1, options.PaddingDigits)}");
            string seq3Str = idx.ToString("D3");
            DateTime fileDt = File.Exists(path) ? File.GetLastWriteTime(path) : DateTime.Now;
            string fileDate = fileDt.ToString("yyyyMMdd"), fileTime = fileDt.ToString("HHmmss");
            string exifDate = fileDate, camera = "Unknown";
            bool needExifDate = tpl.Contains("{exif_date}", StringComparison.OrdinalIgnoreCase);
            bool needCamera = tpl.Contains("{camera}", StringComparison.OrdinalIgnoreCase);
            if ((needExifDate || needCamera) && File.Exists(path) && extNoDot is "jpg" or "jpeg" or "JPG" or "JPEG")
            {
                if (needExifDate) { var edt = ExifToolEngine.TryGetExifDateTime(path); if (edt.HasValue) exifDate = edt.Value.ToString("yyyyMMdd_HHmmss"); }
                if (needCamera) { string? cam = ExifToolEngine.TryGetCameraLabel(path); if (!string.IsNullOrWhiteSpace(cam)) { foreach (char c in Path.GetInvalidFileNameChars()) cam = cam.Replace(c, '_'); camera = cam.Replace(' ', '_'); } }
            }
            string newStem = tpl
                .Replace("{name}", stem, StringComparison.OrdinalIgnoreCase)
                .Replace("{ext}", extNoDot, StringComparison.OrdinalIgnoreCase)
                .Replace("{num}", numStr, StringComparison.OrdinalIgnoreCase)
                .Replace("{seq}", idx.ToString(), StringComparison.OrdinalIgnoreCase)
                .Replace("{seq3}", seq3Str, StringComparison.OrdinalIgnoreCase)
                .Replace("{date}", fileDate, StringComparison.OrdinalIgnoreCase)
                .Replace("{time}", fileTime, StringComparison.OrdinalIgnoreCase)
                .Replace("{year}", fileDt.ToString("yyyy"), StringComparison.OrdinalIgnoreCase)
                .Replace("{month}", fileDt.ToString("MM"), StringComparison.OrdinalIgnoreCase)
                .Replace("{day}", fileDt.ToString("dd"), StringComparison.OrdinalIgnoreCase)
                .Replace("{exif_date}", exifDate, StringComparison.OrdinalIgnoreCase)
                .Replace("{camera}", camera, StringComparison.OrdinalIgnoreCase)
                .Replace("{parent}", parentName, StringComparison.OrdinalIgnoreCase);
            if (!string.IsNullOrEmpty(options.Prefix) || !string.IsNullOrEmpty(options.Suffix)) newStem = $"{options.Prefix}{newStem}{options.Suffix}";
            bool hasSeqToken = tpl.Contains("{num}", StringComparison.OrdinalIgnoreCase) || tpl.Contains("{seq}", StringComparison.OrdinalIgnoreCase) || tpl.Contains("{seq3}", StringComparison.OrdinalIgnoreCase);
            if (options.AddNumbering && !hasSeqToken) newStem = $"{newStem}_{numStr}";

            string newExt = string.IsNullOrWhiteSpace(options.NewExtension)
                ? ext
                : "." + options.NewExtension.TrimStart('.');

            if (!string.IsNullOrEmpty(options.FindText))
            {
                if (options.ApplyToExt)
                {
                    string full = newStem + newExt;
                    full = ApplyFindReplace(full, options.FindText, options.ReplaceText, options.UseRegex);
                    newStem = Path.GetFileNameWithoutExtension(full);
                    newExt = Path.GetExtension(full);
                }
                else
                {
                    newStem = ApplyFindReplace(newStem, options.FindText, options.ReplaceText, options.UseRegex);
                }
            }

            newStem = ApplyCase(newStem, options.CaseMode);
            if (options.ApplyToExt)
                newExt = ApplyCase(newExt, options.CaseMode);

            raw.Add((path, Path.Combine(dir, newStem + newExt)));
            idx += step;
        }

        // Detect collisions among targets
        var targetCounts = new Dictionary<string, int>(StringComparer.OrdinalIgnoreCase);
        foreach (var (_, target) in raw)
            targetCounts[target] = targetCounts.TryGetValue(target, out int c) ? c + 1 : 1;

        var originalSet = new HashSet<string>(filePaths, StringComparer.OrdinalIgnoreCase);
        var plan = new List<RenamePlanItem>(raw.Count);
        foreach (var (orig, target) in raw)
        {
            bool conflict = targetCounts[target] > 1 ||
                            (!orig.Equals(target, StringComparison.OrdinalIgnoreCase) && !originalSet.Contains(target) && (File.Exists(target) || Directory.Exists(target)));
            plan.Add(new RenamePlanItem(orig, target, conflict));
        }
        return plan;
    }

    private static string ApplyFindReplace(string input, string find, string replace, bool useRegex)
    {
        if (useRegex)
        {
            try { return Regex.Replace(input, find, replace ?? ""); }
            catch { return input; }
        }
        return input.Replace(find, replace ?? "", StringComparison.Ordinal);
    }

    private static string ApplyCase(string text, RenameCaseMode mode) => mode switch
    {
        RenameCaseMode.Upper => text.ToUpperInvariant(),
        RenameCaseMode.Lower => text.ToLowerInvariant(),
        RenameCaseMode.Title => CultureInfo.InvariantCulture.TextInfo.ToTitleCase(text.ToLowerInvariant()),
        _ => text
    };

    public static List<RenamePlanItem> ExecutePlan(IReadOnlyList<RenamePlanItem> plan)
    {
        var actionable = plan.Where(p => p.Changed && !p.HasConflict && (File.Exists(p.OriginalPath) || Directory.Exists(p.OriginalPath))).ToList();
        var tempMap = new List<(string TempPath, RenamePlanItem Item)>(actionable.Count);

        foreach (var item in actionable)
        {
            string dir = Path.GetDirectoryName(item.OriginalPath) ?? ".";
            string tmp = Path.Combine(dir, $".angitq_ren_{Guid.NewGuid():N}.tmp");
            MovePath(item.OriginalPath, tmp);
            tempMap.Add((tmp, item));
        }

        var completed = new List<RenamePlanItem>(tempMap.Count);
        foreach (var (tmp, item) in tempMap)
        {
            string finalTarget = item.NewPath;
            if (File.Exists(finalTarget) || Directory.Exists(finalTarget))
                finalTarget = FileOperationsEngine.DeduplicatePath(finalTarget);
            MovePath(tmp, finalTarget);
            completed.Add(new RenamePlanItem(finalTarget, item.OriginalPath));
        }
        return completed;
    }

    private static void MovePath(string src, string dst)
    {
        if (Directory.Exists(src)) Directory.Move(src, dst);
        else File.Move(src, dst);
    }
}
