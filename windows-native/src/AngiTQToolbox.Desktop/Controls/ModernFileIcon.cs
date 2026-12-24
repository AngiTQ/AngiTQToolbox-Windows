using System;
using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Avalonia.Media.Imaging;

namespace AngiTQToolbox.Desktop.Controls;

/// <summary>
/// Pixel-accurate Avalonia port of v2.0.11 ModernFolderIcon + ArchiveTypeFileIcon +
/// ModernDocumentFileIcon + Video PlayCircle Thumbnail overlay.
/// </summary>
public sealed class ModernFileIcon : Control
{
    public static readonly StyledProperty<string> ExtensionProperty =
        AvaloniaProperty.Register<ModernFileIcon, string>(nameof(Extension), string.Empty);

    public static readonly StyledProperty<string> FolderNameProperty =
        AvaloniaProperty.Register<ModernFileIcon, string>(nameof(FolderName), string.Empty);

    public static readonly StyledProperty<bool> IsDirectoryProperty =
        AvaloniaProperty.Register<ModernFileIcon, bool>(nameof(IsDirectory), false);

    public static readonly StyledProperty<bool> IsVideoProperty =
        AvaloniaProperty.Register<ModernFileIcon, bool>(nameof(IsVideo), false);

    public static readonly StyledProperty<Bitmap?> ThumbnailProperty =
        AvaloniaProperty.Register<ModernFileIcon, Bitmap?>(nameof(Thumbnail), null);

    static ModernFileIcon()
    {
        AffectsRender<ModernFileIcon>(
            ExtensionProperty, FolderNameProperty, IsDirectoryProperty, IsVideoProperty, ThumbnailProperty);
    }

    public string Extension { get => GetValue(ExtensionProperty); set => SetValue(ExtensionProperty, value); }
    public string FolderName { get => GetValue(FolderNameProperty); set => SetValue(FolderNameProperty, value); }
    public bool IsDirectory { get => GetValue(IsDirectoryProperty); set => SetValue(IsDirectoryProperty, value); }
    public bool IsVideo { get => GetValue(IsVideoProperty); set => SetValue(IsVideoProperty, value); }
    public Bitmap? Thumbnail { get => GetValue(ThumbnailProperty); set => SetValue(ThumbnailProperty, value); }

    public override void Render(DrawingContext ctx)
    {
        double w = Bounds.Width;
        double h = Bounds.Height;
        if (w < 8 || h < 8) return;

        // 1. Thumbnail bitmap (Image / Video / Win32 EXE / APK)
        if (Thumbnail is { } bmp)
        {
            var rect = new Rect(1, 1, w - 2, h - 2);
            double r = Math.Min(w, h) * 0.20;
            var clipGeo = new RectangleGeometry(rect, r, r);
            using (ctx.PushGeometryClip(clipGeo))
            {
                ctx.DrawImage(bmp, rect);
                if (IsVideo)
                {
                    // Exact v2.0.11 semi-dark overlay + crisp white PlayCircle
                    ctx.FillRectangle(new SolidColorBrush(Color.FromArgb(62, 0, 0, 0)), rect);
                    double pr = Math.Min(w, h) * 0.22;
                    var c = new Point(w * 0.5, h * 0.5);
                    ctx.DrawEllipse(new SolidColorBrush(Color.FromArgb(225, 255, 255, 255)), null, c, pr, pr);
                    var tri = new StreamGeometry();
                    using (var g = tri.Open())
                    {
                        g.BeginFigure(new Point(c.X - pr * 0.30, c.Y - pr * 0.46), true);
                        g.LineTo(new Point(c.X + pr * 0.52, c.Y));
                        g.LineTo(new Point(c.X - pr * 0.30, c.Y + pr * 0.46));
                        g.EndFigure(true);
                    }
                    ctx.DrawGeometry(new SolidColorBrush(Color.Parse("#1E293B")), null, tri);
                }
            }
            ctx.DrawGeometry(null, new Pen(new SolidColorBrush(Color.FromArgb(40, 148, 163, 184)), 1), clipGeo);
            return;
        }

        // 2. Exact v2.0.11 ModernFolderIcon (3D Back Plate + Inner Peek Sheet + Sloped Front Flap + Specular Highlight)
        if (IsDirectory)
        {
            DrawModernFolder(ctx, w, h, FolderName);
            return;
        }

        string ext = (Extension ?? string.Empty).TrimStart('.').ToLowerInvariant();

        // 3. Archive Icon (exact v2.0.11 ArchiveDesignUtils palette)
        if (IsArchiveExt(ext))
        {
            DrawArchiveIcon(ctx, w, h, ext);
            return;
        }

        // 4. Android APK Icon
        if (ext is "apk" or "apks" or "xapk" or "apkm")
        {
            DrawApkIcon(ctx, w, h, ext.ToUpperInvariant());
            return;
        }

        // 5. Folded-corner Modern Document Icon
        DrawDocumentIcon(ctx, w, h, ext);
    }

    private static (Color BackTop, Color BackBottom, Color FrontTop, Color FrontBottom) ResolveFolderColors(string name)
    {
        string n = (name ?? string.Empty).ToLowerInvariant();
        if (n.Contains("download") || n.Contains("下载"))
            return (Color.Parse("#38BDF8"), Color.Parse("#0284C7"), Color.Parse("#60A5FA"), Color.Parse("#2563EB"));
        if (n.Contains("picture") || n.Contains("photo") || n.Contains("image") || n.Contains("dcim") || n.Contains("图片") || n.Contains("相册"))
            return (Color.Parse("#F472B6"), Color.Parse("#DB2777"), Color.Parse("#F9A8D4"), Color.Parse("#EC4899"));
        if (n.Contains("video") || n.Contains("movie") || n.Contains("bilibili") || n.Contains("视频"))
            return (Color.Parse("#A78BFA"), Color.Parse("#7C3AED"), Color.Parse("#C4B5FD"), Color.Parse("#8B5CF6"));
        if (n.Contains("music") || n.Contains("audio") || n.Contains("音乐"))
            return (Color.Parse("#22D3EE"), Color.Parse("#0891B2"), Color.Parse("#67E8F9"), Color.Parse("#06B6D4"));
        if (n.Contains("document") || n.Contains("doc") || n.Contains("文档"))
            return (Color.Parse("#818CF8"), Color.Parse("#4F46E5"), Color.Parse("#A5B4FC"), Color.Parse("#6366F1"));
        if (n.Contains("angitq") || n.Contains("toolbox"))
            return (Color.Parse("#60A5FA"), Color.Parse("#1D4ED8"), Color.Parse("#93C5FD"), Color.Parse("#2563EB"));
        if (n.Contains("android") || n.Contains("apk"))
            return (Color.Parse("#34D399"), Color.Parse("#059669"), Color.Parse("#6EE7B7"), Color.Parse("#10B981"));
        // Default exact v2.0.11 warm golden amber folder!
        return (Color.Parse("#FFA000"), Color.Parse("#FF8F00"), Color.Parse("#FFCA28"), Color.Parse("#FFB300"));
    }

    private static void DrawModernFolder(DrawingContext ctx, double w, double h, string folderName)
    {
        var (backTop, backBottom, frontTop, frontBottom) = ResolveFolderColors(folderName);

        // Maintain exact 1 : 0.84 folder aspect ratio centered in control bounds
        double fw = Math.Min(w, h / 0.84) * 0.94;
        double fh = fw * 0.84;
        double ox = (w - fw) * 0.5;
        double oy = (h - fh) * 0.5;

        double tabW = fw * 0.36;
        double tabH = fh * 0.17;
        double cr = fw * 0.11;
        double scr = fw * 0.06;

        // 1. Back Plate with smooth curved tab
        var backGeo = new StreamGeometry();
        using (var g = backGeo.Open())
        {
            g.BeginFigure(new Point(ox, oy + scr), true);
            g.QuadraticBezierTo(new Point(ox, oy), new Point(ox + scr, oy));
            g.LineTo(new Point(ox + tabW - scr, oy));
            g.CubicBezierTo(
                new Point(ox + tabW + fw * 0.04, oy),
                new Point(ox + tabW + fw * 0.06, oy + tabH),
                new Point(ox + tabW + fw * 0.12, oy + tabH));
            g.LineTo(new Point(ox + fw - scr, oy + tabH));
            g.QuadraticBezierTo(new Point(ox + fw, oy + tabH), new Point(ox + fw, oy + tabH + scr));
            g.LineTo(new Point(ox + fw, oy + fh - cr));
            g.QuadraticBezierTo(new Point(ox + fw, oy + fh), new Point(ox + fw - cr, oy + fh));
            g.LineTo(new Point(ox + cr, oy + fh));
            g.QuadraticBezierTo(new Point(ox, oy + fh), new Point(ox, oy + fh - cr));
            g.EndFigure(true);
        }
        var backBrush = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0.5, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(0.5, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(backTop, 0), new GradientStop(backBottom, 1)]
        };
        ctx.DrawGeometry(backBrush, null, backGeo);

        // 2. Inner White Document Sheet Peeking Out
        double smL = ox + fw * 0.12;
        double smR = ox + fw * 0.88;
        double sTop = oy + tabH * 0.72;
        double sH = fh * 0.42;
        double sR = fw * 0.05;
        var sheetRect = new Rect(smL, sTop, smR - smL, sH);
        ctx.DrawGeometry(
            new LinearGradientBrush
            {
                StartPoint = new RelativePoint(0.5, 0, RelativeUnit.Relative),
                EndPoint = new RelativePoint(0.5, 1, RelativeUnit.Relative),
                GradientStops = [new GradientStop(Colors.White, 0), new GradientStop(Color.Parse("#F8FAFC"), 1)]
            },
            null,
            new RectangleGeometry(sheetRect, sR, sR));

        // Two subtle grey document lines on peeking sheet
        double strokeW = Math.Max(1.0, fw * 0.025);
        double ly1 = sTop + sH * 0.35;
        double ly2 = sTop + sH * 0.58;
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(190, 203, 213, 225)), strokeW, lineCap: PenLineCap.Round),
            new Point(smL + fw * 0.06, ly1), new Point(smR - fw * 0.15, ly1));
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(140, 203, 213, 225)), strokeW, lineCap: PenLineCap.Round),
            new Point(smL + fw * 0.06, ly2), new Point(smR - fw * 0.25, ly2));

        // 3. Front Sloped Pocket / Flap
        double fTopY = oy + fh * 0.30;
        double fSlopeY = oy + fh * 0.35;
        var frontGeo = new StreamGeometry();
        using (var g = frontGeo.Open())
        {
            g.BeginFigure(new Point(ox, fTopY + scr), true);
            g.QuadraticBezierTo(new Point(ox, fTopY), new Point(ox + scr, fTopY));
            g.CubicBezierTo(
                new Point(ox + fw * 0.35, fTopY - fh * 0.01),
                new Point(ox + fw * 0.65, fSlopeY + fh * 0.01),
                new Point(ox + fw - scr, fSlopeY));
            g.QuadraticBezierTo(new Point(ox + fw, fSlopeY), new Point(ox + fw, fSlopeY + scr));
            g.LineTo(new Point(ox + fw, oy + fh - cr));
            g.QuadraticBezierTo(new Point(ox + fw, oy + fh), new Point(ox + fw - cr, oy + fh));
            g.LineTo(new Point(ox + cr, oy + fh));
            g.QuadraticBezierTo(new Point(ox, oy + fh), new Point(ox, oy + fh - cr));
            g.EndFigure(true);
        }
        var frontBrush = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0.5, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(0.5, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(frontTop, 0), new GradientStop(frontBottom, 1)]
        };
        ctx.DrawGeometry(frontBrush, null, frontGeo);

        // Specular highlight along top edge of front flap
        var hiGeo = new StreamGeometry();
        using (var g = hiGeo.Open())
        {
            g.BeginFigure(new Point(ox + scr, fTopY + 1), false);
            g.CubicBezierTo(
                new Point(ox + fw * 0.35, fTopY - fh * 0.01 + 1),
                new Point(ox + fw * 0.65, fSlopeY + fh * 0.01 + 1),
                new Point(ox + fw - scr, fSlopeY + 1));
            g.EndFigure(false);
        }
        var hiBrush = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0, 0.5, RelativeUnit.Relative),
            EndPoint = new RelativePoint(1, 0.5, RelativeUnit.Relative),
            GradientStops =
            [
                new GradientStop(Color.FromArgb(215, 255, 255, 255), 0),
                new GradientStop(Color.FromArgb(90, 255, 255, 255), 0.55),
                new GradientStop(Colors.Transparent, 1)
            ]
        };
        ctx.DrawGeometry(null, new Pen(hiBrush, Math.Max(1.0, fw * 0.035), lineCap: PenLineCap.Round), hiGeo);

        // Subtle dark bottom bevel
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(40, 0, 0, 0)), Math.Max(1.0, fw * 0.03), lineCap: PenLineCap.Round),
            new Point(ox + cr, oy + fh - 1.2), new Point(ox + fw - cr, oy + fh - 1.2));
    }

    private static void DrawArchiveIcon(DrawingContext ctx, double w, double h, string ext)
    {
        var (tint, bg, label) = ext switch
        {
            "zip" or "zipx" or "jar" or "war" => (Color.Parse("#F59E0B"), Color.Parse("#FFEDD5"), "ZIP"),
            "rar" or "rar5" or "rev" => (Color.Parse("#8B5CF6"), Color.Parse("#F3E8FF"), "RAR"),
            "7z" or "7zip" or "cb7" => (Color.Parse("#059669"), Color.Parse("#D1FAE5"), "7Z"),
            "iso" or "img" or "dmg" or "vhd" or "vhdx" => (Color.Parse("#0284C7"), Color.Parse("#E0F2FE"), ext.ToUpperInvariant()),
            "tar" or "gz" or "tgz" or "bz2" or "xz" or "txz" => (Color.Parse("#DC2626"), Color.Parse("#FEE2E2"), ext.ToUpperInvariant()),
            _ => (Color.Parse("#EA580C"), Color.Parse("#FFEDD5"), ext.Length <= 4 ? ext.ToUpperInvariant() : "分卷")
        };

        double pad = w * 0.07;
        var card = new Rect(pad, pad, w - pad * 2, h - pad * 2);
        double r = w * 0.24;
        ctx.DrawGeometry(new SolidColorBrush(bg), new Pen(new SolidColorBrush(Color.FromArgb(95, tint.R, tint.G, tint.B)), 1), new RectangleGeometry(card, r, r));

        // Zipper teeth bar down top center
        double cx = w * 0.5;
        double zw = Math.Max(2.2, w * 0.09);
        for (int i = 0; i < 3; i++)
        {
            double y = card.Y + card.Height * (0.14 + i * 0.12);
            double x = i % 2 == 0 ? cx - zw : cx;
            ctx.FillRectangle(new SolidColorBrush(tint), new Rect(x, y, zw, Math.Max(2, card.Height * 0.07)));
        }

        // Bottom colored pill badge
        var pill = new Rect(card.X + card.Width * 0.10, card.Bottom - card.Height * 0.40, card.Width * 0.80, card.Height * 0.30);
        ctx.DrawGeometry(new SolidColorBrush(tint), null, new RectangleGeometry(pill, pill.Height * 0.45, pill.Height * 0.45));
        DrawCenteredLabel(ctx, label, pill, Colors.White, Math.Clamp(pill.Height * 0.72, 7.5, 11.5));
    }

    private static void DrawApkIcon(DrawingContext ctx, double w, double h, string label)
    {
        double pad = w * 0.07;
        var rect = new Rect(pad, pad, w - pad * 2, h - pad * 2);
        double r = w * 0.24;
        ctx.DrawGeometry(new SolidColorBrush(Color.Parse("#DCFCE7")), new Pen(new SolidColorBrush(Color.Parse("#86EFAC")), 1), new RectangleGeometry(rect, r, r));

        // Android head dome
        double cx = w * 0.5, cy = h * 0.42, rad = w * 0.22;
        ctx.DrawEllipse(new SolidColorBrush(Color.Parse("#10B981")), null, new Point(cx, cy), rad, rad * 0.85);
        ctx.DrawEllipse(Brushes.White, null, new Point(cx - rad * 0.36, cy - rad * 0.10), rad * 0.13, rad * 0.13);
        ctx.DrawEllipse(Brushes.White, null, new Point(cx + rad * 0.36, cy - rad * 0.10), rad * 0.13, rad * 0.13);

        var pill = new Rect(rect.X + rect.Width * 0.12, rect.Bottom - rect.Height * 0.36, rect.Width * 0.76, rect.Height * 0.27);
        ctx.DrawGeometry(new SolidColorBrush(Color.Parse("#059669")), null, new RectangleGeometry(pill, pill.Height * 0.45, pill.Height * 0.45));
        DrawCenteredLabel(ctx, label.Length > 4 ? "APK" : label, pill, Colors.White, Math.Clamp(pill.Height * 0.72, 7.5, 11));
    }

    private static void DrawDocumentIcon(DrawingContext ctx, double w, double h, string ext)
    {
        var (accent, bg, label) = ext switch
        {
            "pdf" => (Color.Parse("#EF4444"), Color.Parse("#FEF2F2"), "PDF"),
            "doc" or "docx" or "rtf" => (Color.Parse("#2563EB"), Color.Parse("#EFF6FF"), "DOC"),
            "xls" or "xlsx" or "csv" => (Color.Parse("#16A34A"), Color.Parse("#F0FDF4"), "XLS"),
            "ppt" or "pptx" => (Color.Parse("#EA580C"), Color.Parse("#FFF7ED"), "PPT"),
            "mp4" or "mkv" or "mov" or "avi" or "webm" or "flv" or "m4s" => (Color.Parse("#8B5CF6"), Color.Parse("#F5F3FF"), "VID"),
            "mp3" or "flac" or "wav" or "aac" or "ogg" or "m4a" => (Color.Parse("#06B6D4"), Color.Parse("#ECFEFF"), "AUD"),
            "png" or "jpg" or "jpeg" or "webp" or "bmp" or "gif" => (Color.Parse("#EC4899"), Color.Parse("#FDF2F8"), "IMG"),
            "exe" or "msi" or "bat" or "cmd" => (Color.Parse("#1D4ED8"), Color.Parse("#DBEAFE"), "EXE"),
            "txt" or "md" or "json" or "xml" or "cs" or "kt" or "cpp" or "h" or "py" or "js" => (Color.Parse("#3B82F6"), Color.Parse("#EFF6FF"), ext.Length <= 4 ? ext.ToUpperInvariant() : "TXT"),
            _ => (Color.Parse("#64748B"), Color.Parse("#F8FAFC"), string.IsNullOrEmpty(ext) ? "FILE" : (ext.Length <= 4 ? ext.ToUpperInvariant() : ext[..4].ToUpperInvariant()))
        };

        double docW = w * 0.74;
        double docH = h * 0.88;
        double left = (w - docW) * 0.5;
        double top = (h - docH) * 0.5;
        double fold = docW * 0.28;
        double cr = docW * 0.12;

        var page = new StreamGeometry();
        using (var g = page.Open())
        {
            g.BeginFigure(new Point(left + cr, top), true);
            g.LineTo(new Point(left + docW - fold, top));
            g.LineTo(new Point(left + docW, top + fold));
            g.LineTo(new Point(left + docW, top + docH - cr));
            g.QuadraticBezierTo(new Point(left + docW, top + docH), new Point(left + docW - cr, top + docH));
            g.LineTo(new Point(left + cr, top + docH));
            g.QuadraticBezierTo(new Point(left, top + docH), new Point(left, top + docH - cr));
            g.LineTo(new Point(left, top + cr));
            g.QuadraticBezierTo(new Point(left, top), new Point(left + cr, top));
            g.EndFigure(true);
        }
        ctx.DrawGeometry(new SolidColorBrush(bg), new Pen(new SolidColorBrush(Color.FromArgb(95, accent.R, accent.G, accent.B)), 1), page);

        // Dog-ear fold
        var ear = new StreamGeometry();
        using (var g = ear.Open())
        {
            g.BeginFigure(new Point(left + docW - fold, top), true);
            g.LineTo(new Point(left + docW - fold, top + fold));
            g.LineTo(new Point(left + docW, top + fold));
            g.EndFigure(true);
        }
        ctx.DrawGeometry(new SolidColorBrush(Color.FromArgb(60, accent.R, accent.G, accent.B)), null, ear);

        // Subtle text lines inside page
        double lx1 = left + docW * 0.16;
        double lx2 = left + docW * 0.72;
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(75, accent.R, accent.G, accent.B)), Math.Max(1.2, docH * 0.05), lineCap: PenLineCap.Round),
            new Point(lx1, top + docH * 0.34), new Point(lx2, top + docH * 0.34));
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(55, accent.R, accent.G, accent.B)), Math.Max(1.2, docH * 0.05), lineCap: PenLineCap.Round),
            new Point(lx1, top + docH * 0.48), new Point(lx1 + (lx2 - lx1) * 0.7, top + docH * 0.48));

        // Bottom colored badge
        var pill = new Rect(left + docW * 0.08, top + docH * 0.62, docW * 0.84, docH * 0.28);
        ctx.DrawGeometry(new SolidColorBrush(accent), null, new RectangleGeometry(pill, pill.Height * 0.40, pill.Height * 0.40));
        DrawCenteredLabel(ctx, label, pill, Colors.White, Math.Clamp(pill.Height * 0.72, 7.0, 10.5));
    }

    private static void DrawCenteredLabel(DrawingContext ctx, string text, Rect rect, Color color, double fontSize)
    {
        if (string.IsNullOrEmpty(text)) return;
        var ft = new FormattedText(
            text,
            CultureInfo.InvariantCulture,
            FlowDirection.LeftToRight,
            new Typeface("Segoe UI, Microsoft YaHei UI", FontStyle.Normal, FontWeight.Bold),
            fontSize,
            new SolidColorBrush(color));
        double tx = rect.X + (rect.Width - ft.Width) * 0.5;
        double ty = rect.Y + (rect.Height - ft.Height) * 0.5;
        ctx.DrawText(ft, new Point(tx, ty));
    }

    private static bool IsArchiveExt(string ext) =>
        ext is "zip" or "zipx" or "7z" or "7zip" or "rar" or "rar5" or "tar" or "gz" or "tgz"
            or "bz2" or "xz" or "txz" or "wim" or "iso" or "img" or "cab" or "001" or "z01" or "r00";
}
