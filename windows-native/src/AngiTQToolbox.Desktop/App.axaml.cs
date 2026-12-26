using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Markup.Xaml;
using Avalonia.Styling;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;
using AngiTQToolbox.Desktop.ViewModels;
using AngiTQToolbox.Desktop.Views;

namespace AngiTQToolbox.Desktop;

public sealed partial class App : Application
{
    private MainWindow? _mainWindow;

    public override void Initialize()
    {
        AvaloniaXamlLoader.Load(this);
    }

    public override void OnFrameworkInitializationCompleted()
    {
        var settings = AppSettingsStore.Current;

        // Read Windows AppsUseLightTheme synchronously (~0.1ms) BEFORE creating MainWindow
        // so the very first frame uses the exact right theme with zero Light->Dark flash!
        bool systemDark = ReadWindowsDarkModeFast(settings.LastSystemDark);
        if (systemDark != settings.LastSystemDark)
            AppSettingsStore.Update(s => s.LastSystemDark = systemDark);

        ApplyThemeMode(settings.ThemeMode, systemDark);

        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
        {
            string? initialArg = desktop.Args is { Length: > 0 } ? desktop.Args[0] : null;
            var mainVm = new MainWindowViewModel(initialArg, mode =>
            {
                AppSettingsStore.Update(s => s.ThemeMode = mode);
                ApplyThemeMode(mode, AppSettingsStore.Current.LastSystemDark);
            });

            var mainWindow = new MainWindow
            {
                DataContext = mainVm,
                Width = Math.Clamp(settings.WindowWidth, 920, 2400),
                Height = Math.Clamp(settings.WindowHeight, 620, 1600),
            };
            if (settings.WindowMaximized)
            {
                mainWindow.WindowState = Avalonia.Controls.WindowState.Maximized;
            }
            _mainWindow = mainWindow;
            desktop.MainWindow = mainWindow;

            AsyncRelayCommand.OnUnhandledException = ex =>
                Avalonia.Threading.Dispatcher.UIThread.Post(() =>
                    mainVm.ShowToast($"操作遇到异常：{ex.Message}", isError: true));

            Program.ActivationRequested += incomingPath =>
                Avalonia.Threading.Dispatcher.UIThread.Post(() =>
                {
                    if (_mainWindow == null) return;
                    if (_mainWindow.WindowState == Avalonia.Controls.WindowState.Minimized)
                        _mainWindow.WindowState = Avalonia.Controls.WindowState.Normal;
                    _mainWindow.Show();
                    _mainWindow.Activate();
                    if (!string.IsNullOrWhiteSpace(incomingPath))
                    {
                        mainVm.SelectedTabIndex = 0;
                        if (Directory.Exists(incomingPath))
                            mainVm.FileManager.NavigateTo(incomingPath, pushHistory: true);
                        else if (File.Exists(incomingPath))
                        {
                            string? dir = Path.GetDirectoryName(incomingPath);
                            if (!string.IsNullOrEmpty(dir))
                                mainVm.FileManager.NavigateTo(dir, pushHistory: true);
                            mainVm.FileManager.MarkRecentlyViewedAndScroll(incomingPath);
                        }
                    }
                });

            // Async post-first-frame warmup: preload native DLL & FFmpeg status without blocking UI
            _ = Task.Run(() =>
            {
                NativeCoreBridge.EnsureLoaded();
                mainVm.RefreshRuntimeInfoAsync();
            });
        }
        base.OnFrameworkInitializationCompleted();
    }

    public void ApplyThemeMode(int mode, bool fallbackSystemDark)
    {
        bool useDark = mode switch
        {
            1 => false,
            2 => true,
            _ => fallbackSystemDark
        };
        RequestedThemeVariant = useDark ? ThemeVariant.Dark : ThemeVariant.Light;
        _mainWindow?.SyncNativeTitleBarTheme(useDark);
    }

    public bool IsCurrentlyDarkTheme() => RequestedThemeVariant == ThemeVariant.Dark;

    private static bool ReadWindowsDarkModeFast(bool fallback)
    {
        if (!OperatingSystem.IsWindows()) return fallback;
        try
        {
            const nuint HKEY_CURRENT_USER = 0x80000001;
            const uint RRF_RT_REG_DWORD = 0x00000010;
            uint value = 1;
            uint size = sizeof(uint);
            int rc = RegGetValueW(
                HKEY_CURRENT_USER,
                @"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
                "AppsUseLightTheme",
                RRF_RT_REG_DWORD,
                out _,
                ref value,
                ref size);
            if (rc == 0)
                return value == 0;
        }
        catch { }
        return fallback;
    }

    [LibraryImport("advapi32.dll", EntryPoint = "RegGetValueW", StringMarshalling = StringMarshalling.Utf16)]
    private static partial int RegGetValueW(
        nuint hkey,
        string lpSubKey,
        string lpValue,
        uint dwFlags,
        out uint pdwType,
        ref uint pvData,
        ref uint pcbData);
}
