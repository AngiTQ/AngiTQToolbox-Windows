using System.Collections.ObjectModel;
using System.Windows.Input;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class AdvancedToolsViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private int _selectedToolIndex;

    // 0. File Camouflage (图种 / 视频种)
    private string _camoCarrierPath = string.Empty;
    private string _camoPayloadPath = string.Empty;
    private string _camoOutputPath = string.Empty;
    private string _camoPassword = string.Empty;
    private string _camoRestoreInputPath = string.Empty;

    // 1. Image Confusion (无损图片混淆)
    private string _imgInputPath = string.Empty;
    private string _imgOutputPath = string.Empty;
    private int _imgAlgoIndex;
    private string _imgSeed = "202601";
    private string _imgBlockSize = "16";

    // 2. Batch Rename (批量重命名)
    private string _renameFolderPath = string.Empty;
    private string _renamePrefix = string.Empty;
    private string _renameSuffix = string.Empty;
    private string _renameFind = string.Empty;
    private string _renameReplace = string.Empty;
    private bool _renameUseRegex;
    private bool _renameAddNumbering;
    private string _renameNewExt = string.Empty;
    private List<RenamePlanItem> _lastExecutedRenamePlan = [];

    // 3. Bilibili Cache Merge (B站缓存无损合并)
    private string _biliVideoM4sPath = string.Empty;
    private string _biliAudioM4sPath = string.Empty;
    private string _biliOutputMp4Path = string.Empty;

    // 4. EzConvert (多媒体格式转换)
    private string _convInputPath = string.Empty;
    private string _convOutputPath = string.Empty;
    private int _convFormatIndex;
    private int _convCrf = 23;
    private string _convStartTime = string.Empty;
    private string _convDuration = string.Empty;

    // 5. EXIF Tool (隐私元数据清理)
    private string _exifInputPath = string.Empty;
    private string _exifReport = "请选择 JPEG 图片以查看隐藏的拍摄设备、时间与 GPS 坐标信息。";

    // 6. Magic Byte Detector (文件头魔数深度检测)
    private string _magicInputPath = string.Empty;
    private string _magicReport = "请选择任意文件，系统将绕过后缀名直接解析二进制文件头与尾部嵌套压缩包。";

    public AdvancedToolsViewModel(MainWindowViewModel host)
    {
        _host = host;
        RenamePreviewItems = new ObservableCollection<RenamePlanItem>();

        SelectToolCommand = new RelayCommand(p =>
        {
            if (p is string s && int.TryParse(s, out int idx)) SelectedToolIndex = idx;
        });

        CreateSeedCommand = new AsyncRelayCommand(CreateSeedAsync);
        RestoreSeedCommand = new AsyncRelayCommand(RestoreSeedAsync);

        EncryptImageCommand = new AsyncRelayCommand(() => RunImageConfusionAsync(decrypt: false));
        DecryptImageCommand = new AsyncRelayCommand(() => RunImageConfusionAsync(decrypt: true));

        PreviewRenameCommand = new RelayCommand(BuildRenamePreview);
        ExecuteRenameCommand = new AsyncRelayCommand(ExecuteRenameAsync);
        UndoRenameCommand = new AsyncRelayCommand(UndoRenameAsync);

        MergeBiliCommand = new AsyncRelayCommand(MergeBiliAsync);
        RunEzConvertCommand = new AsyncRelayCommand(RunEzConvertAsync);

        InspectExifCommand = new AsyncRelayCommand(InspectExifAsync);
        StripExifCommand = new AsyncRelayCommand(StripExifAsync);

        RunMagicInspectCommand = new AsyncRelayCommand(RunMagicInspectAsync);
    }

    public static string[] ImageAlgorithms { get; } = ["Gilbert2D 希尔伯特曲线混淆", "分块像素置乱 (BlockShuffle)", "行列交叉置乱 (RowColShuffle)", "像素异或密钥置乱 (PixelXor)"];
    public static string[] ConvertFormats { get; } = ["mp4", "mkv", "mp3", "aac", "flac", "wav", "gif"];

    public ObservableCollection<RenamePlanItem> RenamePreviewItems { get; }

    public ICommand SelectToolCommand { get; }
    public ICommand CreateSeedCommand { get; }
    public ICommand RestoreSeedCommand { get; }
    public ICommand EncryptImageCommand { get; }
    public ICommand DecryptImageCommand { get; }
    public ICommand PreviewRenameCommand { get; }
    public ICommand ExecuteRenameCommand { get; }
    public ICommand UndoRenameCommand { get; }
    public ICommand MergeBiliCommand { get; }
    public ICommand RunEzConvertCommand { get; }
    public ICommand InspectExifCommand { get; }
    public ICommand StripExifCommand { get; }
    public ICommand RunMagicInspectCommand { get; }

    public int SelectedToolIndex
    {
        get => _selectedToolIndex;
        set
        {
            if (SetProperty(ref _selectedToolIndex, value))
            {
                RaisePropertyChanged(nameof(IsCamoTool));
                RaisePropertyChanged(nameof(IsImageTool));
                RaisePropertyChanged(nameof(IsRenameTool));
                RaisePropertyChanged(nameof(IsBiliTool));
                RaisePropertyChanged(nameof(IsConvertTool));
                RaisePropertyChanged(nameof(IsExifTool));
                RaisePropertyChanged(nameof(IsMagicTool));
            }
        }
    }

    public bool IsCamoTool => _selectedToolIndex == 0;
    public bool IsImageTool => _selectedToolIndex == 1;
    public bool IsRenameTool => _selectedToolIndex == 2;
    public bool IsBiliTool => _selectedToolIndex == 3;
    public bool IsConvertTool => _selectedToolIndex == 4;
    public bool IsExifTool => _selectedToolIndex == 5;
    public bool IsMagicTool => _selectedToolIndex == 6;

    // Camo props
    public string CamoCarrierPath { get => _camoCarrierPath; set => SetProperty(ref _camoCarrierPath, value); }
    public string CamoPayloadPath { get => _camoPayloadPath; set => SetProperty(ref _camoPayloadPath, value); }
    public string CamoOutputPath { get => _camoOutputPath; set => SetProperty(ref _camoOutputPath, value); }
    public string CamoPassword { get => _camoPassword; set => SetProperty(ref _camoPassword, value); }
    public string CamoRestoreInputPath { get => _camoRestoreInputPath; set => SetProperty(ref _camoRestoreInputPath, value); }

    // Image props
    public string ImgInputPath { get => _imgInputPath; set => SetProperty(ref _imgInputPath, value); }
    public string ImgOutputPath { get => _imgOutputPath; set => SetProperty(ref _imgOutputPath, value); }
    public int ImgAlgoIndex { get => _imgAlgoIndex; set => SetProperty(ref _imgAlgoIndex, value); }
    public string ImgSeed { get => _imgSeed; set => SetProperty(ref _imgSeed, value); }
    public string ImgBlockSize { get => _imgBlockSize; set => SetProperty(ref _imgBlockSize, value); }

    // Rename props
    public string RenameFolderPath { get => _renameFolderPath; set => SetProperty(ref _renameFolderPath, value); }
    public string RenamePrefix { get => _renamePrefix; set => SetProperty(ref _renamePrefix, value); }
    public string RenameSuffix { get => _renameSuffix; set => SetProperty(ref _renameSuffix, value); }
    public string RenameFind { get => _renameFind; set => SetProperty(ref _renameFind, value); }
    public string RenameReplace { get => _renameReplace; set => SetProperty(ref _renameReplace, value); }
    public bool RenameUseRegex { get => _renameUseRegex; set => SetProperty(ref _renameUseRegex, value); }
    public bool RenameAddNumbering { get => _renameAddNumbering; set => SetProperty(ref _renameAddNumbering, value); }
    public string RenameNewExt { get => _renameNewExt; set => SetProperty(ref _renameNewExt, value); }

    // Bili props
    public string BiliVideoM4sPath { get => _biliVideoM4sPath; set => SetProperty(ref _biliVideoM4sPath, value); }
    public string BiliAudioM4sPath { get => _biliAudioM4sPath; set => SetProperty(ref _biliAudioM4sPath, value); }
    public string BiliOutputMp4Path { get => _biliOutputMp4Path; set => SetProperty(ref _biliOutputMp4Path, value); }

    // Convert props
    public string ConvInputPath { get => _convInputPath; set => SetProperty(ref _convInputPath, value); }
    public string ConvOutputPath { get => _convOutputPath; set => SetProperty(ref _convOutputPath, value); }
    public int ConvFormatIndex { get => _convFormatIndex; set => SetProperty(ref _convFormatIndex, value); }
    public int ConvCrf { get => _convCrf; set => SetProperty(ref _convCrf, value); }
    public string ConvStartTime { get => _convStartTime; set => SetProperty(ref _convStartTime, value); }
    public string ConvDuration { get => _convDuration; set => SetProperty(ref _convDuration, value); }

    // EXIF & Magic props
    public string ExifInputPath { get => _exifInputPath; set => SetProperty(ref _exifInputPath, value); }
    public string ExifReport { get => _exifReport; set => SetProperty(ref _exifReport, value); }
    public string MagicInputPath { get => _magicInputPath; set => SetProperty(ref _magicInputPath, value); }
    public string MagicReport { get => _magicReport; set => SetProperty(ref _magicReport, value); }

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
        _host.ShowToast(res.Message, isError: !res.Success);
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
        _host.ShowToast(res.Message, isError: !res.Success);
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
        _host.ShowToast(ok ? $"已保存至: {outPath}" : "图片处理失败，请确认格式有效", isError: !ok);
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
        _host.ShowToast($"已重命名 {_lastExecutedRenamePlan.Count} 个文件（支持一键撤销）");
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
        _host.ShowToast("已撤销上一次批量重命名");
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
        _host.ShowToast(res.Message, isError: !res.Success);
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
        _host.ShowToast(res.Message, isError: !res.Success);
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
            $"包含 EXIF: {(summary.HasExif ? "是" : "否")} · 包含 GPS 位置: {(summary.HasGps ? "⚠️ 是（建议清理）" : "否")}",
            $"元数据段数量: {summary.MetadataSegmentCount} · 占用 {FileOperationsEngine.FormatSize(summary.MetadataBytes)}",
            "----------------------------"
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
        _host.ShowToast(res.Message, isError: !res.Success);
    }

    private async Task RunMagicInspectAsync()
    {
        if (!File.Exists(MagicInputPath)) { _host.ShowToast("请先选择要检测的文件", isError: true); return; }
        var r = await Task.Run(() => FileDetector.InspectFile(MagicInputPath));
        var lines = new List<string>
        {
            $"文件名: {Path.GetFileName(MagicInputPath)}",
            $"真实格式: {r.FormatName} (.{r.DetectedExt})",
            $"MIME 类型: {r.MimeType}",
            $"归类: {(r.IsArchive ? "压缩包" : r.IsOfficeDocument ? "Office 文档" : "常规文件")}",
            $"是否存在后缀伪装: {(r.IsDisguised ? "⚠️ 是！" : "否")}"
        };
        if (r.EmbeddedArchiveOffset > 0)
            lines.Add($"尾部嵌套隐藏包: 发现 {r.EmbeddedArchiveFormat?.ToUpperInvariant()}（偏移 {r.EmbeddedArchiveOffset} 字节）");
        if (!string.IsNullOrEmpty(r.Recommendation))
            lines.Add($"建议: {r.Recommendation}");
        MagicReport = string.Join(Environment.NewLine, lines);
    }
}
