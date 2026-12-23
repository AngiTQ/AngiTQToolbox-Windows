using Avalonia;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Markup.Xaml;
using Avalonia.Styling;
using Avalonia.Threading;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;
using AngiTQToolbox.Desktop.ViewModels;
using AngiTQToolbox.Desktop.Views;

namespace AngiTQToolbox.Desktop;

public sealed class App : Application
{
    public override void Initialize()
    {
        AvaloniaXamlLoader.Load(this);
    }

    public override void OnFrameworkInitializationCompleted()
    {
        var settings = AppSettingsStore.Current;
        ApplyThemeMode(settings.ThemeMode, settings.LastSystemDark);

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

            desktop.MainWindow = mainWindow;

            // Async post-first-frame warmup: detect native DLL, refresh Windows dark mode & FFmpeg without blocking startup
            _ = Task.Run(() =>
            {
                NativeCoreBridge.EnsureLoaded();
                bool? sysDark = NativeCoreBridge.IsWindowsDarkMode();
                if (sysDark.HasValue && sysDark.Value != AppSettingsStore.Current.LastSystemDark)
                {
                    AppSettingsStore.Update(s => s.LastSystemDark = sysDark.Value);
                    if (AppSettingsStore.Current.ThemeMode == 0)
                    {
                        Dispatcher.UIThread.Post(() => ApplyThemeMode(0, sysDark.Value));
                    }
                }
                mainVm.RefreshRuntimeInfoAsync();
            });
        }

        base.OnFrameworkInitializationCompleted();
    }

    public void ApplyThemeMode(int mode, bool fallbackSystemDark)
    {
        RequestedThemeVariant = mode switch
        {
            1 => ThemeVariant.Light,
            2 => ThemeVariant.Dark,
            _ => fallbackSystemDark ? ThemeVariant.Dark : ThemeVariant.Light
        };
    }
}
