using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Animation;
using Avalonia.Animation.Easings;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Media;
using Avalonia.Platform.Storage;
using Avalonia.Styling;
using Avalonia.Threading;
using AngiTQToolbox.Core.Tools;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class MainWindow : Window
{
    private const uint WM_DEVICECHANGE = 0x0219;
    private const nuint DBT_DEVICEARRIVAL = 0x8000;
    private const nuint DBT_DEVICEREMOVECOMPLETE = 0x8004;
    private const nuint DBT_DEVNODES_CHANGED = 0x0007;

    private CancellationTokenSource? _deviceRefreshDebounceCts;
    private bool _wndProcHooked;
    private bool _startupAnimated;

    public MainWindow()
    {
        InitializeComponent();
        AddHandler(DragDrop.DragOverEvent, OnDragOver);
        AddHandler(DragDrop.DropEvent, OnDrop);
        Opened += OnWindowOpened;
        Closing += OnWindowClosing;
    }

    private void OnWindowOpened(object? sender, EventArgs e)
    {
        if (Application.Current is App app)
            SyncNativeTitleBarTheme(app.IsCurrentlyDarkTheme());

        if (OperatingSystem.IsWindows() && !_wndProcHooked)
        {
            _wndProcHooked = true;
            Win32Properties.AddWndProcHookCallback(this, OnWin32WndProc);
        }

        if (!_startupAnimated)
        {
            _startupAnimated = true;
            Dispatcher.UIThread.Post(PlayUnifiedStartupEntrance, DispatcherPriority.Render);
        }
    }

    private async void PlayUnifiedStartupEntrance()
    {
        var root = this.FindControl<Grid>("RootShellGrid");
        if (root == null) return;

        var transform = new TranslateTransform(0, 8);
        root.RenderTransform = transform;

        var anim = new Animation
        {
            Duration = TimeSpan.FromMilliseconds(240),
            Easing = new CubicEaseOut(),
            FillMode = FillMode.Forward,
            Children =
            {
                new KeyFrame
                {
                    Cue = new Cue(0.0),
                    Setters =
                    {
                        new Setter(Visual.OpacityProperty, 0.0),
                        new Setter(TranslateTransform.YProperty, 8.0)
                    }
                },
                new KeyFrame
                {
                    Cue = new Cue(1.0),
                    Setters =
                    {
                        new Setter(Visual.OpacityProperty, 1.0),
                        new Setter(TranslateTransform.YProperty, 0.0)
                    }
                }
            }
        };

        try
        {
            await anim.RunAsync(root);
        }
        finally
        {
            root.Opacity = 1.0;
            root.RenderTransform = null;
        }
    }

    public void SyncNativeTitleBarTheme(bool darkMode)
    {
        if (!OperatingSystem.IsWindows()) return;
        try
        {
            var handle = TryGetPlatformHandle()?.Handle ?? IntPtr.Zero;
            if (handle == IntPtr.Zero) return;
            int enabled = darkMode ? 1 : 0;
            // DWMWA_USE_IMMUTABLE_DARK_MODE (20 on Win11/Win10 20H1+, 19 on older Win10 1903)
            if (DwmSetWindowAttribute(handle, 20, ref enabled, sizeof(int)) != 0)
                DwmSetWindowAttribute(handle, 19, ref enabled, sizeof(int));
        }
        catch { }
    }

    private IntPtr OnWin32WndProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == WM_DEVICECHANGE)
        {
            nuint evt = unchecked((nuint)wParam.ToInt64());
            if (evt == DBT_DEVICEARRIVAL || evt == DBT_DEVICEREMOVECOMPLETE || evt == DBT_DEVNODES_CHANGED)
            {
                ScheduleDriveRefresh();
            }
        }
        return IntPtr.Zero;
    }

    private void ScheduleDriveRefresh()
    {
        _deviceRefreshDebounceCts?.Cancel();
        var cts = new CancellationTokenSource();
        _deviceRefreshDebounceCts = cts;
        _ = Task.Delay(200, cts.Token).ContinueWith(t =>
        {
            if (t.IsCanceled) return;
            Dispatcher.UIThread.Post(() =>
            {
                if (DataContext is MainWindowViewModel vm)
                    vm.OnStorageDevicesChanged();
            });
        }, TaskScheduler.Default);
    }

    [LibraryImport("dwmapi.dll")]
    private static partial int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    private void OnDragOver(object? sender, DragEventArgs e)
    {
        e.DragEffects = e.DataTransfer.Contains(DataFormat.File) ? DragDropEffects.Copy : DragDropEffects.None;
    }

    private void OnDrop(object? sender, DragEventArgs e)
    {
        if (DataContext is not MainWindowViewModel vm) return;
        var files = e.DataTransfer.TryGetFiles();
        if (files == null) return;
        var paths = files.Select(f => f.TryGetLocalPath()).Where(p => !string.IsNullOrEmpty(p)).Cast<string>().ToList();
        if (paths.Count > 0)
        {
            vm.SelectedTabIndex = 0;
            vm.FileManager.HandleDroppedPaths(paths);
        }
    }

    private void OnWindowClosing(object? sender, WindowClosingEventArgs e)
    {
        _deviceRefreshDebounceCts?.Cancel();
        bool maximized = WindowState == WindowState.Maximized;
        int w = (int)Math.Round(Width);
        int h = (int)Math.Round(Height);
        AppSettingsStore.Update(s =>
        {
            s.WindowMaximized = maximized;
            if (!maximized && w >= 800 && h >= 550)
            {
                s.WindowWidth = w;
                s.WindowHeight = h;
            }
        });
    }
}
