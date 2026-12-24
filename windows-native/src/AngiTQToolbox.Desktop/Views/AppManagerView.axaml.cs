using System.Linq;
using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Platform.Storage;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class AppManagerView : UserControl
{
    public AppManagerView()
    {
        InitializeComponent();
    }

    private async void PickApk_Click(object? sender, RoutedEventArgs e)
    {
        var sp = TopLevel.GetTopLevel(this)?.StorageProvider;
        if (sp == null || DataContext is not AppManagerViewModel vm) return;
        var files = await sp.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            Title = "选择 Android APK 安装包",
            AllowMultiple = false,
            FileTypeFilter = [new FilePickerFileType("Android APK") { Patterns = ["*.apk"] }]
        });
        if (files.FirstOrDefault()?.TryGetLocalPath() is { } p)
        {
            vm.ApkFilePath = p;
            await vm.AnalyzeApkAsync();
        }
    }

    private async void CopyUninstallCommand_Click(object? sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string cmd } && !string.IsNullOrWhiteSpace(cmd))
        {
            var clipboard = TopLevel.GetTopLevel(this)?.Clipboard;
            if (clipboard != null)
                await clipboard.SetTextAsync(cmd);
        }
    }
}
