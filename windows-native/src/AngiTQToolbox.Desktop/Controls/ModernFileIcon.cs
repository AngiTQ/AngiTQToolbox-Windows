using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Avalonia.Media.Imaging;

namespace AngiTQToolbox.Desktop.Controls;

/// <summary>
/// Custom vector file/folder/archive/APK/EXE icon control ported from v2.0.11 ModernDocumentFileIconCanvas.
/// Renders crisp high-DPI vector artwork, or displays the loaded bitmap thumbnail when available.
/// </summary>
public sealed class ModernFileIcon : Control
{
    public static readonly StyledProperty<string> ExtensionProperty =
        AvaloniaProperty.Register<ModernFileIcon, string>(nameof(Extension), string.Empty);

    public static readonly StyledProperty<bool> IsDirectoryProperty =
        AvaloniaProperty.Register<ModernFileIcon, bool>(nameof(IsDirectory), false);

    public static readonly StyledProperty<Bitmap?> ThumbnailProperty =
        AvaloniaProperty.Register<ModernFileIcon, Bitmap?>(nameof(Thumbnail), null);

    static ModernFileIcon()
    {
        AffectsRender<ModernFileIcon>(ExtensionProperty, IsDirectoryProperty, ThumbnailProperty);
    }

    public string Extension
    {
        get => GetValue(ExtensionProperty);
        set => SetValue(ExtensionProperty, value);
    }

    public bool IsDirectory
    {
        get => GetValue(IsDirectoryProperty);
        set => SetValue(IsDirectoryProperty, value);
    }

    public Bitmap? Thumbnail
    {
        get => GetValue(ThumbnailProperty);
        set => SetValue(ThumbnailProperty, value);
    }

    public override void Render(DrawingContext ctx)
    {
        double w = Bounds.Width;
        double h = Bounds.Height;
        if (w <= 2 || h <= 2) return;

        // If a real image/video/Win32 thumbnail is loaded, render rounded clipped bitmap
        if (Thumbnail is { } bmp)
        {
            double r = Math.Max(4, Math.Min(w, h) * 0.16);
            using (ctx.PushClip(new RoundedRect(new Rect(0, 0, w, h), r)))
            {
                ctx.DrawImage(bmp, new Rect(0, 0, w, h));
            }
            ctx.DrawRectangle(null, new Pen(new SolidColorBrush(Color.FromArgb(40, 148, 163, 184)), 1), new Rect(0.5, 0.5, w - 1, h - 1), r, r);
            return;
        }

        if (IsDirectory)
        {
            DrawFolder(ctx, w, h);
            return;
        }

        string ext = (Extension ?? string.Empty).TrimStart('.').ToUpperInvariant();
        if (ext == "APK")
        {
            DrawApkBadge(ctx, w, h);
            return;
        }
        if (ext is "7Z" or "ZIP" or "RAR" or "TAR" or "GZ" or "BZ2" or "XZ" or "WIM" or "ISO" or "CAB" or "001" or "Z01" or "R00")
        {
            DrawArchive(ctx, w, h, ext);
            return;
        }

        DrawDocument(ctx, w, h, ext);
    }

    private static void DrawFolder(DrawingContext ctx, double w, double h)
    {
        double pad = Math.Min(w, h) * 0.08;
        double fw = w - pad * 2;
        double fh = h - pad * 2;
        double y0 = pad + fh * 0.10;

        // Back tab
        var backBrush = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(0, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(Color.Parse("#F59E0B"), 0), new GradientStop(Color.Parse("#D97706"), 1)]
        };
        ctx.DrawRectangle(backBrush, null, new Rect(pad, y0, fw * 0.48, fh * 0.28), fh * 0.10, fh * 0.10);

        // Front body
        var frontBrush = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(Color.Parse("#FBBF24"), 0), new GradientStop(Color.Parse("#F59E0B"), 1)]
        };
        var bodyRect = new Rect(pad, y0 + fh * 0.14, fw, fh * 0.72);
        ctx.DrawRectangle(frontBrush, new Pen(new SolidColorBrush(Color.FromArgb(60, 255, 255, 255)), 1), bodyRect, fh * 0.14, fh * 0.14);

        // Specular top line
        ctx.DrawLine(new Pen(new SolidColorBrush(Color.FromArgb(110, 255, 255, 255)), 1.2),
            new Point(pad + fw * 0.1, bodyRect.Y + 2),
            new Point(pad + fw * 0.9, bodyRect.Y + 2));
    }

    private static void DrawArchive(DrawingContext ctx, double w, double h, string ext)
    {
        double pad = Math.Min(w, h) * 0.08;
        var rect = new Rect(pad, pad, w - pad * 2, h - pad * 2);
        double rad = rect.Width * 0.22;

        Color c1 = ext switch
        {
            "RAR" => Color.Parse("#9333EA"),
            "ZIP" or "Z01" => Color.Parse("#2563EB"),
            _ => Color.Parse("#4F46E5")
        };
        Color c2 = ext switch
        {
            "RAR" => Color.Parse("#6B21A8"),
            "ZIP" or "Z01" => Color.Parse("#1D4ED8"),
            _ => Color.Parse("#3730A3")
        };

        var grad = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(c1, 0), new GradientStop(c2, 1)]
        };
        ctx.DrawRectangle(grad, new Pen(new SolidColorBrush(Color.FromArgb(80, 255, 255, 255)), 1), rect, rad, rad);

        // Zipper teeth vertical stripe
        double cx = rect.Center.X;
        var zipBrush = new SolidColorBrush(Color.FromArgb(200, 255, 255, 255));
        for (int i = 0; i < 4; i++)
        {
            double zy = rect.Y + rect.Height * (0.12 + i * 0.10);
            double xOff = (i % 2 == 0) ? -2.2 : 0.4;
            ctx.DrawRectangle(zipBrush, null, new Rect(cx + xOff, zy, 2.2, 2.0), 0.6, 0.6);
        }

        // Format pill label at bottom
        DrawBadgeText(ctx, rect, ext.Length > 4 ? ext[..4] : ext, Color.FromArgb(230, 255, 255, 255));
    }

    private static void DrawApkBadge(DrawingContext ctx, double w, double h)
    {
        double pad = Math.Min(w, h) * 0.08;
        var rect = new Rect(pad, pad, w - pad * 2, h - pad * 2);
        double rad = rect.Width * 0.24;
        var grad = new LinearGradientBrush
        {
            StartPoint = new RelativePoint(0, 0, RelativeUnit.Relative),
            EndPoint = new RelativePoint(1, 1, RelativeUnit.Relative),
            GradientStops = [new GradientStop(Color.Parse("#10B981"), 0), new GradientStop(Color.Parse("#059669"), 1)]
        };
        ctx.DrawRectangle(grad, new Pen(new SolidColorBrush(Color.FromArgb(85, 255, 255, 255)), 1), rect, rad, rad);

        // Minimal Android robot head silhouette
        double cx = rect.Center.X;
        double cy = rect.Y + rect.Height * 0.42;
        double r = rect.Width * 0.22;
        ctx.DrawEllipse(Brushes.White, null, new Point(cx, cy), r, r * 0.8);
        ctx.DrawEllipse(new SolidColorBrush(Color.Parse("#059669")), null, new Point(cx - r * 0.38, cy - r * 0.05), r * 0.13, r * 0.13);
        ctx.DrawEllipse(new SolidColorBrush(Color.Parse("#059669")), null, new Point(cx + r * 0.38, cy - r * 0.05), r * 0.13, r * 0.13);
        DrawBadgeText(ctx, rect, "APK", Colors.White);
    }

    private static void DrawDocument(DrawingContext ctx, double w, double h, string ext)
    {
        double padX = w * 0.13;
        double padY = h * 0.07;
        double dw = w - padX * 2;
        double dh = h - padY * 2;
        double fold = dw * 0.28;

        Color accent = ext switch
        {
            "PDF" => Color.Parse("#EF4444"),
            "DOC" or "DOCX" or "RTF" => Color.Parse("#2563EB"),
            "XLS" or "XLSX" or "CSV" => Color.Parse("#10B981"),
            "PPT" or "PPTX" => Color.Parse("#F97316"),
            "PNG" or "JPG" or "JPEG" or "WEBP" or "GIF" or "BMP" => Color.Parse("#06B6D4"),
            "MP4" or "MKV" or "MOV" or "AVI" or "WEBM" or "M4S" => Color.Parse("#6366F1"),
            "MP3" or "FLAC" or "WAV" or "AAC" or "OGG" => Color.Parse("#EC4899"),
            "EXE" or "MSI" or "DLL" or "BAT" or "PS1" => Color.Parse("#0EA5E9"),
            "CS" or "KT" or "CPP" or "H" or "JSON" or "XML" or "YAML" or "YML" => Color.Parse("#8B5CF6"),
            _ => Color.Parse("#64748B")
        };

        var pageGeo = new StreamGeometry();
        using (var g = pageGeo.Open())
        {
            g.BeginFigure(new Point(padX, padY), true);
            g.LineTo(new Point(padX + dw - fold, padY));
            g.LineTo(new Point(padX + dw, padY + fold));
            g.LineTo(new Point(padX + dw, padY + dh));
            g.LineTo(new Point(padX, padY + dh));
            g.EndFigure(true);
        }

        ctx.DrawGeometry(new SolidColorBrush(Color.Parse("#F8FAFC")),
            new Pen(new SolidColorBrush(Color.FromArgb(90, 100, 116, 139)), 1), pageGeo);

        // Folded dog-ear corner
        var foldGeo = new StreamGeometry();
        using (var g = foldGeo.Open())
        {
            g.BeginFigure(new Point(padX + dw - fold, padY), true);
            g.LineTo(new Point(padX + dw, padY + fold));
            g.LineTo(new Point(padX + dw - fold, padY + fold));
            g.EndFigure(true);
        }
        ctx.DrawGeometry(new SolidColorBrush(Color.FromArgb(140, accent.R, accent.G, accent.B)), null, foldGeo);

        // Subtle text lines
        var linePen = new Pen(new SolidColorBrush(Color.Parse("#CBD5E1")), Math.Max(1.0, dh * 0.04));
        ctx.DrawLine(linePen, new Point(padX + dw * 0.18, padY + dh * 0.34), new Point(padX + dw * 0.65, padY + dh * 0.34));
        ctx.DrawLine(linePen, new Point(padX + dw * 0.18, padY + dh * 0.46), new Point(padX + dw * 0.80, padY + dh * 0.46));

        // Colored bottom pill ribbon
        var pillRect = new Rect(padX - w * 0.03, padY + dh * 0.58, dw + w * 0.06, dh * 0.34);
        ctx.DrawRectangle(new SolidColorBrush(accent), null, pillRect, dh * 0.08, dh * 0.08);

        string label = string.IsNullOrEmpty(ext) ? "FILE" : (ext.Length > 4 ? ext[..4] : ext);
        var ft = new FormattedText(
            label, CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            new Typeface("Segoe UI", FontStyle.Normal, FontWeight.Bold),
            Math.Max(7.0, pillRect.Height * 0.62), Brushes.White);
        ctx.DrawText(ft, new Point(pillRect.Center.X - ft.Width / 2, pillRect.Center.Y - ft.Height / 2));
    }

    private static void DrawBadgeText(DrawingContext ctx, Rect rect, string text, Color fg)
    {
        var ft = new FormattedText(
            text, CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            new Typeface("Segoe UI", FontStyle.Normal, FontWeight.Bold),
            Math.Max(7.5, rect.Height * 0.24), new SolidColorBrush(fg));
        ctx.DrawText(ft, new Point(rect.Center.X - ft.Width / 2, rect.Bottom - ft.Height - rect.Height * 0.10));
    }
}
