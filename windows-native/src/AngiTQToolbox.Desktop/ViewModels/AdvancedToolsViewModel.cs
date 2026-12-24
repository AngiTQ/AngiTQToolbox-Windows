using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Input;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class AdvancedToolsViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private string? _activeToolId;

    // 1. Batch Compress (批量压缩引擎)
    private int _bcFormatIndex; // 0 = zip, 1 = 7z
    private bool _bcSeparate;
    private string _bcMergedName = DateTime.Now.ToString("yyyyMMdd");
    private string _bcOutputDir = string.Empty;
    private string _bcPassword = string.Empty;
    private bool _bcRememberPassword = true;

    // 2. EzConvert (音视频格式转换)
    private string _convInputPath = string.Empty;
    private string _convOutputPath = string.Empty;
    private int _convFormatIndex;
    private int _convCrf = 23;
    private string _convStartTime = string.Empty;
    private string _convDuration = string.Empty;

    // 3. Bilibili Cache Merge (B站缓存无损合并)
    private string _biliVideoM4sPath = string.Empty;
    private string _biliAudioM4sPath = string.Empty;
    private string _biliOutputMp4Path = string.Empty;

    // 4. File Camouflage (文件伪装 / 图种加密)
    private string _camoCarrierPath = string.Empty;
    private string _camoPayloadPath = string.Empty;
    private string _camoOutputPath = string.Empty;
    private string _camoPassword = string.Empty;
    private string _camoRestoreInputPath = string.Empty;

    // 5. Image Confusion (图片像素混淆 & 还原 + 实时预览)
    private string _imgInputPath = string.Empty;
    private string _imgOutputPath = string.Empty;
    private int _imgAlgoIndex;
    private string _imgSeed = "202601";
    private string _imgBlockSize = "16";
    private Bitmap? _imgInputPreview;
    private Bitmap? _imgOutputPreview;
    private string _imgLastOutputPath = string.Empty;

    // 6. EXIF Editor & Privacy Cleaner (EXIF 编辑 & 隐私去 GPS)
    private string _exifInputPath = string.Empty;
    private string _exifReport = "请选择 JPEG 图片以查看隐藏的拍摄设备、时间与 GPS 坐标信息。";

    // 7. Batch Rename (批量重命名引擎)
    private string _renameFolderPath = string.Empty;
    private string _renamePrefix = string.Empty;
    private string _renameSuffix = string.Empty;
    private string _renameFind = string.Empty;
    private string _renameReplace = string.Empty;
    private bool _renameUseRegex;
    private bool _renameAddNumbering;
    private string _renameNewExt = string.Empty;
    private List<RenamePlanItem> _lastExecutedRenamePlan = [];

    // 8. Magic Byte Detector & Disguise Repair (魔数格式检测 & 乱码/后缀修复)
    private string _magicInputPath = string.Empty;
    private string _magicReport = "请选择任意文件，系统将绕过后缀名直接解析二进制文件头、分卷真实归属与尾部嵌套压缩包。";
    private string? _magicSuggestedFixName;

    public AdvancedToolsViewModel(MainWindowViewModel host)
    {
        _host = host;
        BatchCompressItems = new ObservableCollection<string>();
        RenamePreviewItems = new ObservableCollection<RenamePlanItem>();

        OpenToolCommand = new RelayCommand(p =>
        {
            if (p is string id && !string.IsNullOrWhiteSpace(id))
                ActiveToolId = id;
        });
        ReturnToHubCommand = new RelayCommand(() => ActiveToolId = null);

        // Batch Compress commands
        RemoveBatchCompressItemCommand = new RelayCommand(p =>
        {
            if (p is string path) BatchCompressItems.Remove(path);
        });
        ClearBatchCompressItemsCommand = new RelayCommand(() => BatchCompressItems.Clear());
        RunBatchCompressCommand = new AsyncRelayCommand(RunBatchCompressAsync);

        // Other 7 tool commands
        RunEzConvertCommand = new AsyncRelayCommand(RunEzConvertAsync);
        MergeBiliCommand = new AsyncRelayCommand(MergeBiliAsync);
        CreateSeedCommand = new AsyncRelayCommand(CreateSeedAsync);
        RestoreSeedCommand = new AsyncRelayCommand(RestoreSeedAsync);
        EncryptImageCommand = new AsyncRelayCommand(() => RunImageConfusionAsync(decrypt: false));
        DecryptImageCommand = new AsyncRelayCommand(() => RunImageConfusionAsync(decrypt: true));
        SwapImageOutputToInputCommand = new RelayCommand(SwapImageOutputToInput);
        InspectExifCommand = new AsyncRelayCommand(InspectExifAsync);
        StripExifCommand = new AsyncRelayCommand(StripExifAsync);
        PreviewRenameCommand = new RelayCommand(BuildRenamePreview);
        ExecuteRenameCommand = new AsyncRelayCommand(ExecuteRenameAsync);
        UndoRenameCommand = new AsyncRelayCommand(UndoRenameAsync);
        RunMagicInspectCommand = new AsyncRelayCommand(RunMagicInspectAsync);
        ApplyMagicFixExtensionCommand = new AsyncRelayCommand(ApplyMagicFixExtensionAsync);
    }

    public static string[] BatchCompressFormats { get; } = ["ZIP 归档 (.zip)", "7Z 归档 (.7z)"];
    public static string[] ImageAlgorithms { get; } = ["Gilbert2D 希尔伯特曲线混淆", "分块像素置乱 (BlockShuffle)", "行列交叉置乱 (RowColShuffle)", "像素异或密钥置乱 (PixelXor)"];
    public static string[] ConvertFormats { get; } = ["mp4", "mkv", "mp3", "aac", "flac", "wav", "gif"];

    public ObservableCollection<string> BatchCompressItems { get; }
    public ObservableCollection<RenamePlanItem> RenamePreviewItems { get; }

    public ICommand OpenToolCommand { get; }
    public ICommand ReturnToHubCommand { get; }
    public ICommand RemoveBatchCompressItemCommand { get; }
    public ICommand ClearBatchCompressItemsCommand { get; }
    public ICommand RunBatchCompressCommand { get; }
    public ICommand RunEzConvertCommand { get; }
    public ICommand MergeBiliCommand { get; }
    public ICommand CreateSeedCommand { get; }
    public ICommand RestoreSeedCommand { get; }
    public ICommand EncryptImageCommand { get; }
    public ICommand DecryptImageCommand { get; }
    public ICommand SwapImageOutputToInputCommand { get; }
    public ICommand InspectExifCommand { get; }
    public ICommand StripExifCommand { get; }
    public ICommand PreviewRenameCommand { get; }
    public ICommand ExecuteRenameCommand { get; }
    public ICommand UndoRenameCommand { get; }
    public ICommand RunMagicInspectCommand { get; }
    public ICommand ApplyMagicFixExtensionCommand { get; }

    public string? ActiveToolId
    {
        get => _activeToolId;
        set
        {
            if (SetProperty(ref _activeToolId, value))
            {
                RaisePropertyChanged(nameof(IsHubVisible));
                RaisePropertyChanged(nameof(IsToolActive));
                RaisePropertyChanged(nameof(ActiveToolTitle));
                RaisePropertyChanged(nameof(IsBatchCompressTool));
                RaisePropertyChanged(nameof(IsEzConvertTool));
                RaisePropertyChanged(nameof(IsBiliTool));
                RaisePropertyChanged(nameof(IsCamoTool));
                RaisePropertyChanged(nameof(IsImageTool));
                RaisePropertyChanged(nameof(IsExifTool));
                RaisePropertyChanged(nameof(IsRenameTool));
                RaisePropertyChanged(nameof(IsMagicTool));
            }
        }
    }

    public bool IsHubVisible => string.IsNullOrEmpty(_activeToolId);
    public bool IsToolActive => !string.IsNullOrEmpty(_activeToolId);

    public string ActiveToolTitle => _activeToolId switch
    {
        "batch_compress" => "批量压缩引擎",
        "media_convert" => "音视频格式转换 (EzConvert)",
        "bili_merge" => "B 站缓存音视频无损合并",
        "disguise" => "文件伪装 / 图种加密",
        "image_confusion" => "图片像素混淆 & 无损还原",
        "exif_editor" => "EXIF 元数据检测 & 隐私去 GPS",
        "batch_rename" => "批量重命名引擎",
        "magic_detect" => "二进制魔数检测 & 伪装后缀修复",
        _ => "高级工具箱"
    };

    public bool IsBatchCompressTool => _activeToolId == "batch_compress";
    public bool IsEzConvertTool => _activeToolId == "media_convert";
    public bool IsBiliTool => _activeToolId == "bili_merge";
    public bool IsCamoTool => _activeToolId == "disguise";
    public bool IsImageTool => _activeToolId == "image_confusion";
    public bool IsExifTool => _activeToolId == "exif_editor";
    public bool IsRenameTool => _activeToolId == "batch_rename";
    public bool IsMagicTool => _activeToolId == "magic_detect";

    // Batch Compress properties
    public int BcFormatIndex { get => _bcFormatIndex; set => SetProperty(ref _bcFormatIndex, value); }
    public bool BcSeparate
    {
        get => _bcSeparate;
        set { if (SetProperty(ref _bcSeparate, value)) RaisePropertyChanged(nameof(BcMerged)); }
    }
    public bool BcMerged => !_bcSeparate;
    public string BcMergedName { get => _bcMergedName; set => SetProperty(ref _bcMergedName, value); }
    public string BcOutputDir { get => _bcOutputDir; set => SetProperty(ref _bcOutputDir, value); }
    public string BcPassword { get => _bcPassword; set => SetProperty(ref _bcPassword, value); }
    public bool BcRememberPassword { get => _bcRememberPassword; set => SetProperty(ref _bcRememberPassword, value); }

    // EzConvert properties
    public string ConvInputPath { get => _convInputPath; set => SetProperty(ref _convInputPath, value); }
    public string ConvOutputPath { get => _convOutputPath; set => SetProperty(ref _convOutputPath, value); }
    public int ConvFormatIndex { get => _convFormatIndex; set => SetProperty(ref _convFormatIndex, value); }
    public int ConvCrf { get => _convCrf; set => SetProperty(ref _convCrf, value); }
    public string ConvStartTime { get => _convStartTime; set => SetProperty(ref _convStartTime, value); }
    public string ConvDuration { get => _convDuration; set => SetProperty(ref _convDuration, value); }

    // Bilibili properties
    public string BiliVideoM4sPath { get => _biliVideoM4sPath; set => SetProperty(ref _biliVideoM4sPath, value); }
    public string BiliAudioM4sPath { get => _biliAudioM4sPath; set => SetProperty(ref _biliAudioM4sPath, value); }
    public string BiliOutputMp4Path { get => _biliOutputMp4Path; set => SetProperty(ref _biliOutputMp4Path, value); }

    // Camo properties
    public string CamoCarrierPath { get => _camoCarrierPath; set => SetProperty(ref _camoCarrierPath, value); }
    public string CamoPayloadPath { get => _camoPayloadPath; set => SetProperty(ref _camoPayloadPath, value); }
    public string CamoOutputPath { get => _camoOutputPath; set => SetProperty(ref _camoOutputPath, value); }
    public string CamoPassword { get => _camoPassword; set => SetProperty(ref _camoPassword, value); }
    public string CamoRestoreInputPath { get => _camoRestoreInputPath; set => SetProperty(ref _camoRestoreInputPath, value); }

    // Image Confusion properties
    public string ImgInputPath
    {
        get => _imgInputPath;
        set
        {
            if (SetProperty(ref _imgInputPath, value))
                LoadPreviewBitmapAsync(value, isOutput: false);
        }
    }
    public string ImgOutputPath { get => _imgOutputPath; set => SetProperty(ref _imgOutputPath, value); }
    public int ImgAlgoIndex { get => _imgAlgoIndex; set => SetProperty(ref _imgAlgoIndex, value); }
    public string ImgSeed { get => _imgSeed; set => SetProperty(ref _imgSeed, value); }
    public string ImgBlockSize { get => _imgBlockSize; set => SetProperty(ref _imgBlockSize, value); }
    public Bitmap? ImgInputPreview { get => _imgInputPreview; private set => SetProperty(ref _imgInputPreview, value); }
    public Bitmap? ImgOutputPreview { get => _imgOutputPreview; private set => SetProperty(ref _imgOutputPreview, value); }
    public bool HasImgOutput => !string.IsNullOrEmpty(_imgLastOutputPath) && File.Exists(_imgLastOutputPath);

    // EXIF properties
    public string ExifInputPath { get => _exifInputPath; set => SetProperty(ref _exifInputPath, value); }
    public string ExifReport { get => _exifReport; set => SetProperty(ref _exifReport, value); }

    // Batch Rename properties
    public string RenameFolderPath { get => _renameFolderPath; set => SetProperty(ref _renameFolderPath, value); }
    public string RenamePrefix { get => _renamePrefix; set => SetProperty(ref _renamePrefix, value); }
    public string RenameSuffix { get => _renameSuffix; set => SetProperty(ref _renameSuffix, value); }
    public string RenameFind { get => _renameFind; set => SetProperty(ref _renameFind, value); }
    public string RenameReplace { get => _renameReplace; set => SetProperty(ref _renameReplace, value); }
    public bool RenameUseRegex { get => _renameUseRegex; set => SetProperty(ref _renameUseRegex, value); }
    public bool RenameAddNumbering { get => _renameAddNumbering; set => SetProperty(ref _renameAddNumbering, value); }
    public string RenameNewExt { get => _renameNewExt; set => SetProperty(ref _renameNewExt, value); }

    // Magic Detector properties
    public string MagicInputPath { get => _magicInputPath; set => SetProperty(ref _magicInputPath, value); }
    public string MagicReport { get => _magicReport; set => SetProperty(ref _magicReport, value); }
    public string? MagicSuggestedFixName
    {
        get => _magicSuggestedFixName;
        private set
        {
            if (SetProperty(ref _magicSuggestedFixName, value))
                RaisePropertyChanged(nameof(HasMagicFixSuggestion));
        }
    }
    public bool HasMagicFixSuggestion => !string.IsNullOrWhiteSpace(_magicSuggestedFixName);

    public void AddBatchCompressPaths(IEnumerable<string> paths)
    {
        foreach (string p in paths)
        {
            if ((File.Exists(p) || Directory.Exists(p)) && !BatchCompressItems.Contains(p))
                BatchCompressItems.Add(p);
        }
        if (string.IsNullOrWhiteSpace(BcOutputDir) && BatchCompressItems.Count > 0)
            BcOutputDir = Path.GetDirectoryName(BatchCompressItems[0]) ?? string.Empty;
    }

    public void OpenToolWithFiles(string toolId, IReadOnlyList<string> paths)
    {
        ActiveToolId = toolId;
        if (paths.Count == 0) return;
        string first = paths[0];

        switch (toolId)
        {
            case "batch_compress":
                AddBatchCompressPaths(paths);
                break;
            case "media_convert":
                ConvInputPath = first;
                break;
            case "bili_merge":
                if (paths.Count >= 2)
                {
                    BiliVideoM4sPath = paths[0];
                    BiliAudioM4sPath = paths[1];
                }
                else BiliVideoM4sPath = first;
                break;
            case "disguise":
                if (FileDetector.ImageExtensions.Contains(Path.GetExtension(first).TrimStart('.')))
                    CamoCarrierPath = first;
                else
                    CamoPayloadPath = first;
                break;
            case "image_confusion":
                ImgInputPath = first;
                break;
            case "exif_editor":
                ExifInputPath = first;
                _ = InspectExifAsync();
                break;
            case "batch_rename":
                RenameFolderPath = Directory.Exists(first) ? first : (Path.GetDirectoryName(first) ?? first);
                BuildRenamePreview();
                break;
            case "magic_detect":
                MagicInputPath = first;
                _ = RunMagicInspectAsync();
                break;
        }
    }

    private async Task RunBatchCompressAsync()
    {
        if (BatchCompressItems.Count == 0)
        {
            _host.ShowToast("请先添加要压缩的文件或文件夹", isError: true);
            return;
        }

        var items = BatchCompressItems.ToList();
        string format = BcFormatIndex == 0 ? "zip" : "7z";
        string outDir = string.IsNullOrWhiteSpace(BcOutputDir)
            ? (Path.GetDirectoryName(items[0]) ?? Environment.GetFolderPath(Environment.SpecialFolder.Desktop))
            : BcOutputDir.Trim();
        Directory.CreateDirectory(outDir);

        string pwd = BcPassword;
        if (BcRememberPassword && !string.IsNullOrWhiteSpace(pwd))
            _host.RememberPasswordIfNeeded(pwd);

        OperationResult lastRes = new(false, "未执行");
        await _host.RunGlobalTaskAsync(BcSeparate ? "正在分别批量压缩" : "正在合并批量压缩", async (report, ct) =>
        {
            if (BcSeparate)
            {
                int okCount = 0;
                for (int i = 0; i < items.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    string src = items[i];
                    string stem = Path.GetFileNameWithoutExtension(src);
                    if (string.IsNullOrWhiteSpace(stem)) stem = Path.GetFileName(src);
                    string outFile = FileOperationsEngine.DeduplicatePath(Path.Combine(outDir, $"{stem}.{format}"));
                    int idx = i;
                    var r = await ArchiveEngine.CompressAsync(
                        [src], outFile,
                        new CompressOptions(Format: format, Level: 5, Password: pwd, Solid: format == "7z"),
                        (p, msg) => report((idx + p) / items.Count, Path.GetFileName(src)), ct);
                    if (r.Success) okCount++;
                }
                lastRes = new OperationResult(okCount > 0, $"批量分别压缩完成：成功 {okCount}/{items.Count} 项");
            }
            else
            {
                string name = string.IsNullOrWhiteSpace(BcMergedName) ? DateTime.Now.ToString("yyyyMMdd") : BcMergedName.Trim();
                string outFile = FileOperationsEngine.DeduplicatePath(Path.Combine(outDir, $"{name}.{format}"));
                lastRes = await ArchiveEngine.CompressAsync(
                    items, outFile,
                    new CompressOptions(Format: format, Level: 5, Password: pwd, Solid: format == "7z"),
                    report, ct);
            }
        });

        _host.ShowToast(lastRes.Message, isError: !lastRes.Success, isSuccess: lastRes.Success);
    }

    private async Task CreateSeedAsync()
    {
        if (!File.Exists(CamoCarrierPath) || (!File.Exists(CamoPayloadPath) && !Directory.Exists(CamoPayloadPath)))
        {
            _host.ShowToast("请先选择有效的载体图片/视频和隐藏文件", isError: true);
            return;
        }
        string outPath = string.IsNullOrWhiteSpace(CamoOutputPath)
            ? FileOperationsEngine.DeduplicatePath(Path.Combine(
                Path.GetDirectoryName(CamoCarrierPath) ?? ".",
                $"{Path.GetFileNameWithoutExtension(CamoCarrierPath)}_seed{Path.GetExtension(CamoCarrierPath)}"))
            : CamoOutputPath.Trim();

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync("正在合成图种 / 视频种", async (report, ct) =>
        {
            bool isArchivePayload = File.Exists(CamoPayloadPath) && FileDetector.InspectFile(CamoPayloadPath).IsArchive;
            res = await FileCamouflageEngine.CreateSeedAsync(
                CamoCarrierPath, [CamoPayloadPath], outPath, "7z", CamoPassword,
                directAppendExistingArchive: isArchivePayload && string.IsNullOrEmpty(CamoPassword),
                onProgress: report, ct: ct);
        });
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private async Task RestoreSeedAsync()
    {
        if (!File.Exists(CamoRestoreInputPath))
        {
            _host.ShowToast("请选择待还原的图种/视频种文件", isError: true);
            return;
        }
        string outDir = Path.GetDirectoryName(CamoRestoreInputPath) ?? ".";
        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync("正在扫描并还原嵌套压缩包", async (_, ct) =>
        {
            res = await FileCamouflageEngine.RestoreSeedArchiveAsync(CamoRestoreInputPath, outDir, ct);
        });
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private void LoadPreviewBitmapAsync(string path, bool isOutput)
    {
        if (!File.Exists(path))
        {
            if (isOutput) ImgOutputPreview = null;
            else ImgInputPreview = null;
            return;
        }

        _ = Task.Run(async () =>
        {
            byte[]? png = await ThumbnailEngine.GetFileThumbnailPngAsync(path, maxSize: 420);
            if (png is { Length: > 0 })
            {
                try
                {
                    using var ms = new MemoryStream(png);
                    var bmp = new Bitmap(ms);
                    Dispatcher.UIThread.Post(() =>
                    {
                        if (isOutput) ImgOutputPreview = bmp;
                        else ImgInputPreview = bmp;
                    });
                }
                catch { }
            }
        });
    }

    private async Task RunImageConfusionAsync(bool decrypt)
    {
        if (!File.Exists(ImgInputPath))
        {
            _host.ShowToast("请先选择输入图片", isError: true);
            return;
        }
        string outPath = string.IsNullOrWhiteSpace(ImgOutputPath)
            ? FileOperationsEngine.DeduplicatePath(Path.Combine(
                Path.GetDirectoryName(ImgInputPath) ?? ".",
                $"{Path.GetFileNameWithoutExtension(ImgInputPath)}_{(decrypt ? "restored" : "confused")}.png"))
            : ImgOutputPath.Trim();

        int seed = int.TryParse(ImgSeed, out int s) ? s : 202601;
        int blockSize = int.TryParse(ImgBlockSize, out int b) ? Math.Clamp(b, 2, 256) : 16;
        var algo = (ConfusionAlgorithm)Math.Clamp(ImgAlgoIndex, 0, 3);

        bool ok = false;
        await _host.RunGlobalTaskAsync(decrypt ? "正在无损还原图片" : "正在无损混淆图片", async (report, ct) =>
        {
            report(0.25f, Path.GetFileName(ImgInputPath));
            ok = await ImageConfusionEngine.ProcessImageAsync(ImgInputPath, outPath, algo, decrypt, seed, blockSize, ct);
            report(1f, "完成");
        });

        if (ok)
        {
            _imgLastOutputPath = outPath;
            RaisePropertyChanged(nameof(HasImgOutput));
            LoadPreviewBitmapAsync(outPath, isOutput: true);
        }
        _host.ShowToast(ok ? $"已保存至: {Path.GetFileName(outPath)}" : "图片处理失败，请确认格式有效", isError: !ok, isSuccess: ok);
    }

    private void SwapImageOutputToInput()
    {
        if (!File.Exists(_imgLastOutputPath)) return;
        ImgInputPath = _imgLastOutputPath;
        ImgOutputPath = string.Empty;
        ImgOutputPreview = null;
        _host.ShowToast("已将输出图设为输入源，可直接点击还原验证无损效果");
    }

    private void BuildRenamePreview()
    {
        if (!Directory.Exists(RenameFolderPath))
        {
            _host.ShowToast("请先选择有效的目标目录", isError: true);
            return;
        }
        var files = Directory.EnumerateFiles(RenameFolderPath).OrderBy(p => p, StringComparer.OrdinalIgnoreCase).ToList();
        var opt = new BatchRenameOptions(
            Prefix: RenamePrefix, Suffix: RenameSuffix, FindText: RenameFind, ReplaceText: RenameReplace,
            UseRegex: RenameUseRegex, AddNumbering: RenameAddNumbering, NewExtension: RenameNewExt);
        var plan = BatchRenameEngine.BuildPlan(files, opt);
        RenamePreviewItems.Clear();
        foreach (var item in plan) RenamePreviewItems.Add(item);
        _host.ShowToast($"已预览 {plan.Count(x => x.Changed)} / {plan.Count} 项变更");
    }

    private async Task ExecuteRenameAsync()
    {
        if (RenamePreviewItems.Count == 0) BuildRenamePreview();
        var plan = RenamePreviewItems.ToList();
        if (plan.Count == 0) return;

        await _host.RunGlobalTaskAsync("正在执行批量重命名", async (report, _) =>
        {
            await Task.Run(() =>
            {
                report(0.5f, $"处理 {plan.Count} 个文件...");
                _lastExecutedRenamePlan = BatchRenameEngine.ExecutePlan(plan);
            });
        });

        BuildRenamePreview();
        _host.ShowToast($"已重命名 {_lastExecutedRenamePlan.Count} 个文件（支持一键撤销）", isSuccess: true);
    }

    private async Task UndoRenameAsync()
    {
        if (_lastExecutedRenamePlan.Count == 0)
        {
            _host.ShowToast("当前没有可撤销的重命名操作", isError: true);
            return;
        }
        var reversed = _lastExecutedRenamePlan.Select(x => new RenamePlanItem(x.NewPath, x.OriginalPath)).ToList();
        await _host.RunGlobalTaskAsync("正在撤销重命名", async (_, _) =>
        {
            await Task.Run(() => BatchRenameEngine.ExecutePlan(reversed));
        });
        _lastExecutedRenamePlan.Clear();
        BuildRenamePreview();
        _host.ShowToast("已撤销上一次批量重命名", isSuccess: true);
    }

    private async Task MergeBiliAsync()
    {
        if (!File.Exists(BiliVideoM4sPath) || !File.Exists(BiliAudioM4sPath))
        {
            _host.ShowToast("请先选择视频和音频 .m4s 缓存文件", isError: true);
            return;
        }
        string outMp4 = string.IsNullOrWhiteSpace(BiliOutputMp4Path)
            ? FileOperationsEngine.DeduplicatePath(Path.Combine(Path.GetDirectoryName(BiliVideoM4sPath) ?? ".", "bili_merged.mp4"))
            : BiliOutputMp4Path.Trim();

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync("正在无损合并 B 站缓存", async (report, ct) =>
        {
            report(0.3f, "自动剥离 PC 9字节混淆头并封装 MP4...");
            res = await BiliMergeEngine.MergeAsync(BiliVideoM4sPath, BiliAudioM4sPath, outMp4, AppSettingsStore.Current.CustomFfmpegPath, ct);
        });
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private async Task RunEzConvertAsync()
    {
        if (!File.Exists(ConvInputPath))
        {
            _host.ShowToast("请先选择待转换的音视频文件", isError: true);
            return;
        }
        string fmt = ConvertFormats[Math.Clamp(ConvFormatIndex, 0, ConvertFormats.Length - 1)];
        string outPath = string.IsNullOrWhiteSpace(ConvOutputPath)
            ? FileOperationsEngine.DeduplicatePath(Path.Combine(
                Path.GetDirectoryName(ConvInputPath) ?? ".",
                $"{Path.GetFileNameWithoutExtension(ConvInputPath)}_converted.{fmt}"))
            : ConvOutputPath.Trim();

        var opt = new EzConvertOptions(
            OutputFormat: fmt,
            VideoCodec: fmt is "mp4" or "mkv" ? "libx264" : "copy",
            AudioCodec: fmt switch { "mp3" => "libmp3lame", "aac" => "aac", "flac" => "flac", "wav" => "pcm_s16le", _ => "aac" },
            Crf: Math.Clamp(ConvCrf, 14, 35),
            StartTime: string.IsNullOrWhiteSpace(ConvStartTime) ? null : ConvStartTime.Trim(),
            Duration: string.IsNullOrWhiteSpace(ConvDuration) ? null : ConvDuration.Trim());

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在转换媒体 ({fmt.ToUpperInvariant()})", async (report, ct) =>
        {
            res = await EzConvertEngine.ConvertAsync(ConvInputPath, outPath, opt, AppSettingsStore.Current.CustomFfmpegPath, report, ct);
        });
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private async Task InspectExifAsync()
    {
        if (!File.Exists(ExifInputPath)) { _host.ShowToast("请先选择 JPEG 图片", isError: true); return; }
        var summary = await Task.Run(() => ExifToolEngine.InspectJpeg(ExifInputPath));
        if (!summary.IsJpeg)
        {
            ExifReport = "该文件不是标准 JPEG 图片。";
            return;
        }
        var lines = new List<string>
        {
            $"文件: {Path.GetFileName(ExifInputPath)}",
            $"包含 EXIF: {(summary.HasExif ? "是" : "否")} · 包含 GPS 位置: {(summary.HasGps ? "是（建议立即清理）" : "否")}",
            $"元数据段数量: {summary.MetadataSegmentCount} · 占用 {FileOperationsEngine.FormatSize(summary.MetadataBytes)}",
            "----------------------------------------"
        };
        foreach (var kv in summary.Tags) lines.Add($"{kv.Key}: {kv.Value}");
        if (summary.Tags.Count == 0) lines.Add("未发现敏感 EXIF 标签。");
        ExifReport = string.Join(Environment.NewLine, lines);
    }

    private async Task StripExifAsync()
    {
        if (!File.Exists(ExifInputPath)) { _host.ShowToast("请先选择 JPEG 图片", isError: true); return; }
        string outPath = FileOperationsEngine.DeduplicatePath(Path.Combine(
            Path.GetDirectoryName(ExifInputPath) ?? ".",
            $"{Path.GetFileNameWithoutExtension(ExifInputPath)}_clean.jpg"));
        var res = await Task.Run(() => ExifToolEngine.StripJpegMetadataLossless(ExifInputPath, outPath));
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private async Task RunMagicInspectAsync()
    {
        if (!File.Exists(MagicInputPath)) { _host.ShowToast("请先选择要检测的文件", isError: true); return; }

        var (reportText, suggestedName) = await Task.Run(() =>
        {
            var r = FileDetector.InspectFile(MagicInputPath);
            var probe = SplitArchiveAdvancedEngine.ProbeFile(MagicInputPath);
            string? cleanSplit = SplitArchiveAdvancedEngine.SuggestCleanSplitName(MagicInputPath);

            var lines = new List<string>
            {
                $"文件名: {Path.GetFileName(MagicInputPath)}",
                $"真实格式: {r.FormatName} (.{r.DetectedExt})",
                $"MIME 类型: {r.MimeType}",
                $"归类: {(r.IsArchive ? "压缩包" : r.IsOfficeDocument ? "Office 文档" : "常规文件")}",
                $"后缀伪装检测: {(r.IsDisguised ? "检测到后缀伪装！" : "扩展名与二进制文件头一致")}"
            };

            if (probe.Kind != BinarySplitKind.Unknown)
                lines.Add($"分卷探测: {probe.DetectedFormat} ({probe.Kind}) · {(probe.HasVolumeFlag ? $"多卷分卷 (卷号 #{probe.VolumeNumber?.ToString() ?? "?"})" : "单卷")}");

            if (r.EmbeddedArchiveOffset > 0)
                lines.Add($"尾部嵌套隐藏包: 发现 {r.EmbeddedArchiveFormat?.ToUpperInvariant()}（偏移 {r.EmbeddedArchiveOffset} 字节）");

            if (!string.IsNullOrEmpty(r.Recommendation))
                lines.Add($"诊断建议: {r.Recommendation}");

            string? fix = null;
            if (!string.IsNullOrWhiteSpace(cleanSplit))
            {
                fix = cleanSplit;
                lines.Add($"一键修复建议: 还原被伪装的分卷名为 {cleanSplit}");
            }
            else if (r.IsDisguised && !string.IsNullOrWhiteSpace(r.DetectedExt) && r.DetectedExt != "bin")
            {
                fix = $"{Path.GetFileNameWithoutExtension(MagicInputPath)}.{r.DetectedExt}";
                lines.Add($"一键修复建议: 重命名为 {fix}");
            }

            return (string.Join(Environment.NewLine, lines), fix);
        });

        MagicReport = reportText;
        MagicSuggestedFixName = suggestedName;
    }

    private async Task ApplyMagicFixExtensionAsync()
    {
        if (!File.Exists(MagicInputPath) || string.IsNullOrWhiteSpace(MagicSuggestedFixName)) return;
        string dir = Path.GetDirectoryName(MagicInputPath) ?? ".";
        string dest = FileOperationsEngine.DeduplicatePath(Path.Combine(dir, MagicSuggestedFixName));
        try
        {
            await Task.Run(() => File.Move(MagicInputPath, dest));
            MagicInputPath = dest;
            MagicSuggestedFixName = null;
            await RunMagicInspectAsync();
            _host.ShowToast($"已一键修复文件名: {Path.GetFileName(dest)}", isSuccess: true);
        }
        catch (Exception ex)
        {
            _host.ShowToast($"重命名修复失败: {ex.Message}", isError: true);
        }
    }
}
