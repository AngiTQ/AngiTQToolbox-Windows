using System.Text.RegularExpressions;

namespace AngiTQToolbox.Core.Tools;

public sealed record RenamePlanItem(string OriginalPath, string NewPath)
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
    int PaddingDigits = 3,
    string NewExtension = "");

public static class BatchRenameEngine
{
    public static List<RenamePlanItem> BuildPlan(IReadOnlyList<string> filePaths, BatchRenameOptions opt)
    {
        var result = new List<RenamePlanItem>(filePaths.Count);
        int num = opt.StartNumber;
        foreach (string path in filePaths)
        {
            bool isDir = Directory.Exists(path);
            string dir = Path.GetDirectoryName(path) ?? ".";
            string nameNoExt = isDir ? Path.GetFileName(path) : Path.GetFileNameWithoutExtension(path);
            string ext = isDir ? string.Empty : Path.GetExtension(path);

            string stem = nameNoExt;
            if (!string.IsNullOrEmpty(opt.FindText))
            {
                if (opt.UseRegex)
                {
                    try { stem = Regex.Replace(stem, opt.FindText, opt.ReplaceText); } catch { }
                }
                else
                {
                    stem = stem.Replace(opt.FindText, opt.ReplaceText, StringComparison.OrdinalIgnoreCase);
                }
            }

            if (opt.AddNumbering)
            {
                string numStr = num.ToString().PadLeft(Math.Clamp(opt.PaddingDigits, 1, 6), '0');
                stem = $"{opt.Prefix}{stem}{opt.Suffix}_{numStr}";
                num++;
            }
            else
            {
                stem = $"{opt.Prefix}{stem}{opt.Suffix}";
            }

            string finalExt = isDir ? string.Empty
                : (!string.IsNullOrWhiteSpace(opt.NewExtension) ? "." + opt.NewExtension.Trim().TrimStart('.') : ext);

            result.Add(new RenamePlanItem(path, Path.Combine(dir, stem + finalExt)));
        }
        return result;
    }

    /// <summary>
    /// Executes two-phase rename via unique temporary paths to avoid A->B / B->A or case-only Windows collisions.
    /// Returns the undo plan.
    /// </summary>
    public static List<RenamePlanItem> ExecutePlan(IReadOnlyList<RenamePlanItem> plan)
    {
        var changed = plan.Where(p => p.Changed).ToList();
        var tempMap = new List<(string TempPath, string FinalPath, string OriginalPath, bool IsDir)>();

        foreach (var item in changed)
        {
            bool isDir = Directory.Exists(item.OriginalPath);
            if (!isDir && !File.Exists(item.OriginalPath)) continue;
            string dir = Path.GetDirectoryName(item.OriginalPath) ?? ".";
            string tmp = Path.Combine(dir, $".angitq_ren_{Guid.NewGuid():N}.tmp");
            if (isDir) Directory.Move(item.OriginalPath, tmp);
            else File.Move(item.OriginalPath, tmp);
            tempMap.Add((tmp, item.NewPath, item.OriginalPath, isDir));
        }

        var undoPlan = new List<RenamePlanItem>();
        foreach (var (tmp, finalPath, origPath, isDir) in tempMap)
        {
            string target = File.Exists(finalPath) || Directory.Exists(finalPath)
                ? FileOperationsEngine.DeduplicatePath(finalPath)
                : finalPath;
            if (isDir) Directory.Move(tmp, target);
            else File.Move(tmp, target);
            undoPlan.Add(new RenamePlanItem(target, origPath));
        }
        return undoPlan;
    }
}
