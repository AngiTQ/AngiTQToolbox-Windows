using Avalonia.Controls;
using Avalonia.Interactivity;
using Avalonia.Platform.Storage;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class AdvancedToolsView : UserControl
{
    public AdvancedToolsView()
    {
        InitializeComponent();
    }

    private async Task<string?> PickSingleFileAsync(string title)
    {
        var sp = TopLevel.GetTopLevel(this)?.StorageProvider;
        if (sp == null) return null;
        var files = await sp.OpenFilePickerAsync(new FilePickerOpenOptions { Title = title, AllowMultiple = false });
        return files.FirstOrDefault()?.TryGetLocalPath();
    }

    private async Task<string?> PickSingleFolderAsync(string title)
    {
        var sp = TopLevel.GetTopLevel(this)?.StorageProvider;
        if (sp == null) return null;
        var folders = await sp.OpenFolderPickerAsync(new FolderPickerOpenOptions { Title = title, AllowMultiple = false });
        return folders.FirstOrDefault()?.TryGetLocalPath();
    }

    private async void PickCamoCarrier_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择载体图片或视频") is { } p) vm.CamoCarrierPath = p;
    }

    private async void PickCamoPayload_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择要隐藏的文件或压缩包") is { } p) vm.CamoPayloadPath = p;
    }

    private async void PickCamoRestore_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择图种或视频种文件") is { } p) vm.CamoRestoreInputPath = p;
    }

    private async void PickImgInput_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择图片文件") is { } p) vm.ImgInputPath = p;
    }

    private async void PickRenameFolder_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFolderAsync("选择批量重命名文件夹") is { } p)
        {
            vm.RenameFolderPath = p;
            vm.PreviewRenameCommand.Execute(null);
        }
    }

    private async void PickBiliVideo_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择 B 站视频 .m4s") is { } p) vm.BiliVideoM4sPath = p;
    }

    private async void PickBiliAudio_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择 B 站音频 .m4s") is { } p) vm.BiliAudioM4sPath = p;
    }

    private async void PickConvInput_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择音视频文件") is { } p) vm.ConvInputPath = p;
    }

    private async void PickExifInput_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择 JPEG 图片") is { } p)
        {
            vm.ExifInputPath = p;
            vm.InspectExifCommand.Execute(null);
        }
    }

    private async void PickMagicInput_Click(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm && await PickSingleFileAsync("选择要检测的文件") is { } p)
        {
            vm.MagicInputPath = p;
            vm.RunMagicInspectCommand.Execute(null);
        }
    }
}
