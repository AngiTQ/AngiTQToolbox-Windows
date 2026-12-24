using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;

namespace AngiTQToolbox.Desktop.Controls;

public sealed class CircularProgressRing : Control
{
    public static readonly StyledProperty<double> ValueProperty =
        AvaloniaProperty.Register<CircularProgressRing, double>(nameof(Value), 0.0);

    public static readonly StyledProperty<double> StrokeThicknessProperty =
        AvaloniaProperty.Register<CircularProgressRing, double>(nameof(StrokeThickness), 7.0);

    public static readonly StyledProperty<IBrush?> AccentBrushProperty =
        AvaloniaProperty.Register<CircularProgressRing, IBrush?>(nameof(AccentBrush), new SolidColorBrush(Color.Parse("#4F46E5")));

    public static readonly StyledProperty<IBrush?> TrackBrushProperty =
        AvaloniaProperty.Register<CircularProgressRing, IBrush?>(nameof(TrackBrush), new SolidColorBrush(Color.FromArgb(45, 148, 163, 184)));

    static CircularProgressRing()
    {
        AffectsRender<CircularProgressRing>(ValueProperty, StrokeThicknessProperty, AccentBrushProperty, TrackBrushProperty);
    }

    public double Value { get => GetValue(ValueProperty); set => SetValue(ValueProperty, value); }
    public double StrokeThickness { get => GetValue(StrokeThicknessProperty); set => SetValue(StrokeThicknessProperty, value); }
    public IBrush? AccentBrush { get => GetValue(AccentBrushProperty); set => SetValue(AccentBrushProperty, value); }
    public IBrush? TrackBrush { get => GetValue(TrackBrushProperty); set => SetValue(TrackBrushProperty, value); }

    public override void Render(DrawingContext ctx)
    {
        double size = Math.Min(Bounds.Width, Bounds.Height);
        if (size <= 4) return;
        double stroke = StrokeThickness;
        double radius = (size - stroke) / 2.0;
        var center = new Point(Bounds.Width / 2.0, Bounds.Height / 2.0);

        // Background track ring
        ctx.DrawEllipse(null, new Pen(TrackBrush ?? Brushes.Gray, stroke), center, radius, radius);

        double pct = Math.Clamp(Value, 0, 100);
        if (pct > 0.1)
        {
            double sweep = pct >= 99.95 ? 359.9 : pct * 3.6;
            double startRad = -Math.PI / 2.0;
            double endRad = startRad + sweep * Math.PI / 180.0;
            var startPt = new Point(center.X + radius * Math.Cos(startRad), center.Y + radius * Math.Sin(startRad));
            var endPt = new Point(center.X + radius * Math.Cos(endRad), center.Y + radius * Math.Sin(endRad));

            var arcGeo = new StreamGeometry();
            using (var g = arcGeo.Open())
            {
                g.BeginFigure(startPt, false);
                g.ArcTo(endPt, new Size(radius, radius), 0, sweep > 180, SweepDirection.Clockwise);
                g.EndFigure(false);
            }
            ctx.DrawGeometry(null, new Pen(AccentBrush ?? Brushes.DodgerBlue, stroke, lineCap: PenLineCap.Round), arcGeo);
        }

        // Center percentage text
        var ft = new FormattedText(
            $"{pct:F0}%", CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
            new Typeface("Segoe UI", FontStyle.Normal, FontWeight.Bold),
            Math.Max(11, size * 0.22), AccentBrush ?? Brushes.DodgerBlue);
        ctx.DrawText(ft, new Point(center.X - ft.Width / 2, center.Y - ft.Height / 2));
    }
}
