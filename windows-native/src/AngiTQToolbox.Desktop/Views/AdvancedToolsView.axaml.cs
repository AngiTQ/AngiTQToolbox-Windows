using System.Linq;
using System.Threading.Tasks;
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

    private AdvancedToolsViewModel? Vm => DataContext as AdvancedToolsViewModel;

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

    private async void PickBatchCompressFiles_Click(object? sender, RoutedEventArgs e)
    {
        var sp = TopLevel.GetTopLevel(this)?.StorageProvider;
        if (sp == null || Vm == null) return;
        var files = await sp.OpenFilePickerAsync(new FilePickerOpenOptions { Title = "添加待压缩文件", AllowMultiple = true });
        Vm.AddBatchCompressPaths(files.Select(f => f.TryGetLocalPath()).Where(p => !string.IsNullOrEmpty(p))!);
    }

    private async void PickBatchCompressFolder_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFolderAsync("添加待压缩文件夹") is { } p && Vm != null)
            Vm.AddBatchCompressPaths([p]);
    }

    private async void PickBatchCompressOutDir_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFolderAsync("选择压缩输出目录") is { } p && Vm != null)
            Vm.BcOutputDir = p;
    }

    private async void PickConvInput_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择待转换音视频") is { } p && Vm != null) Vm.ConvInputPath = p;
    }

    private async void PickBiliVideo_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择视频 .m4s 文件") is { } p && Vm != null) Vm.BiliVideoM4sPath = p;
    }

    private async void PickBiliAudio_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择音频 .m4s 文件") is { } p && Vm != null) Vm.BiliAudioM4sPath = p;
    }

    private async void PickCamoCarrier_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择载体图片或视频") is { } p && Vm != null) Vm.CamoCarrierPath = p;
    }

    private async void PickCamoPayload_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择待隐藏载荷文件") is { } p && Vm != null) Vm.CamoPayloadPath = p;
    }

    private async void PickCamoRestore_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择待还原图种") is { } p && Vm != null) Vm.CamoRestoreInputPath = p;
    }

    private async void PickImgInput_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择输入图片") is { } p && Vm != null) Vm.ImgInputPath = p;
    }

    private async void PickExifInput_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择 JPEG 照片") is { } p && Vm != null)
        {
            Vm.ExifInputPath = p;
            Vm.InspectExifCommand.Execute(null);
        }
    }

    private async void PickRenameFolder_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFolderAsync("选择批量重命名目录") is { } p && Vm != null)
        {
            Vm.RenameFolderPath = p;
            Vm.PreviewRenameCommand.Execute(null);
        }
    }

    private async void PickMagicInput_Click(object? sender, RoutedEventArgs e)
    {
        if (await PickSingleFileAsync("选择待检测文件") is { } p && Vm != null)
        {
            Vm.MagicInputPath = p;
            Vm.RunMagicInspectCommand.Execute(null);
        }
    }
}
