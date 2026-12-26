using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Windows.Input;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using SkiaSharp;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed record ToolCardInfo(string Id, string Title, string Subtitle, string Badge, string AccentHex, string IconPath, string Category = "archive")
{
    public IBrush AccentBrush { get; } = CreateBrush(AccentHex, 255);
    public IBrush AccentTintBrush { get; } = CreateBrush(AccentHex, 34);
    public IBrush AccentBorderBrush { get; } = CreateBrush(AccentHex, 78);

    private static IBrush CreateBrush(string hex, byte alpha)
    {
        try
        {
            var c = Color.Parse(hex);
            return new SolidColorBrush(Color.FromArgb(alpha, c.R, c.G, c.B));
        }
        catch
        {
            return new SolidColorBrush(Color.FromArgb(alpha, 99, 102, 241));
        }
    }
}

public sealed class SelectableFileItem : ViewModelBase
{
    private bool _isSelected = true;
    public SelectableFileItem(string fullPath, bool isSelected = true)
    {
        FullPath = fullPath;
        _isSelected = isSelected;
    }

    public string FullPath { get; }
    public string FileName => Path.GetFileName(FullPath);
    public string DisplaySize
    {
        get
        {
            if (Directory.Exists(FullPath)) return "文件夹";
            try { return FileManagerViewModel.FormatBytes(new FileInfo(FullPath).Length); }
            catch { return "-"; }
        }
    }
    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
}

public sealed class BiliTaskRowViewModel : ViewModelBase
{
    private bool _isSelected = true;
    public BiliTaskRowViewModel(BiliCacheTask task)
    {
        Task = task;
    }

    public BiliCacheTask Task { get; }
    public string Title => Task.Title;
    public string SizeText => FileManagerViewModel.FormatBytes(Task.TotalBytes);
    public string FolderText => Task.SourceFolder;
    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
}

public sealed class ConfusionQueueItem : ViewModelBase
{
    private string _workingPath;
    private string _statusText = "未混淆 (原件)";
    private string _lastAlgorithm = string.Empty;
    private bool _isModified;
    private bool _isCurrent;
    private int _width;
    private int _height;
    private Bitmap? _thumbnailBitmap;

    public ConfusionQueueItem(string originalPath)
    {
        OriginalPath = originalPath;
        _workingPath = originalPath;
        ReadDimensions(originalPath);
        ReloadThumbnail(originalPath);
    }

    public Bitmap? ThumbnailBitmap
    {
        get => _thumbnailBitmap;
        private set => SetProperty(ref _thumbnailBitmap, value);
    }

    public string DetailStatusLine => IsModified ? $"方式: {LastAlgorithm}" : "未混淆 (原件)";

    private void ReloadThumbnail(string path)
    {
        var old = _thumbnailBitmap;
        try
        {
            if (File.Exists(path))
            {
                byte[] bytes = File.ReadAllBytes(path);
                using var ms = new MemoryStream(bytes);
                ThumbnailBitmap = Bitmap.DecodeToWidth(ms, 96);
            }
            else ThumbnailBitmap = null;
        }
        catch { ThumbnailBitmap = null; }
        old?.Dispose();
    }

    public string OriginalPath { get; }
    public string FileName => Path.GetFileName(OriginalPath);
    public string Extension => Path.GetExtension(OriginalPath).TrimStart('.').ToUpperInvariant();

    public string WorkingPath
    {
        get => _workingPath;
        set
        {
            if (SetProperty(ref _workingPath, value))
            {
                ReadDimensions(value);
                ReloadThumbnail(value);
            }
        }
    }

    public string StatusText { get => _statusText; set => SetProperty(ref _statusText, value); }
    public string LastAlgorithm { get => _lastAlgorithm; set { if (SetProperty(ref _lastAlgorithm, value)) RaisePropertyChanged(nameof(DetailStatusLine)); } }
    public bool IsModified { get => _isModified; set { if (SetProperty(ref _isModified, value)) RaisePropertyChanged(nameof(DetailStatusLine)); } }
    public bool IsCurrent { get => _isCurrent; set => SetProperty(ref _isCurrent, value); }
    public string DimensionsText => _width > 0 && _height > 0 ? $"{_width} × {_height} px" : "未知分辨率";

    private void ReadDimensions(string path)
    {
        try
        {
            using var stream = File.OpenRead(path);
            using var codec = SKCodec.Create(stream);
            if (codec != null)
            {
                _width = codec.Info.Width;
                _height = codec.Info.Height;
                RaisePropertyChanged(nameof(DimensionsText));
            }
        }
        catch { }
    }
}

public sealed class ExifQueueItem : ViewModelBase
{
    private bool _isCurrent;
    private bool _hasGps;
    private string _statusBadge = "未检查";

    public ExifQueueItem(string path) => FilePath = path;
    public string FilePath { get; }
    public string FileName => Path.GetFileName(FilePath);
    public bool IsCurrent { get => _isCurrent; set => SetProperty(ref _isCurrent, value); }
    public bool HasGps { get => _hasGps; set => SetProperty(ref _hasGps, value); }
    public string StatusBadge { get => _statusBadge; set => SetProperty(ref _statusBadge, value); }
}

public sealed class ExifTagRow
{
    public ExifTagRow(string key, string value) { Key = key; Value = value; }
    public string Key { get; }
    public string Value { get; }
}

public sealed class RenamePreviewRow : ViewModelBase
{
    private bool _isSelected = true;
    public RenamePreviewRow(RenamePlanItem planItem, bool isSelected = true)
    {
        PlanItem = planItem;
        _isSelected = isSelected;
    }

    public RenamePlanItem PlanItem { get; }
    public string OriginalPath => PlanItem.OriginalPath;
    public string OldName => PlanItem.OldName;
    public string NewName => PlanItem.NewName;
    public bool Changed => PlanItem.Changed;
    public bool HasConflict => PlanItem.HasConflict;
    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
}

public sealed class MagicFixRow : ViewModelBase
{
    private string _filePath;
    private bool _isSelected;
    private bool _isFixed;

    public MagicFixRow(SmartCorrectionItem plan)
    {
        Plan = plan;
        _filePath = plan.FilePath;
        SuggestedName = plan.SuggestedName ?? string.Empty;
        NeedsFix = plan.NeedsFix && !string.IsNullOrWhiteSpace(plan.SuggestedName);
        _isSelected = NeedsFix;
        (BadgeBrush, BadgeBgBrush) = ResolveCategoryBrushes(plan.CategoryBadge, NeedsFix);
    }

    public SmartCorrectionItem Plan { get; }
    public string FilePath
    {
        get => _filePath;
        set
        {
            if (SetProperty(ref _filePath, value))
                RaisePropertyChanged(nameof(FileName));
        }
    }
    public string FileName => Path.GetFileName(_filePath);
    public string DetectedLabel => Plan.BinaryFormat != BinaryArchiveFormat.Unknown
        ? SplitArchiveBinaryInspector.DisplayLabel(Plan.BinaryFormat)
        : !string.IsNullOrWhiteSpace(Plan.DetectedMagicExt)
            ? $".{Plan.DetectedMagicExt.ToUpperInvariant()}"
            : "二进制校验";
    public string CategoryBadge => _isFixed ? "已修复" : Plan.CategoryBadge;
    public string DetailReason => Plan.Reason;
    public string SuggestedName { get; }
    public bool NeedsFix { get; }
    public bool CanFixNow => NeedsFix && !_isFixed;
    public IBrush BadgeBrush { get; }
    public IBrush BadgeBgBrush { get; }
    public string StatusText => _isFixed
        ? $"已修复为 {FileName}"
        : NeedsFix
            ? $"建议修正 → {SuggestedName}"
            : Plan.CategoryBadge.Contains("图种") || Plan.CategoryBadge.Contains("内嵌")
                ? "检测到图种 / 尾部隐藏归档"
                : "校验通过 · 后缀一致";

    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
    public bool IsFixed
    {
        get => _isFixed;
        set
        {
            if (SetProperty(ref _isFixed, value))
            {
                RaisePropertyChanged(nameof(StatusText));
                RaisePropertyChanged(nameof(CategoryBadge));
                RaisePropertyChanged(nameof(CanFixNow));
            }
        }
    }

    private static (IBrush Fg, IBrush Bg) ResolveCategoryBrushes(string badge, bool needsFix)
    {
        if (badge.Contains("伪分卷"))
            return (new SolidColorBrush(Color.Parse("#D97706")), new SolidColorBrush(Color.FromArgb(36, 245, 158, 11)));
        if (badge.Contains("真分卷") || badge.Contains("分卷纠错"))
            return (new SolidColorBrush(Color.Parse("#DC2626")), new SolidColorBrush(Color.FromArgb(34, 239, 68, 68)));
        if (badge.Contains("混淆"))
            return (new SolidColorBrush(Color.Parse("#7C3AED")), new SolidColorBrush(Color.FromArgb(34, 139, 92, 246)));
        if (badge.Contains("图种") || badge.Contains("内嵌"))
            return (new SolidColorBrush(Color.Parse("#0284C7")), new SolidColorBrush(Color.FromArgb(34, 14, 165, 233)));
        if (needsFix)
            return (new SolidColorBrush(Color.Parse("#EA580C")), new SolidColorBrush(Color.FromArgb(34, 249, 115, 22)));
        return (new SolidColorBrush(Color.Parse("#059669")), new SolidColorBrush(Color.FromArgb(32, 16, 185, 129)));
    }
}

public sealed class AdvancedToolsViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private readonly string _confusionTempDir;
    private string? _activeToolId;
    private string _selectedCategory = "all";
    private string _lastOutputPath = string.Empty;
    private string _lastOutputSummary = string.Empty;

    // EXIF Undo backup (targetPath -> backupFilePath)
    private (string TargetPath, string BackupPath)? _lastExifBackup;

    // 9. Smart File Organizer
    private string _organizerSourceDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
    private int _organizerModeIndex;
    private bool _organizerIncludeSubfolders;
    private List<FileOrganizeMoveRecord> _lastOrganizerUndo = [];
    private string _organizerSummary = "请选择需要整理的文件夹，先预览归类方案再一键执行（支持一键撤销）";

    // 10. Image Batch Processing
    private string _imgBatchOutputDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "AngiTQ_ImageBatch");
    private string _imgBatchFormat = "jpg";
    private int _imgBatchQuality = 88;
    private string _imgBatchMaxDimText = "0";
    private int _imgBatchScalePercent = 100;
    private string _imgBatchPrefix = string.Empty;
    private string _imgBatchSuffix = string.Empty;
    private bool _imgBatchSeqNumbering;

    // 11. Video to Animated GIF / AVIF
    private string _animInputPath = string.Empty;
    private string _animOutputDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
    private string _animFormat = "gif";
    private string _animStartTime = "00:00:00";
    private string _animDurationText = "5";
    private int _animFps = 15;
    private int _animWidth = 480;
    private int _animLoopCount;
    private int _animAvifCrf = 32;
    private bool _animEnableChromaKey;
    private string _animChromaColor = "0x00FF00";

    // 12. Physical Secure Shredder
    private int _shredPassModeIndex = 1; // 0 = 1-Pass Random, 1 = 3-Pass DoD
    private bool _shredConfirmArmed;

    // 1. Batch Compress
    private string _batchFormat = "zip";
    private bool _batchMergeSingle = true;
    private string _batchOutputDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
    private string _batchPassword = string.Empty;
    private bool _batchRememberPwd;

    // 2. EzConvert (Media Convert)
    private string _ffmpegStatusText = "正在检测 FFmpeg...";
    private bool _ffmpegAvailable;
    private bool _isFfmpegDetailsExpanded;
    private string _ezOutputDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
    private int _ezModeIndex; // 0=VideoTranscode, 1=ExtractAudio, 2=TrimClip, 3=MakeGif
    private string _ezVideoFormat = "mp4";
    private string _ezVideoCodec = "libx264";
    private int _ezCrf = 23;
    private int _ezMaxHeight;
    private string _ezAudioFormat = "mp3";
    private string _ezAudioBitrate = "192k";
    private string _ezStartTime = string.Empty;
    private string _ezEndTime = string.Empty;
    private bool _ezLosslessTrim = true;
    private int _ezGifFps = 12;
    private int _ezGifWidth = 480;

    // 3. BiliMerge
    private string _biliCacheRoot = string.Empty;
    private string _biliOutputDir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyVideos), "AngiTQ_BiliMerge");
    private bool _biliDeleteSource;
    private string _biliManualVideo = string.Empty;
    private string _biliManualAudio = string.Empty;
    private string _biliManualTitle = "merged_video";

    // 4. Disguise / Camouflage
    private int _camoModeIndex; // 0=Create, 1=Restore
    private string _camoCoverPath = string.Empty;
    private string _camoFormat = "7z";
    private bool _camoDirectAppend;
    private string _camoPassword = string.Empty;
    private string _camoOutputDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
    private string _camoRestoreFile = string.Empty;
    private string _camoProbeSummary = "请选择疑似图种或视频种文件，系统将自动扫描尾部隐藏归档";
    private bool _camoProbeDetected;
    private string _camoRestorePassword = string.Empty;
    private string _camoRestoreOutputDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);

    // 5. Image Confusion (100% synced with Android ImageConfusionPage)
    private ConfusionQueueItem? _currentConfusionItem;
    private Bitmap? _confusionPreviewBitmap;
    private int _confusionAlgoIndex; // 0..5 matching ImageConfusionEngine.AndroidModeNames
    private string _confusionKeyText = "1.0";

    // 6. EXIF Editor
    private ExifQueueItem? _currentExifItem;
    private Bitmap? _exifPreviewBitmap;
    private string _exifPhotoMetaSummary = "请先从左侧或按钮添加照片";
    private bool _exifHasGps;
    private string _exifDateTimeOriginal = string.Empty;
    private string _exifMake = string.Empty;
    private string _exifModel = string.Empty;
    private string _exifSoftware = string.Empty;

    // 7. Batch Rename
    private string _renameTemplate = "{name}";
    private string _renamePrefix = string.Empty;
    private string _renameSuffix = string.Empty;
    private string _renameFind = string.Empty;
    private string _renameReplace = string.Empty;
    private bool _renameUseRegex;
    private bool _renameApplyToExt;
    private string _renameStartText = "1";
    private string _renameStepText = "1";
    private string _renamePadText = "3";
    private string _renameNewExt = string.Empty;
    private int _renameCaseIndex; // 0=Keep, 1=Upper, 2=Lower, 3=Title
    private bool _renameHasConflict;
    private List<RenamePlanItem> _lastRenameUndo = [];

    public AdvancedToolsViewModel(MainWindowViewModel host)
    {
        _host = host;
        _confusionTempDir = Path.Combine(Path.GetTempPath(), "AngiTQ_Confusion_" + Guid.NewGuid().ToString("N")[..8]);
        Directory.CreateDirectory(_confusionTempDir);

        var st = AppSettingsStore.Current;
        if (!string.IsNullOrWhiteSpace(st.BatchCompressFormat)) _batchFormat = st.BatchCompressFormat;
        _batchMergeSingle = st.BatchMergeSingle;
        if (!string.IsNullOrWhiteSpace(st.BatchOutputDir) && Directory.Exists(st.BatchOutputDir)) _batchOutputDir = st.BatchOutputDir;

        if (!string.IsNullOrWhiteSpace(st.MediaOutputDir) && Directory.Exists(st.MediaOutputDir)) _ezOutputDir = st.MediaOutputDir;
        _ezModeIndex = Math.Clamp(st.MediaModeIndex, 0, 3);
        if (!string.IsNullOrWhiteSpace(st.MediaVideoFormat)) _ezVideoFormat = st.MediaVideoFormat;
        if (!string.IsNullOrWhiteSpace(st.MediaVideoCodec)) _ezVideoCodec = st.MediaVideoCodec;
        _ezCrf = st.MediaCrf is 18 or 23 or 28 ? st.MediaCrf : 23;
        _ezMaxHeight = st.MediaMaxHeight;
        if (!string.IsNullOrWhiteSpace(st.MediaAudioFormat)) _ezAudioFormat = st.MediaAudioFormat;
        if (!string.IsNullOrWhiteSpace(st.MediaAudioBitrate)) _ezAudioBitrate = st.MediaAudioBitrate;
        _ezLosslessTrim = st.MediaLosslessTrim;
        _ezGifFps = st.MediaGifFps is 10 or 12 or 15 or 20 ? st.MediaGifFps : 12;
        _ezGifWidth = st.MediaGifWidth is 320 or 480 or 640 or 720 ? st.MediaGifWidth : 480;

        if (!string.IsNullOrWhiteSpace(st.BiliCacheRoot)) _biliCacheRoot = st.BiliCacheRoot;
        if (!string.IsNullOrWhiteSpace(st.BiliOutputDir)) _biliOutputDir = st.BiliOutputDir;
        _biliDeleteSource = st.BiliDeleteSource;

        _confusionAlgoIndex = Math.Clamp(st.ConfusionModeIndex, 0, ImageConfusionEngine.AndroidModeNames.Length - 1);
        _confusionKeyText = string.IsNullOrWhiteSpace(st.ConfusionKey)
            ? ImageConfusionEngine.GetDefaultKey((ConfusionAlgorithm)_confusionAlgoIndex)
            : st.ConfusionKey;

        Tools =
        [
            new ToolCardInfo("batch_compress", "批量压缩", "多文件/目录合并或逐个独立打包，支持 10 种格式与密码记忆", "ZIP / 7Z / TAR", "#2E6BE6",
                "M14,17H12V15H10V13H12V15H14M14,9H12V11H14V13H12V11H10V9H12V7H10V5H12V7H14M19,3H5C3.89,3 3,3.89 3,5V19A2,2 0 0,0 5,21H19A2,2 0 0,0 21,19V5C21,3.89 20.1,3 19,3Z", "archive"),
            new ToolCardInfo("disguise", "图种 / 视频种伪装", "三步零重压隐藏压缩包到图片/视频，并支持智能还原", "隐写封装", "#0EA5E9",
                "M12,1L3,5V11C3,16.55 6.84,21.74 12,23C17.16,21.74 21,16.55 21,11V5L12,1M12,7A3,3 0 0,1 15,10A3,3 0 0,1 12,13A3,3 0 0,1 9,10A3,3 0 0,1 12,7Z", "archive"),
            new ToolCardInfo("magic_detect", "真伪分卷与后缀纠错", "深度解析 7Z/ZIP/RAR 底层结构，识别伪分卷、跨前缀 RAR 链与混淆后缀", "真伪分卷", "#F97316",
                "M15.5,14H14.71L14.43,13.73C15.41,12.59 16,11.11 16,9.5A6.5,6.5 0 0,0 9.5,3A6.5,6.5 0 0,0 3,9.5A6.5,6.5 0 0,0 9.5,16C11.11,16 12.59,15.41 13.73,14.43L14,14.71V15.5L19,20.49L20.49,19L15.5,14M9.5,14A4.5,4.5 0 0,1 5,9.5A4.5,4.5 0 0,1 9.5,5A4.5,4.5 0 0,1 14,9.5A4.5,4.5 0 0,1 9.5,14Z", "archive"),
            new ToolCardInfo("media_convert", "音视频转换", "视频转码、提取音频、无损裁剪与动图 GIF 制作", "FFmpeg 引擎", "#7C3AED",
                "M18,4L20,8H17L15,4H13L15,8H12L10,4H8L10,8H7L5,4H4A2,2 0 0,0 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V4H18Z", "media"),
            new ToolCardInfo("bili_merge", "B站缓存合并", "自动扫描 PC/Android m4s 缓存目录，去混淆直出 MP4", "M4S → MP4", "#EC4899",
                "M4,6H20V16H4M20,18A2,2 0 0,0 22,16V6C22,4.89 21.1,4 20,4H4C2.89,4 2,4.89 2,6V16A2,2 0 0,0 4,18H0V20H24V18H20Z", "media"),
            new ToolCardInfo("image_confusion", "图片空间密钥加解密混淆", "番茄曲线 / 方块 / 像素 / 行像素 / 兼容 PE1 & PE2 批量加解密", "6 种算法", "#F59E0B",
                "M8.5,13.5L11,16.5L14.5,12L19,18H5M21,19V5C21,3.89 20.1,3 19,3H5A2,2 0 0,0 3,5V19A2,2 0 0,0 5,21H19A2,2 0 0,0 21,19Z", "media"),
            new ToolCardInfo("image_batch", "图片批量处理", "批量转码 JPG / PNG / WEBP / BMP、等比缩放、质量压缩与序列命名", "SkiaSharp 原生", "#14B8A6",
                "M22,16V4A2,2 0 0,0 20,2H8A2,2 0 0,0 6,4V16A2,2 0 0,0 8,18H20A2,2 0 0,0 22,16M11,12L13.03,14.71L16,11L20,16H8M2,6V20A2,2 0 0,0 4,22H18V20H4V6", "media"),
            new ToolCardInfo("video_to_anim", "视频转动图 (GIF / AVIF)", "双遍调色板高清 GIF 与高压缩率动态 AVIF，支持截取时段与绿幕透明抠图", "GIF / AVIF", "#8B5CF6",
                "M11.5,9H13V15H11.5V9M9,9H6C5.4,9 5,9.5 5,10V14C5,14.5 5.4,15 6,15H9C9.6,15 10,14.5 10,14V12H8.5V13.5H6.5V10.5H10V10C10,9.5 9.6,9 9,9M19,10.5V9H14.5V15H16V13H18V11.5H16V10.5H19Z", "media"),
            new ToolCardInfo("exif_editor", "照片 EXIF 与隐私", "无损读写 EXIF 字段、批量抹除 GPS、克隆、时间同步与一键撤销", "无损写入", "#10B981",
                "M4,4H7L9,2H15L17,4H20A2,2 0 0,1 22,6V18A2,2 0 0,1 20,20H4A2,2 0 0,1 2,18V6A2,2 0 0,1 4,4M12,7A5,5 0 0,0 7,12A5,5 0 0,0 12,17A5,5 0 0,0 17,12A5,5 0 0,0 12,7Z", "organize"),
            new ToolCardInfo("batch_rename", "批量重命名", "占位符模板（含 EXIF 拍摄日/相机）、正则替换、冲突检测与一键撤销", "智能预览", "#6366F1",
                "M15,16L11,20H21V16H15M12.06,7.19L3,16.25V20H6.75L15.81,10.94L12.06,7.19M18.71,8.04C19.1,7.65 19.1,7 18.71,6.63L16.37,4.29C16,3.9 15.35,3.9 14.96,4.29L13.13,6.12L16.88,9.87L18.71,8.04Z", "organize"),
            new ToolCardInfo("file_organizer", "智能文件归类整理", "按文件格式、EXIF 拍摄年月或相机机型自动归档整理，支持预演与一键撤销", "3 种归档", "#0284C7",
                "M10,4H4C2.89,4 2,4.89 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V8C22,6.89 21.1,6 20,6H12L10,4M14,10H18V12H14V10M14,14H18V16H14V14Z", "organize"),
            new ToolCardInfo("secure_shredder", "物理安全粉碎", "DoD 3 次覆写（0x00 / 0xFF / 随机）+ 落盘刷写 + 文件名混淆后永久销毁", "DoD 覆写", "#DC2626",
                "M19,4H15.5L14.5,3H9.5L8.5,4H5V6H19M6,19A2,2 0 0,0 8,21H16A2,2 0 0,0 18,19V7H6V19M8,9H10V17H8V9M14,9H16V17H14V9Z", "organize")
        ];
        FilteredTools = new ObservableCollection<ToolCardInfo>(Tools);

        SuggestedBiliDirs = new ObservableCollection<string>(BiliMergeEngine.GetSuggestedCacheDirs());

        // Hub & navigation
        OpenToolCommand = new RelayCommand(p => { if (p is string id) OpenTool(id); });
        ReturnToHubCommand = new RelayCommand(() => ActiveToolId = null);
        SelectCategoryCommand = new RelayCommand(p => { if (p is string cat) SelectedCategory = cat; });
        JumpToLastOutputCommand = new RelayCommand(() =>
        {
            if (!string.IsNullOrWhiteSpace(LastOutputPath))
                _host.JumpToPathInFileManager(LastOutputPath);
        });
        RevealLastOutputCommand = new RelayCommand(() =>
        {
            if (!string.IsNullOrWhiteSpace(LastOutputPath))
                _host.RevealInExplorer(LastOutputPath);
        });
        ClearLastOutputCommand = new RelayCommand(() =>
        {
            LastOutputPath = string.Empty;
            LastOutputSummary = string.Empty;
        });

        // Tool 1: Batch Compress
        BatchAddFilesCommand = new RelayCommand(async () => await AddBatchFilesAsync(false));
        BatchAddFolderCommand = new RelayCommand(async () => await AddBatchFilesAsync(true));
        BatchClearCommand = new RelayCommand(() => { BatchFiles.Clear(); RaisePropertyChanged(nameof(BatchRunButtonText)); });
        BatchRemoveItemCommand = new RelayCommand(p => { if (p is SelectableFileItem i) { BatchFiles.Remove(i); RaisePropertyChanged(nameof(BatchRunButtonText)); } });
        BatchPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择批量压缩输出目录", BatchOutputDir);
            if (!string.IsNullOrEmpty(dir)) BatchOutputDir = dir;
        });
        BatchSetFormatCommand = new RelayCommand(p => { if (p is string f) BatchFormat = f; });
        BatchSetModeCommand = new RelayCommand(p => { BatchMergeSingle = p?.ToString() == "merge"; });
        RunBatchCompressCommand = new RelayCommand(async () => await RunBatchCompressAsync());

        // Tool 2: EzConvert
        RefreshFfmpegCommand = new RelayCommand(RefreshFfmpegStatus);
        ToggleFfmpegDetailsCommand = new RelayCommand(() => IsFfmpegDetailsExpanded = !IsFfmpegDetailsExpanded);
        PickCustomFfmpegCommand = new RelayCommand(async () =>
        {
            string? exe = await _host.FilePicker.PickSingleFileAsync("选择 ffmpeg.exe 可执行文件", null, ["exe"]);
            if (!string.IsNullOrEmpty(exe))
            {
                _host.CustomFfmpegPath = exe;
                _host.SaveFfmpegPathCommand.Execute(null);
                RefreshFfmpegStatus();
            }
        });
        EzAddMediaCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync(
                "选择音视频文件（可多选）",
                null,
                ["mp4", "mkv", "mov", "avi", "webm", "flv", "ts", "wmv", "m4v", "mp3", "flac", "wav", "aac", "m4a", "ogg", "opus"]);
            foreach (string f in files)
                if (!EzMediaFiles.Any(x => string.Equals(x.FullPath, f, StringComparison.OrdinalIgnoreCase)))
                    EzMediaFiles.Add(new SelectableFileItem(f));
            RaisePropertyChanged(nameof(EzRunButtonText));
        });
        EzRemoveMediaCommand = new RelayCommand(p => { if (p is SelectableFileItem i) { EzMediaFiles.Remove(i); RaisePropertyChanged(nameof(EzRunButtonText)); } });
        EzClearMediaCommand = new RelayCommand(() => { EzMediaFiles.Clear(); RaisePropertyChanged(nameof(EzRunButtonText)); });
        EzPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择音视频输出目录", EzOutputDir);
            if (!string.IsNullOrEmpty(dir)) EzOutputDir = dir;
        });
        EzSetModeCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int m)) EzModeIndex = m; });
        EzSetVideoFormatCommand = new RelayCommand(p => { if (p is string s) EzVideoFormat = s; });
        EzSetVideoCodecCommand = new RelayCommand(p => { if (p is string s) EzVideoCodec = s; });
        EzSetCrfCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int c)) EzCrf = c; });
        EzSetMaxHeightCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int h)) EzMaxHeight = h; });
        EzSetAudioFormatCommand = new RelayCommand(p => { if (p is string s) EzAudioFormat = s; });
        EzSetAudioBitrateCommand = new RelayCommand(p => { if (p is string s) EzAudioBitrate = s; });
        EzSetGifFpsCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int fps)) EzGifFps = fps; });
        EzSetGifWidthCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int w)) EzGifWidth = w; });
        RunEzConvertCommand = new RelayCommand(async () => await RunEzConvertAsync());

        // Tool 3: BiliMerge
        BiliPickCacheRootCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择 B站缓存根目录", string.IsNullOrEmpty(BiliCacheRoot) ? null : BiliCacheRoot);
            if (!string.IsNullOrEmpty(dir))
            {
                BiliCacheRoot = dir;
                ScanBiliCache();
            }
        });
        BiliUseSuggestedDirCommand = new RelayCommand(p =>
        {
            if (p is string dir && Directory.Exists(dir))
            {
                BiliCacheRoot = dir;
                ScanBiliCache();
            }
        });
        BiliScanCommand = new RelayCommand(ScanBiliCache);
        BiliSelectAllCommand = new RelayCommand(() => { foreach (var t in BiliTasks) t.IsSelected = true; RaisePropertyChanged(nameof(BiliMergeButtonText)); });
        BiliInvertSelectCommand = new RelayCommand(() => { foreach (var t in BiliTasks) t.IsSelected = !t.IsSelected; RaisePropertyChanged(nameof(BiliMergeButtonText)); });
        BiliClearSelectCommand = new RelayCommand(() => { foreach (var t in BiliTasks) t.IsSelected = false; RaisePropertyChanged(nameof(BiliMergeButtonText)); });
        BiliPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择 MP4 输出目录", BiliOutputDir);
            if (!string.IsNullOrEmpty(dir)) BiliOutputDir = dir;
        });
        BiliOpenOutputDirCommand = new RelayCommand(() =>
        {
            try
            {
                Directory.CreateDirectory(BiliOutputDir);
                Process.Start(new ProcessStartInfo("explorer.exe", $"\"{BiliOutputDir}\"") { UseShellExecute = true });
            }
            catch { }
        });
        BiliPickManualVideoCommand = new RelayCommand(async () =>
        {
            string? f = await _host.FilePicker.PickSingleFileAsync("选择视频流 (.m4s)", null, ["m4s", "mp4"]);
            if (!string.IsNullOrEmpty(f)) BiliManualVideo = f;
        });
        BiliPickManualAudioCommand = new RelayCommand(async () =>
        {
            string? f = await _host.FilePicker.PickSingleFileAsync("选择音频流 (.m4s)", null, ["m4s", "aac", "m4a"]);
            if (!string.IsNullOrEmpty(f)) BiliManualAudio = f;
        });
        RunBiliMergeSelectedCommand = new RelayCommand(async () => await RunBiliMergeSelectedAsync());
        RunBiliMergeManualCommand = new RelayCommand(async () => await RunBiliMergeManualAsync());

        // Tool 4: Disguise
        CamoSetModeCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int m)) CamoModeIndex = m; });
        CamoPickCoverCommand = new RelayCommand(async () =>
        {
            string? f = await _host.FilePicker.PickSingleFileAsync("选择封面图片或视频", null, ["jpg", "jpeg", "png", "webp", "bmp", "gif", "mp4", "mkv", "mov"]);
            if (!string.IsNullOrEmpty(f)) CamoCoverPath = f;
        });
        CamoSetFormatCommand = new RelayCommand(p => { if (p is string fmt) CamoFormat = fmt; });
        CamoAddPayloadFilesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择要隐藏的文件（可多选）");
            foreach (string f in files)
                if (!CamoPayloadFiles.Any(x => string.Equals(x.FullPath, f, StringComparison.OrdinalIgnoreCase)))
                    CamoPayloadFiles.Add(new SelectableFileItem(f));
            RaisePropertyChanged(nameof(CamoPayloadCountText));
        });
        CamoAddPayloadFolderCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择要隐藏的文件夹");
            if (!string.IsNullOrEmpty(dir) && !CamoPayloadFiles.Any(x => string.Equals(x.FullPath, dir, StringComparison.OrdinalIgnoreCase)))
            {
                CamoPayloadFiles.Add(new SelectableFileItem(dir));
                RaisePropertyChanged(nameof(CamoPayloadCountText));
            }
        });
        CamoRemovePayloadCommand = new RelayCommand(p => { if (p is SelectableFileItem i) { CamoPayloadFiles.Remove(i); RaisePropertyChanged(nameof(CamoPayloadCountText)); } });
        CamoClearPayloadCommand = new RelayCommand(() => { CamoPayloadFiles.Clear(); RaisePropertyChanged(nameof(CamoPayloadCountText)); });
        CamoPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择图种输出目录", CamoOutputDir);
            if (!string.IsNullOrEmpty(dir)) CamoOutputDir = dir;
        });
        RunCamoCreateCommand = new RelayCommand(async () => await RunCamoCreateAsync());
        CamoPickRestoreFileCommand = new RelayCommand(async () =>
        {
            string? f = await _host.FilePicker.PickSingleFileAsync("选择疑似图种或视频种文件");
            if (!string.IsNullOrEmpty(f)) SetCamoRestoreFile(f);
        });
        CamoPickRestoreOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择还原输出目录", CamoRestoreOutputDir);
            if (!string.IsNullOrEmpty(dir)) CamoRestoreOutputDir = dir;
        });
        RunCamoRestoreArchiveCommand = new RelayCommand(async () => await RunCamoRestoreAsync(extractArchive: false));
        RunCamoRestoreExtractCommand = new RelayCommand(async () => await RunCamoRestoreAsync(extractArchive: true));

        // Tool 5: Image Confusion (all 10 exact v2.0.11 actions!)
        ConfusionAddImagesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择图片（可多选）", null, ["png", "jpg", "jpeg", "webp", "bmp"]);
            AddConfusionImages(files);
        });
        ConfusionSelectItemCommand = new RelayCommand(p => { if (p is ConfusionQueueItem item) SelectConfusionItem(item); });
        ConfusionSetAlgoCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int a)) ConfusionAlgoIndex = a; });
        ConfusionEncryptCurrentCommand = new RelayCommand(async () => await ProcessConfusionAsync(decrypt: false, batch: false));
        ConfusionDecryptCurrentCommand = new RelayCommand(async () => await ProcessConfusionAsync(decrypt: true, batch: false));
        ConfusionEncryptBatchCommand = new RelayCommand(async () => await ProcessConfusionAsync(decrypt: false, batch: true));
        ConfusionDecryptBatchCommand = new RelayCommand(async () => await ProcessConfusionAsync(decrypt: true, batch: true));
        ConfusionSaveCurrentCommand = new RelayCommand(async () => await SaveConfusionCurrentAsync());
        ConfusionSaveBatchCommand = new RelayCommand(async () => await SaveConfusionBatchAsync());
        ConfusionRestoreCurrentCommand = new RelayCommand(RestoreConfusionCurrent);
        ConfusionRestoreBatchCommand = new RelayCommand(RestoreConfusionBatch);
        ConfusionRemoveCurrentCommand = new RelayCommand(RemoveConfusionCurrent);
        ConfusionRemoveBatchCommand = new RelayCommand(RemoveConfusionBatch);
        ConfusionStepCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int d)) StepConfusionImage(d); });

        // Tool 6: EXIF Editor
        ExifAddPhotosCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择照片（支持批量）", null, ["jpg", "jpeg", "png", "webp"]);
            AddExifPhotos(files);
        });
        ExifClearQueueCommand = new RelayCommand(() =>
        {
            ExifQueue.Clear();
            CurrentExifItem = null;
            ExifTags.Clear();
            SetExifPreview(null);
            ExifPhotoMetaSummary = "请先添加照片";
        });
        ExifSelectItemCommand = new RelayCommand(p => { if (p is ExifQueueItem item) SelectExifItem(item); });
        ExifSaveLosslessCommand = new RelayCommand(async () => await SaveExifLosslessAsync());
        ExifBatchStripGpsCommand = new RelayCommand(async () => await BatchStripExifAsync(onlyGpsLabel: true));
        ExifClearAllCommand = new RelayCommand(async () => await BatchStripExifAsync(onlyGpsLabel: false));
        ExifCloneFromRefCommand = new RelayCommand(async () => await CloneExifFromRefAsync());
        ExifSyncFileDateFromExifCommand = new RelayCommand(SyncFileDateFromExif);
        ExifWriteFileDateToExifCommand = new RelayCommand(WriteFileDateToExif);
        ExifUndoCommand = new RelayCommand(UndoLastExifEdit);

        // Tool 7: Batch Rename
        RenameAddFilesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("添加待重命名文件（可多选）");
            AddRenameFiles(files);
        });
        RenameAddFolderCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("导入文件夹内全部文件");
            if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir))
            {
                try { AddRenameFiles(Directory.GetFiles(dir)); }
                catch (Exception ex) { _host.ShowToast($"读取目录失败: {ex.Message}", isError: true); }
            }
        });
        RenameClearCommand = new RelayCommand(() =>
        {
            _renameSourcePaths.Clear();
            RenamePreview.Clear();
            RenameHasConflict = false;
            RaisePropertyChanged(nameof(RenameExecuteButtonText));
        });
        RenameSelectAllCommand = new RelayCommand(() => { foreach (var r in RenamePreview) r.IsSelected = true; RaisePropertyChanged(nameof(RenameExecuteButtonText)); });
        RenameInvertSelectCommand = new RelayCommand(() => { foreach (var r in RenamePreview) r.IsSelected = !r.IsSelected; RaisePropertyChanged(nameof(RenameExecuteButtonText)); });
        RenameInsertPlaceholderCommand = new RelayCommand(p =>
        {
            if (p is string ph) RenameTemplate = (RenameTemplate ?? string.Empty) + ph;
        });
        RenameSetCaseCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int c)) RenameCaseIndex = c; });
        RunBatchRenameCommand = new RelayCommand(RunBatchRename);
        UndoBatchRenameCommand = new RelayCommand(UndoBatchRename);

        // Tool 8: Magic Detect
        MagicAddFilesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择待识别文件（可多选）");
            await ScanMagicFilesAsync(files);
        });
        MagicScanFolderCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("扫描整个文件夹进行文件头体检");
            if (!string.IsNullOrEmpty(dir) && Directory.Exists(dir))
            {
                try { await ScanMagicFilesAsync(Directory.GetFiles(dir)); }
                catch (Exception ex) { _host.ShowToast($"扫描失败: {ex.Message}", isError: true); }
            }
        });
        MagicClearCommand = new RelayCommand(() => { MagicRows.Clear(); RaisePropertyChanged(nameof(MagicFixSelectedText)); RaisePropertyChanged(nameof(MagicSummaryText)); });
        MagicSelectAllCommand = new RelayCommand(() => { foreach (var r in MagicRows) if (r.NeedsFix && !r.IsFixed) r.IsSelected = true; RaisePropertyChanged(nameof(MagicFixSelectedText)); });
        MagicInvertSelectCommand = new RelayCommand(() => { foreach (var r in MagicRows) if (r.NeedsFix && !r.IsFixed) r.IsSelected = !r.IsSelected; RaisePropertyChanged(nameof(MagicFixSelectedText)); });
        MagicFixOneCommand = new RelayCommand(p => { if (p is MagicFixRow row) FixMagicRows([row]); });
        MagicFixSelectedCommand = new RelayCommand(() => FixMagicRows(MagicRows.Where(r => r.IsSelected && r.NeedsFix && !r.IsFixed).ToList()));
        MagicJumpToItemCommand = new RelayCommand(p =>
        {
            if (p is MagicFixRow row && !string.IsNullOrWhiteSpace(row.FilePath))
                _host.JumpToPathInFileManager(row.FilePath);
        });

        // Tool 9: File Organizer
        OrganizerPickDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择需要智能整理的目标文件夹", OrganizerSourceDir);
            if (!string.IsNullOrEmpty(dir)) { OrganizerSourceDir = dir; PreviewOrganizerPlan(); }
        });
        OrganizerSetModeCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int m)) OrganizerModeIndex = m; });
        OrganizerPreviewCommand = new RelayCommand(PreviewOrganizerPlan);
        OrganizerExecuteCommand = new AsyncRelayCommand(ExecuteOrganizerPlanAsync);
        OrganizerUndoCommand = new RelayCommand(UndoOrganizerMoves);

        // Tool 10: Image Batch Processing
        ImgBatchAddFilesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择要批量处理的图片（可多选）", null, ["jpg", "jpeg", "png", "webp", "bmp", "gif"]);
            foreach (string f in files)
                if (!ImgBatchFiles.Any(x => string.Equals(x.FullPath, f, StringComparison.OrdinalIgnoreCase)))
                    ImgBatchFiles.Add(new SelectableFileItem(f));
            RaisePropertyChanged(nameof(ImgBatchRunButtonText));
        });
        ImgBatchClearCommand = new RelayCommand(() => { ImgBatchFiles.Clear(); RaisePropertyChanged(nameof(ImgBatchRunButtonText)); });
        ImgBatchRemoveItemCommand = new RelayCommand(p => { if (p is SelectableFileItem item) { ImgBatchFiles.Remove(item); RaisePropertyChanged(nameof(ImgBatchRunButtonText)); } });
        ImgBatchPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择图片批量输出目录", ImgBatchOutputDir);
            if (!string.IsNullOrEmpty(dir)) ImgBatchOutputDir = dir;
        });
        ImgBatchSetFormatCommand = new RelayCommand(p => { if (p is string fmt) ImgBatchFormat = fmt; });
        RunImgBatchCommand = new AsyncRelayCommand(RunImageBatchAsync);

        // Tool 11: Video to Animated GIF / AVIF
        AnimPickInputCommand = new RelayCommand(async () =>
        {
            string? file = await _host.FilePicker.PickSingleFileAsync("选择源视频文件", null, ["mp4", "mkv", "mov", "webm", "avi", "flv", "ts"]);
            if (!string.IsNullOrEmpty(file))
            {
                AnimInputPath = file;
                AnimOutputDir = Path.GetDirectoryName(file) ?? AnimOutputDir;
            }
        });
        AnimPickOutputDirCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择动图输出目录", AnimOutputDir);
            if (!string.IsNullOrEmpty(dir)) AnimOutputDir = dir;
        });
        AnimSetFormatCommand = new RelayCommand(p => { if (p is string fmt) AnimFormat = fmt; });
        RunVideoToAnimCommand = new AsyncRelayCommand(RunVideoToAnimAsync);

        // Tool 12: Physical Secure Shredder
        ShredAddFilesCommand = new RelayCommand(async () =>
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("选择要物理粉碎的文件（不可恢复！）");
            foreach (string f in files)
                if (!ShredTargets.Any(x => string.Equals(x.FullPath, f, StringComparison.OrdinalIgnoreCase)))
                    ShredTargets.Add(new SelectableFileItem(f));
            ShredConfirmArmed = false;
            RaisePropertyChanged(nameof(ShredRunButtonText));
        });
        ShredAddFolderCommand = new RelayCommand(async () =>
        {
            string? dir = await _host.FilePicker.PickDirectoryAsync("选择要整目录物理粉碎的文件夹（不可恢复！）");
            if (!string.IsNullOrEmpty(dir) && !ShredTargets.Any(x => string.Equals(x.FullPath, dir, StringComparison.OrdinalIgnoreCase)))
                ShredTargets.Add(new SelectableFileItem(dir));
            ShredConfirmArmed = false;
            RaisePropertyChanged(nameof(ShredRunButtonText));
        });
        ShredClearCommand = new RelayCommand(() => { ShredTargets.Clear(); ShredConfirmArmed = false; RaisePropertyChanged(nameof(ShredRunButtonText)); });
        ShredRemoveItemCommand = new RelayCommand(p => { if (p is SelectableFileItem item) { ShredTargets.Remove(item); ShredConfirmArmed = false; RaisePropertyChanged(nameof(ShredRunButtonText)); } });
        ShredSetPassModeCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int m)) ShredPassModeIndex = m; });
        ShredCancelConfirmCommand = new RelayCommand(() => ShredConfirmArmed = false);
        RunSecureShredCommand = new AsyncRelayCommand(RunSecureShredAsync);

        RefreshFfmpegStatus();
    }

    public IReadOnlyList<ToolCardInfo> Tools { get; }
    public ObservableCollection<ToolCardInfo> FilteredTools { get; }
    public ObservableCollection<FileOrganizePlanItem> OrganizerPlanItems { get; } = [];
    public ObservableCollection<SelectableFileItem> ImgBatchFiles { get; } = [];
    public ObservableCollection<SelectableFileItem> ShredTargets { get; } = [];
    public ObservableCollection<SelectableFileItem> BatchFiles { get; } = [];
    public ObservableCollection<SelectableFileItem> EzMediaFiles { get; } = [];
    public ObservableCollection<string> SuggestedBiliDirs { get; }
    public ObservableCollection<BiliTaskRowViewModel> BiliTasks { get; } = [];
    public ObservableCollection<SelectableFileItem> CamoPayloadFiles { get; } = [];
    public ObservableCollection<ConfusionQueueItem> ConfusionQueue { get; } = [];
    public ObservableCollection<ExifQueueItem> ExifQueue { get; } = [];
    public ObservableCollection<ExifTagRow> ExifTags { get; } = [];
    public ObservableCollection<RenamePreviewRow> RenamePreview { get; } = [];
    public ObservableCollection<MagicFixRow> MagicRows { get; } = [];

    private readonly List<string> _renameSourcePaths = [];

    // Hub & Tool Visibility
    public string? ActiveToolId
    {
        get => _activeToolId;
        set
        {
            if (SetProperty(ref _activeToolId, value))
            {
                RaisePropertyChanged(nameof(IsHubVisible));
                RaisePropertyChanged(nameof(IsToolWorkspaceVisible));
                RaisePropertyChanged(nameof(IsBatchCompressActive));
                RaisePropertyChanged(nameof(IsMediaConvertActive));
                RaisePropertyChanged(nameof(IsBiliMergeActive));
                RaisePropertyChanged(nameof(IsDisguiseActive));
                RaisePropertyChanged(nameof(IsImageConfusionActive));
                RaisePropertyChanged(nameof(IsExifEditorActive));
                RaisePropertyChanged(nameof(IsBatchRenameActive));
                RaisePropertyChanged(nameof(IsMagicDetectActive));
                RaisePropertyChanged(nameof(IsFileOrganizerActive));
                RaisePropertyChanged(nameof(IsImageBatchActive));
                RaisePropertyChanged(nameof(IsVideoToAnimActive));
                RaisePropertyChanged(nameof(IsSecureShredderActive));
            }
        }
    }

    public string SelectedCategory
    {
        get => _selectedCategory;
        set
        {
            if (SetProperty(ref _selectedCategory, value))
            {
                FilteredTools.Clear();
                foreach (var t in Tools)
                    if (value == "all" || t.Category == value) FilteredTools.Add(t);
                RaisePropertyChanged(nameof(IsCategoryAll));
                RaisePropertyChanged(nameof(IsCategoryArchive));
                RaisePropertyChanged(nameof(IsCategoryMedia));
                RaisePropertyChanged(nameof(IsCategoryOrganize));
            }
        }
    }
    public bool IsCategoryAll => _selectedCategory == "all";
    public bool IsCategoryArchive => _selectedCategory == "archive";
    public bool IsCategoryMedia => _selectedCategory == "media";
    public bool IsCategoryOrganize => _selectedCategory == "organize";

    public bool IsHubVisible => string.IsNullOrEmpty(_activeToolId);
    public bool IsToolWorkspaceVisible => !IsHubVisible;
    public bool IsBatchCompressActive => _activeToolId == "batch_compress";
    public bool IsMediaConvertActive => _activeToolId == "media_convert";
    public bool IsBiliMergeActive => _activeToolId == "bili_merge";
    public bool IsDisguiseActive => _activeToolId == "disguise";
    public bool IsImageConfusionActive => _activeToolId == "image_confusion";
    public bool IsExifEditorActive => _activeToolId == "exif_editor";
    public bool IsBatchRenameActive => _activeToolId == "batch_rename";
    public bool IsMagicDetectActive => _activeToolId == "magic_detect";
    public bool IsFileOrganizerActive => _activeToolId == "file_organizer";
    public bool IsImageBatchActive => _activeToolId == "image_batch";
    public bool IsVideoToAnimActive => _activeToolId == "video_to_anim";
    public bool IsSecureShredderActive => _activeToolId == "secure_shredder";

    // Commands
    public ICommand OpenToolCommand { get; }
    public ICommand ReturnToHubCommand { get; }
    public ICommand SelectCategoryCommand { get; }

    // Tool 1 Properties & Commands
    public string BatchFormat
    {
        get => _batchFormat;
        set
        {
            if (SetProperty(ref _batchFormat, value))
            {
                AppSettingsStore.Update(st => st.BatchCompressFormat = value);
                RaisePropertyChanged(nameof(IsBatchZip));
                RaisePropertyChanged(nameof(IsBatch7z));
                RaisePropertyChanged(nameof(IsBatchTar));
                RaisePropertyChanged(nameof(IsBatchTarGz));
                RaisePropertyChanged(nameof(IsBatchTarBz2));
                RaisePropertyChanged(nameof(IsBatchTarXz));
                RaisePropertyChanged(nameof(IsBatchGz));
                RaisePropertyChanged(nameof(IsBatchBz2));
                RaisePropertyChanged(nameof(IsBatchXz));
                RaisePropertyChanged(nameof(IsBatchWim));
                RaisePropertyChanged(nameof(IsBatchPasswordSupported));
            }
        }
    }
    public bool IsBatchZip => BatchFormat == "zip";
    public bool IsBatch7z => BatchFormat == "7z";
    public bool IsBatchTar => BatchFormat == "tar";
    public bool IsBatchTarGz => BatchFormat == "tar.gz";
    public bool IsBatchTarBz2 => BatchFormat == "tar.bz2";
    public bool IsBatchTarXz => BatchFormat == "tar.xz";
    public bool IsBatchGz => BatchFormat == "gz";
    public bool IsBatchBz2 => BatchFormat == "bz2";
    public bool IsBatchXz => BatchFormat == "xz";
    public bool IsBatchWim => BatchFormat == "wim";
    public bool IsBatchPasswordSupported => BatchFormat is "zip" or "7z";
    public bool BatchMergeSingle
    {
        get => _batchMergeSingle;
        set
        {
            if (SetProperty(ref _batchMergeSingle, value))
            {
                AppSettingsStore.Update(st => st.BatchMergeSingle = value);
                RaisePropertyChanged(nameof(BatchSeparateMode));
            }
        }
    }
    public bool BatchSeparateMode => !_batchMergeSingle;
    public string BatchOutputDir { get => _batchOutputDir; set { if (SetProperty(ref _batchOutputDir, value)) AppSettingsStore.Update(st => st.BatchOutputDir = value); } }
    public string BatchPassword { get => _batchPassword; set => SetProperty(ref _batchPassword, value); }
    public bool BatchRememberPwd { get => _batchRememberPwd; set => SetProperty(ref _batchRememberPwd, value); }
    public string BatchRunButtonText => $"开始批量压缩 ({BatchFiles.Count})";

    public ICommand BatchAddFilesCommand { get; }
    public ICommand BatchAddFolderCommand { get; }
    public ICommand BatchClearCommand { get; }
    public ICommand BatchRemoveItemCommand { get; }
    public ICommand BatchPickOutputDirCommand { get; }
    public ICommand BatchSetFormatCommand { get; }
    public ICommand BatchSetModeCommand { get; }
    public ICommand RunBatchCompressCommand { get; }

    // Tool 2 Properties & Commands
    public string FfmpegStatusText { get => _ffmpegStatusText; private set => SetProperty(ref _ffmpegStatusText, value); }
    public bool FfmpegAvailable { get => _ffmpegAvailable; private set { if (SetProperty(ref _ffmpegAvailable, value)) RaisePropertyChanged(nameof(FfmpegCompactLabel)); } }
    public bool IsFfmpegDetailsExpanded { get => _isFfmpegDetailsExpanded; set { if (SetProperty(ref _isFfmpegDetailsExpanded, value)) RaisePropertyChanged(nameof(FfmpegCompactLabel)); } }
    public string FfmpegCompactLabel => FfmpegAvailable
        ? (IsFfmpegDetailsExpanded ? "FFmpeg 已就绪  ▴ 收起详情" : "FFmpeg 已就绪  ▾ 点击展开详情")
        : "未检测到 FFmpeg  ▾ 点击配置路径";
    public ICommand ToggleFfmpegDetailsCommand { get; }
    public string EzOutputDir { get => _ezOutputDir; set { if (SetProperty(ref _ezOutputDir, value)) AppSettingsStore.Update(st => st.MediaOutputDir = value); } }
    public int EzModeIndex
    {
        get => _ezModeIndex;
        set
        {
            if (SetProperty(ref _ezModeIndex, value))
            {
                AppSettingsStore.Update(st => st.MediaModeIndex = value);
                RaisePropertyChanged(nameof(IsEzVideoMode));
                RaisePropertyChanged(nameof(IsEzAudioMode));
                RaisePropertyChanged(nameof(IsEzTrimMode));
                RaisePropertyChanged(nameof(IsEzGifMode));
            }
        }
    }
    public bool IsEzVideoMode => _ezModeIndex == 0;
    public bool IsEzAudioMode => _ezModeIndex == 1;
    public bool IsEzTrimMode => _ezModeIndex == 2;
    public bool IsEzGifMode => _ezModeIndex == 3;

    public string EzVideoFormat { get => _ezVideoFormat; set { if (SetProperty(ref _ezVideoFormat, value)) { AppSettingsStore.Update(st => st.MediaVideoFormat = value); RaisePropertyChanged(nameof(IsEzFmtMp4)); RaisePropertyChanged(nameof(IsEzFmtMkv)); RaisePropertyChanged(nameof(IsEzFmtMov)); RaisePropertyChanged(nameof(IsEzFmtWebm)); RaisePropertyChanged(nameof(IsEzFmtAvi)); } } }
    public bool IsEzFmtMp4 => EzVideoFormat == "mp4";
    public bool IsEzFmtMkv => EzVideoFormat == "mkv";
    public bool IsEzFmtMov => EzVideoFormat == "mov";
    public bool IsEzFmtWebm => EzVideoFormat == "webm";
    public bool IsEzFmtAvi => EzVideoFormat == "avi";

    public string EzVideoCodec { get => _ezVideoCodec; set { if (SetProperty(ref _ezVideoCodec, value)) { AppSettingsStore.Update(st => st.MediaVideoCodec = value); RaisePropertyChanged(nameof(IsEzCodec264)); RaisePropertyChanged(nameof(IsEzCodec265)); RaisePropertyChanged(nameof(IsEzCodec264Hw)); RaisePropertyChanged(nameof(IsEzCodec265Hw)); RaisePropertyChanged(nameof(IsEzCodecCopy)); } } }
    public bool IsEzCodec264 => EzVideoCodec == "libx264";
    public bool IsEzCodec265 => EzVideoCodec == "libx265";
    public bool IsEzCodec264Hw => EzVideoCodec == "h264_mf";
    public bool IsEzCodec265Hw => EzVideoCodec == "hevc_mf";
    public bool IsEzCodecCopy => EzVideoCodec == "copy";

    public int EzCrf { get => _ezCrf; set { if (SetProperty(ref _ezCrf, value)) { AppSettingsStore.Update(st => st.MediaCrf = value); RaisePropertyChanged(nameof(IsEzCrf18)); RaisePropertyChanged(nameof(IsEzCrf23)); RaisePropertyChanged(nameof(IsEzCrf28)); } } }
    public bool IsEzCrf18 => EzCrf == 18;
    public bool IsEzCrf23 => EzCrf == 23;
    public bool IsEzCrf28 => EzCrf == 28;

    public int EzMaxHeight { get => _ezMaxHeight; set { if (SetProperty(ref _ezMaxHeight, value)) { AppSettingsStore.Update(st => st.MediaMaxHeight = value); RaisePropertyChanged(nameof(IsEzResOrig)); RaisePropertyChanged(nameof(IsEzRes1080)); RaisePropertyChanged(nameof(IsEzRes720)); RaisePropertyChanged(nameof(IsEzRes480)); } } }
    public bool IsEzResOrig => EzMaxHeight == 0;
    public bool IsEzRes1080 => EzMaxHeight == 1080;
    public bool IsEzRes720 => EzMaxHeight == 720;
    public bool IsEzRes480 => EzMaxHeight == 480;

    public string EzAudioFormat { get => _ezAudioFormat; set { if (SetProperty(ref _ezAudioFormat, value)) { AppSettingsStore.Update(st => st.MediaAudioFormat = value); RaisePropertyChanged(nameof(IsEzAudMp3)); RaisePropertyChanged(nameof(IsEzAudFlac)); RaisePropertyChanged(nameof(IsEzAudAac)); RaisePropertyChanged(nameof(IsEzAudM4a)); RaisePropertyChanged(nameof(IsEzAudWav)); RaisePropertyChanged(nameof(IsEzAudOgg)); RaisePropertyChanged(nameof(IsEzAudOpus)); } } }
    public bool IsEzAudMp3 => EzAudioFormat == "mp3";
    public bool IsEzAudFlac => EzAudioFormat == "flac";
    public bool IsEzAudAac => EzAudioFormat == "aac";
    public bool IsEzAudM4a => EzAudioFormat == "m4a";
    public bool IsEzAudWav => EzAudioFormat == "wav";
    public bool IsEzAudOgg => EzAudioFormat == "ogg";
    public bool IsEzAudOpus => EzAudioFormat == "opus";

    public string EzAudioBitrate { get => _ezAudioBitrate; set { if (SetProperty(ref _ezAudioBitrate, value)) { AppSettingsStore.Update(st => st.MediaAudioBitrate = value); RaisePropertyChanged(nameof(IsEzBr128)); RaisePropertyChanged(nameof(IsEzBr192)); RaisePropertyChanged(nameof(IsEzBr256)); RaisePropertyChanged(nameof(IsEzBr320)); } } }
    public bool IsEzBr128 => EzAudioBitrate == "128k";
    public bool IsEzBr192 => EzAudioBitrate == "192k";
    public bool IsEzBr256 => EzAudioBitrate == "256k";
    public bool IsEzBr320 => EzAudioBitrate == "320k";

    public string EzStartTime { get => _ezStartTime; set => SetProperty(ref _ezStartTime, value); }
    public string EzEndTime { get => _ezEndTime; set => SetProperty(ref _ezEndTime, value); }
    public bool EzLosslessTrim { get => _ezLosslessTrim; set { if (SetProperty(ref _ezLosslessTrim, value)) AppSettingsStore.Update(st => st.MediaLosslessTrim = value); } }

    public int EzGifFps { get => _ezGifFps; set { if (SetProperty(ref _ezGifFps, value)) { AppSettingsStore.Update(st => st.MediaGifFps = value); RaisePropertyChanged(nameof(IsEzFps10)); RaisePropertyChanged(nameof(IsEzFps12)); RaisePropertyChanged(nameof(IsEzFps15)); RaisePropertyChanged(nameof(IsEzFps20)); } } }
    public bool IsEzFps10 => EzGifFps == 10;
    public bool IsEzFps12 => EzGifFps == 12;
    public bool IsEzFps15 => EzGifFps == 15;
    public bool IsEzFps20 => EzGifFps == 20;

    public int EzGifWidth { get => _ezGifWidth; set { if (SetProperty(ref _ezGifWidth, value)) { AppSettingsStore.Update(st => st.MediaGifWidth = value); RaisePropertyChanged(nameof(IsEzGif320)); RaisePropertyChanged(nameof(IsEzGif480)); RaisePropertyChanged(nameof(IsEzGif640)); RaisePropertyChanged(nameof(IsEzGif720)); } } }
    public bool IsEzGif320 => EzGifWidth == 320;
    public bool IsEzGif480 => EzGifWidth == 480;
    public bool IsEzGif640 => EzGifWidth == 640;
    public bool IsEzGif720 => EzGifWidth == 720;

    public string EzRunButtonText => $"开始转换 ({EzMediaFiles.Count})";

    public ICommand RefreshFfmpegCommand { get; }
    public ICommand PickCustomFfmpegCommand { get; }
    public ICommand EzAddMediaCommand { get; }
    public ICommand EzRemoveMediaCommand { get; }
    public ICommand EzClearMediaCommand { get; }
    public ICommand EzPickOutputDirCommand { get; }
    public ICommand EzSetModeCommand { get; }
    public ICommand EzSetVideoFormatCommand { get; }
    public ICommand EzSetVideoCodecCommand { get; }
    public ICommand EzSetCrfCommand { get; }
    public ICommand EzSetMaxHeightCommand { get; }
    public ICommand EzSetAudioFormatCommand { get; }
    public ICommand EzSetAudioBitrateCommand { get; }
    public ICommand EzSetGifFpsCommand { get; }
    public ICommand EzSetGifWidthCommand { get; }
    public ICommand RunEzConvertCommand { get; }

    // Tool 3 Properties & Commands
    public string BiliCacheRoot { get => _biliCacheRoot; set { if (SetProperty(ref _biliCacheRoot, value)) AppSettingsStore.Update(st => st.BiliCacheRoot = value); } }
    public string BiliOutputDir { get => _biliOutputDir; set { if (SetProperty(ref _biliOutputDir, value)) AppSettingsStore.Update(st => st.BiliOutputDir = value); } }
    public bool BiliDeleteSource { get => _biliDeleteSource; set { if (SetProperty(ref _biliDeleteSource, value)) AppSettingsStore.Update(st => st.BiliDeleteSource = value); } }
    public string BiliManualVideo { get => _biliManualVideo; set => SetProperty(ref _biliManualVideo, value); }
    public string BiliManualAudio { get => _biliManualAudio; set => SetProperty(ref _biliManualAudio, value); }
    public string BiliManualTitle { get => _biliManualTitle; set => SetProperty(ref _biliManualTitle, value); }
    public string BiliMergeButtonText => $"开始合并选中任务 ({BiliTasks.Count(t => t.IsSelected)})";

    public ICommand BiliPickCacheRootCommand { get; }
    public ICommand BiliUseSuggestedDirCommand { get; }
    public ICommand BiliScanCommand { get; }
    public ICommand BiliSelectAllCommand { get; }
    public ICommand BiliInvertSelectCommand { get; }
    public ICommand BiliClearSelectCommand { get; }
    public ICommand BiliPickOutputDirCommand { get; }
    public ICommand BiliOpenOutputDirCommand { get; }
    public ICommand BiliPickManualVideoCommand { get; }
    public ICommand BiliPickManualAudioCommand { get; }
    public ICommand RunBiliMergeSelectedCommand { get; }
    public ICommand RunBiliMergeManualCommand { get; }

    // Tool 4 Properties & Commands
    public int CamoModeIndex
    {
        get => _camoModeIndex;
        set
        {
            if (SetProperty(ref _camoModeIndex, value))
            {
                RaisePropertyChanged(nameof(IsCamoCreateMode));
                RaisePropertyChanged(nameof(IsCamoRestoreMode));
            }
        }
    }
    public bool IsCamoCreateMode => _camoModeIndex == 0;
    public bool IsCamoRestoreMode => _camoModeIndex == 1;
    public string CamoCoverPath { get => _camoCoverPath; set => SetProperty(ref _camoCoverPath, value); }
    public string CamoFormat
    {
        get => _camoFormat;
        set
        {
            if (SetProperty(ref _camoFormat, value))
            {
                if (string.Equals(value, "rar", StringComparison.OrdinalIgnoreCase))
                    CamoDirectAppend = true;
                RaisePropertyChanged(nameof(IsCamoZip));
                RaisePropertyChanged(nameof(IsCamo7z));
                RaisePropertyChanged(nameof(IsCamoRar));
            }
        }
    }
    public bool IsCamoZip => CamoFormat == "zip";
    public bool IsCamo7z => CamoFormat == "7z";
    public bool IsCamoRar => CamoFormat == "rar";
    public bool CamoDirectAppend { get => _camoDirectAppend; set => SetProperty(ref _camoDirectAppend, value); }
    public string CamoPassword { get => _camoPassword; set => SetProperty(ref _camoPassword, value); }
    public string CamoOutputDir { get => _camoOutputDir; set => SetProperty(ref _camoOutputDir, value); }
    public string CamoPayloadCountText => $"已选 {CamoPayloadFiles.Count} 项待隐藏内容";
    public string CamoRestoreFile { get => _camoRestoreFile; set => SetProperty(ref _camoRestoreFile, value); }
    public string CamoProbeSummary { get => _camoProbeSummary; private set => SetProperty(ref _camoProbeSummary, value); }
    public bool CamoProbeDetected { get => _camoProbeDetected; private set => SetProperty(ref _camoProbeDetected, value); }
    public string CamoRestorePassword { get => _camoRestorePassword; set => SetProperty(ref _camoRestorePassword, value); }
    public string CamoRestoreOutputDir { get => _camoRestoreOutputDir; set => SetProperty(ref _camoRestoreOutputDir, value); }

    public ICommand CamoSetModeCommand { get; }
    public ICommand CamoPickCoverCommand { get; }
    public ICommand CamoSetFormatCommand { get; }
    public ICommand CamoAddPayloadFilesCommand { get; }
    public ICommand CamoAddPayloadFolderCommand { get; }
    public ICommand CamoRemovePayloadCommand { get; }
    public ICommand CamoClearPayloadCommand { get; }
    public ICommand CamoPickOutputDirCommand { get; }
    public ICommand RunCamoCreateCommand { get; }
    public ICommand CamoPickRestoreFileCommand { get; }
    public ICommand CamoPickRestoreOutputDirCommand { get; }
    public ICommand RunCamoRestoreArchiveCommand { get; }
    public ICommand RunCamoRestoreExtractCommand { get; }

    // Tool 5 Properties & Commands
    public ConfusionQueueItem? CurrentConfusionItem
    {
        get => _currentConfusionItem;
        private set
        {
            if (SetProperty(ref _currentConfusionItem, value))
                RaisePropertyChanged(nameof(HasCurrentConfusionItem));
        }
    }
    public bool HasCurrentConfusionItem => _currentConfusionItem != null;
    public Bitmap? ConfusionPreviewBitmap { get => _confusionPreviewBitmap; private set => SetProperty(ref _confusionPreviewBitmap, value); }
    public IReadOnlyList<string> ConfusionModes => ImageConfusionEngine.AndroidModeNames;
    public string ConfusionTrackBadge => $"控制轨: {ConfusionQueue.Count}张";
    public bool HasMultipleConfusionImages => ConfusionQueue.Count > 1;
    public string ConfusionKeyWatermark => _confusionAlgoIndex == 0 ? "数学密钥 (默认 1.0)" : "数学密钥 (默认 0.666)";
    public ICommand ConfusionStepCommand { get; }

    public int ConfusionAlgoIndex
    {
        get => _confusionAlgoIndex;
        set
        {
            int clamped = Math.Clamp(value, 0, ImageConfusionEngine.AndroidModeNames.Length - 1);
            if (SetProperty(ref _confusionAlgoIndex, clamped))
            {
                if (clamped == 0)
                {
                    if (string.IsNullOrWhiteSpace(_confusionKeyText) || _confusionKeyText == "0.666")
                        ConfusionKeyText = "1.0";
                }
                else
                {
                    if (string.IsNullOrWhiteSpace(_confusionKeyText) || _confusionKeyText == "1.0")
                        ConfusionKeyText = "0.666";
                }
                AppSettingsStore.Update(st => st.ConfusionModeIndex = clamped);
                RaisePropertyChanged(nameof(ConfusionKeyWatermark));
            }
        }
    }

    public string ConfusionKeyText
    {
        get => _confusionKeyText;
        set
        {
            if (SetProperty(ref _confusionKeyText, value))
                AppSettingsStore.Update(st => st.ConfusionKey = value);
        }
    }

    public ICommand ConfusionAddImagesCommand { get; }
    public ICommand ConfusionSelectItemCommand { get; }
    public ICommand ConfusionSetAlgoCommand { get; }
    public ICommand ConfusionEncryptCurrentCommand { get; }
    public ICommand ConfusionDecryptCurrentCommand { get; }
    public ICommand ConfusionEncryptBatchCommand { get; }
    public ICommand ConfusionDecryptBatchCommand { get; }
    public ICommand ConfusionSaveCurrentCommand { get; }
    public ICommand ConfusionSaveBatchCommand { get; }
    public ICommand ConfusionRestoreCurrentCommand { get; }
    public ICommand ConfusionRestoreBatchCommand { get; }
    public ICommand ConfusionRemoveCurrentCommand { get; }
    public ICommand ConfusionRemoveBatchCommand { get; }

    // Tool 6 Properties & Commands
    public ExifQueueItem? CurrentExifItem
    {
        get => _currentExifItem;
        private set
        {
            if (SetProperty(ref _currentExifItem, value))
                RaisePropertyChanged(nameof(HasCurrentExifItem));
        }
    }
    public bool HasCurrentExifItem => _currentExifItem != null;
    public Bitmap? ExifPreviewBitmap { get => _exifPreviewBitmap; private set => SetProperty(ref _exifPreviewBitmap, value); }
    public string ExifPhotoMetaSummary { get => _exifPhotoMetaSummary; private set => SetProperty(ref _exifPhotoMetaSummary, value); }
    public bool ExifHasGps { get => _exifHasGps; private set => SetProperty(ref _exifHasGps, value); }
    public string ExifDateTimeOriginal { get => _exifDateTimeOriginal; set => SetProperty(ref _exifDateTimeOriginal, value); }
    public string ExifMake { get => _exifMake; set => SetProperty(ref _exifMake, value); }
    public string ExifModel { get => _exifModel; set => SetProperty(ref _exifModel, value); }
    public string ExifSoftware { get => _exifSoftware; set => SetProperty(ref _exifSoftware, value); }

    public ICommand ExifAddPhotosCommand { get; }
    public ICommand ExifClearQueueCommand { get; }
    public ICommand ExifSelectItemCommand { get; }
    public ICommand ExifSaveLosslessCommand { get; }
    public ICommand ExifBatchStripGpsCommand { get; }
    public ICommand ExifClearAllCommand { get; }
    public ICommand ExifCloneFromRefCommand { get; }
    public ICommand ExifSyncFileDateFromExifCommand { get; }
    public ICommand ExifWriteFileDateToExifCommand { get; }
    public ICommand ExifUndoCommand { get; }
    public bool CanUndoExif => _lastExifBackup != null && File.Exists(_lastExifBackup.Value.BackupPath);

    // Tool 9: Smart File Organizer properties & commands
    public string OrganizerSourceDir { get => _organizerSourceDir; set => SetProperty(ref _organizerSourceDir, value); }
    public int OrganizerModeIndex
    {
        get => _organizerModeIndex;
        set
        {
            if (SetProperty(ref _organizerModeIndex, value))
            {
                RaisePropertyChanged(nameof(IsOrganizerByFormat));
                RaisePropertyChanged(nameof(IsOrganizerByPhotoDate));
                RaisePropertyChanged(nameof(IsOrganizerByCamera));
                if (Directory.Exists(_organizerSourceDir)) PreviewOrganizerPlan();
            }
        }
    }
    public bool IsOrganizerByFormat => _organizerModeIndex == 0;
    public bool IsOrganizerByPhotoDate => _organizerModeIndex == 1;
    public bool IsOrganizerByCamera => _organizerModeIndex == 2;
    public bool OrganizerIncludeSubfolders
    {
        get => _organizerIncludeSubfolders;
        set { if (SetProperty(ref _organizerIncludeSubfolders, value) && Directory.Exists(_organizerSourceDir)) PreviewOrganizerPlan(); }
    }
    public string OrganizerSummary { get => _organizerSummary; private set => SetProperty(ref _organizerSummary, value); }
    public bool CanUndoOrganizer => _lastOrganizerUndo.Count > 0;
    public string OrganizerUndoText => _lastOrganizerUndo.Count > 0 ? $"撤销上次整理 ({_lastOrganizerUndo.Count})" : "撤销上次整理";
    public ICommand OrganizerPickDirCommand { get; }
    public ICommand OrganizerSetModeCommand { get; }
    public ICommand OrganizerPreviewCommand { get; }
    public ICommand OrganizerExecuteCommand { get; }
    public ICommand OrganizerUndoCommand { get; }

    // Tool 10: Image Batch Processing properties & commands
    public string ImgBatchOutputDir { get => _imgBatchOutputDir; set => SetProperty(ref _imgBatchOutputDir, value); }
    public string ImgBatchFormat
    {
        get => _imgBatchFormat;
        set
        {
            if (SetProperty(ref _imgBatchFormat, value))
            {
                RaisePropertyChanged(nameof(IsImgFmtJpg));
                RaisePropertyChanged(nameof(IsImgFmtPng));
                RaisePropertyChanged(nameof(IsImgFmtWebp));
                RaisePropertyChanged(nameof(IsImgFmtBmp));
            }
        }
    }
    public bool IsImgFmtJpg => _imgBatchFormat == "jpg";
    public bool IsImgFmtPng => _imgBatchFormat == "png";
    public bool IsImgFmtWebp => _imgBatchFormat == "webp";
    public bool IsImgFmtBmp => _imgBatchFormat == "bmp";
    public int ImgBatchQuality { get => _imgBatchQuality; set { if (SetProperty(ref _imgBatchQuality, value)) RaisePropertyChanged(nameof(ImgBatchQualityText)); } }
    public string ImgBatchQualityText => $"{_imgBatchQuality}%";
    public string ImgBatchMaxDimText { get => _imgBatchMaxDimText; set => SetProperty(ref _imgBatchMaxDimText, value); }
    public int ImgBatchScalePercent { get => _imgBatchScalePercent; set { if (SetProperty(ref _imgBatchScalePercent, value)) RaisePropertyChanged(nameof(ImgBatchScaleText)); } }
    public string ImgBatchScaleText => $"{_imgBatchScalePercent}%";
    public string ImgBatchPrefix { get => _imgBatchPrefix; set => SetProperty(ref _imgBatchPrefix, value); }
    public string ImgBatchSuffix { get => _imgBatchSuffix; set => SetProperty(ref _imgBatchSuffix, value); }
    public bool ImgBatchSeqNumbering { get => _imgBatchSeqNumbering; set => SetProperty(ref _imgBatchSeqNumbering, value); }
    public string ImgBatchRunButtonText => $"开始批量处理 ({ImgBatchFiles.Count})";
    public ICommand ImgBatchAddFilesCommand { get; }
    public ICommand ImgBatchClearCommand { get; }
    public ICommand ImgBatchRemoveItemCommand { get; }
    public ICommand ImgBatchPickOutputDirCommand { get; }
    public ICommand ImgBatchSetFormatCommand { get; }
    public ICommand RunImgBatchCommand { get; }

    // Tool 11: Video to Animated GIF / AVIF properties & commands
    public string AnimInputPath { get => _animInputPath; set => SetProperty(ref _animInputPath, value); }
    public string AnimOutputDir { get => _animOutputDir; set => SetProperty(ref _animOutputDir, value); }
    public string AnimFormat
    {
        get => _animFormat;
        set
        {
            if (SetProperty(ref _animFormat, value))
            {
                RaisePropertyChanged(nameof(IsAnimGif));
                RaisePropertyChanged(nameof(IsAnimAvif));
            }
        }
    }
    public bool IsAnimGif => _animFormat == "gif";
    public bool IsAnimAvif => _animFormat == "avif";
    public string AnimStartTime { get => _animStartTime; set => SetProperty(ref _animStartTime, value); }
    public string AnimDurationText { get => _animDurationText; set => SetProperty(ref _animDurationText, value); }
    public int AnimFps { get => _animFps; set { if (SetProperty(ref _animFps, value)) RaisePropertyChanged(nameof(AnimFpsText)); } }
    public string AnimFpsText => $"{_animFps} fps";
    public int AnimWidth { get => _animWidth; set { if (SetProperty(ref _animWidth, value)) RaisePropertyChanged(nameof(AnimWidthText)); } }
    public string AnimWidthText => $"{_animWidth} px";
    public int AnimLoopCount { get => _animLoopCount; set => SetProperty(ref _animLoopCount, value); }
    public int AnimAvifCrf { get => _animAvifCrf; set { if (SetProperty(ref _animAvifCrf, value)) RaisePropertyChanged(nameof(AnimAvifCrfText)); } }
    public string AnimAvifCrfText => $"CRF {_animAvifCrf}";
    public bool AnimEnableChromaKey { get => _animEnableChromaKey; set => SetProperty(ref _animEnableChromaKey, value); }
    public string AnimChromaColor { get => _animChromaColor; set => SetProperty(ref _animChromaColor, value); }
    public ICommand AnimPickInputCommand { get; }
    public ICommand AnimPickOutputDirCommand { get; }
    public ICommand AnimSetFormatCommand { get; }
    public ICommand RunVideoToAnimCommand { get; }

    // Tool 12: Physical Secure Shredder properties & commands
    public int ShredPassModeIndex
    {
        get => _shredPassModeIndex;
        set
        {
            if (SetProperty(ref _shredPassModeIndex, value))
            {
                RaisePropertyChanged(nameof(IsShred1Pass));
                RaisePropertyChanged(nameof(IsShred3Pass));
            }
        }
    }
    public bool IsShred1Pass => _shredPassModeIndex == 0;
    public bool IsShred3Pass => _shredPassModeIndex == 1;
    public bool ShredConfirmArmed
    {
        get => _shredConfirmArmed;
        private set
        {
            if (SetProperty(ref _shredConfirmArmed, value))
                RaisePropertyChanged(nameof(ShredRunButtonText));
        }
    }
    public string ShredRunButtonText => _shredConfirmArmed
        ? $"再次点击确认永久粉碎 ({ShredTargets.Count} 项，不可恢复！)"
        : $"物理安全粉碎 ({ShredTargets.Count} 项)";
    public ICommand ShredAddFilesCommand { get; }
    public ICommand ShredAddFolderCommand { get; }
    public ICommand ShredClearCommand { get; }
    public ICommand ShredRemoveItemCommand { get; }
    public ICommand ShredSetPassModeCommand { get; }
    public ICommand ShredCancelConfirmCommand { get; }
    public ICommand RunSecureShredCommand { get; }

    // Tool 7 Properties & Commands
    public string RenameTemplate { get => _renameTemplate; set { if (SetProperty(ref _renameTemplate, value)) RebuildRenamePreview(); } }
    public string RenamePrefix { get => _renamePrefix; set { if (SetProperty(ref _renamePrefix, value)) RebuildRenamePreview(); } }
    public string RenameSuffix { get => _renameSuffix; set { if (SetProperty(ref _renameSuffix, value)) RebuildRenamePreview(); } }
    public string RenameFind { get => _renameFind; set { if (SetProperty(ref _renameFind, value)) RebuildRenamePreview(); } }
    public string RenameReplace { get => _renameReplace; set { if (SetProperty(ref _renameReplace, value)) RebuildRenamePreview(); } }
    public bool RenameUseRegex { get => _renameUseRegex; set { if (SetProperty(ref _renameUseRegex, value)) RebuildRenamePreview(); } }
    public bool RenameApplyToExt { get => _renameApplyToExt; set { if (SetProperty(ref _renameApplyToExt, value)) RebuildRenamePreview(); } }
    public string RenameStartText { get => _renameStartText; set { if (SetProperty(ref _renameStartText, value)) RebuildRenamePreview(); } }
    public string RenameStepText { get => _renameStepText; set { if (SetProperty(ref _renameStepText, value)) RebuildRenamePreview(); } }
    public string RenamePadText { get => _renamePadText; set { if (SetProperty(ref _renamePadText, value)) RebuildRenamePreview(); } }
    public string RenameNewExt { get => _renameNewExt; set { if (SetProperty(ref _renameNewExt, value)) RebuildRenamePreview(); } }
    public int RenameCaseIndex
    {
        get => _renameCaseIndex;
        set
        {
            if (SetProperty(ref _renameCaseIndex, value))
            {
                RaisePropertyChanged(nameof(IsCaseKeep));
                RaisePropertyChanged(nameof(IsCaseUpper));
                RaisePropertyChanged(nameof(IsCaseLower));
                RaisePropertyChanged(nameof(IsCaseTitle));
                RebuildRenamePreview();
            }
        }
    }
    public bool IsCaseKeep => _renameCaseIndex == 0;
    public bool IsCaseUpper => _renameCaseIndex == 1;
    public bool IsCaseLower => _renameCaseIndex == 2;
    public bool IsCaseTitle => _renameCaseIndex == 3;
    public bool RenameHasConflict { get => _renameHasConflict; private set => SetProperty(ref _renameHasConflict, value); }
    public bool CanUndoRename => _lastRenameUndo.Count > 0;
    public string RenameUndoButtonText => $"撤销上次 ({_lastRenameUndo.Count})";
    public string RenameExecuteButtonText => $"执行重命名 ({RenamePreview.Count(r => r.IsSelected && r.Changed)})";

    public ICommand RenameAddFilesCommand { get; }
    public ICommand RenameAddFolderCommand { get; }
    public ICommand RenameClearCommand { get; }
    public ICommand RenameSelectAllCommand { get; }
    public ICommand RenameInvertSelectCommand { get; }
    public ICommand RenameInsertPlaceholderCommand { get; }
    public ICommand RenameSetCaseCommand { get; }
    public ICommand RunBatchRenameCommand { get; }
    public ICommand UndoBatchRenameCommand { get; }

    // Persistent Output Result Jump Bar (shown after any tool completes)
    public string LastOutputPath
    {
        get => _lastOutputPath;
        private set
        {
            if (SetProperty(ref _lastOutputPath, value))
                RaisePropertyChanged(nameof(HasLastOutput));
        }
    }
    public string LastOutputSummary { get => _lastOutputSummary; private set => SetProperty(ref _lastOutputSummary, value); }
    public bool HasLastOutput => !string.IsNullOrWhiteSpace(_lastOutputPath);
    public ICommand JumpToLastOutputCommand { get; }
    public ICommand RevealLastOutputCommand { get; }
    public ICommand ClearLastOutputCommand { get; }

    private void RecordOutputAndToast(string message, string? outputPath, bool isError = false, bool isSuccess = false)
    {
        if (!isError && isSuccess && !string.IsNullOrWhiteSpace(outputPath))
        {
            Dispatcher.UIThread.Post(() =>
            {
                LastOutputPath = outputPath;
                LastOutputSummary = message;
            });
        }
        _host.ShowToast(message, isError: isError, isSuccess: isSuccess, actionPath: (!isError && isSuccess) ? outputPath : null);
    }

    // Tool 8 Properties & Commands
    public string MagicFixSelectedText => $"一键纠错修复 ({MagicRows.Count(r => r.IsSelected && r.NeedsFix && !r.IsFixed)})";
    public string MagicSummaryText
    {
        get
        {
            if (MagicRows.Count == 0)
                return "支持 7Z / ZIP / ZIP64 / RAR4 / RAR5 真伪分卷判定、网盘删字/混淆分卷还原与二进制魔数纠错";
            int pending = MagicRows.Count(r => r.NeedsFix && !r.IsFixed);
            int done = MagicRows.Count(r => r.IsFixed);
            int falseSplits = MagicRows.Count(r => r.Plan.BinaryVerdict == BinarySplitVerdict.StandaloneComplete && r.NeedsFix);
            int trueSplits = MagicRows.Count(r => r.Plan.BinaryVerdict is BinarySplitVerdict.TrueMultiVolume or BinarySplitVerdict.ContinuationSlice && r.NeedsFix);
            return $"共扫描 {MagicRows.Count} 项 · 待修复 {pending} 项 · 已修复 {done} 项（伪分卷 {falseSplits} / 真分卷纠错 {trueSplits}）";
        }
    }
    public ICommand MagicAddFilesCommand { get; }
    public ICommand MagicScanFolderCommand { get; }
    public ICommand MagicClearCommand { get; }
    public ICommand MagicSelectAllCommand { get; }
    public ICommand MagicInvertSelectCommand { get; }
    public ICommand MagicFixOneCommand { get; }
    public ICommand MagicFixSelectedCommand { get; }
    public ICommand MagicJumpToItemCommand { get; }

    // ===================== PUBLIC ENTRY POINTS =====================

    public void OpenTool(string toolId)
    {
        ActiveToolId = toolId;
        if (toolId is "media_convert" or "bili_merge")
            RefreshFfmpegStatus();
    }

    public void OpenToolWithFiles(string toolId, IReadOnlyList<string> paths)
    {
        ActiveToolId = toolId;
        if (paths.Count == 0) return;

        switch (toolId)
        {
            case "batch_compress":
                foreach (string p in paths)
                    if (!BatchFiles.Any(x => string.Equals(x.FullPath, p, StringComparison.OrdinalIgnoreCase)))
                        BatchFiles.Add(new SelectableFileItem(p));
                RaisePropertyChanged(nameof(BatchRunButtonText));
                break;
            case "media_convert":
                foreach (string p in paths.Where(File.Exists))
                    if (!EzMediaFiles.Any(x => string.Equals(x.FullPath, p, StringComparison.OrdinalIgnoreCase)))
                        EzMediaFiles.Add(new SelectableFileItem(p));
                RaisePropertyChanged(nameof(EzRunButtonText));
                break;
            case "bili_merge":
                if (Directory.Exists(paths[0]))
                {
                    BiliCacheRoot = paths[0];
                    ScanBiliCache();
                }
                break;
            case "disguise":
                if (File.Exists(paths[0]))
                {
                    var emb = FileDetector.ScanEmbeddedArchive(paths[0]);
                    if (emb != null)
                    {
                        CamoModeIndex = 1;
                        SetCamoRestoreFile(paths[0]);
                    }
                    else
                    {
                        CamoModeIndex = 0;
                        CamoCoverPath = paths[0];
                    }
                }
                break;
            case "image_confusion":
                AddConfusionImages(paths.Where(File.Exists).ToList());
                break;
            case "exif_editor":
                AddExifPhotos(paths.Where(File.Exists).ToList());
                break;
            case "batch_rename":
                AddRenameFiles(paths);
                break;
            case "magic_detect":
                _ = ScanMagicFilesAsync(paths.Where(File.Exists).ToList());
                break;
        }
    }

    public void NotifyBiliSelectionChanged() => RaisePropertyChanged(nameof(BiliMergeButtonText));
    public void NotifyRenameSelectionChanged() => RaisePropertyChanged(nameof(RenameExecuteButtonText));
    public void NotifyMagicSelectionChanged() => RaisePropertyChanged(nameof(MagicFixSelectedText));

    // ===================== TOOL 1: BATCH COMPRESS =====================

    private async Task AddBatchFilesAsync(bool pickDir)
    {
        if (pickDir)
        {
            var dirs = await _host.FilePicker.PickMultipleDirectoriesAsync("添加文件夹到批量压缩队列（支持勾选或鼠标框选多选）");
            foreach (string dir in dirs)
                if (!string.IsNullOrEmpty(dir) && !BatchFiles.Any(x => string.Equals(x.FullPath, dir, StringComparison.OrdinalIgnoreCase)))
                    BatchFiles.Add(new SelectableFileItem(dir));
        }
        else
        {
            var files = await _host.FilePicker.PickMultipleFilesAsync("添加文件/文件夹到批量压缩队列（支持勾选或鼠标框选多选）", allowDirectories: true);
            foreach (string f in files)
                if (!BatchFiles.Any(x => string.Equals(x.FullPath, f, StringComparison.OrdinalIgnoreCase)))
                    BatchFiles.Add(new SelectableFileItem(f));
        }
        RaisePropertyChanged(nameof(BatchRunButtonText));
    }

    private async Task RunBatchCompressAsync()
    {
        if (BatchFiles.Count == 0) { _host.ShowToast("请先添加待压缩的文件或文件夹", isError: true); return; }
        Directory.CreateDirectory(BatchOutputDir);
        var items = BatchFiles.Select(x => x.FullPath).ToList();
        string fmt = BatchFormat;
        string pwd = IsBatchPasswordSupported ? BatchPassword : string.Empty;
        if (BatchRememberPwd && !string.IsNullOrWhiteSpace(pwd))
            _host.RememberPasswordIfNeeded(pwd);

        await _host.RunGlobalTaskAsync("批量压缩", async (report, ct) =>
        {
            if (BatchMergeSingle)
            {
                string baseName = $"Batch_{DateTime.Now:yyyyMMdd_HHmmss}";
                string outFile = ArchiveEngine.ResolveCompressOutputPath(BatchOutputDir, baseName, fmt, items);
                outFile = FileOperationsEngine.DeduplicatePath(outFile);
                var opts = new CompressOptions(fmt, 5, pwd);
                var res = await ArchiveEngine.CompressAsync(items, outFile, opts, report, ct);
                RecordOutputAndToast(res.Success ? $"合并压缩完成：{Path.GetFileName(outFile)}" : res.Message, res.OutputPath ?? outFile, isError: !res.Success, isSuccess: res.Success);
            }
            else
            {
                int ok = 0;
                for (int i = 0; i < items.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    string src = items[i];
                    string baseName = Directory.Exists(src) ? Path.GetFileName(src) : Path.GetFileNameWithoutExtension(src);
                    string outFile = FileOperationsEngine.DeduplicatePath(ArchiveEngine.ResolveCompressOutputPath(BatchOutputDir, baseName, fmt, [src]));
                    int idx = i;
                    var res = await ArchiveEngine.CompressAsync([src], outFile, new CompressOptions(fmt, 5, pwd),
                        (p, m) => report((idx + p) / items.Count, $"[{idx + 1}/{items.Count}] {Path.GetFileName(src)}"), ct);
                    if (res.Success) ok++;
                }
                RecordOutputAndToast($"逐个压缩完成：{ok}/{items.Count} 项成功", BatchOutputDir, isError: ok == 0, isSuccess: ok > 0);
            }
        });
    }

    // ===================== TOOL 2: EZCONVERT =====================

    private void RefreshFfmpegStatus()
    {
        var info = FfmpegLocator.Detect(AppSettingsStore.Current.CustomFfmpegPath, forceRefresh: true);
        FfmpegAvailable = info.Available;
        IsFfmpegDetailsExpanded = !info.Available;
        FfmpegStatusText = info.Available
            ? $"FFmpeg 已就绪 · {info.VersionInfo} ({info.ExecutablePath})"
            : "未检测到 ffmpeg.exe — 请点击右侧指定路径，或在设置中配置";
    }

    private async Task RunEzConvertAsync()
    {
        if (EzMediaFiles.Count == 0) { _host.ShowToast("请先添加音视频文件", isError: true); return; }
        Directory.CreateDirectory(EzOutputDir);
        var mode = (EzConvertMode)EzModeIndex;
        var items = EzMediaFiles.Select(x => x.FullPath).ToList();

        string ext = mode switch
        {
            EzConvertMode.ExtractAudio => EzAudioFormat,
            EzConvertMode.MakeGif => "gif",
            EzConvertMode.TrimClip => "mp4",
            _ => EzVideoFormat
        };

        var opts = new EzConvertOptions(
            Mode: mode,
            OutputFormat: ext,
            VideoCodec: EzVideoCodec,
            AudioCodec: EzAudioFormat == "flac" ? "flac" : EzAudioFormat == "wav" ? "pcm_s16le" : EzAudioFormat == "opus" ? "libopus" : EzAudioFormat == "ogg" ? "libvorbis" : EzAudioFormat == "mp3" ? "libmp3lame" : "aac",
            Crf: EzCrf,
            MaxHeight: EzMaxHeight,
            AudioBitrate: EzAudioBitrate,
            StartTime: string.IsNullOrWhiteSpace(EzStartTime) ? null : EzStartTime.Trim(),
            EndTime: string.IsNullOrWhiteSpace(EzEndTime) ? null : EzEndTime.Trim(),
            LosslessTrim: EzLosslessTrim,
            GifFps: EzGifFps,
            GifWidth: EzGifWidth);

        await _host.RunGlobalTaskAsync("音视频转换", async (report, ct) =>
        {
            int ok = 0;
            string lastErr = string.Empty;
            string? lastOut = null;
            for (int i = 0; i < items.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                string src = items[i];
                string targetExt = mode == EzConvertMode.TrimClip
                    ? Path.GetExtension(src).TrimStart('.')
                    : ext;
                if (string.IsNullOrWhiteSpace(targetExt)) targetExt = "mp4";
                string suffix = mode switch
                {
                    EzConvertMode.ExtractAudio => "_audio",
                    EzConvertMode.TrimClip => "_trim",
                    EzConvertMode.MakeGif => "_gif",
                    _ => "_conv"
                };
                string outFile = FileOperationsEngine.DeduplicatePath(
                    Path.Combine(EzOutputDir, $"{Path.GetFileNameWithoutExtension(src)}{suffix}.{targetExt}"));
                int idx = i;
                var res = await EzConvertEngine.ConvertAsync(src, outFile, opts, AppSettingsStore.Current.CustomFfmpegPath,
                    (p, m) => report((idx + p) / items.Count, $"[{idx + 1}/{items.Count}] {Path.GetFileName(src)} · {m}"), ct);
                if (res.Success) { ok++; lastOut = outFile; } else lastErr = res.Message;
            }
            RecordOutputAndToast(ok > 0 ? $"转换完成：{ok}/{items.Count} 项成功" : $"转换失败：{lastErr}", items.Count == 1 ? lastOut : EzOutputDir, isError: ok == 0, isSuccess: ok > 0);
        });
    }

    // ===================== TOOL 3: BILI MERGE =====================

    private void ScanBiliCache()
    {
        if (string.IsNullOrWhiteSpace(BiliCacheRoot) || !Directory.Exists(BiliCacheRoot))
        {
            _host.ShowToast("请先选择有效的 B站缓存目录", isError: true);
            return;
        }
        var found = BiliMergeEngine.ScanCacheTasks(BiliCacheRoot);
        BiliTasks.Clear();
        foreach (var t in found) BiliTasks.Add(new BiliTaskRowViewModel(t));
        RaisePropertyChanged(nameof(BiliMergeButtonText));
        _host.ShowToast(found.Count > 0 ? $"扫描到 {found.Count} 个可合并的 B站缓存任务" : "未在所选目录发现 .m4s 音视频缓存对", isError: found.Count == 0, isSuccess: found.Count > 0);
    }

    private async Task RunBiliMergeSelectedAsync()
    {
        var selected = BiliTasks.Where(t => t.IsSelected).ToList();
        if (selected.Count == 0) { _host.ShowToast("请先勾选要合并的缓存任务", isError: true); return; }
        Directory.CreateDirectory(BiliOutputDir);

        await _host.RunGlobalTaskAsync("B站缓存音视频合并", async (report, ct) =>
        {
            int ok = 0;
            string lastErr = string.Empty;
            string? lastMp4 = null;
            for (int i = 0; i < selected.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                var item = selected[i].Task;
                string safeName = SanitizeFileName(item.Title);
                string outMp4 = FileOperationsEngine.DeduplicatePath(Path.Combine(BiliOutputDir, $"{safeName}.mp4"));
                int idx = i;
                report((float)idx / selected.Count, $"[{idx + 1}/{selected.Count}] 正在合并 {item.Title}");
                var res = await BiliMergeEngine.MergeAsync(item.VideoM4sPath, item.AudioM4sPath, outMp4,
                    AppSettingsStore.Current.CustomFfmpegPath, BiliDeleteSource, ct,
                    onProgress: (p, msg) => report((idx + Math.Clamp(p, 0f, 1f)) / selected.Count, $"[{idx + 1}/{selected.Count}] {item.Title} · {msg}"));
                if (res.Success) { ok++; lastMp4 = outMp4; } else lastErr = res.Message;
            }
            report(1f, "合并完成");
            RecordOutputAndToast(ok > 0 ? $"合并完成：{ok}/{selected.Count} 个视频已输出至 {BiliOutputDir}" : $"合并失败：{lastErr}",
                selected.Count == 1 ? lastMp4 : BiliOutputDir, isError: ok == 0, isSuccess: ok > 0);
            if (BiliDeleteSource && ok > 0)
                Dispatcher.UIThread.Post(ScanBiliCache);
        });
    }

    private async Task RunBiliMergeManualAsync()
    {
        if (!File.Exists(BiliManualVideo) || !File.Exists(BiliManualAudio))
        {
            _host.ShowToast("请同时选择视频流与音频流 .m4s 文件", isError: true);
            return;
        }
        Directory.CreateDirectory(BiliOutputDir);
        string safeName = SanitizeFileName(string.IsNullOrWhiteSpace(BiliManualTitle) ? "merged_video" : BiliManualTitle);
        string outMp4 = FileOperationsEngine.DeduplicatePath(Path.Combine(BiliOutputDir, $"{safeName}.mp4"));

        await _host.RunGlobalTaskAsync("手动合并 M4S", async (report, ct) =>
        {
            report(0.02f, "正在准备无损合并 M4S...");
            var res = await BiliMergeEngine.MergeAsync(BiliManualVideo, BiliManualAudio, outMp4,
                AppSettingsStore.Current.CustomFfmpegPath, BiliDeleteSource, ct,
                onProgress: (p, msg) => report(p, msg));
            report(1f, res.Message);
            RecordOutputAndToast(res.Success ? $"合并完成：{Path.GetFileName(outMp4)}" : res.Message, outMp4, isError: !res.Success, isSuccess: res.Success);
        });
    }

    // ===================== TOOL 4: DISGUISE / CAMOUFLAGE =====================

    private async Task RunCamoCreateAsync()
    {
        if (!File.Exists(CamoCoverPath)) { _host.ShowToast("第 1 步：请先选择封面图片或视频", isError: true); return; }
        if (CamoPayloadFiles.Count == 0) { _host.ShowToast("第 3 步：请至少添加 1 个待隐藏的文件或文件夹", isError: true); return; }
        Directory.CreateDirectory(CamoOutputDir);

        string coverExt = Path.GetExtension(CamoCoverPath);
        string outPath = FileOperationsEngine.DeduplicatePath(
            Path.Combine(CamoOutputDir, $"{Path.GetFileNameWithoutExtension(CamoCoverPath)}_seed{coverExt}"));
        var payloads = CamoPayloadFiles.Select(x => x.FullPath).ToList();

        await _host.RunGlobalTaskAsync("生成图种 / 视频种", async (report, ct) =>
        {
            var res = await FileCamouflageEngine.CreateSeedAsync(
                CamoCoverPath, payloads, outPath, CamoFormat, CamoPassword, CamoDirectAppend, report, ct);
            RecordOutputAndToast(res.Success ? $"图种制作成功：{Path.GetFileName(outPath)}" : res.Message, outPath, isError: !res.Success, isSuccess: res.Success);
        });
    }

    private void SetCamoRestoreFile(string path)
    {
        CamoRestoreFile = path;
        var emb = FileDetector.ScanEmbeddedArchive(path);
        if (emb != null)
        {
            CamoProbeDetected = true;
            CamoProbeSummary = $"已探测到隐藏 {emb.Value.Format.ToUpperInvariant()} 归档 · 起始偏移量 0x{emb.Value.Offset:X} ({FileManagerViewModel.FormatBytes(emb.Value.Offset)})";
        }
        else
        {
            CamoProbeDetected = false;
            CamoProbeSummary = "未在该文件尾部探测到隐藏的 ZIP / 7Z / RAR 归档";
        }
    }

    private async Task RunCamoRestoreAsync(bool extractArchive)
    {
        if (!File.Exists(CamoRestoreFile)) { _host.ShowToast("请先选择待探测的图种/视频种文件", isError: true); return; }
        Directory.CreateDirectory(CamoRestoreOutputDir);

        await _host.RunGlobalTaskAsync(extractArchive ? "还原并解压隐藏归档" : "还原隐藏归档", async (report, ct) =>
        {
            report(0.3f, "正在剥离尾部隐藏归档...");
            var res = await FileCamouflageEngine.RestoreSeedArchiveAsync(CamoRestoreFile, CamoRestoreOutputDir, ct);
            if (!res.Success)
            {
                _host.ShowToast(res.Message, isError: true);
                return;
            }
            if (extractArchive)
            {
                var emb = FileDetector.ScanEmbeddedArchive(CamoRestoreFile);
                string ext = emb?.Format ?? "zip";
                // Find the most recently created restored file in output dir
                var restoredFile = Directory.GetFiles(CamoRestoreOutputDir, $"*_restored*.{ext}")
                    .OrderByDescending(File.GetLastWriteTimeUtc)
                    .FirstOrDefault();
                if (restoredFile != null)
                {
                    string extractDir = FileOperationsEngine.DeduplicatePath(
                        Path.Combine(CamoRestoreOutputDir, Path.GetFileNameWithoutExtension(restoredFile)));
                    var exRes = await ArchiveEngine.ExtractAsync(restoredFile, extractDir,
                        new ExtractOptions(CamoRestorePassword, ExtractToSubfolder: false, NestedExtract: AppSettingsStore.Current.AutoNestedExtract, PasswordBook: AppSettingsStore.GetCommonPasswords()),
                        (p, m) => report(0.4f + p * 0.6f, m), ct);
                    RecordOutputAndToast(exRes.Success ? $"已还原并解压到：{extractDir}" : $"归档已还原，但解压失败：{exRes.Message}",
                        exRes.Success ? extractDir : restoredFile, isError: !exRes.Success, isSuccess: exRes.Success);
                    return;
                }
            }
            report(1f, "还原完成");
            RecordOutputAndToast(res.Message, CamoRestoreOutputDir, isSuccess: true);
        });
    }

    // ===================== TOOL 5: IMAGE CONFUSION =====================

    private void AddConfusionImages(IReadOnlyList<string> files)
    {
        ConfusionQueueItem? firstAdded = null;
        foreach (string f in files)
        {
            if (ConfusionQueue.Any(x => string.Equals(x.OriginalPath, f, StringComparison.OrdinalIgnoreCase)))
                continue;
            var item = new ConfusionQueueItem(f);
            ConfusionQueue.Add(item);
            firstAdded ??= item;
        }
        if (CurrentConfusionItem == null && firstAdded != null)
            SelectConfusionItem(firstAdded);
        else if (firstAdded != null)
            SelectConfusionItem(firstAdded);
        RaisePropertyChanged(nameof(ConfusionTrackBadge));
        RaisePropertyChanged(nameof(HasMultipleConfusionImages));
    }

    public void StepConfusionImage(int delta)
    {
        if (ConfusionQueue.Count <= 1 || CurrentConfusionItem == null) return;
        int idx = ConfusionQueue.IndexOf(CurrentConfusionItem);
        if (idx < 0) return;
        int next = Math.Clamp(idx + delta, 0, ConfusionQueue.Count - 1);
        if (next != idx) SelectConfusionItem(ConfusionQueue[next]);
    }

    private void SelectConfusionItem(ConfusionQueueItem? item)
    {
        foreach (var q in ConfusionQueue) q.IsCurrent = ReferenceEquals(q, item);
        CurrentConfusionItem = item;
        LoadConfusionPreview(item?.WorkingPath);
    }

    private void LoadConfusionPreview(string? path)
    {
        var old = _confusionPreviewBitmap;
        if (string.IsNullOrEmpty(path) || !File.Exists(path))
        {
            ConfusionPreviewBitmap = null;
            old?.Dispose();
            return;
        }
        try
        {
            byte[] bytes = File.ReadAllBytes(path);
            using var ms = new MemoryStream(bytes);
            ConfusionPreviewBitmap = new Bitmap(ms);
        }
        catch
        {
            ConfusionPreviewBitmap = null;
        }
        old?.Dispose();
    }

    private async Task ProcessConfusionAsync(bool decrypt, bool batch)
    {
        var targets = batch
            ? ConfusionQueue.ToList()
            : CurrentConfusionItem != null ? [CurrentConfusionItem] : new List<ConfusionQueueItem>();
        if (targets.Count == 0) { _host.ShowToast("请先添加图片到队列", isError: true); return; }

        var algo = (ConfusionAlgorithm)ConfusionAlgoIndex;
        string modeName = ImageConfusionEngine.AndroidModeNames[ConfusionAlgoIndex];
        string actionTag = decrypt ? (batch ? " [批量解密]" : " [解密]") : (batch ? " [批量混淆]" : " [混淆]");
        string keyStr = ConfusionKeyText?.Trim() ?? ImageConfusionEngine.GetDefaultKey(algo);

        await _host.RunGlobalTaskAsync(decrypt ? "图片空间密钥解密" : "图片空间密钥混淆", async (report, ct) =>
        {
            int ok = 0;
            for (int i = 0; i < targets.Count; i++)
            {
                ct.ThrowIfCancellationRequested();
                var item = targets[i];
                report((float)i / targets.Count, $"[{i + 1}/{targets.Count}] {item.FileName}");
                string tempOut = Path.Combine(_confusionTempDir, $"{Guid.NewGuid():N}.png");
                bool done = await ImageConfusionEngine.ProcessImageAsync(item.WorkingPath, tempOut, algo, decrypt, keyStr, ct);
                if (done)
                {
                    ok++;
                    Dispatcher.UIThread.Post(() =>
                    {
                        item.WorkingPath = tempOut;
                        item.IsModified = true;
                        item.StatusText = decrypt ? "已解密" : "已混淆";
                        item.LastAlgorithm = modeName + actionTag;
                        if (ReferenceEquals(item, CurrentConfusionItem))
                            LoadConfusionPreview(tempOut);
                    });
                }
            }
            report(1f, "处理完成");
            _host.ShowToast($"【{modeName}】{(decrypt ? "解密" : "混淆")}完毕：{ok}/{targets.Count} 张", isError: ok == 0, isSuccess: ok == targets.Count);
        });
    }

    private async Task SaveConfusionCurrentAsync()
    {
        if (CurrentConfusionItem == null) { _host.ShowToast("当前没有选中的图片", isError: true); return; }
        string defaultName = $"{Path.GetFileNameWithoutExtension(CurrentConfusionItem.OriginalPath)}_{(CurrentConfusionItem.StatusText == "已解密" ? "decrypted" : "confused")}.png";
        string? dest = await _host.FilePicker.PickSaveFileAsync("保存当前图片", defaultName, Path.GetDirectoryName(CurrentConfusionItem.OriginalPath), ["png"]);
        if (string.IsNullOrEmpty(dest)) return;
        File.Copy(CurrentConfusionItem.WorkingPath, dest, overwrite: true);
        RecordOutputAndToast($"已保存：{Path.GetFileName(dest)}", dest, isSuccess: true);
    }

    private async Task SaveConfusionBatchAsync()
    {
        if (ConfusionQueue.Count == 0) { _host.ShowToast("队列为空", isError: true); return; }
        string? dir = await _host.FilePicker.PickDirectoryAsync("选择批量保存目录");
        if (string.IsNullOrEmpty(dir)) return;
        int ok = 0;
        foreach (var item in ConfusionQueue)
        {
            try
            {
                string suffix = item.StatusText == "已解密" ? "decrypted" : item.StatusText == "已混淆" ? "confused" : "copy";
                string outFile = FileOperationsEngine.DeduplicatePath(Path.Combine(dir, $"{Path.GetFileNameWithoutExtension(item.OriginalPath)}_{suffix}.png"));
                File.Copy(item.WorkingPath, outFile, overwrite: true);
                ok++;
            }
            catch { }
        }
        RecordOutputAndToast($"批量保存完成：{ok}/{ConfusionQueue.Count} 张", dir, isError: ok == 0, isSuccess: ok > 0);
    }

    private void RestoreConfusionCurrent()
    {
        if (CurrentConfusionItem == null) return;
        CurrentConfusionItem.WorkingPath = CurrentConfusionItem.OriginalPath;
        CurrentConfusionItem.IsModified = false;
        CurrentConfusionItem.StatusText = "未混淆 (原件)";
        CurrentConfusionItem.LastAlgorithm = string.Empty;
        LoadConfusionPreview(CurrentConfusionItem.WorkingPath);
        _host.ShowToast("已还原当前图片为原图", isSuccess: true);
    }

    private void RestoreConfusionBatch()
    {
        foreach (var item in ConfusionQueue)
        {
            item.WorkingPath = item.OriginalPath;
            item.IsModified = false;
            item.StatusText = "未混淆 (原件)";
            item.LastAlgorithm = string.Empty;
        }
        if (CurrentConfusionItem != null) LoadConfusionPreview(CurrentConfusionItem.WorkingPath);
        _host.ShowToast("已将队列中全部图片还原为原图", isSuccess: true);
    }

    private void RemoveConfusionCurrent()
    {
        if (CurrentConfusionItem == null) return;
        int idx = ConfusionQueue.IndexOf(CurrentConfusionItem);
        ConfusionQueue.Remove(CurrentConfusionItem);
        if (ConfusionQueue.Count == 0) SelectConfusionItem(null);
        else SelectConfusionItem(ConfusionQueue[Math.Clamp(idx, 0, ConfusionQueue.Count - 1)]);
        RaisePropertyChanged(nameof(ConfusionTrackBadge));
        RaisePropertyChanged(nameof(HasMultipleConfusionImages));
    }

    private void RemoveConfusionBatch()
    {
        ConfusionQueue.Clear();
        SelectConfusionItem(null);
        RaisePropertyChanged(nameof(ConfusionTrackBadge));
        RaisePropertyChanged(nameof(HasMultipleConfusionImages));
    }

    // ===================== TOOL 6: EXIF EDITOR =====================

    private void AddExifPhotos(IReadOnlyList<string> files)
    {
        ExifQueueItem? first = null;
        foreach (string f in files)
        {
            if (ExifQueue.Any(x => string.Equals(x.FilePath, f, StringComparison.OrdinalIgnoreCase))) continue;
            var item = new ExifQueueItem(f);
            var sum = ExifToolEngine.InspectJpeg(f);
            item.HasGps = sum.HasGps;
            item.StatusBadge = sum.HasGps ? "含 GPS" : sum.HasExif ? "含 EXIF" : "无 EXIF";
            ExifQueue.Add(item);
            first ??= item;
        }
        if (first != null) SelectExifItem(first);
    }

    private void SelectExifItem(ExifQueueItem item)
    {
        foreach (var q in ExifQueue) q.IsCurrent = ReferenceEquals(q, item);
        CurrentExifItem = item;
        InspectCurrentExif();
    }

    private void InspectCurrentExif()
    {
        if (CurrentExifItem == null || !File.Exists(CurrentExifItem.FilePath)) return;
        string path = CurrentExifItem.FilePath;
        var sum = ExifToolEngine.InspectJpeg(path);
        CurrentExifItem.HasGps = sum.HasGps;
        CurrentExifItem.StatusBadge = sum.HasGps ? "含 GPS" : sum.HasExif ? "含 EXIF" : "无 EXIF";
        ExifHasGps = sum.HasGps;

        ExifTags.Clear();
        foreach (var kv in sum.Tags) ExifTags.Add(new ExifTagRow(kv.Key, kv.Value));

        ExifDateTimeOriginal = sum.Tags.TryGetValue("DateTimeOriginal", out string? dt) ? dt :
            sum.Tags.TryGetValue("DateTime", out string? dt2) ? dt2 : string.Empty;
        ExifMake = sum.Tags.TryGetValue("Make", out string? mk) ? mk : string.Empty;
        ExifModel = sum.Tags.TryGetValue("Model", out string? md) ? md : string.Empty;
        ExifSoftware = sum.Tags.TryGetValue("Software", out string? sw) ? sw : string.Empty;

        string dimText = "";
        try
        {
            using var s = File.OpenRead(path);
            using var c = SKCodec.Create(s);
            if (c != null) dimText = $"{c.Info.Width} × {c.Info.Height} · ";
        }
        catch { }
        var fi = new FileInfo(path);
        ExifPhotoMetaSummary = $"{dimText}{FileManagerViewModel.FormatBytes(fi.Length)} · 修改时间 {fi.LastWriteTime:yyyy-MM-dd HH:mm:ss} · 元数据段 {sum.MetadataSegmentCount} 个 ({FileManagerViewModel.FormatBytes(sum.MetadataBytes)})";

        SetExifPreview(path);
    }

    private void SetExifPreview(string? path)
    {
        var old = _exifPreviewBitmap;
        if (string.IsNullOrEmpty(path) || !File.Exists(path))
        {
            ExifPreviewBitmap = null;
            old?.Dispose();
            return;
        }
        try
        {
            byte[] bytes = File.ReadAllBytes(path);
            using var ms = new MemoryStream(bytes);
            ExifPreviewBitmap = Bitmap.DecodeToWidth(ms, 260);
        }
        catch { ExifPreviewBitmap = null; }
        old?.Dispose();
    }

    private void CreateExifUndoBackup(string targetPath)
    {
        try
        {
            if (!File.Exists(targetPath)) return;
            if (_lastExifBackup != null && File.Exists(_lastExifBackup.Value.BackupPath))
                try { File.Delete(_lastExifBackup.Value.BackupPath); } catch { }
            string bak = Path.Combine(_confusionTempDir, $"exif_bak_{Guid.NewGuid():N}.jpg");
            File.Copy(targetPath, bak, overwrite: true);
            _lastExifBackup = (targetPath, bak);
            Dispatcher.UIThread.Post(() => RaisePropertyChanged(nameof(CanUndoExif)));
        }
        catch { }
    }

    private void UndoLastExifEdit()
    {
        if (_lastExifBackup == null || !File.Exists(_lastExifBackup.Value.BackupPath))
        {
            _host.ShowToast("没有可撤销的 EXIF 修改记录", isError: true);
            return;
        }
        var (target, bak) = _lastExifBackup.Value;
        try
        {
            File.Copy(bak, target, overwrite: true);
            try { File.Delete(bak); } catch { }
            _lastExifBackup = null;
            RaisePropertyChanged(nameof(CanUndoExif));
            InspectCurrentExif();
            RecordOutputAndToast($"已无损恢复原照片 EXIF：{Path.GetFileName(target)}", target, isSuccess: true);
        }
        catch (Exception ex)
        {
            _host.ShowToast($"撤销失败: {ex.Message}", isError: true);
        }
    }

    private async Task SaveExifLosslessAsync()
    {
        if (CurrentExifItem == null) { _host.ShowToast("请先选择照片", isError: true); return; }
        string path = CurrentExifItem.FilePath;
        await Task.Run(() =>
        {
            CreateExifUndoBackup(path);
            var res = ExifToolEngine.EditJpegExifLossless(path, path, ExifDateTimeOriginal, ExifMake, ExifModel, ExifSoftware);
            Dispatcher.UIThread.Post(() =>
            {
                RecordOutputAndToast(res.Message, path, isError: !res.Success, isSuccess: res.Success);
                if (res.Success) InspectCurrentExif();
            });
        });
    }

    private async Task BatchStripExifAsync(bool onlyGpsLabel)
    {
        if (ExifQueue.Count == 0) { _host.ShowToast("请先添加照片", isError: true); return; }
        var targets = ExifQueue.Select(x => x.FilePath).ToList();
        await _host.RunGlobalTaskAsync(onlyGpsLabel ? "批量清除 GPS / 隐私元数据" : "清空全部 EXIF 元数据", async (report, ct) =>
        {
            int ok = await Task.Run(() =>
            {
                int count = 0;
                for (int i = 0; i < targets.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / targets.Count, $"[{i + 1}/{targets.Count}] {Path.GetFileName(targets[i])}");
                    var res = ExifToolEngine.StripJpegMetadataLossless(targets[i], targets[i]);
                    if (res.Success) count++;
                }
                return count;
            }, ct);
            report(1f, "处理完成");
            Dispatcher.UIThread.Post(() =>
            {
                foreach (var q in ExifQueue)
                {
                    var s = ExifToolEngine.InspectJpeg(q.FilePath);
                    q.HasGps = s.HasGps;
                    q.StatusBadge = s.HasGps ? "含 GPS" : s.HasExif ? "含 EXIF" : "已清空";
                }
                InspectCurrentExif();
            });
            RecordOutputAndToast($"无损隐私清理完成：{ok}/{targets.Count} 张 JPEG 已清除元数据", targets.FirstOrDefault(), isError: ok == 0, isSuccess: ok > 0);
        });
    }

    private async Task CloneExifFromRefAsync()
    {
        if (CurrentExifItem == null) { _host.ShowToast("请先在队列中选中目标照片", isError: true); return; }
        string? refFile = await _host.FilePicker.PickSingleFileAsync("选择参考照片（复制其 EXIF 到当前照片）", null, ["jpg", "jpeg"]);
        if (string.IsNullOrEmpty(refFile)) return;
        CreateExifUndoBackup(CurrentExifItem.FilePath);
        var res = ExifToolEngine.CloneExifFromReference(refFile, CurrentExifItem.FilePath);
        RecordOutputAndToast(res.Message, CurrentExifItem.FilePath, isError: !res.Success, isSuccess: res.Success);
        if (res.Success) InspectCurrentExif();
    }

    private void SyncFileDateFromExif()
    {
        if (CurrentExifItem == null) { _host.ShowToast("请先选择照片", isError: true); return; }
        var res = ExifToolEngine.SyncFileDateFromExif(CurrentExifItem.FilePath);
        RecordOutputAndToast(res.Message, CurrentExifItem.FilePath, isError: !res.Success, isSuccess: res.Success);
        if (res.Success) InspectCurrentExif();
    }

    private void WriteFileDateToExif()
    {
        if (CurrentExifItem == null) { _host.ShowToast("请先选择照片", isError: true); return; }
        CreateExifUndoBackup(CurrentExifItem.FilePath);
        var res = ExifToolEngine.WriteFileDateToExif(CurrentExifItem.FilePath);
        RecordOutputAndToast(res.Message, CurrentExifItem.FilePath, isError: !res.Success, isSuccess: res.Success);
        if (res.Success) InspectCurrentExif();
    }

    // ===================== TOOL 7: BATCH RENAME =====================

    private void AddRenameFiles(IEnumerable<string> paths)
    {
        foreach (string p in paths)
            if (!_renameSourcePaths.Contains(p, StringComparer.OrdinalIgnoreCase))
                _renameSourcePaths.Add(p);
        RebuildRenamePreview();
    }

    private void RebuildRenamePreview()
    {
        var selectedMap = RenamePreview.ToDictionary(r => r.OriginalPath, r => r.IsSelected, StringComparer.OrdinalIgnoreCase);
        int start = int.TryParse(RenameStartText, out int st) ? st : 1;
        int step = int.TryParse(RenameStepText, out int sp) ? Math.Max(1, sp) : 1;
        int pad = int.TryParse(RenamePadText, out int pd) ? Math.Clamp(pd, 1, 8) : 3;

        var opts = new BatchRenameOptions(
            Prefix: RenamePrefix,
            Suffix: RenameSuffix,
            FindText: RenameFind,
            ReplaceText: RenameReplace,
            UseRegex: RenameUseRegex,
            AddNumbering: false,
            StartNumber: start,
            Step: step,
            PaddingDigits: pad,
            NewExtension: RenameNewExt,
            Template: string.IsNullOrWhiteSpace(RenameTemplate) ? "{name}" : RenameTemplate,
            CaseMode: (RenameCaseMode)RenameCaseIndex,
            ApplyToExt: RenameApplyToExt);

        var plan = BatchRenameEngine.BuildPlan(_renameSourcePaths, opts);
        RenamePreview.Clear();
        bool conflict = false;
        foreach (var item in plan)
        {
            if (item.HasConflict) conflict = true;
            bool sel = selectedMap.TryGetValue(item.OriginalPath, out bool prev) ? prev : true;
            RenamePreview.Add(new RenamePreviewRow(item, sel));
        }
        RenameHasConflict = conflict;
        RaisePropertyChanged(nameof(RenameExecuteButtonText));
    }

    private void RunBatchRename()
    {
        var plan = RenamePreview.Where(r => r.IsSelected && r.Changed).Select(r => r.PlanItem).ToList();
        if (plan.Count == 0) { _host.ShowToast("没有需要变更的文件名", isError: true); return; }
        if (plan.Any(p => p.HasConflict)) { _host.ShowToast("存在重名冲突，请先调整命名规则或加入 {num}", isError: true); return; }

        try
        {
            var undo = BatchRenameEngine.ExecutePlan(plan);
            _lastRenameUndo = undo;
            // Refresh source paths to their new locations
            var map = undo.ToDictionary(u => u.NewPath, u => u.OriginalPath, StringComparer.OrdinalIgnoreCase);
            for (int i = 0; i < _renameSourcePaths.Count; i++)
                if (map.TryGetValue(_renameSourcePaths[i], out string? updated))
                    _renameSourcePaths[i] = updated;
            RebuildRenamePreview();
            RaisePropertyChanged(nameof(CanUndoRename));
            RaisePropertyChanged(nameof(RenameUndoButtonText));
            RecordOutputAndToast($"批量重命名完成：已更新 {undo.Count} 项", undo.FirstOrDefault()?.OriginalPath, isSuccess: true);
        }
        catch (Exception ex)
        {
            _host.ShowToast($"重命名失败：{ex.Message}", isError: true);
        }
    }

    private void UndoBatchRename()
    {
        if (_lastRenameUndo.Count == 0) return;
        try
        {
            var reverted = BatchRenameEngine.ExecutePlan(_lastRenameUndo);
            var map = reverted.ToDictionary(u => u.NewPath, u => u.OriginalPath, StringComparer.OrdinalIgnoreCase);
            for (int i = 0; i < _renameSourcePaths.Count; i++)
                if (map.TryGetValue(_renameSourcePaths[i], out string? restored))
                    _renameSourcePaths[i] = restored;
            _lastRenameUndo = [];
            RebuildRenamePreview();
            RaisePropertyChanged(nameof(CanUndoRename));
            RaisePropertyChanged(nameof(RenameUndoButtonText));
            _host.ShowToast($"已撤销 {reverted.Count} 项重命名", isSuccess: true);
        }
        catch (Exception ex)
        {
            _host.ShowToast($"撤销失败：{ex.Message}", isError: true);
        }
    }

    // ===================== TOOL 8: TRUE/FALSE SPLIT & MAGIC DETECT =====================

    private async Task ScanMagicFilesAsync(IReadOnlyList<string> paths)
    {
        if (paths.Count == 0) return;

        // Combine existing scanned files with newly added paths so sibling split volumes in the same folder
        // are analyzed together for accurate 7Z/ZIP/RAR topology reconstruction!
        var combined = MagicRows.Where(r => !r.IsFixed).Select(r => r.FilePath)
            .Concat(paths)
            .Where(File.Exists)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();

        var plans = await Task.Run(() => SplitArchiveBinaryInspector.PlanBatchCorrections(combined));

        var fixedRows = MagicRows.Where(r => r.IsFixed).ToList();
        MagicRows.Clear();
        foreach (var f in fixedRows) MagicRows.Add(f);
        foreach (var plan in plans)
        {
            if (!MagicRows.Any(x => string.Equals(x.FilePath, plan.FilePath, StringComparison.OrdinalIgnoreCase)))
                MagicRows.Add(new MagicFixRow(plan));
        }

        RaisePropertyChanged(nameof(MagicFixSelectedText));
        RaisePropertyChanged(nameof(MagicSummaryText));

        int fixCount = plans.Count(p => p.NeedsFix);
        int falseSplits = plans.Count(p => p.BinaryVerdict == BinarySplitVerdict.StandaloneComplete && p.NeedsFix);
        int trueSplits = plans.Count(p => p.BinaryVerdict is BinarySplitVerdict.TrueMultiVolume or BinarySplitVerdict.ContinuationSlice && p.NeedsFix);
        string msg = fixCount > 0
            ? $"扫描 {plans.Count} 个文件：发现 {fixCount} 项待纠错（伪分卷 {falseSplits} / 真分卷 {trueSplits}）"
            : $"扫描 {plans.Count} 个文件：全部校验正常，未发现错乱后缀或伪分卷";
        _host.ShowToast(msg, isSuccess: true);
    }

    private void FixMagicRows(List<MagicFixRow> rows)
    {
        if (rows.Count == 0) { _host.ShowToast("没有可修复的勾选项目", isError: true); return; }

        var jobs = rows
            .Where(r => !string.IsNullOrWhiteSpace(r.SuggestedName))
            .Select(r => (r.FilePath, r.SuggestedName))
            .ToList();
        var results = SplitArchiveBinaryInspector.ExecutePlannedBatchRenames(jobs);
        var bySource = results.ToDictionary(r => r.OriginalPath, r => r.FinalPath, StringComparer.OrdinalIgnoreCase);

        int ok = 0;
        string? firstFixedPath = null;
        foreach (var row in rows)
        {
            if (bySource.TryGetValue(row.FilePath, out string? finalPath) && !string.IsNullOrWhiteSpace(finalPath))
            {
                row.FilePath = finalPath;
                row.IsFixed = true;
                row.IsSelected = false;
                firstFixedPath ??= finalPath;
                ok++;
            }
        }

        RaisePropertyChanged(nameof(MagicFixSelectedText));
        RaisePropertyChanged(nameof(MagicSummaryText));
        RecordOutputAndToast(
            $"真伪分卷与后缀纠错完成：已修复 {ok}/{rows.Count} 项",
            firstFixedPath,
            isError: ok == 0,
            isSuccess: ok > 0);
    }

    // ===================== TOOL 9: SMART FILE ORGANIZER =====================

    private void PreviewOrganizerPlan()
    {
        OrganizerPlanItems.Clear();
        if (string.IsNullOrWhiteSpace(OrganizerSourceDir) || !Directory.Exists(OrganizerSourceDir))
        {
            OrganizerSummary = "目标文件夹不存在，请重新选择";
            return;
        }
        var plan = FileOrganizerEngine.BuildPlan(OrganizerSourceDir, (FileOrganizerMode)_organizerModeIndex, OrganizerIncludeSubfolders);
        foreach (var item in plan.Take(500)) OrganizerPlanItems.Add(item);
        int cats = plan.Select(p => p.CategoryLabel).Distinct(StringComparer.OrdinalIgnoreCase).Count();
        OrganizerSummary = plan.Count == 0
            ? "未发现需要归类移动的文件（可能已整理完成或目录为空）"
            : $"预演就绪：共 {plan.Count} 个文件将归入 {cats} 个分类子目录（列表中最多预览前 500 项）";
    }

    private async Task ExecuteOrganizerPlanAsync()
    {
        if (string.IsNullOrWhiteSpace(OrganizerSourceDir) || !Directory.Exists(OrganizerSourceDir))
        {
            _host.ShowToast("请先选择有效的目标文件夹", isError: true);
            return;
        }
        var plan = FileOrganizerEngine.BuildPlan(OrganizerSourceDir, (FileOrganizerMode)_organizerModeIndex, OrganizerIncludeSubfolders);
        if (plan.Count == 0) { _host.ShowToast("当前没有待整理的文件", isError: true); return; }

        List<FileOrganizeMoveRecord> undo = [];
        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync("正在智能归类整理文件", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                (undo, res) = FileOrganizerEngine.ExecutePlan(plan, report, ct);
            }, ct);
        });
        if (undo.Count > 0)
        {
            _lastOrganizerUndo = undo;
            RaisePropertyChanged(nameof(CanUndoOrganizer));
            RaisePropertyChanged(nameof(OrganizerUndoText));
        }
        PreviewOrganizerPlan();
        RecordOutputAndToast(res.Message, OrganizerSourceDir, isError: !res.Success, isSuccess: res.Success);
    }

    private void UndoOrganizerMoves()
    {
        if (_lastOrganizerUndo.Count == 0) return;
        var res = FileOrganizerEngine.UndoMoves(_lastOrganizerUndo);
        _lastOrganizerUndo = [];
        RaisePropertyChanged(nameof(CanUndoOrganizer));
        RaisePropertyChanged(nameof(OrganizerUndoText));
        PreviewOrganizerPlan();
        RecordOutputAndToast(res.Message, OrganizerSourceDir, isError: !res.Success, isSuccess: res.Success);
    }

    // ===================== TOOL 10: IMAGE BATCH PROCESSING =====================

    private async Task RunImageBatchAsync()
    {
        var files = ImgBatchFiles.Select(f => f.FullPath).Where(File.Exists).ToList();
        if (files.Count == 0) { _host.ShowToast("请先添加至少一张待处理图片", isError: true); return; }
        int maxDim = int.TryParse(ImgBatchMaxDimText, out int md) && md > 0 ? md : 0;
        var opts = new ImageBatchOptions(
            OutputFormat: ImgBatchFormat,
            Quality: ImgBatchQuality,
            MaxDimensionPx: maxDim,
            ScalePercent: ImgBatchScalePercent,
            NamePrefix: ImgBatchPrefix,
            NameSuffix: ImgBatchSuffix,
            SequentialNumbering: ImgBatchSeqNumbering);

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"图片批量处理 ({files.Count} 张)", async (report, ct) =>
        {
            res = await ImageBatchEngine.ProcessBatchAsync(files, ImgBatchOutputDir, opts, report, ct);
        });
        RecordOutputAndToast(res.Message, res.OutputPath ?? ImgBatchOutputDir, isError: !res.Success, isSuccess: res.Success);
    }

    // ===================== TOOL 11: VIDEO TO ANIMATED GIF / AVIF =====================

    private async Task RunVideoToAnimAsync()
    {
        if (string.IsNullOrWhiteSpace(AnimInputPath) || !File.Exists(AnimInputPath))
        {
            _host.ShowToast("请先选择源视频文件", isError: true);
            return;
        }
        double duration = double.TryParse(AnimDurationText, out double d) && d > 0 ? d : 5.0;
        string stem = SanitizeFileName(Path.GetFileNameWithoutExtension(AnimInputPath));
        string outDir = string.IsNullOrWhiteSpace(AnimOutputDir) ? (Path.GetDirectoryName(AnimInputPath) ?? ".") : AnimOutputDir;
        Directory.CreateDirectory(outDir);
        string outPath = FileOperationsEngine.DeduplicatePath(Path.Combine(outDir, $"{stem}_{AnimFormat}.{AnimFormat}"));
        var opts = new VideoToAnimOptions(
            OutputFormat: AnimFormat,
            StartTime: AnimStartTime,
            DurationSeconds: duration,
            Fps: AnimFps,
            Width: AnimWidth,
            LoopCount: AnimLoopCount,
            AvifCrf: AnimAvifCrf,
            EnableChromaKey: AnimEnableChromaKey,
            ChromaKeyColor: AnimChromaColor);

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"生成动态 {AnimFormat.ToUpperInvariant()}", async (report, ct) =>
        {
            res = await VideoToAnimEngine.ConvertAsync(AnimInputPath, outPath, opts, AppSettingsStore.Current.CustomFfmpegPath, report, ct);
        });
        RecordOutputAndToast(res.Message, res.OutputPath ?? outPath, isError: !res.Success, isSuccess: res.Success);
    }

    // ===================== TOOL 12: PHYSICAL SECURE SHREDDER =====================

    private async Task RunSecureShredAsync()
    {
        var paths = ShredTargets.Select(x => x.FullPath).Where(p => File.Exists(p) || Directory.Exists(p)).ToList();
        if (paths.Count == 0) { _host.ShowToast("请先添加要物理粉碎的文件或文件夹", isError: true); return; }
        if (!ShredConfirmArmed)
        {
            ShredConfirmArmed = true;
            _host.ShowToast("危险操作警告：物理粉碎后无法通过任何数据恢复软件还原！请再次点击红色按钮确认执行", isError: true, durationMs: 5500);
            return;
        }

        ShredConfirmArmed = false;
        var mode = ShredPassModeIndex == 0 ? ShredPassMode.SinglePassRandom : ShredPassMode.ThreePassDoD;
        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"物理安全粉碎 ({paths.Count} 项)", async (report, ct) =>
        {
            res = await SecureShredderEngine.ShredPathsAsync(paths, mode, report, ct);
        });
        ShredTargets.Clear();
        RaisePropertyChanged(nameof(ShredRunButtonText));
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private static string SanitizeFileName(string name)
    {
        var invalid = Path.GetInvalidFileNameChars();
        string cleaned = new string(name.Select(c => invalid.Contains(c) ? '_' : c).ToArray()).Trim();
        return string.IsNullOrEmpty(cleaned) ? "output" : cleaned;
    }
}
