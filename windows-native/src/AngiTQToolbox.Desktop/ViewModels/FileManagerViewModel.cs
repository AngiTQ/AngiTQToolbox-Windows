using Avalonia;
using Avalonia.Platform;
using System.Runtime.InteropServices;
using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Input;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class QuickPlaceItem : ViewModelBase
{
    private static readonly Dictionary<string, Geometry> GeoCache = new(StringComparer.OrdinalIgnoreCase);
    private bool _isActive;

    public string Name { get; init; } = string.Empty;
    public string Path { get; init; } = string.Empty;
    public string IconKey { get; init; } = "folder";

    public bool IsActive
    {
        get => _isActive;
        set => SetProperty(ref _isActive, value);
    }

    public Geometry IconGeometry
    {
        get
        {
            if (GeoCache.TryGetValue(IconKey, out var cached)) return cached;
            string data = IconKey switch
            {
                "desktop" => "M21,14H3V4H21M21,2H3C1.89,2 1,2.89 1,4V16A2,2 0 0,0 3,18H10L8,21V22H16V21L14,18H21A2,2 0 0,0 23,16V4C23,2.89 22.1,2 21,2Z",
                "download" => "M5,20H19V18H5M19,9H15V3H9V9H5L12,16L19,9Z",
                "document" => "M14,2H6A2,2 0 0,0 4,4V20A2,2 0 0,0 6,22H18A2,2 0 0,0 20,20V8L14,2M18,20H6V4H13V9H18V20M8,12H16V14H8V12M8,16H13V18H8V16Z",
                "image" => "M21,19V5C21,3.89 20.1,3 19,3H5A2,2 0 0,0 3,5V19A2,2 0 0,0 5,21H19A2,2 0 0,0 21,19M8.5,13.5L11,16.5L14.5,12L19,18H5L8.5,13.5Z",
                "video" => "M18,4L20,8H17L15,4H13L15,8H12L10,4H8L10,8H7L5,4H4A2,2 0 0,0 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V4H18Z",
                "music" => "M12,3V13.55C11.41,13.21 10.73,13 10,13A4,4 0 0,0 6,17A4,4 0 0,0 10,21A4,4 0 0,0 14,17V7H18V3H12Z",
                "home" => "M10,20V14H14V20H19V12H22L12,3L2,12H5V20H10Z",
                "drive" => "M2,20H22V16H2V20M4,17H6V19H4V17M2,4V8H22V4H2M6,7H4V5H6V7M2,14H22V10H2V14M4,11H6V13H4V11Z",
                "star" => "M12,17.27L18.18,21L16.54,13.97L22,9.24L14.81,8.62L12,2L9.19,8.62L2,9.24L7.45,13.97L5.82,21L12,17.27Z",
                "history" => "M13.5,8H12V13L16.28,15.54L17,14.33L13.5,12.25V8M13,3A9,9 0 0,0 4,12H1L4.96,16.03L9,12H6A7,7 0 0,1 13,5A7,7 0 0,1 20,12A7,7 0 0,1 13,19C11.07,19 9.32,18.21 8.06,16.94L6.64,18.36C8.27,20 10.5,21 13,21A9,9 0 0,0 22,12A9,9 0 0,0 13,3",
                _ => "M10,4H4C2.89,4 2,4.89 2,6V18A2,2 0 0,0 4,20H20A2,2 0 0,0 22,18V8C22,6.89 21.1,6 20,6H12L10,4Z"
            };
            var geo = Geometry.Parse(data);
            GeoCache[IconKey] = geo;
            return geo;
        }
    }

    public IBrush IconBrush => new SolidColorBrush(Color.Parse(IconKey switch
    {
        "desktop" => "#4F46E5",
        "download" => "#10B981",
        "document" => "#2563EB",
        "image" => "#EC4899",
        "video" => "#F59E0B",
        "music" => "#8B5CF6",
        "home" => "#06B6D4",
        "drive" => "#0EA5E9",
        "star" => "#F59E0B",
        "history" => "#14B8A6",
        _ => "#4F46E5"
    }));

    public IBrush IconBgBrush => new SolidColorBrush(Color.Parse(IconKey switch
    {
        "desktop" => "#224F46E5",
        "download" => "#2210B981",
        "document" => "#222563EB",
        "image" => "#22EC4899",
        "video" => "#22F59E0B",
        "music" => "#228B5CF6",
        "home" => "#2206B6D4",
        "drive" => "#220EA5E9",
        "star" => "#22F59E0B",
        "history" => "#2214B8A6",
        _ => "#224F46E5"
    }));
}

public sealed class BreadcrumbItem
{
    public string Label { get; init; } = string.Empty;
    public string FullPath { get; init; } = string.Empty;
    public bool IsLast { get; init; }
}

public sealed class FileEntryItem : ViewModelBase
{
    private bool _isSelected;
    private bool _isRecentViewed;
    private Bitmap? _thumbnail;

    public string FullPath { get; init; } = string.Empty;
    public string Name { get; init; } = string.Empty;
    public string Extension { get; init; } = string.Empty;
    public bool IsDirectory { get; init; }
    public long SizeBytes { get; init; }
    public string SizeText { get; init; } = string.Empty;
    public DateTime LastModified { get; init; }
    public string ModifiedText => LastModified.ToString("yyyy-MM-dd HH:mm");
    public string TypeLabel { get; init; } = string.Empty;
    public string BadgeText { get; init; } = string.Empty;
    public bool HasBadge => !string.IsNullOrEmpty(BadgeText);
    public bool IsArchiveCandidate { get; init; }
    public bool IsApk => Extension is "apk" or "apks" or "xapk" or "apkm";
    public bool IsExe => Extension is "exe" or "msi";
    public bool IsImage => FileDetector.ImageExtensions.Contains(Extension);
    public bool IsVideo => Extension is "mp4" or "mkv" or "mov" or "avi" or "webm" or "flv" or "wmv" or "m4s";
    public bool IsMedia => IsVideo || Extension is "mp3" or "flac" or "wav" or "aac" or "ogg" or "m4a";

    public bool IsSelected
    {
        get => _isSelected;
        set => SetProperty(ref _isSelected, value);
    }

    private string _customRecentBadge = string.Empty;
    public string CustomRecentBadge
    {
        get => _customRecentBadge;
        set
        {
            if (SetProperty(ref _customRecentBadge, value))
                RaisePropertyChanged(nameof(RecentBadgeText));
        }
    }
    public string RecentBadgeText => !string.IsNullOrEmpty(_customRecentBadge)
        ? _customRecentBadge
        : (IsDirectory ? "刚退出" : "刚查看");

    public bool IsRecentViewed
    {
        get => _isRecentViewed;
        set => SetProperty(ref _isRecentViewed, value);
    }

    public Bitmap? Thumbnail
    {
        get => _thumbnail;
        set
        {
            var prev = _thumbnail;
            if (SetProperty(ref _thumbnail, value) && !ReferenceEquals(prev, value))
                try { prev?.Dispose(); } catch { }
        }
    }

    public void DisposeThumbnail()
    {
        Thumbnail = null;
    }
}

public sealed class RecentFileRecord
{
    public string FullPath { get; init; } = string.Empty;
    public string FileName => Path.GetFileName(FullPath);
    public string ParentDir => Path.GetDirectoryName(FullPath) ?? string.Empty;
    public string ViewedTime { get; init; } = DateTime.Now.ToString("HH:mm:ss");
}

public sealed class ArchivePreviewRow : ViewModelBase
{
    private bool _isSelected;
    public ArchiveEntryInfo Entry { get; }
    public ArchivePreviewRow(ArchiveEntryInfo entry) => Entry = entry;
    public string Name => Entry.Name;
    public ulong Size => Entry.Size;
    public bool IsDirectory => Entry.IsDirectory;
    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
}

public sealed class FileManagerViewModel : ViewModelBase
{
    public static string FormatBytes(long bytes) => FileOperationsEngine.FormatSize(bytes);

    private readonly MainWindowViewModel _host;
    private string _currentPath = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
    private string _pathInput = string.Empty;
    private bool _isEditingPath;
    private string _searchQuery = string.Empty;
    private int _sortModeIndex;
    private bool _sortAscending = true;
    private bool _isGridView;
    private bool _showHidden;
    private bool _isLoading;
    private string _statusSummary = string.Empty;
    private int _selectedCount;
    private int _selectedArchiveCount;
    private string? _lastAnchorPath;
    private string? _recentViewedPath;
    private string? _pendingScrollPath;
    private List<FileEntryItem> _allEntries = [];
    private CancellationTokenSource? _thumbCts;

    private readonly Stack<string> _backHistory = new();
    private readonly Stack<(string Source, string Dest)> _undoRenameStack = new();

    private List<string> _clipboardPaths = [];
    private bool _clipboardIsCut;

    // 1. Compress modal (Exact v2.0.11: ALL 10 formats + 7z Method/Dict + ZIP Enc + Smart Split presets)
    private bool _isCompressModalOpen;
    private string _compressArchiveName = "Archive";
    private string _compressFormat = "zip";
    private int _compressLevel = 5;
    private string _compressZipEnc = "AES256";
    private string _compress7zMethod = "LZMA2";
    private int _compress7zDictMb = 0; // 0 = Auto
    private string _compressPassword = string.Empty;
    private bool _compressShowPassword;
    private bool _compressRememberPassword = true;
    private bool _compressSolid = true;
    private bool _compressEnableSplit;
    private string _compressSplitValue = "100";
    private string _compressSplitUnit = "MB"; // KB, MB, GB
    private bool _compressZipNumberedSplit = true;

    // 2. Batch Compress modal
    private bool _isBatchCompressModalOpen;
    private int _batchCompressFormatIndex;
    private bool _batchCompressSeparate;
    private string _batchCompressMergedName = DateTime.Now.ToString("yyyyMMdd");
    private string _batchCompressPassword = string.Empty;
    private bool _batchCompressRememberPassword = true;

    // 3. Single Extract modal (Subfolder + Nested + SmartUnwrap ALWAYS ON; AutoPasswordBook defaults OFF per user choice)
    private bool _isExtractModalOpen;
    private string _extractTargetArchive = string.Empty;
    private string _extractDestDir = string.Empty;
    private string _extractPassword = string.Empty;
    private bool _extractAutoPasswordBook;
    private bool _extractDeleteSource = AppSettingsStore.Current.DeleteSourceAfterExtract;
    private int _extractCodePageIndex;
    private bool _batchExtractAutoPasswordBook;
    private bool _batchExtractDeleteSource;
    private string _pendingHighlightBadge = string.Empty;

    // 4. Smart Batch Extract modal + live CircularProgress + Interactive Recovery
    private bool _isBatchExtractConfigOpen;
    private int _batchExtractTargetCount;
    private bool _batchExtractToSameFolder; // false = separate folders (default), true = same folder (yyyy-MM-dd)
    private string _batchExtractPassword = string.Empty;
    private bool _isBatchExtractRunning;
    private double _batchExtractProgress;
    private string _batchExtractCurrentFile = string.Empty;
    private string _batchExtractCounterText = string.Empty;
    private string _batchExtractEtaText = string.Empty;
    private CancellationTokenSource? _batchExtractCts;
    private List<string> _pendingBatchArchives = [];

    private bool _isBatchRecoveryOpen;
    private string _batchRecoveryFileName = string.Empty;
    private string _batchRecoveryError = string.Empty;
    private string _batchRecoveryPassword = string.Empty;
    private bool _batchRecoveryApplyToAll = true;
    private TaskCompletionSource<(string Action, string Password, bool ApplyAll)>? _batchRecoveryTcs;

    // 5A. Decompress Target Conflict modal (100% Android FileManager.kt parity)
    private bool _isConflictModalOpen;
    private string _conflictTitle = "解压目标同名冲突";
    private string _conflictTargetDirName = string.Empty;
    private string _conflictTargetDirPath = string.Empty;
    private string _conflictTotalCountText = string.Empty;
    private string _conflictMoreCountText = string.Empty;
    private bool _conflictHasMoreItems;
    private string _conflictExampleCopyName = "文件 - 副本.txt";
    private TaskCompletionSource<ConflictStrategy?>? _conflictTcs;

    // 5B. Paste / Cut / Drag-Drop Conflict modal (100% Android FileManagerConflictDialog.kt parity)
    private sealed record PasteConflictResolution(string Action, string? CustomName, bool ApplyAll);
    private bool _isPasteConflictOpen;
    private string _pasteConflictHeader = "同名文件冲突";
    private string _pasteConflictSrcBadge = "源文件（复制）";
    private string _pasteConflictSrcPath = string.Empty;
    private string _pasteConflictSrcName = string.Empty;
    private string _pasteConflictSrcSize = string.Empty;
    private string _pasteConflictSrcTime = string.Empty;
    private string _pasteConflictSrcIcon = "📄";
    private Bitmap? _pasteConflictSrcThumb;
    private string _pasteConflictDestPath = string.Empty;
    private string _pasteConflictDestName = string.Empty;
    private string _pasteConflictDestSize = string.Empty;
    private string _pasteConflictDestTime = string.Empty;
    private string _pasteConflictDestIcon = "📄";
    private Bitmap? _pasteConflictDestThumb;
    private string _pasteConflictCompareSummary = string.Empty;
    private bool _pasteConflictHasCompareSummary;
    private bool _pasteConflictTypeMismatch;
    private bool _pasteConflictIsSamePath;
    private string _pasteConflictCustomName = string.Empty;
    private string _pasteConflictAutoName = string.Empty;
    private string _pasteConflictErrorText = string.Empty;
    private bool _pasteConflictApplyAll;
    private int _pasteConflictRemainingCount;
    private string _pasteConflictDestDir = string.Empty;
    private TaskCompletionSource<PasteConflictResolution?>? _pasteConflictTcs;

    // 6. Searchable Archive Preview modal
    private bool _isPreviewModalOpen;
    private string? _previewArchivePath;
    private string _previewArchiveTitle = string.Empty;
    private string _previewStatus = string.Empty;
    private string _previewFilter = string.Empty;
    private List<ArchivePreviewRow> _allPreviewEntries = [];

    // 7. Built-in Image Viewer Dialog (with Prev/Next + Zoom + Exit highlight & scroll!)
    private bool _isImageViewerOpen;
    private List<string> _viewerImagePaths = [];
    private int _viewerImageIndex;
    private Bitmap? _viewerImageBitmap;

    // Modified-extension / disguised format open prompt (Android parity)
    private bool _isExtMismatchModalOpen;
    private string _extMismatchSourcePath = string.Empty;
    private string _extMismatchFileName = string.Empty;
    private string _extMismatchTitle = string.Empty;
    private string _extMismatchDetectedFormat = string.Empty;
    private string _extMismatchReason = string.Empty;
    private string _extMismatchSuggestedName = string.Empty;
    private string _extMismatchRealExt = string.Empty;
    private bool _extMismatchRealIsArchive;
    private List<SmartCorrectionItem> _extMismatchPlans = [];
    private string _viewerImageTitle = string.Empty;
    private string _viewerImageMeta = string.Empty;
    private double _viewerZoom = 1.0;

    // 8. Large Text / Hex 16-进制 Viewer Dialog (with Exit highlight & scroll!)
    private bool _isHexModalOpen;
    private string _hexFilePath = string.Empty;
    private string _hexFileTitle = string.Empty;
    private bool _hexIsTextMode = true;
    private string _hexContent = string.Empty;
    private string _hexEncoding = "UTF-8";
    private int _hexPageIndex;
    private int _hexTotalPages = 1;
    private string _hexPageSummary = "第 1 / 1 页";
    private string _hexSearchKeyword = string.Empty;
    private string _hexSearchStatus = string.Empty;
    private bool _hexIsEditMode;
    private bool _hexCanEdit;

    // 9. Properties & SHA-256 Dialog
    private bool _isPropsModalOpen;
    private string _propsFilePath = string.Empty;
    private string _propsTitle = string.Empty;
    private string _propsBody = string.Empty;
    private string _propsSha256 = string.Empty;

    // 10. Binary Correction Preview Dialog
    private bool _isCorrectionModalOpen;

    // 11. Recent Files Dialog
    private bool _isRecentModalOpen;

    // 12. Prompt Dialog (New Folder / Rename)
    private bool _isPromptModalOpen;
    private string _promptTitle = string.Empty;
    private string _promptValue = string.Empty;
    private Action<string>? _promptOnConfirm;

    public event Action<FileEntryItem>? ScrollToItemRequested;
    public event Action? ScrollToTopRequested;

    public FileManagerViewModel(MainWindowViewModel host, string? initialPathArg)
    {
        _host = host;
        _showHidden = AppSettingsStore.Current.ShowHidden;
        _isGridView = AppSettingsStore.Current.IsGridView;
        _sortModeIndex = Math.Clamp(AppSettingsStore.Current.SortModeIndex, 0, SortModes.Length - 1);
        _sortAscending = AppSettingsStore.Current.SortAscending;

        QuickPlaces = new ObservableCollection<QuickPlaceItem>();
        Drives = new ObservableCollection<QuickPlaceItem>();
        Favorites = new ObservableCollection<QuickPlaceItem>();
        Breadcrumbs = new ObservableCollection<BreadcrumbItem>();
        VisibleEntries = new BulkObservableCollection<FileEntryItem>();
        PreviewEntries = new ObservableCollection<ArchivePreviewRow>();
        CorrectionItems = new ObservableCollection<BinaryCorrectionPlanItem>();
        ConflictSampleItems = new ObservableCollection<string>();
        RecentFiles = new ObservableCollection<RecentFileRecord>();

        NavigateToCommand = new RelayCommand(p => { if (p is string path) NavigateTo(path, pushHistory: true); });
        NavigateBackCommand = new RelayCommand(NavigateBack);
        NavigateUpCommand = new RelayCommand(NavigateUp);
        GoToPathInputCommand = new RelayCommand(() => { IsEditingPath = false; NavigateTo(PathInput, pushHistory: true); });
        ToggleEditPathCommand = new RelayCommand(() => { IsEditingPath = !IsEditingPath; PathInput = CurrentPath; });
        ClearSearchCommand = new RelayCommand(() => SearchQuery = string.Empty);
        RefreshCommand = new RelayCommand(() => { RefreshDrives(); LoadDirectoryAsync(CurrentPath); });
        ToggleViewModeCommand = new RelayCommand(() => IsGridView = !IsGridView);
        ToggleSortDirectionCommand = new RelayCommand(() => { SortAscending = !SortAscending; });
        SelectSortModeCommand = new RelayCommand(p => { if (p is string s && int.TryParse(s, out int idx)) SortModeIndex = idx; });
        ToggleShowHiddenCommand = new RelayCommand(() => ShowHidden = !ShowHidden);
        ToggleSelectAllCommand = new RelayCommand(ToggleSelectAll);
        InvertSelectionCommand = new RelayCommand(InvertSelection);
        SelectAllCommand = new RelayCommand(SelectAll);
        ClearSelectionCommand = new RelayCommand(ClearSelection);
        ToggleFavoriteCommand = new RelayCommand(ToggleCurrentFavorite);
        UndoLastCommand = new RelayCommand(UndoLastAction);
        OpenCurrentInExplorerCommand = new RelayCommand(() => FileOperationsEngine.RevealInExplorer(CurrentPath));
        OpenRecentModalCommand = new RelayCommand(() => IsRecentModalOpen = true);
        CloseRecentModalCommand = new RelayCommand(() => IsRecentModalOpen = false);
        LocateRecentFileCommand = new RelayCommand(p =>
        {
            if (p is string filePath && File.Exists(filePath))
            {
                IsRecentModalOpen = false;
                string? dir = Path.GetDirectoryName(filePath);
                if (!string.IsNullOrEmpty(dir)) NavigateTo(dir, pushHistory: true);
                MarkRecentlyViewedAndScroll(filePath);
            }
        });

        NewFolderCommand = new RelayCommand(OpenNewFolderPrompt);
        RenameSelectedCommand = new RelayCommand(OpenRenamePrompt);
        CopySelectedCommand = new RelayCommand(() => StageClipboard(isCut: false));
        CutSelectedCommand = new RelayCommand(() => StageClipboard(isCut: true));
        PasteCommand = new AsyncRelayCommand(PasteClipboardAsync);
        DeleteSelectedCommand = new AsyncRelayCommand(() => DeleteSelectedAsync(permanent: false));
        PermanentDeleteSelectedCommand = new AsyncRelayCommand(() => DeleteSelectedAsync(permanent: true));

        // Compress modal commands
        OpenCompressModalCommand = new RelayCommand(OpenCompressModal);
        SelectCompressFormatCommand = new RelayCommand(p => { if (p is string f) CompressFormat = f; });
        SelectCompressLevelCommand = new RelayCommand(p => { if (p is string s && int.TryParse(s, out int lv)) CompressLevel = lv; });
        SelectCompressZipEncCommand = new RelayCommand(p => { if (p is string enc) CompressZipEnc = enc; });
        SelectCompress7zMethodCommand = new RelayCommand(p => { if (p is string m) Compress7zMethod = m; });
        SelectCompress7zDictCommand = new RelayCommand(p => { if (p is string s && int.TryParse(s, out int mb)) Compress7zDictMb = mb; });
        ToggleCompressShowPwdCommand = new RelayCommand(() => CompressShowPassword = !CompressShowPassword);
        ApplySplitPresetCommand = new RelayCommand(p =>
        {
            if (p is string preset)
            {
                var parts = preset.Split(':');
                if (parts.Length == 2)
                {
                    CompressSplitValue = parts[0];
                    CompressSplitUnit = parts[1];
                }
            }
        });
        SelectSplitUnitCommand = new RelayCommand(p => { if (p is string u) CompressSplitUnit = u; });
        ConfirmCompressCommand = new AsyncRelayCommand(ExecuteCompressAsync);
        CloseCompressModalCommand = new RelayCommand(() => IsCompressModalOpen = false);

        OpenBatchCompressModalCommand = new RelayCommand(OpenBatchCompressModal);
        ConfirmBatchCompressCommand = new AsyncRelayCommand(ExecuteBatchCompressAsync);
        CloseBatchCompressModalCommand = new RelayCommand(() => IsBatchCompressModalOpen = false);

        OpenExtractModalCommand = new RelayCommand(OpenExtractModalForSelected);
        PickExtractDestDirCommand = new AsyncRelayCommand(async () =>
        {
            string? picked = await _host.FilePicker.PickDirectoryAsync("选择解压目标目录", ExtractDestDir);
            if (!string.IsNullOrEmpty(picked)) ExtractDestDir = picked;
        });
        ConfirmExtractCommand = new AsyncRelayCommand(ExecuteExtractAsync);
        CloseExtractModalCommand = new RelayCommand(() => IsExtractModalOpen = false);

        OpenBatchExtractModalCommand = new RelayCommand(OpenBatchExtractConfig);
        StartBatchExtractCommand = new AsyncRelayCommand(ExecuteSmartBatchExtractAsync);
        CloseBatchExtractModalCommand = new RelayCommand(() => IsBatchExtractConfigOpen = false);
        CancelBatchExtractCommand = new RelayCommand(() => _batchExtractCts?.Cancel());

        BatchRecoveryRetryCommand = new RelayCommand(() => ResolveBatchRecovery("retry"));
        BatchRecoverySkipCommand = new RelayCommand(() => ResolveBatchRecovery("skip"));
        BatchRecoveryAbortCommand = new RelayCommand(() => ResolveBatchRecovery("abort"));

        ResolveConflictOverwriteCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Overwrite));
        ResolveConflictRenameCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Rename));
        ResolveConflictSkipCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Skip));
        CancelConflictCommand = new RelayCommand(() => ResolveConflict(null));

        PasteConflictPreviewSrcCommand = new RelayCommand(() => PreviewConflictFile(_pasteConflictSrcPath));
        PasteConflictPreviewDestCommand = new RelayCommand(() => PreviewConflictFile(_pasteConflictDestPath));
        PasteConflictResetCopyNameCommand = new RelayCommand(() => { PasteConflictCustomName = _pasteConflictAutoName; PasteConflictErrorText = string.Empty; });
        PasteConflictRenameSaveCommand = new RelayCommand(ExecutePasteConflictRenameSave);
        PasteConflictReplaceCommand = new RelayCommand(ExecutePasteConflictReplace);
        PasteConflictSkipCommand = new RelayCommand(() => ResolvePasteConflict(new PasteConflictResolution("skip", null, PasteConflictApplyAll)));
        PasteConflictCancelCommand = new RelayCommand(() => ResolvePasteConflict(null));

        PreviewSelectedArchiveCommand = new AsyncRelayCommand(PreviewSelectedArchiveAsync);
        ClosePreviewModalCommand = new RelayCommand(() =>
        {
            string? viewed = _previewArchivePath;
            IsPreviewModalOpen = false;
            if (!string.IsNullOrEmpty(viewed)) MarkRecentlyViewedAndScroll(viewed);
        });

        ScanBinaryCorrectionsCommand = new AsyncRelayCommand(ScanBinaryCorrectionsAsync);
        ExecuteBinaryCorrectionsCommand = new AsyncRelayCommand(ExecuteBinaryCorrectionsAsync);
        CloseCorrectionModalCommand = new RelayCommand(() => IsCorrectionModalOpen = false);

        // Built-in Image Viewer commands
        ImageViewerPrevCommand = new RelayCommand(() => StepImageViewer(-1));
        ImageViewerNextCommand = new RelayCommand(() => StepImageViewer(1));
        ImageViewerZoomInCommand = new RelayCommand(() => ViewerZoom = Math.Min(4.0, ViewerZoom + 0.25));
        ImageViewerZoomOutCommand = new RelayCommand(() => ViewerZoom = Math.Max(0.25, ViewerZoom - 0.25));
        ImageViewerResetZoomCommand = new RelayCommand(() => ViewerZoom = 1.0);
        ImageViewerOpenExternalCommand = new RelayCommand(() =>
        {
            if (_viewerImageIndex >= 0 && _viewerImageIndex < _viewerImagePaths.Count)
                OpenExternal(_viewerImagePaths[_viewerImageIndex]);
        });
        CloseImageViewerCommand = new RelayCommand(CloseImageViewer);
        ExtMismatchRenameAndOpenCommand = new RelayCommand(ExecuteExtMismatchRenameAndOpen);
        ExtMismatchOpenByRealFormatCommand = new RelayCommand(ExecuteExtMismatchOpenByRealFormat);
        ExtMismatchOpenOriginalCommand = new RelayCommand(ExecuteExtMismatchOpenOriginal);
        CloseExtMismatchModalCommand = new RelayCommand(() => IsExtMismatchModalOpen = false);

        DetectMagicSelectedCommand = new AsyncRelayCommand(DetectMagicSelectedAsync);
        PreviewSelectAllCommand = new RelayCommand(ToggleSelectAllPreviewEntries);
        ExtractSelectedPreviewEntriesCommand = new AsyncRelayCommand(ExtractSelectedPreviewEntriesAsync);

        OpenHexViewerCommand = new RelayCommand(OpenHexViewerForSelected);
        ToggleHexModeCommand = new RelayCommand(() => { HexIsTextMode = !HexIsTextMode; _hexPageIndex = 0; HexIsEditMode = false; LoadHexOrTextContent(); });
        HexPrevPageCommand = new RelayCommand(() => { if (_hexPageIndex > 0) { _hexPageIndex--; LoadHexOrTextContent(); } });
        HexNextPageCommand = new RelayCommand(() => { if (_hexPageIndex + 1 < _hexTotalPages) { _hexPageIndex++; LoadHexOrTextContent(); } });
        SearchInHexFileCommand = new AsyncRelayCommand(SearchInHexFileAsync);
        ToggleHexEditModeCommand = new RelayCommand(ToggleHexEditMode);
        SaveHexTextCommand = new RelayCommand(SaveHexTextFile);
        CloseHexModalCommand = new RelayCommand(CloseHexViewer);

        OpenPropertiesCommand = new AsyncRelayCommand(OpenPropertiesForSelectedAsync);
        ClosePropsModalCommand = new RelayCommand(ClosePropertiesModal);

        RevealSelectedInExplorerCommand = new RelayCommand(() =>
        {
            var sel = GetSelectedItems();
            if (sel.Count > 0) FileOperationsEngine.RevealInExplorer(sel[0].FullPath);
        });
        OpenWithSystemDefaultCommand = new RelayCommand(() =>
        {
            var sel = GetSelectedItems();
            if (sel.Count > 0) OpenExternal(sel[0].FullPath);
        });
        SendSelectedToToolCommand = new RelayCommand(p =>
        {
            var sel = GetSelectedItems();
            if (p is string toolId && sel.Count > 0)
            {
                if (toolId == "apk") _host.AnalyzeApkInAppManager(sel[0].FullPath);
                else _host.SendFilesToTool(toolId, sel.Select(x => x.FullPath).ToList());
            }
        });
        ConfirmPromptCommand = new RelayCommand(() =>
        {
            var cb = _promptOnConfirm;
            string val = PromptValue.Trim();
            IsPromptModalOpen = false;
            if (!string.IsNullOrEmpty(val)) cb?.Invoke(val);
        });
        CancelPromptCommand = new RelayCommand(() => IsPromptModalOpen = false);

        UseCommonPasswordForExtractCommand = new RelayCommand(p => { if (p is string pwd) ExtractPassword = pwd; });
        UseCommonPasswordForBatchExtractCommand = new RelayCommand(p => { if (p is string pwd) BatchExtractPassword = pwd; });

        InitializeSidebar();

        // Always start in Quick Access -> Desktop (桌面) on cold launch (unless launched with a CLI path)
        string desktopDir = Environment.GetFolderPath(Environment.SpecialFolder.Desktop);
        if (string.IsNullOrWhiteSpace(desktopDir) || !Directory.Exists(desktopDir))
            desktopDir = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
        string startDir = (!string.IsNullOrWhiteSpace(desktopDir) && Directory.Exists(desktopDir))
            ? desktopDir
            : Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        string? autoExtractArchive = null;
        if (!string.IsNullOrWhiteSpace(initialPathArg))
        {
            if (Directory.Exists(initialPathArg)) startDir = initialPathArg;
            else if (File.Exists(initialPathArg))
            {
                startDir = Path.GetDirectoryName(initialPathArg) ?? startDir;
                if (FileDetector.InspectFile(initialPathArg).IsArchive) autoExtractArchive = initialPathArg;
            }
        }

        NavigateTo(startDir, pushHistory: false);
        if (autoExtractArchive != null) OpenExtractModal(autoExtractArchive);
    }

    public ObservableCollection<QuickPlaceItem> QuickPlaces { get; }
    public ObservableCollection<QuickPlaceItem> Drives { get; }
    public ObservableCollection<QuickPlaceItem> Favorites { get; }
    public ObservableCollection<BreadcrumbItem> Breadcrumbs { get; }
    public BulkObservableCollection<FileEntryItem> VisibleEntries { get; }
    public ObservableCollection<ArchivePreviewRow> PreviewEntries { get; }
    public ObservableCollection<BinaryCorrectionPlanItem> CorrectionItems { get; }
    public ObservableCollection<string> ConflictSampleItems { get; }
    public ObservableCollection<RecentFileRecord> RecentFiles { get; }
    public ObservableCollection<string> CommonPasswords => _host.CommonPasswords;

    public static string[] BatchCompressFormats { get; } =
    [
        "ZIP 归档 (.zip)",
        "7Z 归档 (.7z)",
        "TAR 归档 (.tar)",
        "TAR.GZ 归档 (.tar.gz)",
        "TAR.BZ2 归档 (.tar.bz2)",
        "TAR.XZ 归档 (.tar.xz)",
        "GZIP 流 (.gz)",
        "BZIP2 流 (.bz2)",
        "XZ 流 (.xz)",
        "WIM 映像 (.wim)"
    ];
    private static readonly string[] BatchCompressFormatKeys =
        ["zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"];
    public static string[] SortModes { get; } = ["按名称", "按大小", "按修改时间", "按类型"];
    public static string[] CodePageOptions { get; } = ["自动检测 (UTF-8 / 系统)", "简体中文 GBK (CP936)", "日语 Shift-JIS (CP932)", "韩语 EUC-KR (CP949)", "繁体中文 Big5 (CP950)"];

    public ICommand NavigateToCommand { get; }
    public ICommand NavigateBackCommand { get; }
    public ICommand NavigateUpCommand { get; }
    public ICommand GoToPathInputCommand { get; }
    public ICommand ToggleEditPathCommand { get; }
    public ICommand ClearSearchCommand { get; }
    public ICommand RefreshCommand { get; }
    public ICommand ToggleViewModeCommand { get; }
    public ICommand ToggleSortDirectionCommand { get; }
    public ICommand SelectSortModeCommand { get; }
    public ICommand ToggleShowHiddenCommand { get; }
    public ICommand ToggleSelectAllCommand { get; }
    public ICommand InvertSelectionCommand { get; }
    public ICommand SelectAllCommand { get; }
    public ICommand ClearSelectionCommand { get; }
    public ICommand ToggleFavoriteCommand { get; }
    public ICommand UndoLastCommand { get; }
    public ICommand OpenCurrentInExplorerCommand { get; }
    public ICommand OpenRecentModalCommand { get; }
    public ICommand CloseRecentModalCommand { get; }
    public ICommand LocateRecentFileCommand { get; }
    public ICommand NewFolderCommand { get; }
    public ICommand RenameSelectedCommand { get; }
    public ICommand CopySelectedCommand { get; }
    public ICommand CutSelectedCommand { get; }
    public ICommand PasteCommand { get; }
    public ICommand DeleteSelectedCommand { get; }
    public ICommand PermanentDeleteSelectedCommand { get; }
    public ICommand OpenCompressModalCommand { get; }
    public ICommand SelectCompressFormatCommand { get; }
    public ICommand SelectCompressLevelCommand { get; }
    public ICommand SelectCompressZipEncCommand { get; }
    public ICommand SelectCompress7zMethodCommand { get; }
    public ICommand SelectCompress7zDictCommand { get; }
    public ICommand ToggleCompressShowPwdCommand { get; }
    public ICommand ApplySplitPresetCommand { get; }
    public ICommand SelectSplitUnitCommand { get; }
    public ICommand ConfirmCompressCommand { get; }
    public ICommand CloseCompressModalCommand { get; }
    public ICommand OpenBatchCompressModalCommand { get; }
    public ICommand ConfirmBatchCompressCommand { get; }
    public ICommand CloseBatchCompressModalCommand { get; }
    public ICommand OpenExtractModalCommand { get; }
    public ICommand PickExtractDestDirCommand { get; }
    public ICommand ConfirmExtractCommand { get; }
    public ICommand CloseExtractModalCommand { get; }
    public ICommand OpenBatchExtractModalCommand { get; }
    public ICommand StartBatchExtractCommand { get; }
    public ICommand CloseBatchExtractModalCommand { get; }
    public ICommand CancelBatchExtractCommand { get; }
    public ICommand BatchRecoveryRetryCommand { get; }
    public ICommand BatchRecoverySkipCommand { get; }
    public ICommand BatchRecoveryAbortCommand { get; }
    public ICommand ResolveConflictOverwriteCommand { get; }
    public ICommand ResolveConflictRenameCommand { get; }
    public ICommand ResolveConflictSkipCommand { get; }
    public ICommand CancelConflictCommand { get; }
    public ICommand PasteConflictPreviewSrcCommand { get; }
    public ICommand PasteConflictPreviewDestCommand { get; }
    public ICommand PasteConflictResetCopyNameCommand { get; }
    public ICommand PasteConflictRenameSaveCommand { get; }
    public ICommand PasteConflictReplaceCommand { get; }
    public ICommand PasteConflictSkipCommand { get; }
    public ICommand PasteConflictCancelCommand { get; }
    public ICommand PreviewSelectedArchiveCommand { get; }
    public ICommand ClosePreviewModalCommand { get; }
    public ICommand ScanBinaryCorrectionsCommand { get; }
    public ICommand ExecuteBinaryCorrectionsCommand { get; }
    public ICommand CloseCorrectionModalCommand { get; }
    public ICommand ImageViewerPrevCommand { get; }
    public ICommand ImageViewerNextCommand { get; }
    public ICommand ImageViewerZoomInCommand { get; }
    public ICommand ImageViewerZoomOutCommand { get; }
    public ICommand ImageViewerResetZoomCommand { get; }
    public ICommand ImageViewerOpenExternalCommand { get; }
    public ICommand CloseImageViewerCommand { get; }
    public ICommand ExtMismatchRenameAndOpenCommand { get; }
    public ICommand ExtMismatchOpenByRealFormatCommand { get; }
    public ICommand ExtMismatchOpenOriginalCommand { get; }
    public ICommand CloseExtMismatchModalCommand { get; }
    public ICommand DetectMagicSelectedCommand { get; }
    public ICommand PreviewSelectAllCommand { get; }
    public ICommand ExtractSelectedPreviewEntriesCommand { get; }
    public ICommand OpenHexViewerCommand { get; }
    public ICommand ToggleHexModeCommand { get; }
    public ICommand HexPrevPageCommand { get; }
    public ICommand HexNextPageCommand { get; }
    public ICommand SearchInHexFileCommand { get; }
    public ICommand ToggleHexEditModeCommand { get; }
    public ICommand SaveHexTextCommand { get; }
    public ICommand CloseHexModalCommand { get; }
    public ICommand OpenPropertiesCommand { get; }
    public ICommand ClosePropsModalCommand { get; }
    public ICommand RevealSelectedInExplorerCommand { get; }
    public ICommand OpenWithSystemDefaultCommand { get; }
    public ICommand SendSelectedToToolCommand { get; }
    public ICommand ConfirmPromptCommand { get; }
    public ICommand CancelPromptCommand { get; }
    public ICommand UseCommonPasswordForExtractCommand { get; }
    public ICommand UseCommonPasswordForBatchExtractCommand { get; }

    public string CurrentPath { get => _currentPath; private set { if (SetProperty(ref _currentPath, value)) RaisePropertyChanged(nameof(IsCurrentFavorite)); } }
    public string PathInput { get => _pathInput; set => SetProperty(ref _pathInput, value); }
    public bool IsEditingPath { get => _isEditingPath; set => SetProperty(ref _isEditingPath, value); }
    public bool IsCurrentFavorite => AppSettingsStore.Current.Favorites.Any(f => f.Equals(_currentPath, StringComparison.OrdinalIgnoreCase));
    public bool CanNavigateBack => _backHistory.Count > 0;
    public bool CanUndo => _undoRenameStack.Count > 0;

    public string SearchQuery
    {
        get => _searchQuery;
        set
        {
            if (SetProperty(ref _searchQuery, value))
            {
                RaisePropertyChanged(nameof(HasSearchQuery));
                ApplyFilterAndSort();
            }
        }
    }
    public bool HasSearchQuery => !string.IsNullOrEmpty(_searchQuery);

    public int SortModeIndex
    {
        get => _sortModeIndex;
        set
        {
            if (SetProperty(ref _sortModeIndex, value))
            {
                AppSettingsStore.Update(st => st.SortModeIndex = value);
                RaisePropertyChanged(nameof(SortButtonLabel));
                ApplyFilterAndSort();
            }
        }
    }

    public bool SortAscending
    {
        get => _sortAscending;
        set
        {
            if (SetProperty(ref _sortAscending, value))
            {
                AppSettingsStore.Update(st => st.SortAscending = value);
                RaisePropertyChanged(nameof(SortButtonLabel));
                ApplyFilterAndSort();
            }
        }
    }

    public string SortButtonLabel => $"{SortModes[Math.Clamp(_sortModeIndex, 0, SortModes.Length - 1)]} {(_sortAscending ? "↑" : "↓")}";

    public bool IsGridView
    {
        get => _isGridView;
        set
        {
            if (SetProperty(ref _isGridView, value))
            {
                AppSettingsStore.Update(st => st.IsGridView = value);
                RaisePropertyChanged(nameof(IsListView));
                RaisePropertyChanged(nameof(ViewToggleLabel));
            }
        }
    }
    public bool IsListView => !_isGridView;
    public string ViewToggleLabel => _isGridView ? "列表" : "网格";

    public bool ShowHidden
    {
        get => _showHidden;
        set
        {
            if (SetProperty(ref _showHidden, value))
            {
                AppSettingsStore.Update(s => s.ShowHidden = value);
                LoadDirectoryAsync(CurrentPath);
            }
        }
    }

    public bool IsLoading { get => _isLoading; private set => SetProperty(ref _isLoading, value); }
    public string StatusSummary { get => _statusSummary; private set => SetProperty(ref _statusSummary, value); }
    public int SelectedCount
    {
        get => _selectedCount;
        private set
        {
            if (SetProperty(ref _selectedCount, value))
            {
                RaisePropertyChanged(nameof(HasSelection));
                RaisePropertyChanged(nameof(IsAllSelected));
                RaisePropertyChanged(nameof(SelectionHeaderText));
            }
        }
    }
    public bool HasSelection => _selectedCount > 0;
    public bool? IsAllSelected
    {
        get
        {
            if (VisibleEntries.Count == 0 || _selectedCount == 0) return false;
            if (_selectedCount >= VisibleEntries.Count) return true;
            return null;
        }
    }
    public string SelectionHeaderText => _selectedCount > 0
        ? $"已选 {_selectedCount} / 共 {VisibleEntries.Count} 项"
        : $"全选（共 {VisibleEntries.Count} 项）";

    public int SelectedArchiveCount
    {
        get => _selectedArchiveCount;
        private set { if (SetProperty(ref _selectedArchiveCount, value)) RaisePropertyChanged(nameof(HasSelectedArchives)); }
    }
    public bool HasSelectedArchives => _selectedArchiveCount > 0;
    public bool HasClipboard => _clipboardPaths.Count > 0;
    public string PasteButtonText => $"粘贴 ({_clipboardPaths.Count})";

    // Compress modal bindings (ALL 10 formats!)
    public bool IsCompressModalOpen { get => _isCompressModalOpen; set => SetProperty(ref _isCompressModalOpen, value); }
    public string CompressArchiveName
    {
        get => _compressArchiveName;
        set { if (SetProperty(ref _compressArchiveName, value)) RaisePropertyChanged(nameof(CompressOutputPreview)); }
    }
    public string CompressFormat
    {
        get => _compressFormat;
        set
        {
            if (SetProperty(ref _compressFormat, value))
            {
                RaisePropertyChanged(nameof(IsFmtZip)); RaisePropertyChanged(nameof(IsFmt7z));
                RaisePropertyChanged(nameof(IsFmtTar)); RaisePropertyChanged(nameof(IsFmtTarGz));
                RaisePropertyChanged(nameof(IsFmtTarBz2)); RaisePropertyChanged(nameof(IsFmtTarXz));
                RaisePropertyChanged(nameof(IsFmtGz)); RaisePropertyChanged(nameof(IsFmtBz2));
                RaisePropertyChanged(nameof(IsFmtXz)); RaisePropertyChanged(nameof(IsFmtWim));
                RaisePropertyChanged(nameof(CompressSupportsEncryption));
                RaisePropertyChanged(nameof(CompressSupportsLevel));
                RaisePropertyChanged(nameof(CompressAutoUpgradesToTar));
                RaisePropertyChanged(nameof(CompressOutputPreview));
                if ((ArchiveEngine.StreamOnlyFormats.Contains(value) || ArchiveEngine.CompoundTarFormats.Contains(value)) && CompressLevel <= 0)
                    CompressLevel = 5;
            }
        }
    }
    public bool IsFmtZip => _compressFormat == "zip";
    public bool IsFmt7z => _compressFormat == "7z";
    public bool IsFmtTar => _compressFormat == "tar";
    public bool IsFmtTarGz => _compressFormat == "tar.gz";
    public bool IsFmtTarBz2 => _compressFormat == "tar.bz2";
    public bool IsFmtTarXz => _compressFormat == "tar.xz";
    public bool IsFmtGz => _compressFormat == "gz";
    public bool IsFmtBz2 => _compressFormat == "bz2";
    public bool IsFmtXz => _compressFormat == "xz";
    public bool IsFmtWim => _compressFormat == "wim";
    public bool CompressSupportsEncryption => _compressFormat is "zip" or "7z";
    public bool CompressSupportsLevel => _compressFormat is not ("tar" or "wim");
    public bool CompressAutoUpgradesToTar
    {
        get
        {
            var sel = GetSelectedItems().Select(x => x.FullPath).ToList();
            return ArchiveEngine.StreamOnlyFormats.Contains(_compressFormat) && ArchiveEngine.IsCompoundTarNeeded(_compressFormat, sel);
        }
    }
    public string CompressOutputPreview
    {
        get
        {
            var sel = GetSelectedItems().Select(x => x.FullPath).ToList();
            string path = ArchiveEngine.ResolveCompressOutputPath(CurrentPath, CompressArchiveName, _compressFormat, sel);
            return $"输出文件名：{Path.GetFileName(path)}";
        }
    }
    public int CompressLevel
    {
        get => _compressLevel;
        set
        {
            if (SetProperty(ref _compressLevel, value))
            {
                RaisePropertyChanged(nameof(IsLv0)); RaisePropertyChanged(nameof(IsLv1));
                RaisePropertyChanged(nameof(IsLv3)); RaisePropertyChanged(nameof(IsLv5));
                RaisePropertyChanged(nameof(IsLv7)); RaisePropertyChanged(nameof(IsLv9));
            }
        }
    }
    public bool IsLv0 => _compressLevel == 0;
    public bool IsLv1 => _compressLevel == 1;
    public bool IsLv3 => _compressLevel == 3;
    public bool IsLv5 => _compressLevel == 5;
    public bool IsLv7 => _compressLevel == 7;
    public bool IsLv9 => _compressLevel == 9;

    public string CompressZipEnc
    {
        get => _compressZipEnc;
        set { if (SetProperty(ref _compressZipEnc, value)) { RaisePropertyChanged(nameof(IsZipAes)); RaisePropertyChanged(nameof(IsZipCrypto)); } }
    }
    public bool IsZipAes => _compressZipEnc == "AES256";
    public bool IsZipCrypto => _compressZipEnc == "ZipCrypto";

    public string Compress7zMethod
    {
        get => _compress7zMethod;
        set
        {
            if (SetProperty(ref _compress7zMethod, value))
            {
                RaisePropertyChanged(nameof(IsM7zLzma2)); RaisePropertyChanged(nameof(IsM7zLzma));
                RaisePropertyChanged(nameof(IsM7zPpmd)); RaisePropertyChanged(nameof(IsM7zBzip2));
            }
        }
    }
    public bool IsM7zLzma2 => _compress7zMethod == "LZMA2";
    public bool IsM7zLzma => _compress7zMethod == "LZMA";
    public bool IsM7zPpmd => _compress7zMethod == "PPMd";
    public bool IsM7zBzip2 => _compress7zMethod == "BZip2";

    public int Compress7zDictMb
    {
        get => _compress7zDictMb;
        set
        {
            if (SetProperty(ref _compress7zDictMb, value))
            {
                RaisePropertyChanged(nameof(Compress7zDictLabel));
                RaisePropertyChanged(nameof(IsDict0)); RaisePropertyChanged(nameof(IsDict4));
                RaisePropertyChanged(nameof(IsDict16)); RaisePropertyChanged(nameof(IsDict32));
                RaisePropertyChanged(nameof(IsDict64)); RaisePropertyChanged(nameof(IsDict128));
            }
        }
    }
    public string Compress7zDictLabel => _compress7zDictMb == 0 ? "自动" : $"{_compress7zDictMb} MB";
    public bool IsDict0 => _compress7zDictMb == 0;
    public bool IsDict4 => _compress7zDictMb == 4;
    public bool IsDict16 => _compress7zDictMb == 16;
    public bool IsDict32 => _compress7zDictMb == 32;
    public bool IsDict64 => _compress7zDictMb == 64;
    public bool IsDict128 => _compress7zDictMb == 128;

    public string CompressPassword { get => _compressPassword; set => SetProperty(ref _compressPassword, value); }
    public bool CompressShowPassword { get => _compressShowPassword; set { if (SetProperty(ref _compressShowPassword, value)) RaisePropertyChanged(nameof(CompressPasswordChar)); } }
    public char CompressPasswordChar => _compressShowPassword ? '\0' : '•';
    public bool CompressRememberPassword { get => _compressRememberPassword; set => SetProperty(ref _compressRememberPassword, value); }
    public bool CompressSolid { get => _compressSolid; set => SetProperty(ref _compressSolid, value); }
    public bool CompressEnableSplit { get => _compressEnableSplit; set => SetProperty(ref _compressEnableSplit, value); }
    public string CompressSplitValue { get => _compressSplitValue; set => SetProperty(ref _compressSplitValue, value); }
    public string CompressSplitUnit
    {
        get => _compressSplitUnit;
        set { if (SetProperty(ref _compressSplitUnit, value)) { RaisePropertyChanged(nameof(IsSplitKb)); RaisePropertyChanged(nameof(IsSplitMb)); RaisePropertyChanged(nameof(IsSplitGb)); } }
    }
    public bool IsSplitKb => _compressSplitUnit == "KB";
    public bool IsSplitMb => _compressSplitUnit == "MB";
    public bool IsSplitGb => _compressSplitUnit == "GB";
    public bool CompressZipNumberedSplit { get => _compressZipNumberedSplit; set => SetProperty(ref _compressZipNumberedSplit, value); }

    // Batch Compress bindings
    public bool IsBatchCompressModalOpen { get => _isBatchCompressModalOpen; set => SetProperty(ref _isBatchCompressModalOpen, value); }
    public int BatchCompressFormatIndex
    {
        get => _batchCompressFormatIndex;
        set
        {
            if (SetProperty(ref _batchCompressFormatIndex, value))
                RaisePropertyChanged(nameof(BatchCompressSupportsPassword));
        }
    }
    public bool BatchCompressSupportsPassword => _batchCompressFormatIndex is 0 or 1;
    public bool BatchCompressSeparate { get => _batchCompressSeparate; set { if (SetProperty(ref _batchCompressSeparate, value)) RaisePropertyChanged(nameof(BatchCompressMerged)); } }
    public bool BatchCompressMerged => !_batchCompressSeparate;
    public string BatchCompressMergedName { get => _batchCompressMergedName; set => SetProperty(ref _batchCompressMergedName, value); }
    public string BatchCompressPassword { get => _batchCompressPassword; set => SetProperty(ref _batchCompressPassword, value); }
    public bool BatchCompressRememberPassword { get => _batchCompressRememberPassword; set => SetProperty(ref _batchCompressRememberPassword, value); }

    // Single Extract bindings
    public bool IsExtractModalOpen { get => _isExtractModalOpen; set => SetProperty(ref _isExtractModalOpen, value); }
    public string ExtractTargetArchive { get => _extractTargetArchive; set => SetProperty(ref _extractTargetArchive, value); }
    public string ExtractDestDir { get => _extractDestDir; set => SetProperty(ref _extractDestDir, value); }
    public string ExtractPassword { get => _extractPassword; set => SetProperty(ref _extractPassword, value); }
    public bool ExtractAutoPasswordBook { get => _extractAutoPasswordBook; set => SetProperty(ref _extractAutoPasswordBook, value); }
    public bool ExtractDeleteSource
    {
        get => _extractDeleteSource;
        set
        {
            if (SetProperty(ref _extractDeleteSource, value))
                AppSettingsStore.Update(s => s.DeleteSourceAfterExtract = value);
        }
    }
    public bool BatchExtractAutoPasswordBook { get => _batchExtractAutoPasswordBook; set => SetProperty(ref _batchExtractAutoPasswordBook, value); }
    public bool BatchExtractDeleteSource { get => _batchExtractDeleteSource; set => SetProperty(ref _batchExtractDeleteSource, value); }
    public int ExtractCodePageIndex { get => _extractCodePageIndex; set => SetProperty(ref _extractCodePageIndex, value); }

    // Smart Batch Extract bindings (100% Android radio mode parity)
    public bool IsBatchExtractConfigOpen { get => _isBatchExtractConfigOpen; set => SetProperty(ref _isBatchExtractConfigOpen, value); }
    public int BatchExtractTargetCount { get => _batchExtractTargetCount; set => SetProperty(ref _batchExtractTargetCount, value); }
    public bool BatchExtractToSameFolder
    {
        get => _batchExtractToSameFolder;
        set
        {
            if (SetProperty(ref _batchExtractToSameFolder, value))
                RaisePropertyChanged(nameof(BatchExtractToSeparateFolders));
        }
    }
    public bool BatchExtractToSeparateFolders
    {
        get => !_batchExtractToSameFolder;
        set
        {
            if (value == _batchExtractToSameFolder)
            {
                _batchExtractToSameFolder = !value;
                RaisePropertyChanged();
                RaisePropertyChanged(nameof(BatchExtractToSameFolder));
            }
        }
    }
    public string BatchExtractTodayFolderHint => $"提取到当前文件夹下新建文件夹（以年-月-日命名：{DateTime.Now:yyyy-MM-dd}），直接解压到该目录不额外建子文件夹";
    public string BatchExtractPassword { get => _batchExtractPassword; set => SetProperty(ref _batchExtractPassword, value); }
    public bool IsBatchExtractRunning { get => _isBatchExtractRunning; set => SetProperty(ref _isBatchExtractRunning, value); }
    public double BatchExtractProgress { get => _batchExtractProgress; set => SetProperty(ref _batchExtractProgress, value); }
    public string BatchExtractCurrentFile { get => _batchExtractCurrentFile; set => SetProperty(ref _batchExtractCurrentFile, value); }
    public string BatchExtractCounterText { get => _batchExtractCounterText; set => SetProperty(ref _batchExtractCounterText, value); }
    public string BatchExtractEtaText { get => _batchExtractEtaText; set => SetProperty(ref _batchExtractEtaText, value); }
    public bool IsBatchRecoveryOpen { get => _isBatchRecoveryOpen; set => SetProperty(ref _isBatchRecoveryOpen, value); }
    public string BatchRecoveryFileName { get => _batchRecoveryFileName; set => SetProperty(ref _batchRecoveryFileName, value); }
    public string BatchRecoveryError { get => _batchRecoveryError; set => SetProperty(ref _batchRecoveryError, value); }
    public string BatchRecoveryPassword { get => _batchRecoveryPassword; set => SetProperty(ref _batchRecoveryPassword, value); }
    public bool BatchRecoveryApplyToAll { get => _batchRecoveryApplyToAll; set => SetProperty(ref _batchRecoveryApplyToAll, value); }

    // Decompress Target Conflict bindings (Android FileManager.kt parity)
    public bool IsConflictModalOpen { get => _isConflictModalOpen; set => SetProperty(ref _isConflictModalOpen, value); }
    public string ConflictTitle { get => _conflictTitle; set => SetProperty(ref _conflictTitle, value); }
    public string ConflictTargetDirName { get => _conflictTargetDirName; set => SetProperty(ref _conflictTargetDirName, value); }
    public string ConflictTargetDirPath { get => _conflictTargetDirPath; set => SetProperty(ref _conflictTargetDirPath, value); }
    public string ConflictTotalCountText { get => _conflictTotalCountText; set => SetProperty(ref _conflictTotalCountText, value); }
    public string ConflictMoreCountText { get => _conflictMoreCountText; set => SetProperty(ref _conflictMoreCountText, value); }
    public bool ConflictHasMoreItems { get => _conflictHasMoreItems; set => SetProperty(ref _conflictHasMoreItems, value); }
    public string ConflictExampleCopyName { get => _conflictExampleCopyName; set => SetProperty(ref _conflictExampleCopyName, value); }

    // Paste / Cut / Drag-Drop Conflict bindings (Android FileManagerConflictDialog.kt parity)
    public bool IsPasteConflictOpen { get => _isPasteConflictOpen; set => SetProperty(ref _isPasteConflictOpen, value); }
    public string PasteConflictHeader { get => _pasteConflictHeader; set => SetProperty(ref _pasteConflictHeader, value); }
    public string PasteConflictSrcBadge { get => _pasteConflictSrcBadge; set => SetProperty(ref _pasteConflictSrcBadge, value); }
    public string PasteConflictSrcName { get => _pasteConflictSrcName; set => SetProperty(ref _pasteConflictSrcName, value); }
    public string PasteConflictSrcSize { get => _pasteConflictSrcSize; set => SetProperty(ref _pasteConflictSrcSize, value); }
    public string PasteConflictSrcTime { get => _pasteConflictSrcTime; set => SetProperty(ref _pasteConflictSrcTime, value); }
    public string PasteConflictSrcIcon { get => _pasteConflictSrcIcon; set => SetProperty(ref _pasteConflictSrcIcon, value); }
    public Bitmap? PasteConflictSrcThumb
    {
        get => _pasteConflictSrcThumb;
        private set
        {
            var prev = _pasteConflictSrcThumb;
            if (SetProperty(ref _pasteConflictSrcThumb, value) && !ReferenceEquals(prev, value))
            {
                try { prev?.Dispose(); } catch { }
            }
            RaisePropertyChanged(nameof(PasteConflictHasSrcThumb));
        }
    }
    public bool PasteConflictHasSrcThumb => _pasteConflictSrcThumb is not null;
    public string PasteConflictDestName { get => _pasteConflictDestName; set => SetProperty(ref _pasteConflictDestName, value); }
    public string PasteConflictDestSize { get => _pasteConflictDestSize; set => SetProperty(ref _pasteConflictDestSize, value); }
    public string PasteConflictDestTime { get => _pasteConflictDestTime; set => SetProperty(ref _pasteConflictDestTime, value); }
    public string PasteConflictDestIcon { get => _pasteConflictDestIcon; set => SetProperty(ref _pasteConflictDestIcon, value); }
    public Bitmap? PasteConflictDestThumb
    {
        get => _pasteConflictDestThumb;
        private set
        {
            var prev = _pasteConflictDestThumb;
            if (SetProperty(ref _pasteConflictDestThumb, value) && !ReferenceEquals(prev, value))
            {
                try { prev?.Dispose(); } catch { }
            }
            RaisePropertyChanged(nameof(PasteConflictHasDestThumb));
        }
    }
    public bool PasteConflictHasDestThumb => _pasteConflictDestThumb is not null;
    public string PasteConflictCompareSummary { get => _pasteConflictCompareSummary; set => SetProperty(ref _pasteConflictCompareSummary, value); }
    public bool PasteConflictHasCompareSummary { get => _pasteConflictHasCompareSummary; set => SetProperty(ref _pasteConflictHasCompareSummary, value); }
    public bool PasteConflictCanReplace => !_pasteConflictTypeMismatch && !_pasteConflictIsSamePath;
    public string PasteConflictCustomName
    {
        get => _pasteConflictCustomName;
        set
        {
            if (SetProperty(ref _pasteConflictCustomName, value) && !string.IsNullOrEmpty(_pasteConflictErrorText))
                PasteConflictErrorText = string.Empty;
        }
    }
    public string PasteConflictErrorText
    {
        get => _pasteConflictErrorText;
        set
        {
            if (SetProperty(ref _pasteConflictErrorText, value))
                RaisePropertyChanged(nameof(PasteConflictHasError));
        }
    }
    public bool PasteConflictHasError => !string.IsNullOrEmpty(_pasteConflictErrorText);
    public bool PasteConflictApplyAll { get => _pasteConflictApplyAll; set => SetProperty(ref _pasteConflictApplyAll, value); }
    public bool PasteConflictHasRemaining => _pasteConflictRemainingCount > 0;
    public string PasteConflictApplyAllText => $"对后续全部冲突应用此处理方式（剩余 {_pasteConflictRemainingCount} 项）";

    // Preview bindings
    public bool IsPreviewModalOpen { get => _isPreviewModalOpen; set => SetProperty(ref _isPreviewModalOpen, value); }
    public string PreviewArchiveTitle { get => _previewArchiveTitle; set => SetProperty(ref _previewArchiveTitle, value); }
    public string PreviewStatus { get => _previewStatus; set => SetProperty(ref _previewStatus, value); }
    public string PreviewFilter { get => _previewFilter; set { if (SetProperty(ref _previewFilter, value)) FilterPreviewEntries(); } }

    // Built-in Image Viewer bindings
    public bool IsImageViewerOpen { get => _isImageViewerOpen; set => SetProperty(ref _isImageViewerOpen, value); }
    public Bitmap? ViewerImageBitmap
    {
        get => _viewerImageBitmap;
        private set
        {
            var prev = _viewerImageBitmap;
            if (SetProperty(ref _viewerImageBitmap, value) && !ReferenceEquals(prev, value))
                try { prev?.Dispose(); } catch { }
        }
    }

    public bool IsExtMismatchModalOpen { get => _isExtMismatchModalOpen; private set => SetProperty(ref _isExtMismatchModalOpen, value); }
    public string ExtMismatchFileName { get => _extMismatchFileName; private set => SetProperty(ref _extMismatchFileName, value); }
    public string ExtMismatchTitle { get => _extMismatchTitle; private set => SetProperty(ref _extMismatchTitle, value); }
    public string ExtMismatchDetectedFormat { get => _extMismatchDetectedFormat; private set => SetProperty(ref _extMismatchDetectedFormat, value); }
    public string ExtMismatchReason { get => _extMismatchReason; private set => SetProperty(ref _extMismatchReason, value); }
    public string ExtMismatchSuggestedName { get => _extMismatchSuggestedName; private set => SetProperty(ref _extMismatchSuggestedName, value); }
    public bool ExtMismatchHasRename => !string.IsNullOrWhiteSpace(_extMismatchSuggestedName) &&
                                        !_extMismatchSuggestedName.Equals(_extMismatchFileName, StringComparison.OrdinalIgnoreCase);
    public string ViewerImageTitle { get => _viewerImageTitle; private set => SetProperty(ref _viewerImageTitle, value); }
    public string ViewerImageMeta { get => _viewerImageMeta; private set => SetProperty(ref _viewerImageMeta, value); }
    public double ViewerZoom
    {
        get => _viewerZoom;
        set
        {
            if (SetProperty(ref _viewerZoom, value))
            {
                RaisePropertyChanged(nameof(ViewerZoomText));
                RaisePropertyChanged(nameof(ViewerScaledWidth));
            }
        }
    }
    public string ViewerZoomText => $"{(int)Math.Round(_viewerZoom * 100)}%";
    public double ViewerScaledWidth => 740.0 * _viewerZoom;

    // Text/Hex Viewer bindings (v3.0.2 chunked multi-encoding + search + edit/save)
    public string[] TextEncodings => TextViewerEngine.SupportedEncodings;
    public bool IsHexModalOpen { get => _isHexModalOpen; set => SetProperty(ref _isHexModalOpen, value); }
    public string HexFileTitle { get => _hexFileTitle; set => SetProperty(ref _hexFileTitle, value); }
    public bool HexIsTextMode { get => _hexIsTextMode; set { if (SetProperty(ref _hexIsTextMode, value)) { RaisePropertyChanged(nameof(HexModeButtonText)); RaisePropertyChanged(nameof(HexIsReadOnly)); } } }
    public string HexModeButtonText => _hexIsTextMode ? "切换 Hex 十六进制" : "切换文本模式";
    public string HexContent { get => _hexContent; set => SetProperty(ref _hexContent, value); }
    public string HexEncoding
    {
        get => _hexEncoding;
        set
        {
            if (SetProperty(ref _hexEncoding, value) && _isHexModalOpen && _hexIsTextMode)
                LoadHexOrTextContent();
        }
    }
    public string HexPageSummary { get => _hexPageSummary; private set => SetProperty(ref _hexPageSummary, value); }
    public bool HexHasMultiPages => _hexTotalPages > 1;
    public string HexSearchKeyword { get => _hexSearchKeyword; set => SetProperty(ref _hexSearchKeyword, value); }
    public string HexSearchStatus { get => _hexSearchStatus; private set => SetProperty(ref _hexSearchStatus, value); }
    public bool HexIsEditMode
    {
        get => _hexIsEditMode;
        set
        {
            if (SetProperty(ref _hexIsEditMode, value))
            {
                RaisePropertyChanged(nameof(HexIsReadOnly));
                RaisePropertyChanged(nameof(HexEditButtonText));
            }
        }
    }
    public bool HexCanEdit { get => _hexCanEdit; private set => SetProperty(ref _hexCanEdit, value); }
    public bool HexIsReadOnly => !_hexIsEditMode || !_hexIsTextMode;
    public string HexEditButtonText => _hexIsEditMode ? "退出编辑" : "编辑文本";

    // Properties bindings
    public bool IsPropsModalOpen { get => _isPropsModalOpen; set => SetProperty(ref _isPropsModalOpen, value); }
    public string PropsTitle { get => _propsTitle; set => SetProperty(ref _propsTitle, value); }
    public string PropsBody { get => _propsBody; set => SetProperty(ref _propsBody, value); }
    public string PropsSha256 { get => _propsSha256; set => SetProperty(ref _propsSha256, value); }

    // Binary Correction & Recent Files & Prompt bindings
    public bool IsCorrectionModalOpen { get => _isCorrectionModalOpen; set => SetProperty(ref _isCorrectionModalOpen, value); }
    public bool IsRecentModalOpen { get => _isRecentModalOpen; set => SetProperty(ref _isRecentModalOpen, value); }
    public bool IsPromptModalOpen { get => _isPromptModalOpen; set => SetProperty(ref _isPromptModalOpen, value); }
    public string PromptTitle { get => _promptTitle; set => SetProperty(ref _promptTitle, value); }
    public string PromptValue { get => _promptValue; set => SetProperty(ref _promptValue, value); }

    public string? GetFirstSelectedPath() => GetSelectedItems().FirstOrDefault()?.FullPath;

    public void UpdateSelectionCounts()
    {
        int total = 0, archives = 0;
        foreach (var item in VisibleEntries)
        {
            if (item.IsSelected)
            {
                total++;
                if (!item.IsDirectory && item.IsArchiveCandidate) archives++;
            }
        }
        SelectedCount = total;
        SelectedArchiveCount = archives;
    }

    public void ToggleItemCheckbox(FileEntryItem item)
    {
        _lastAnchorPath = item.FullPath;
        UpdateSelectionCounts();
    }

    public void SetItemSelected(FileEntryItem item, bool selected)
    {
        if (item.IsSelected != selected)
        {
            item.IsSelected = selected;
            _lastAnchorPath = item.FullPath;
            UpdateSelectionCounts();
        }
    }

    public void HandleItemClick(FileEntryItem item, bool ctrl, bool shift)
    {
        if (shift && _lastAnchorPath != null)
        {
            int idxA = VisibleEntries.ToList().FindIndex(x => x.FullPath.Equals(_lastAnchorPath, StringComparison.OrdinalIgnoreCase));
            int idxB = VisibleEntries.IndexOf(item);
            if (idxA >= 0 && idxB >= 0)
            {
                int lo = Math.Min(idxA, idxB), hi = Math.Max(idxA, idxB);
                if (!ctrl) foreach (var e in VisibleEntries) e.IsSelected = false;
                for (int i = lo; i <= hi; i++) VisibleEntries[i].IsSelected = true;
                UpdateSelectionCounts();
                return;
            }
        }

        if (ctrl) item.IsSelected = !item.IsSelected;
        else
        {
            foreach (var e in VisibleEntries) e.IsSelected = ReferenceEquals(e, item);
        }
        _lastAnchorPath = item.FullPath;
        UpdateSelectionCounts();
    }

    public void EnsureRightClickedSelected(FileEntryItem item)
    {
        if (!item.IsSelected)
        {
            foreach (var e in VisibleEntries) e.IsSelected = ReferenceEquals(e, item);
            _lastAnchorPath = item.FullPath;
            UpdateSelectionCounts();
        }
    }

    public void ApplyMarqueeSelection(HashSet<FileEntryItem> hitItems, bool additiveCtrl)
    {
        foreach (var entry in VisibleEntries)
        {
            bool hit = hitItems.Contains(entry);
            entry.IsSelected = additiveCtrl ? (entry.IsSelected || hit) : hit;
        }
        UpdateSelectionCounts();
    }

    public void OpenItem(FileEntryItem item)
    {
        if (item.IsDirectory) { NavigateTo(item.FullPath, pushHistory: true); return; }
        if (!File.Exists(item.FullPath))
        {
            _host.ShowToast("文件不存在或已被移动/删除", isError: true);
            RefreshDrives();
            LoadDirectoryAsync(CurrentPath);
            return;
        }

        // Android-parity binary suffix / disguised format / image-seed check before opening
        if (TryShowExtensionMismatchPrompt(item))
            return;

        OpenByExtensionDirect(item.FullPath, item.Extension, item.IsApk, item.IsArchiveCandidate, item.IsImage);
    }

    private void OpenByExtensionDirect(string fullPath, string ext, bool isApk, bool isArchive, bool isImage)
    {
        if (isApk) { MarkRecentlyViewedAndScroll(fullPath); _host.AnalyzeApkInAppManager(fullPath); return; }
        if (isArchive) { MarkRecentlyViewedAndScroll(fullPath); OpenExtractModal(fullPath); return; }
        if (isImage) { OpenImageViewer(fullPath); return; }
        if (ext is "txt" or "md" or "json" or "xml" or "ini" or "log" or "yml" or "yaml" or "cs" or "kt" or "cpp" or "h" or "py" or "js" or "ts" or "csv")
        {
            OpenHexViewerForPath(fullPath, textMode: true);
            return;
        }
        MarkRecentlyViewedAndScroll(fullPath);
        OpenExternal(fullPath);
    }

    private bool TryShowExtensionMismatchPrompt(FileEntryItem item)
    {
        try
        {
            var magic = FileDetector.InspectFile(item.FullPath);
            var plans = SplitArchiveBinaryInspector.PlanBatchCorrections([item.FullPath])
                .Where(p => p.NeedsFix && !string.IsNullOrWhiteSpace(p.SuggestedName))
                .ToList();
            bool hasPlan = plans.Count > 0;
            bool hasEmbedded = !string.IsNullOrWhiteSpace(magic.EmbeddedArchiveFormat) && magic.EmbeddedArchiveOffset > 0;
            bool hasDisguise = magic.IsDisguised && !magic.IsOfficeDocument &&
                               !string.IsNullOrWhiteSpace(magic.DetectedExt) &&
                               !magic.DetectedExt.Equals("unknown", StringComparison.OrdinalIgnoreCase);

            if (!hasPlan && !hasEmbedded && !hasDisguise)
                return false;

            _extMismatchSourcePath = item.FullPath;
            _extMismatchPlans = plans;
            ExtMismatchFileName = item.Name;

            if (hasEmbedded && !hasPlan)
            {
                string embFmt = magic.EmbeddedArchiveFormat!.ToLowerInvariant();
                ExtMismatchTitle = "检测到内嵌伪装压缩包 (图种/拼接包)";
                ExtMismatchDetectedFormat = $"{embFmt.ToUpperInvariant()} 归档（内嵌偏移 {magic.EmbeddedArchiveOffset:N0} 字节）";
                ExtMismatchReason = magic.Recommendation ?? $"当前文件外壳为 {magic.FormatName}，尾部检测到隐藏的 {embFmt.ToUpperInvariant()} 归档数据。";
                ExtMismatchSuggestedName = string.Empty;
                _extMismatchRealExt = embFmt;
                _extMismatchRealIsArchive = true;
            }
            else if (hasPlan)
            {
                var p0 = plans[0];
                string suggested = p0.SuggestedName ?? string.Empty;
                string targetExt = Path.GetExtension(suggested).TrimStart('.').ToLowerInvariant();
                ExtMismatchTitle = "检测到文件后缀与真实格式不符";
                ExtMismatchDetectedFormat = string.IsNullOrWhiteSpace(magic.FormatName)
                    ? targetExt.ToUpperInvariant()
                    : $"{magic.FormatName} (.{magic.DetectedExt})";
                ExtMismatchReason = p0.Reason;
                ExtMismatchSuggestedName = suggested;
                _extMismatchRealExt = !string.IsNullOrWhiteSpace(magic.DetectedExt) ? magic.DetectedExt.ToLowerInvariant() : targetExt;
                _extMismatchRealIsArchive = magic.IsArchive || FileDetector.ArchiveExtensions.Contains(_extMismatchRealExt) ||
                                            FileDetector.ArchiveExtensions.Contains(targetExt);
            }
            else
            {
                string realExt = magic.DetectedExt.ToLowerInvariant();
                string stem = Path.GetFileNameWithoutExtension(item.Name);
                if (string.IsNullOrWhiteSpace(stem)) stem = item.Name;
                ExtMismatchTitle = "检测到文件后缀与真实格式不符";
                ExtMismatchDetectedFormat = $"{magic.FormatName} (.{realExt})";
                ExtMismatchReason = magic.Recommendation ?? $"当前后缀为 .{(string.IsNullOrEmpty(item.Extension) ? "无" : item.Extension)}，二进制文件头真实格式为 {magic.FormatName}。";
                ExtMismatchSuggestedName = $"{stem}.{realExt}";
                _extMismatchRealExt = realExt;
                _extMismatchRealIsArchive = magic.IsArchive || FileDetector.ArchiveExtensions.Contains(realExt);
            }

            RaisePropertyChanged(nameof(ExtMismatchHasRename));
            IsExtMismatchModalOpen = true;
            return true;
        }
        catch
        {
            return false;
        }
    }

    private void ExecuteExtMismatchRenameAndOpen()
    {
        IsExtMismatchModalOpen = false;
        string src = _extMismatchSourcePath;
        if (string.IsNullOrEmpty(src) || !File.Exists(src)) return;

        try
        {
            string? newPath = null;
            if (_extMismatchPlans.Count > 0)
            {
                var renamePairs = _extMismatchPlans
                    .Where(p => p.NeedsFix && !string.IsNullOrWhiteSpace(p.SuggestedName))
                    .Select(p => (p.FilePath, p.SuggestedName!))
                    .ToList();
                var done = SplitArchiveBinaryInspector.ExecutePlannedBatchRenames(renamePairs);
                if (done.Count > 0)
                    newPath = done[^1].FinalPath;
            }
            if (string.IsNullOrEmpty(newPath) && !string.IsNullOrWhiteSpace(ExtMismatchSuggestedName))
            {
                string dir = Path.GetDirectoryName(src) ?? CurrentPath;
                string candidate = FileOperationsEngine.DeduplicatePath(Path.Combine(dir, ExtMismatchSuggestedName));
                File.Move(src, candidate);
                newPath = candidate;
            }

            if (!string.IsNullOrEmpty(newPath) && File.Exists(newPath))
            {
                _pendingScrollPath = newPath;
                _pendingHighlightBadge = "已修正";
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast($"已重命名为 {Path.GetFileName(newPath)}", isSuccess: true);
            }
            else
            {
                _host.ShowToast("重命名失败，请检查目标名称是否已被占用", isError: true);
            }
        }
        catch (Exception ex)
        {
            _host.ShowToast($"重命名失败：{ex.Message}", isError: true);
        }
    }

    private void ExecuteExtMismatchOpenByRealFormat()
    {
        IsExtMismatchModalOpen = false;
        if (string.IsNullOrEmpty(_extMismatchSourcePath) || !File.Exists(_extMismatchSourcePath)) return;
        OpenByRealDetectedFormat(_extMismatchSourcePath, _extMismatchRealExt, _extMismatchRealIsArchive);
    }

    private void ExecuteExtMismatchOpenOriginal()
    {
        IsExtMismatchModalOpen = false;
        string path = _extMismatchSourcePath;
        if (string.IsNullOrEmpty(path) || !File.Exists(path)) return;
        string ext = Path.GetExtension(path).TrimStart('.').ToLowerInvariant();
        bool isApk = ext is "apk" or "apks" or "xapk" or "apkm";
        bool isArchive = FileDetector.ArchiveExtensions.Contains(ext) || ext is "001" or "z01" or "r00";
        bool isImage = FileDetector.ImageExtensions.Contains(ext);
        OpenByExtensionDirect(path, ext, isApk, isArchive, isImage);
    }

    private void OpenByRealDetectedFormat(string path, string realExt, bool realIsArchive)
    {
        if (realExt is "apk" or "apks" or "xapk" or "apkm")
        {
            MarkRecentlyViewedAndScroll(path);
            _host.AnalyzeApkInAppManager(path);
            return;
        }
        if (realIsArchive)
        {
            MarkRecentlyViewedAndScroll(path);
            OpenExtractModal(path);
            return;
        }
        if (FileDetector.ImageExtensions.Contains(realExt))
        {
            OpenImageViewer(path);
            return;
        }
        if (realExt is "txt" or "md" or "json" or "xml" or "ini" or "log" or "yml" or "yaml" or "csv")
        {
            OpenHexViewerForPath(path, textMode: true);
            return;
        }
        MarkRecentlyViewedAndScroll(path);
        OpenExternal(path);
    }

    public void OpenSingleSelected()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 1) OpenItem(sel[0]);
    }

    private void RecordRecent(string path)
    {
        var existing = RecentFiles.FirstOrDefault(r => r.FullPath.Equals(path, StringComparison.OrdinalIgnoreCase));
        if (existing != null) RecentFiles.Remove(existing);
        RecentFiles.Insert(0, new RecentFileRecord { FullPath = path, ViewedTime = DateTime.Now.ToString("HH:mm:ss") });
        while (RecentFiles.Count > 30) RecentFiles.RemoveAt(RecentFiles.Count - 1);
    }

    public void MarkRecentlyViewedAndScroll(string filePath)
    {
        _recentViewedPath = filePath;
        RecordRecent(filePath);
        FileEntryItem? target = null;
        foreach (var entry in VisibleEntries)
        {
            bool match = entry.FullPath.Equals(filePath, StringComparison.OrdinalIgnoreCase);
            entry.IsRecentViewed = match;
            if (match) target = entry;
        }
        if (target != null)
            ScrollToItemRequested?.Invoke(target);
    }

    // ==================== BUILT-IN IMAGE VIEWER (Exact v2.0.11) ====================
    public void OpenImageViewer(string imagePath)
    {
        _viewerImagePaths = VisibleEntries.Where(x => !x.IsDirectory && x.IsImage).Select(x => x.FullPath).ToList();
        if (!_viewerImagePaths.Any(p => p.Equals(imagePath, StringComparison.OrdinalIgnoreCase)))
            _viewerImagePaths = [imagePath];

        _viewerImageIndex = _viewerImagePaths.FindIndex(p => p.Equals(imagePath, StringComparison.OrdinalIgnoreCase));
        if (_viewerImageIndex < 0) _viewerImageIndex = 0;

        ViewerZoom = 1.0;
        IsImageViewerOpen = true;
        LoadCurrentViewerImage();
    }

    public void StepImageViewer(int delta)
    {
        if (!_isImageViewerOpen || _viewerImagePaths.Count == 0) return;
        _viewerImageIndex = (_viewerImageIndex + delta + _viewerImagePaths.Count) % _viewerImagePaths.Count;
        ViewerZoom = 1.0;
        LoadCurrentViewerImage();
    }

    private void LoadCurrentViewerImage()
    {
        if (_viewerImageIndex < 0 || _viewerImageIndex >= _viewerImagePaths.Count) return;
        string path = _viewerImagePaths[_viewerImageIndex];
        ViewerImageTitle = Path.GetFileName(path);
        var fi = new FileInfo(path);
        ViewerImageMeta = $"第 {_viewerImageIndex + 1} / {_viewerImagePaths.Count} 张 · {(fi.Exists ? FileOperationsEngine.FormatSize(fi.Length) : "")}";
        RecordRecent(path);

        _ = Task.Run(() =>
        {
            try
            {
                using var fs = File.OpenRead(path);
                var bmp = Bitmap.DecodeToWidth(fs, 2560, BitmapInterpolationMode.MediumQuality);
                Dispatcher.UIThread.Post(() =>
                {
                    ViewerImageBitmap = bmp;
                    ViewerImageMeta = $"第 {_viewerImageIndex + 1} / {_viewerImagePaths.Count} 张 · {bmp.PixelSize.Width}×{bmp.PixelSize.Height} · {(fi.Exists ? FileOperationsEngine.FormatSize(fi.Length) : "")}";
                });
            }
            catch
            {
                Dispatcher.UIThread.Post(() => ViewerImageBitmap = null);
            }
        });
    }

    private void CloseImageViewer()
    {
        string? lastViewed = (_viewerImageIndex >= 0 && _viewerImageIndex < _viewerImagePaths.Count)
            ? _viewerImagePaths[_viewerImageIndex]
            : null;
        IsImageViewerOpen = false;
        ViewerImageBitmap = null;
        if (!string.IsNullOrEmpty(lastViewed))
            MarkRecentlyViewedAndScroll(lastViewed);
    }

    public bool HasAnyModalOpen =>
        IsCompressModalOpen || IsBatchCompressModalOpen || IsExtractModalOpen ||
        IsBatchExtractConfigOpen || IsBatchExtractRunning || IsBatchRecoveryOpen ||
        IsConflictModalOpen || IsPasteConflictOpen || IsPreviewModalOpen ||
        IsCorrectionModalOpen || IsPropsModalOpen || IsHexModalOpen ||
        IsPromptModalOpen || IsRecentModalOpen || IsImageViewerOpen || IsExtMismatchModalOpen;

    public bool TryHandleEscape() => CloseTopModalOrClearSelection();

    public bool CloseTopModalOrClearSelection()
    {
        if (IsExtMismatchModalOpen) { IsExtMismatchModalOpen = false; return true; }
        if (IsImageViewerOpen) { CloseImageViewer(); return true; }
        if (IsPromptModalOpen) { IsPromptModalOpen = false; return true; }
        if (IsPasteConflictOpen) { ResolvePasteConflict(null); return true; }
        if (IsConflictModalOpen) { ResolveConflict(null); return true; }
        if (IsBatchRecoveryOpen) { ResolveBatchRecovery("abort"); return true; }
        if (IsCorrectionModalOpen) { IsCorrectionModalOpen = false; return true; }
        if (IsRecentModalOpen) { IsRecentModalOpen = false; return true; }
        if (IsHexModalOpen) { CloseHexViewer(); return true; }
        if (IsPropsModalOpen) { ClosePropertiesModal(); return true; }
        if (IsPreviewModalOpen)
        {
            string? viewed = _previewArchivePath;
            IsPreviewModalOpen = false;
            if (!string.IsNullOrEmpty(viewed)) MarkRecentlyViewedAndScroll(viewed);
            return true;
        }
        if (IsBatchExtractConfigOpen) { IsBatchExtractConfigOpen = false; return true; }
        if (IsBatchCompressModalOpen) { IsBatchCompressModalOpen = false; return true; }
        if (IsExtractModalOpen) { IsExtractModalOpen = false; return true; }
        if (IsCompressModalOpen) { IsCompressModalOpen = false; return true; }
        if (IsEditingPath) { IsEditingPath = false; return true; }
        if (HasSelection) { ClearSelection(); return true; }
        return false;
    }

    public void NavigateTo(string path, bool pushHistory = true, bool preservePendingScroll = false)
    {
        if (string.IsNullOrWhiteSpace(path) || !Directory.Exists(path))
        {
            _host.ShowToast($"目录不存在：{path}", isError: true);
            return;
        }
        string full = Path.GetFullPath(path);
        string previousPath = _currentPath;
        if (pushHistory && !string.IsNullOrEmpty(previousPath) && !previousPath.Equals(full, StringComparison.OrdinalIgnoreCase))
        {
            _backHistory.Push(previousPath);
            RaisePropertyChanged(nameof(CanNavigateBack));
        }

        // If we are exiting a subfolder back into an ancestor directory, mark that exited folder so user immediately sees where they came from!
        string? exitedChild = GetDirectChildUnderParent(full, previousPath);
        if (!string.IsNullOrEmpty(exitedChild))
        {
            _recentViewedPath = exitedChild;
            _pendingScrollPath = exitedChild;
        }
        else if (!preservePendingScroll)
        {
            _pendingScrollPath = null;
            _pendingHighlightBadge = string.Empty;
        }

        CurrentPath = full;
        PathInput = full;
        IsEditingPath = false;
        AppSettingsStore.Update(s => s.LastVisitedDirectory = full);
        UpdateActiveSidebarItems(full);
        RebuildBreadcrumbs(full);
        LoadDirectoryAsync(full, resetScrollToTop: true);
    }

    private void NavigateBack()
    {
        if (_backHistory.Count == 0) return;
        string prev = _backHistory.Pop();
        RaisePropertyChanged(nameof(CanNavigateBack));
        NavigateTo(prev, pushHistory: false);
    }

    public void NavigateUp()
    {
        var parent = Directory.GetParent(CurrentPath);
        if (parent != null) NavigateTo(parent.FullName, pushHistory: true);
    }

    public void NavigateAndHighlightPath(string targetPath)
    {
        if (string.IsNullOrWhiteSpace(targetPath)) return;
        string full = Path.GetFullPath(targetPath);

        if (Directory.Exists(full))
        {
            SearchQuery = string.Empty;
            if (CurrentPath.Equals(full, StringComparison.OrdinalIgnoreCase))
                LoadDirectoryAsync(full);
            else
                NavigateTo(full, pushHistory: true);
            return;
        }

        string? parentDir = Path.GetDirectoryName(full);
        if (string.IsNullOrEmpty(parentDir) || !Directory.Exists(parentDir))
            return;

        SearchQuery = string.Empty;
        _recentViewedPath = full;
        _pendingScrollPath = full;
        _pendingHighlightBadge = "刚处理";

        if (CurrentPath.Equals(parentDir, StringComparison.OrdinalIgnoreCase))
            LoadDirectoryAsync(parentDir);
        else
            NavigateTo(parentDir, pushHistory: true, preservePendingScroll: true);
    }

    private static string? GetDirectChildUnderParent(string parentDir, string? childOrDescendant)
    {
        if (string.IsNullOrWhiteSpace(parentDir) || string.IsNullOrWhiteSpace(childOrDescendant)) return null;
        string normParent = Path.GetFullPath(parentDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string normChild = Path.GetFullPath(childOrDescendant).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        if (normParent.Equals(normChild, StringComparison.OrdinalIgnoreCase)) return null;

        string parentPrefix = normParent.EndsWith(":") ? normParent + Path.DirectorySeparatorChar : normParent + Path.DirectorySeparatorChar;
        if (!normChild.StartsWith(parentPrefix, StringComparison.OrdinalIgnoreCase)) return null;

        string rest = normChild[parentPrefix.Length..];
        int sepIdx = rest.IndexOfAny([Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar]);
        string firstSegment = sepIdx >= 0 ? rest[..sepIdx] : rest;
        if (string.IsNullOrEmpty(firstSegment)) return null;
        return Path.Combine(parentDir, firstSegment);
    }

    private void UpdateActiveSidebarItems(string fullPath)
    {
        string norm = fullPath.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);

        // QuickPlaces: highlight exact match or longest matching prefix (so Downloads beats UserProfile!)
        QuickPlaceItem? bestQuick = null;
        int bestLen = -1;
        foreach (var q in QuickPlaces)
        {
            q.IsActive = false;
            string qp = q.Path.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            bool exact = norm.Equals(qp, StringComparison.OrdinalIgnoreCase);
            bool under = norm.StartsWith(qp + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
            if ((exact || under) && qp.Length > bestLen)
            {
                bestLen = qp.Length;
                bestQuick = q;
            }
        }
        if (bestQuick != null) bestQuick.IsActive = true;

        // Drives: highlight the drive currently being browsed
        foreach (var d in Drives)
        {
            string dp = d.Path;
            d.IsActive = fullPath.StartsWith(dp, StringComparison.OrdinalIgnoreCase);
        }

        // Favorites: highlight exact match
        foreach (var f in Favorites)
        {
            string fp = f.Path.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            f.IsActive = norm.Equals(fp, StringComparison.OrdinalIgnoreCase);
        }
    }

    private void RebuildBreadcrumbs(string fullPath)
    {
        Breadcrumbs.Clear();
        var segments = new List<(string Label, string Full)>();
        var cur = new DirectoryInfo(fullPath);
        while (cur != null)
        {
            string label = cur.Parent == null ? cur.Name.TrimEnd('\\') : cur.Name;
            segments.Add((label, cur.FullName));
            cur = cur.Parent;
        }
        segments.Reverse();
        for (int i = 0; i < segments.Count; i++)
            Breadcrumbs.Add(new BreadcrumbItem { Label = segments[i].Label, FullPath = segments[i].Full, IsLast = i == segments.Count - 1 });
    }

    private void InitializeSidebar()
    {
        QuickPlaces.Clear();
        string user = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        void AddQuick(string name, string path, string iconKey)
        {
            if (!string.IsNullOrWhiteSpace(path) && Directory.Exists(path))
                QuickPlaces.Add(new QuickPlaceItem { Name = name, Path = path, IconKey = iconKey });
        }
        AddQuick("桌面", Environment.GetFolderPath(Environment.SpecialFolder.Desktop), "desktop");
        AddQuick("下载", Path.Combine(user, "Downloads"), "download");
        AddQuick("文档", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments), "document");
        AddQuick("图片", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "image");
        AddQuick("视频", Environment.GetFolderPath(Environment.SpecialFolder.MyVideos), "video");
        AddQuick("音乐", Environment.GetFolderPath(Environment.SpecialFolder.MyMusic), "music");
        AddQuick("用户目录", user, "home");

        RefreshDrives(checkCurrentPath: false);
        ReloadFavorites();
    }

    public void RefreshDrives(bool checkCurrentPath = true)
    {
        var fresh = new List<QuickPlaceItem>();
        foreach (var drive in DriveInfo.GetDrives())
        {
            try
            {
                if (!drive.IsReady) continue;
                string root = drive.RootDirectory.FullName;
                if (!Directory.Exists(root)) continue;
                string letter = drive.Name.TrimEnd('\\');
                string typePrefix = drive.DriveType == DriveType.Removable ? "可移动磁盘" :
                                    drive.DriveType == DriveType.Network ? "网络驱动器" :
                                    drive.DriveType == DriveType.CDRom ? "光盘驱动器" : "本地磁盘";
                string lbl = string.IsNullOrWhiteSpace(drive.VolumeLabel)
                    ? $"{typePrefix} ({letter})"
                    : $"{drive.VolumeLabel} ({letter})";
                fresh.Add(new QuickPlaceItem { Name = lbl, Path = root, IconKey = "drive" });
            }
            catch { }
        }

        Drives.Clear();
        foreach (var item in fresh)
            Drives.Add(item);

        if (checkCurrentPath && !string.IsNullOrWhiteSpace(CurrentPath) && !Directory.Exists(CurrentPath))
        {
            string fallback = Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
            if (!Directory.Exists(fallback))
                fallback = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if (!Directory.Exists(fallback) && fresh.Count > 0)
                fallback = fresh[0].Path;
            if (!string.IsNullOrEmpty(fallback) && Directory.Exists(fallback))
            {
                NavigateTo(fallback, pushHistory: false);
                _host.ShowToast("检测到移动存储设备已移除，已自动返回安全目录");
                return;
            }
        }

        if (!string.IsNullOrEmpty(CurrentPath))
            UpdateActiveSidebarItems(CurrentPath);
    }

    private void ReloadFavorites()
    {
        Favorites.Clear();
        foreach (string fav in AppSettingsStore.Current.Favorites)
        {
            if (Directory.Exists(fav))
            {
                string name = Path.GetFileName(fav.TrimEnd('\\', '/'));
                Favorites.Add(new QuickPlaceItem { Name = string.IsNullOrEmpty(name) ? fav : name, Path = fav, IconKey = "star" });
            }
        }
        if (!string.IsNullOrEmpty(CurrentPath)) UpdateActiveSidebarItems(CurrentPath);
        RaisePropertyChanged(nameof(IsCurrentFavorite));
    }

    private void ToggleCurrentFavorite()
    {
        bool wasFav = IsCurrentFavorite;
        AppSettingsStore.Update(s =>
        {
            if (wasFav) s.Favorites.RemoveAll(f => f.Equals(CurrentPath, StringComparison.OrdinalIgnoreCase));
            else s.Favorites.Add(CurrentPath);
        });
        ReloadFavorites();
        _host.ShowToast(wasFav ? "已取消收藏当前目录" : $"已收藏目录：{Path.GetFileName(CurrentPath)}", isSuccess: !wasFav);
    }

    private void UndoLastAction()
    {
        if (_undoRenameStack.Count == 0) { _host.ShowToast("没有可撤销的最近操作"); return; }
        var (current, original) = _undoRenameStack.Pop();
        RaisePropertyChanged(nameof(CanUndo));
        try
        {
            if (Directory.Exists(current)) Directory.Move(current, original);
            else if (File.Exists(current)) File.Move(current, original);
            LoadDirectoryAsync(CurrentPath);
            _host.ShowToast($"已撤销重命名，恢复为 {Path.GetFileName(original)}", isSuccess: true);
        }
        catch (Exception ex) { _host.ShowToast($"撤销失败：{ex.Message}", isError: true); }
    }

    private void LoadDirectoryAsync(string path, bool resetScrollToTop = false)
    {
        IsLoading = true;
        _thumbCts?.Cancel();
        _thumbCts = new CancellationTokenSource();
        var ct = _thumbCts.Token;

        _ = Task.Run(() =>
        {
            var list = new List<FileEntryItem>();
            try
            {
                var di = new DirectoryInfo(path);
                foreach (var entry in di.EnumerateFileSystemInfos())
                {
                    if (!_showHidden && (entry.Attributes & (FileAttributes.Hidden | FileAttributes.System)) != 0)
                        continue;

                    bool isDir = (entry.Attributes & FileAttributes.Directory) != 0;
                    long size = isDir ? 0L : ((FileInfo)entry).Length;
                    string ext = isDir ? string.Empty : entry.Extension.TrimStart('.').ToLowerInvariant();
                    bool isArchive = !isDir && (FileDetector.ArchiveExtensions.Contains(ext) ||
                                                ext is "001" or "z01" or "r00" ||
                                                SplitArchiveAdvancedEngine.SuggestCleanSplitName(entry.FullName) != null);

                    string badge = isDir ? "" : ext switch
                    {
                        "apk" or "apks" or "xapk" or "apkm" => "APK 安装包",
                        "exe" or "msi" => "Windows 应用",
                        "zip" or "zipx" => "ZIP 压缩包",
                        "7z" or "7zip" => "7-Zip 归档",
                        "rar" or "rar5" => "RAR 压缩包",
                        "tar" or "gz" or "tgz" or "bz2" or "xz" => "Tar / 流压缩",
                        "001" or "z01" or "r00" => "多卷分卷包",
                        _ => isArchive ? "归档压缩包" : ""
                    };

                    list.Add(new FileEntryItem
                    {
                        FullPath = entry.FullName,
                        Name = entry.Name,
                        Extension = ext,
                        IsDirectory = isDir,
                        SizeBytes = size,
                        SizeText = isDir ? "文件夹" : FileOperationsEngine.FormatSize(size),
                        LastModified = entry.LastWriteTime,
                        TypeLabel = isDir ? "文件夹" : (string.IsNullOrEmpty(ext) ? "文件" : $"{ext.ToUpperInvariant()} 文件"),
                        BadgeText = badge,
                        IsArchiveCandidate = isArchive,
                        IsRecentViewed = !string.IsNullOrEmpty(_recentViewedPath) &&
                                         entry.FullName.Equals(_recentViewedPath, StringComparison.OrdinalIgnoreCase)
                    });
                }
            }
            catch (Exception ex)
            {
                _host.ShowToast($"读取目录失败: {ex.Message}", isError: true);
            }

            Dispatcher.UIThread.Post(() =>
            {
                foreach (var oldEntry in _allEntries)
                    oldEntry.DisposeThumbnail();
                _allEntries = list;
                ApplyFilterAndSort();
                IsLoading = false;
                bool scrolledToTarget = false;
                if (!string.IsNullOrEmpty(_pendingScrollPath))
                {
                    string sp = _pendingScrollPath;
                    _pendingScrollPath = null;
                    var match = VisibleEntries.FirstOrDefault(e => e.FullPath.Equals(sp, StringComparison.OrdinalIgnoreCase));
                    if (match != null)
                    {
                        match.CustomRecentBadge = _pendingHighlightBadge;
                        _pendingHighlightBadge = string.Empty;
                        match.IsRecentViewed = true;
                        ScrollToItemRequested?.Invoke(match);
                        scrolledToTarget = true;
                    }
                    else
                    {
                        _pendingHighlightBadge = string.Empty;
                    }
                }
                if (resetScrollToTop && !scrolledToTarget)
                {
                    ScrollToTopRequested?.Invoke();
                }
                StartAsyncThumbnailLoading(list, ct);
            });
        }, ct);
    }

    private void StartAsyncThumbnailLoading(List<FileEntryItem> items, CancellationToken ct)
    {
        var thumbCandidates = items.Where(x => !x.IsDirectory && ThumbnailEngine.SupportsPreviewThumbnail(x.FullPath)).Take(240).ToList();
        if (thumbCandidates.Count == 0) return;

        _ = Task.Run(async () =>
        {
            using var gate = new SemaphoreSlim(3);
            var tasks = thumbCandidates.Select(async entry =>
            {
                if (ct.IsCancellationRequested) return;
                await gate.WaitAsync(ct);
                try
                {
                    if (ct.IsCancellationRequested) return;
                    var bgra = await ThumbnailEngine.GetFileThumbnailBgraAsync(entry.FullPath, 144, ct);
                    if (bgra is { Width: > 0, Height: > 0 } px && !ct.IsCancellationRequested)
                    {
                        var wb = new WriteableBitmap(
                            new PixelSize(px.Width, px.Height),
                            new Vector(96, 96),
                            PixelFormat.Bgra8888,
                            AlphaFormat.Premul);
                        using (var fb = wb.Lock())
                        {
                            int srcStride = px.Width * 4;
                            if (fb.RowBytes == srcStride)
                            {
                                Marshal.Copy(px.Pixels, 0, fb.Address, Math.Min(px.Pixels.Length, srcStride * px.Height));
                            }
                            else
                            {
                                for (int y = 0; y < px.Height; y++)
                                    Marshal.Copy(px.Pixels, y * srcStride, fb.Address + y * fb.RowBytes, srcStride);
                            }
                        }
                        Dispatcher.UIThread.Post(() =>
                        {
                            if (ct.IsCancellationRequested)
                            {
                                try { wb.Dispose(); } catch { }
                                return;
                            }
                            entry.Thumbnail = wb;
                        });
                    }
                }
                catch { }
                finally { gate.Release(); }
            });
            try { await Task.WhenAll(tasks); } catch { }
        }, ct);
    }

    private void ApplyFilterAndSort()
    {
        IEnumerable<FileEntryItem> seq = _allEntries;
        if (!string.IsNullOrWhiteSpace(SearchQuery))
        {
            string q = SearchQuery.Trim();
            seq = seq.Where(e => e.Name.Contains(q, StringComparison.OrdinalIgnoreCase));
        }

        IOrderedEnumerable<FileEntryItem> ordered = seq.OrderByDescending(e => e.IsDirectory);
        ordered = (SortModeIndex, SortAscending) switch
        {
            (1, true) => ordered.ThenBy(e => e.SizeBytes),
            (1, false) => ordered.ThenByDescending(e => e.SizeBytes),
            (2, true) => ordered.ThenBy(e => e.LastModified),
            (2, false) => ordered.ThenByDescending(e => e.LastModified),
            (3, true) => ordered.ThenBy(e => e.Extension, StringComparer.OrdinalIgnoreCase).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
            (3, false) => ordered.ThenByDescending(e => e.Extension, StringComparer.OrdinalIgnoreCase).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
            (_, false) => ordered.ThenByDescending(e => e.Name, StringComparer.OrdinalIgnoreCase),
            _ => ordered.ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase)
        };

        var result = ordered.ToList();
        VisibleEntries.ResetRange(result);

        int dirs = result.Count(x => x.IsDirectory);
        int files = result.Count - dirs;
        long totalSize = result.Where(x => !x.IsDirectory).Sum(x => x.SizeBytes);
        StatusSummary = $"{result.Count} 项（{dirs} 个文件夹，{files} 个文件 · 共 {FileOperationsEngine.FormatSize(totalSize)}）";
        UpdateSelectionCounts();
        RaisePropertyChanged(nameof(SelectionHeaderText));
    }

    public List<FileEntryItem> GetSelectedItems() => VisibleEntries.Where(x => x.IsSelected).ToList();

    private void ToggleSelectAll()
    {
        bool selectAll = _selectedCount < VisibleEntries.Count;
        foreach (var e in VisibleEntries) e.IsSelected = selectAll;
        UpdateSelectionCounts();
    }

    private void InvertSelection()
    {
        foreach (var e in VisibleEntries) e.IsSelected = !e.IsSelected;
        UpdateSelectionCounts();
    }

    public void SelectAll()
    {
        foreach (var e in VisibleEntries) e.IsSelected = true;
        UpdateSelectionCounts();
    }

    public void ClearSelection()
    {
        foreach (var e in VisibleEntries) e.IsSelected = false;
        UpdateSelectionCounts();
    }

    private static void OpenExternal(string path)
    {
        try
        {
            if (OperatingSystem.IsWindows() && NativeCoreBridge.IsLoaded)
                NativeCoreBridge.ShellExecuteOpen(path);
            else
                Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
        }
        catch { }
    }

    public void OpenNewFolderPrompt()
    {
        PromptTitle = "新建文件夹";
        PromptValue = "新建文件夹";
        _promptOnConfirm = name =>
        {
            try
            {
                string dest = FileOperationsEngine.DeduplicatePath(Path.Combine(CurrentPath, name));
                Directory.CreateDirectory(dest);
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast($"已创建文件夹: {Path.GetFileName(dest)}", isSuccess: true);
            }
            catch (Exception ex) { _host.ShowToast($"创建失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    public void OpenRenamePrompt()
    {
        var sel = GetSelectedItems();
        if (sel.Count != 1) { _host.ShowToast("请选择单个文件或文件夹进行重命名", isError: true); return; }
        var target = sel[0];
        PromptTitle = "重命名";
        PromptValue = target.Name;
        _promptOnConfirm = newName =>
        {
            try
            {
                string dest = Path.Combine(CurrentPath, newName);
                if (target.IsDirectory) Directory.Move(target.FullPath, dest);
                else File.Move(target.FullPath, dest);
                _undoRenameStack.Push((dest, target.FullPath));
                RaisePropertyChanged(nameof(CanUndo));
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast($"已重命名为: {newName}", isSuccess: true);
            }
            catch (Exception ex) { _host.ShowToast($"重命名失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    private void StageClipboard(bool isCut)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择文件或文件夹", isError: true); return; }
        _clipboardPaths = sel.Select(x => x.FullPath).ToList();
        _clipboardIsCut = isCut;
        RaisePropertyChanged(nameof(HasClipboard));
        RaisePropertyChanged(nameof(PasteButtonText));
        _host.ShowToast($"已{(isCut ? "剪切" : "复制")} {_clipboardPaths.Count} 个项目，切换到目标目录按 Ctrl+V 粘贴");
    }

    private Task<ConflictStrategy?> AskDecompressConflictStrategyAsync(string targetDirPath, ConflictCheckResult conflict)
    {
        var tcs = new TaskCompletionSource<ConflictStrategy?>();
        _conflictTcs = tcs;
        Dispatcher.UIThread.Post(() =>
        {
            ConflictTitle = "解压目标同名冲突";
            string trimmed = targetDirPath.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            ConflictTargetDirName = string.IsNullOrEmpty(Path.GetFileName(trimmed)) ? trimmed : Path.GetFileName(trimmed);
            ConflictTargetDirPath = targetDirPath;
            ConflictTotalCountText = $"共 {conflict.TotalConflicts} 项";
            ConflictSampleItems.Clear();
            foreach (string s in conflict.SampleNames.Take(8))
                ConflictSampleItems.Add(s);
            int remaining = Math.Max(0, conflict.TotalConflicts - ConflictSampleItems.Count);
            ConflictHasMoreItems = remaining > 0;
            ConflictMoreCountText = $"... 还有 {remaining} 个同名冲突项";
            string first = conflict.SampleNames.FirstOrDefault() ?? "示例文件.txt";
            string firstFile = Path.GetFileName(first.Replace('/', Path.DirectorySeparatorChar));
            string stem = Path.GetFileNameWithoutExtension(firstFile);
            string ext = Path.GetExtension(firstFile);
            ConflictExampleCopyName = string.IsNullOrEmpty(ext) ? $"{stem} - 副本" : $"{stem} - 副本{ext}";
            IsConflictModalOpen = true;
        });
        return tcs.Task;
    }

    private void ResolveConflict(ConflictStrategy? strategy)
    {
        IsConflictModalOpen = false;
        _conflictTcs?.TrySetResult(strategy);
        _conflictTcs = null;
    }

    private static Bitmap? TryLoadSmallConflictThumbnail(string path)
    {
        if (!File.Exists(path)) return null;
        string ext = Path.GetExtension(path).TrimStart('.').ToLowerInvariant();
        if (ext is not ("jpg" or "jpeg" or "png" or "webp" or "bmp" or "gif")) return null;
        try
        {
            using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            return Bitmap.DecodeToWidth(fs, 120);
        }
        catch { return null; }
    }

    private static (string Name, string Size, string Time, string Icon, bool IsDir, long Bytes, DateTime LastWrite) InspectConflictSide(string path)
    {
        string trimmed = path.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string name = Path.GetFileName(trimmed);
        if (Directory.Exists(path))
        {
            var di = new DirectoryInfo(path);
            int childCount = 0;
            try { childCount = Directory.EnumerateFileSystemEntries(path).Take(1000).Count(); } catch { }
            string sizeLabel = childCount >= 1000 ? "文件夹 (999+ 项)" : $"文件夹 ({childCount} 项)";
            return (name, sizeLabel, di.LastWriteTime.ToString("yyyy-MM-dd HH:mm:ss"), "📁", true, -1, di.LastWriteTime);
        }
        if (File.Exists(path))
        {
            var fi = new FileInfo(path);
            string ext = fi.Extension.TrimStart('.').ToLowerInvariant();
            string icon = ext switch
            {
                "zip" or "7z" or "rar" or "tar" or "gz" or "bz2" or "xz" => "🗜️",
                "jpg" or "jpeg" or "png" or "webp" or "bmp" or "gif" => "🖼️",
                "mp4" or "mkv" or "avi" or "mov" or "webm" => "🎬",
                "mp3" or "flac" or "wav" or "ogg" or "m4a" => "🎵",
                "pdf" or "doc" or "docx" or "xls" or "xlsx" or "ppt" or "pptx" => "📑",
                _ => "📄"
            };
            return (name, FileOperationsEngine.FormatSize(fi.Length), fi.LastWriteTime.ToString("yyyy-MM-dd HH:mm:ss"), icon, false, fi.Length, fi.LastWriteTime);
        }
        return (name, "—", "—", "📄", false, 0, DateTime.MinValue);
    }

    private void PreviewConflictFile(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        if (Directory.Exists(path)) { FileOperationsEngine.RevealInExplorer(path); return; }
        if (!File.Exists(path)) return;
        string ext = Path.GetExtension(path).TrimStart('.').ToLowerInvariant();
        if (ext is "jpg" or "jpeg" or "png" or "webp" or "bmp" or "gif")
        {
            OpenImageViewer(path);
            return;
        }
        if (ext is "txt" or "md" or "json" or "xml" or "ini" or "log" or "csv" or "yaml" or "yml" or "cs" or "kt" or "js" or "ts" or "py" or "html" or "css")
        {
            OpenHexViewerForPath(path, textMode: true);
            return;
        }
        OpenExternal(path);
    }

    private Task<PasteConflictResolution?> AskPasteConflictAsync(string sourcePath, string targetPath, bool isMove, int index, int total)
    {
        var tcs = new TaskCompletionSource<PasteConflictResolution?>();
        _pasteConflictTcs = tcs;

        var srcInfo = InspectConflictSide(sourcePath);
        var dstInfo = InspectConflictSide(targetPath);
        var srcThumb = TryLoadSmallConflictThumbnail(sourcePath);
        var dstThumb = TryLoadSmallConflictThumbnail(targetPath);
        string destDir = Path.GetDirectoryName(targetPath) ?? CurrentPath;
        string autoName = FileOperationsEngine.GenerateAutoRenameName(destDir, srcInfo.Name);
        bool typeMismatch = srcInfo.IsDir != dstInfo.IsDir;
        bool samePath = string.Equals(
            Path.GetFullPath(sourcePath).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
            Path.GetFullPath(targetPath).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
            StringComparison.OrdinalIgnoreCase);

        string compareSummary;
        if (samePath)
        {
            compareSummary = "💡 对比信息：源文件与目标文件位于同一位置，建议重命名创建副本或跳过";
        }
        else if (typeMismatch)
        {
            compareSummary = "⚠️ 类型冲突：一方为文件、另一方为文件夹，无法直接替换（请重命名保存或跳过）";
        }
        else if (!srcInfo.IsDir && !dstInfo.IsDir)
        {
            long diff = srcInfo.Bytes - dstInfo.Bytes;
            string sizePart = diff > 0
                ? $"源文件大 {FileOperationsEngine.FormatSize(diff)}"
                : diff < 0
                    ? $"源文件小 {FileOperationsEngine.FormatSize(-diff)}"
                    : "文件大小相同";
            long secDiff = (long)(srcInfo.LastWrite - dstInfo.LastWrite).TotalSeconds;
            string timePart = secDiff > 1
                ? "源文件较新"
                : secDiff < -1
                    ? "目标文件较新"
                    : "修改时间相同";
            compareSummary = $"💡 对比信息：{sizePart}  |  {timePart}";
        }
        else
        {
            compareSummary = "💡 对比信息：目标位置已存在同名文件夹（选择直接替换将合并并覆盖同名文件）";
        }

        Dispatcher.UIThread.Post(() =>
        {
            _pasteConflictSrcPath = sourcePath;
            _pasteConflictDestPath = targetPath;
            _pasteConflictDestDir = destDir;
            _pasteConflictAutoName = autoName;
            _pasteConflictTypeMismatch = typeMismatch;
            _pasteConflictIsSamePath = samePath;
            _pasteConflictRemainingCount = Math.Max(0, total - index - 1);

            PasteConflictHeader = total > 1 ? $"同名文件冲突 ({index + 1}/{total})" : "同名文件冲突";
            PasteConflictSrcBadge = isMove ? "源文件（移动）" : "源文件（复制）";
            PasteConflictSrcName = srcInfo.Name;
            PasteConflictSrcSize = srcInfo.Size;
            PasteConflictSrcTime = srcInfo.Time;
            PasteConflictSrcIcon = srcInfo.Icon;
            PasteConflictSrcThumb = srcThumb;

            PasteConflictDestName = dstInfo.Name;
            PasteConflictDestSize = dstInfo.Size;
            PasteConflictDestTime = dstInfo.Time;
            PasteConflictDestIcon = dstInfo.Icon;
            PasteConflictDestThumb = dstThumb;

            PasteConflictCompareSummary = compareSummary;
            PasteConflictHasCompareSummary = !string.IsNullOrEmpty(compareSummary);
            PasteConflictCustomName = autoName;
            PasteConflictErrorText = string.Empty;
            PasteConflictApplyAll = false;

            RaisePropertyChanged(nameof(PasteConflictCanReplace));
            RaisePropertyChanged(nameof(PasteConflictHasRemaining));
            RaisePropertyChanged(nameof(PasteConflictApplyAllText));
            IsPasteConflictOpen = true;
        });

        return tcs.Task;
    }

    private void ExecutePasteConflictRenameSave()
    {
        string trimmed = PasteConflictCustomName.Trim();
        string? err = FileOperationsEngine.ValidateFileName(trimmed);
        if (err is not null)
        {
            PasteConflictErrorText = err;
            return;
        }
        string targetPath = Path.Combine(_pasteConflictDestDir, trimmed);
        if (File.Exists(targetPath) || Directory.Exists(targetPath))
        {
            PasteConflictErrorText = "该名称在目标目录中已存在，请修改名称或点击“重置为副本名”";
            return;
        }
        ResolvePasteConflict(new PasteConflictResolution("rename", trimmed, PasteConflictApplyAll));
    }

    private void ExecutePasteConflictReplace()
    {
        if (_pasteConflictTypeMismatch)
        {
            PasteConflictErrorText = "文件与文件夹类型不同，无法直接替换，请重命名保存或跳过";
            return;
        }
        if (_pasteConflictIsSamePath)
        {
            PasteConflictErrorText = "源路径与目标路径相同，无法直接替换，请重命名保存或跳过";
            return;
        }
        ResolvePasteConflict(new PasteConflictResolution("replace", null, PasteConflictApplyAll));
    }

    private void ResolvePasteConflict(PasteConflictResolution? resolution)
    {
        IsPasteConflictOpen = false;
        PasteConflictSrcThumb = null;
        PasteConflictDestThumb = null;
        _pasteConflictTcs?.TrySetResult(resolution);
        _pasteConflictTcs = null;
    }

    private async Task<(int Transferred, int Skipped, bool Cancelled)> TransferWithConflictResolutionAsync(
        IReadOnlyList<string> sources, string targetDir, bool isMove)
    {
        var nonConflicting = new List<string>();
        var conflicts = new List<(string Src, string Dst)>();
        int skipped = 0;

        foreach (string src in sources)
        {
            if (!File.Exists(src) && !Directory.Exists(src)) continue;
            string name = Path.GetFileName(src.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
            string dst = Path.Combine(targetDir, name);
            bool samePath = string.Equals(
                Path.GetFullPath(src).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
                Path.GetFullPath(dst).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
                StringComparison.OrdinalIgnoreCase);

            if (samePath && isMove)
            {
                skipped++;
                continue;
            }
            if (samePath || File.Exists(dst) || Directory.Exists(dst))
                conflicts.Add((src, dst));
            else
                nonConflicting.Add(src);
        }

        int transferred = 0;
        if (nonConflicting.Count > 0)
        {
            await _host.RunGlobalTaskAsync(isMove ? "正在移动文件" : "正在复制文件", async (report, ct) =>
            {
                await Task.Run(() =>
                {
                    for (int i = 0; i < nonConflicting.Count; i++)
                    {
                        ct.ThrowIfCancellationRequested();
                        report((float)i / nonConflicting.Count, Path.GetFileName(nonConflicting[i]));
                        FileOperationsEngine.ExecuteTransfer(nonConflicting[i], targetDir, isMove, ConflictStrategy.Rename);
                        transferred++;
                    }
                }, ct);
            });
        }

        string? globalAction = null;
        bool cancelled = false;
        for (int i = 0; i < conflicts.Count; i++)
        {
            var (src, dst) = conflicts[i];
            string action;
            string? customName = null;

            if (globalAction is not null)
            {
                action = globalAction;
            }
            else
            {
                var res = await AskPasteConflictAsync(src, dst, isMove, i, conflicts.Count);
                if (res is null)
                {
                    cancelled = true;
                    break;
                }
                action = res.Action;
                customName = res.CustomName;
                if (res.ApplyAll)
                    globalAction = action == "rename" ? "auto_rename" : action;
            }

            try
            {
                if (action == "skip")
                {
                    skipped++;
                }
                else if (action == "rename" && !string.IsNullOrWhiteSpace(customName))
                {
                    string exactTarget = Path.Combine(targetDir, customName);
                    await Task.Run(() => FileOperationsEngine.ExecuteTransferToExactPath(src, exactTarget, isMove));
                    transferred++;
                }
                else if (action == "auto_rename")
                {
                    string name = Path.GetFileName(src.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar));
                    string autoName = FileOperationsEngine.GenerateAutoRenameName(targetDir, name);
                    string exactTarget = Path.Combine(targetDir, autoName);
                    await Task.Run(() => FileOperationsEngine.ExecuteTransferToExactPath(src, exactTarget, isMove));
                    transferred++;
                }
                else if (action == "replace")
                {
                    bool typeMismatch = Directory.Exists(src) != Directory.Exists(dst);
                    bool samePath = string.Equals(
                        Path.GetFullPath(src).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
                        Path.GetFullPath(dst).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar),
                        StringComparison.OrdinalIgnoreCase);
                    if (typeMismatch || samePath)
                    {
                        skipped++;
                    }
                    else
                    {
                        await Task.Run(() => FileOperationsEngine.ExecuteTransferToExactPath(src, dst, isMove));
                        transferred++;
                    }
                }
            }
            catch (Exception ex)
            {
                _host.ShowToast($"处理冲突项 {Path.GetFileName(src)} 失败：{ex.Message}", isError: true);
            }
        }

        return (transferred, skipped, cancelled);
    }

    private async Task PasteClipboardAsync()
    {
        if (_clipboardPaths.Count == 0) { _host.ShowToast("剪贴板为空"); return; }
        var sources = _clipboardPaths.ToList();
        bool isMove = _clipboardIsCut;

        var (transferred, skipped, cancelled) = await TransferWithConflictResolutionAsync(sources, CurrentPath, isMove);

        if (isMove && !cancelled && transferred > 0)
        {
            _clipboardPaths.Clear();
            RaisePropertyChanged(nameof(HasClipboard));
            RaisePropertyChanged(nameof(PasteButtonText));
        }
        LoadDirectoryAsync(CurrentPath);
        if (cancelled)
            _host.ShowToast($"已取消剩余冲突处理（已完成 {transferred} 项，跳过 {skipped} 项）");
        else if (skipped > 0)
            _host.ShowToast($"已完成{(isMove ? "移动" : "复制")} {transferred} 项，跳过 {skipped} 项", isSuccess: transferred > 0);
        else
            _host.ShowToast($"已完成{(isMove ? "移动" : "复制")} {transferred} 项", isSuccess: transferred > 0);
    }

    private async Task DeleteSelectedAsync(bool permanent)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择要删除的项目", isError: true); return; }

        int ok = 0;
        await _host.RunGlobalTaskAsync(permanent ? "正在永久删除" : "正在移入回收站", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                for (int i = 0; i < sel.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / sel.Count, sel[i].Name);
                    if (FileOperationsEngine.DeleteEntry(sel[i].FullPath, permanent)) ok++;
                }
            }, ct);
        });
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast($"已{(permanent ? "彻底删除" : "移入回收站")} {ok} 项", isSuccess: ok > 0);
    }

    private void OpenCompressModal()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择要压缩的文件或文件夹", isError: true); return; }
        CompressArchiveName = sel.Count == 1
            ? (sel[0].IsDirectory ? sel[0].Name : Path.GetFileNameWithoutExtension(sel[0].Name))
            : DateTime.Now.ToString("yyyyMMdd");
        CompressPassword = string.Empty;
        CompressEnableSplit = false;
        RaisePropertyChanged(nameof(CompressAutoUpgradesToTar));
        RaisePropertyChanged(nameof(CompressOutputPreview));
        IsCompressModalOpen = true;
    }

    private async Task ExecuteCompressAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        IsCompressModalOpen = false;

        var srcPaths = sel.Select(x => x.FullPath).ToList();
        string destPath = FileOperationsEngine.DeduplicatePath(
            ArchiveEngine.ResolveCompressOutputPath(CurrentPath, CompressArchiveName, CompressFormat, srcPaths));

        ulong volBytes = 0;
        if (CompressEnableSplit && double.TryParse(CompressSplitValue.Trim(), out double val) && val > 0)
        {
            double mult = CompressSplitUnit switch { "KB" => 1024.0, "GB" => 1024.0 * 1024 * 1024, _ => 1024.0 * 1024 };
            volBytes = (ulong)(val * mult);
        }

        string pwd = CompressSupportsEncryption ? CompressPassword : string.Empty;
        if (CompressRememberPassword && !string.IsNullOrWhiteSpace(pwd))
            _host.RememberPasswordIfNeeded(pwd);

        var opt = new CompressOptions(
            Format: CompressFormat,
            Level: CompressLevel,
            Password: pwd,
            Solid: CompressSolid,
            VolumeSizeBytes: volBytes,
            ZipNumberedSplit: CompressZipNumberedSplit,
            ZipEncryptionMode: CompressZipEnc,
            Method: CompressFormat == "7z" ? Compress7zMethod : string.Empty,
            DictSizeBytes: CompressFormat == "7z" && Compress7zDictMb > 0 ? (uint)(Compress7zDictMb * 1024 * 1024) : 0u);

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在压缩 {Path.GetFileName(destPath)}", async (report, ct) =>
        {
            res = await ArchiveEngine.CompressAsync(srcPaths, destPath, opt, report, ct);
        });
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success, actionPath: res.Success ? (res.OutputPath ?? destPath) : null);
    }

    private void OpenBatchCompressModal()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先勾选或选中至少一个文件/文件夹", isError: true); return; }
        BatchCompressMergedName = DateTime.Now.ToString("yyyyMMdd");
        BatchCompressPassword = string.Empty;
        IsBatchCompressModalOpen = true;
    }

    private async Task ExecuteBatchCompressAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        IsBatchCompressModalOpen = false;

        string fmt = BatchCompressFormatKeys[Math.Clamp(BatchCompressFormatIndex, 0, BatchCompressFormatKeys.Length - 1)];
        string pwd = BatchCompressSupportsPassword ? BatchCompressPassword : string.Empty;
        if (BatchCompressRememberPassword && !string.IsNullOrWhiteSpace(pwd))
            _host.RememberPasswordIfNeeded(pwd);

        string targetDir = CurrentPath;
        int ok = 0;
        string? lastOutput = null;
        await _host.RunGlobalTaskAsync(BatchCompressSeparate ? $"分别批量压缩 ({fmt.ToUpperInvariant()})" : $"合并批量压缩 ({fmt.ToUpperInvariant()})", async (report, ct) =>
        {
            if (BatchCompressSeparate)
            {
                for (int i = 0; i < sel.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    string stem = sel[i].IsDirectory ? sel[i].Name : Path.GetFileNameWithoutExtension(sel[i].Name);
                    string outPath = FileOperationsEngine.DeduplicatePath(
                        ArchiveEngine.ResolveCompressOutputPath(targetDir, stem, fmt, [sel[i].FullPath]));
                    int idx = i;
                    var r = await ArchiveEngine.CompressAsync([sel[i].FullPath], outPath, new CompressOptions(fmt, 5, pwd, fmt == "7z"),
                        (p, _) => report((idx + p) / sel.Count, sel[idx].Name), ct);
                    if (r.Success) { ok++; lastOutput = r.OutputPath ?? outPath; }
                }
            }
            else
            {
                string name = string.IsNullOrWhiteSpace(BatchCompressMergedName) ? DateTime.Now.ToString("yyyyMMdd") : BatchCompressMergedName.Trim();
                var paths = sel.Select(x => x.FullPath).ToList();
                string outPath = FileOperationsEngine.DeduplicatePath(
                    ArchiveEngine.ResolveCompressOutputPath(targetDir, name, fmt, paths));
                var r = await ArchiveEngine.CompressAsync(paths, outPath, new CompressOptions(fmt, 5, pwd, fmt == "7z"), report, ct);
                if (r.Success) { ok = sel.Count; lastOutput = r.OutputPath ?? outPath; }
            }
        });

        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast($"批量压缩完成（成功 {ok}/{sel.Count}）", isError: ok == 0, isSuccess: ok > 0, actionPath: ok > 0 ? (lastOutput ?? CurrentPath) : null);
    }

    private void OpenExtractModalForSelected()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个压缩包", isError: true); return; }
        OpenExtractModal(sel[0].FullPath);
    }

    public void OpenExtractModal(string archivePath)
    {
        ExtractTargetArchive = archivePath;
        ExtractDestDir = Path.GetDirectoryName(archivePath) ?? CurrentPath;
        ExtractPassword = string.Empty;
        ExtractAutoPasswordBook = false;
        ExtractDeleteSource = AppSettingsStore.Current.DeleteSourceAfterExtract;
        IsExtractModalOpen = true;
    }

    private async Task ExecuteExtractAsync()
    {
        if (!File.Exists(ExtractTargetArchive)) return;
        IsExtractModalOpen = false;

        uint cp = ExtractCodePageIndex switch { 1 => 936u, 2 => 932u, 3 => 949u, 4 => 950u, _ => 0u };
        string destDir = string.IsNullOrWhiteSpace(ExtractDestDir) ? CurrentPath : ExtractDestDir;
        string finalSubDir = Path.Combine(destDir, SplitArchiveHelper.GetArchiveBaseName(SplitArchiveAdvancedEngine.Reconstruct(ExtractTargetArchive).PrimaryFile));

        ConflictStrategy conflictStrategy = ConflictStrategy.Overwrite;
        var conflict = await ArchiveEngine.DetectExtractConflictsAsync(
            ExtractTargetArchive, destDir, ExtractPassword, cp,
            extractToSubfolder: true, smartUnwrapSingleFolder: true);
        if (conflict.HasConflicts)
        {
            var chosen = await AskDecompressConflictStrategyAsync(finalSubDir, conflict);
            if (chosen == null) return;
            conflictStrategy = chosen.Value;
        }

        var passwordsToTry = ExtractAutoPasswordBook
            ? BuildPasswordCandidates(ExtractPassword)
            : new List<string> { ExtractPassword };
        var pwdBook = ExtractAutoPasswordBook ? AppSettingsStore.GetCommonPasswords() : null;
        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在解压 {Path.GetFileName(ExtractTargetArchive)}", async (report, ct) =>
        {
            foreach (string pwd in passwordsToTry)
            {
                ct.ThrowIfCancellationRequested();
                res = await ArchiveEngine.ExtractAsync(
                    ExtractTargetArchive,
                    destDir,
                    new ExtractOptions(
                        Password: pwd,
                        CodePage: cp,
                        ExtractToSubfolder: true,
                        NestedExtract: true,
                        MaxNestedDepth: 3,
                        DeleteSourceAfterExtract: ExtractDeleteSource,
                        PasswordBook: pwdBook,
                        SmartUnwrapSingleFolder: true,
                        AutoTryPasswordBook: ExtractAutoPasswordBook,
                        ConflictStrategy: conflictStrategy),
                    report,
                    ct);
                if (res.Success || res.IsCancelled || !res.IsPasswordError) break;
            }
        });

        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success, actionPath: res.Success ? res.OutputPath : null);
    }

    private List<string> BuildPasswordCandidates(string explicitPwd)
    {
        var list = new List<string>();
        if (!string.IsNullOrEmpty(explicitPwd)) list.Add(explicitPwd);
        list.Add(string.Empty);
        foreach (string saved in AppSettingsStore.GetCommonPasswords())
            if (!list.Contains(saved)) list.Add(saved);
        return list;
    }

    private void OpenBatchExtractConfig()
    {
        var selected = GetSelectedItems().Where(x => !x.IsDirectory && x.IsArchiveCandidate).Select(x => x.FullPath).ToList();
        if (selected.Count == 0)
            selected = VisibleEntries.Where(x => !x.IsDirectory && x.IsArchiveCandidate).Select(x => x.FullPath).ToList();
        if (selected.Count == 0) { _host.ShowToast("当前未选中且目录中无待解压的压缩包", isError: true); return; }

        var primarySet = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var primaries = new List<string>();
        foreach (string f in selected)
        {
            var group = SplitArchiveAdvancedEngine.Reconstruct(f);
            if (primarySet.Add(group.PrimaryFile)) primaries.Add(group.PrimaryFile);
        }

        _pendingBatchArchives = primaries;
        BatchExtractTargetCount = primaries.Count;
        BatchExtractPassword = string.Empty;
        BatchExtractToSameFolder = false;
        BatchExtractAutoPasswordBook = false;
        BatchExtractDeleteSource = false;
        RaisePropertyChanged(nameof(BatchExtractTodayFolderHint));
        IsBatchExtractConfigOpen = true;
    }

    private Task<(string Action, string Password, bool ApplyAll)> AskBatchRecoveryAsync(string fileName, string error)
    {
        var tcs = new TaskCompletionSource<(string, string, bool)>();
        _batchRecoveryTcs = tcs;
        Dispatcher.UIThread.Post(() =>
        {
            BatchRecoveryFileName = fileName;
            BatchRecoveryError = error;
            BatchRecoveryPassword = string.Empty;
            BatchRecoveryApplyToAll = true;
            IsBatchRecoveryOpen = true;
        });
        return tcs.Task;
    }

    private void ResolveBatchRecovery(string action)
    {
        IsBatchRecoveryOpen = false;
        _batchRecoveryTcs?.TrySetResult((action, BatchRecoveryPassword, BatchRecoveryApplyToAll));
        _batchRecoveryTcs = null;
    }

    private async Task ExecuteSmartBatchExtractAsync()
    {
        IsBatchExtractConfigOpen = false;
        if (_pendingBatchArchives.Count == 0) return;

        var archives = _pendingBatchArchives.ToList();
        bool sameFolder = BatchExtractToSameFolder;
        string baseOut = sameFolder ? Path.Combine(CurrentPath, DateTime.Now.ToString("yyyy-MM-dd")) : CurrentPath;

        ConflictStrategy conflictStrategy = ConflictStrategy.Overwrite;
        var conflict = await ArchiveEngine.DetectBatchExtractConflictsAsync(archives, CurrentPath, sameFolder, BatchExtractPassword);
        if (conflict.HasConflicts)
        {
            var chosen = await AskDecompressConflictStrategyAsync(baseOut, conflict);
            if (chosen == null) return;
            conflictStrategy = chosen.Value;
        }

        // Do NOT pre-create baseOut before extraction succeeds (avoids leaving empty folders when password is wrong)
        string failedDir = Path.Combine(CurrentPath, "批量解压失败存档");

        var cts = new CancellationTokenSource();
        _batchExtractCts = cts;
        IsBatchExtractRunning = true;
        BatchExtractProgress = 0;

        string activePwd = BatchExtractPassword;
        bool usePwdBook = BatchExtractAutoPasswordBook;
        var pwdBook = usePwdBook ? AppSettingsStore.GetCommonPasswords() : null;
        int succeeded = 0, skipped = 0;
        var sw = Stopwatch.StartNew();

        try
        {
            for (int i = 0; i < archives.Count; i++)
            {
                if (cts.IsCancellationRequested) break;
                string arc = archives[i];
                string fileName = Path.GetFileName(arc);
                int idx = i;

                while (!cts.IsCancellationRequested)
                {
                    Dispatcher.UIThread.Post(() =>
                    {
                        BatchExtractCurrentFile = fileName;
                        BatchExtractCounterText = $"正在解压第 {idx + 1} / {archives.Count} 个";
                    });

                    var candidates = usePwdBook
                        ? BuildPasswordCandidates(activePwd)
                        : new List<string> { activePwd };
                    OperationResult lastRes = new(false, "解压失败");
                    foreach (string pwd in candidates)
                    {
                        lastRes = await ArchiveEngine.ExtractAsync(
                            arc,
                            baseOut,
                            new ExtractOptions(
                                Password: pwd,
                                CodePage: 0,
                                ExtractToSubfolder: !sameFolder,
                                NestedExtract: true,
                                MaxNestedDepth: 3,
                                DeleteSourceAfterExtract: BatchExtractDeleteSource,
                                PasswordBook: pwdBook,
                                SmartUnwrapSingleFolder: !sameFolder,
                                AutoTryPasswordBook: usePwdBook,
                                ConflictStrategy: conflictStrategy),
                            (p, _) =>
                            {
                                double overall = (idx + Math.Clamp(p, 0, 1)) / archives.Count * 100.0;
                                string eta = overall > 2 && sw.Elapsed.TotalSeconds > 1
                                    ? $"预计剩余 {TimeSpan.FromSeconds(sw.Elapsed.TotalSeconds * (100.0 - overall) / overall):mm\\:ss}"
                                    : "正在估算剩余时间...";
                                Dispatcher.UIThread.Post(() => { BatchExtractProgress = overall; BatchExtractEtaText = eta; });
                            },
                            cts.Token);

                        if (lastRes.Success || lastRes.IsCancelled || !lastRes.IsPasswordError) break;
                    }

                    if (lastRes.Success) { succeeded++; break; }
                    if (lastRes.IsCancelled) break;

                    var (action, newPwd, applyAll) = await AskBatchRecoveryAsync(fileName, lastRes.Message);
                    if (action == "abort") { cts.Cancel(); break; }
                    if (action == "skip")
                    {
                        ArchiveEngine.MoveArchiveAndVolumesToFailedDir(arc, failedDir);
                        skipped++;
                        break;
                    }
                    if (!string.IsNullOrEmpty(newPwd))
                    {
                        if (applyAll) { activePwd = newPwd; _host.RememberPasswordIfNeeded(newPwd); }
                        else
                        {
                            var retry = await ArchiveEngine.ExtractAsync(
                                arc,
                                baseOut,
                                new ExtractOptions(
                                    Password: newPwd,
                                    CodePage: 0,
                                    ExtractToSubfolder: !sameFolder,
                                    NestedExtract: true,
                                    MaxNestedDepth: 3,
                                    DeleteSourceAfterExtract: BatchExtractDeleteSource,
                                    PasswordBook: pwdBook,
                                    SmartUnwrapSingleFolder: !sameFolder,
                                    AutoTryPasswordBook: usePwdBook,
                                    ConflictStrategy: conflictStrategy),
                                null,
                                cts.Token);
                            if (retry.Success) { succeeded++; break; }
                        }
                    }
                }
            }
        }
        finally
        {
            _batchExtractCts = null;
            IsBatchExtractRunning = false;
            IsBatchRecoveryOpen = false;
            LoadDirectoryAsync(CurrentPath);
            _host.ShowToast($"批量解压结束：成功 {succeeded} 个，跳过 {skipped} 个", isError: succeeded == 0 && skipped > 0, isSuccess: succeeded > 0, actionPath: succeeded > 0 ? baseOut : null);
        }
    }

    private async Task ScanBinaryCorrectionsAsync()
    {
        var targets = GetSelectedItems().Where(x => !x.IsDirectory).Select(x => x.FullPath).ToList();
        if (targets.Count == 0)
            targets = VisibleEntries.Where(x => !x.IsDirectory).Select(x => x.FullPath).ToList();

        var plan = await Task.Run(() => ArchiveEngine.ScanBinaryCorrections(targets));
        CorrectionItems.Clear();
        foreach (var item in plan) CorrectionItems.Add(item);
        if (plan.Count == 0)
        {
            _host.ShowToast("扫描完成：未发现伪装或损坏的分卷/文件后缀", isSuccess: true);
            return;
        }
        IsCorrectionModalOpen = true;
    }

    private async Task ExecuteBinaryCorrectionsAsync()
    {
        var items = CorrectionItems.ToList();
        IsCorrectionModalOpen = false;
        var jobs = items.Select(it => (it.SourcePath, it.TargetName)).ToList();
        var results = await Task.Run(() => SplitArchiveBinaryInspector.ExecutePlannedBatchRenames(jobs));
        int fixedCount = results.Count;
        string? firstFixed = results.FirstOrDefault().FinalPath;
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(
            $"已完成真伪分卷与后缀纠错 {fixedCount}/{items.Count} 项",
            isError: fixedCount == 0,
            isSuccess: fixedCount > 0,
            actionPath: firstFixed);
    }

    private async Task PreviewSelectedArchiveAsync()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个压缩包以预览内容", isError: true); return; }
        string target = sel[0].FullPath;

        PreviewArchiveTitle = Path.GetFileName(target);
        PreviewStatus = "正在零解压读取目录...";
        PreviewFilter = string.Empty;
        _allPreviewEntries = [];
        PreviewEntries.Clear();
        _previewArchivePath = target;
        IsPreviewModalOpen = true;

        var (entries, err) = await ArchiveEngine.ListEntriesAsync(target, ExtractPassword);
        Dispatcher.UIThread.Post(() =>
        {
            _allPreviewEntries = entries.Select(e => new ArchivePreviewRow(e)).ToList();
            FilterPreviewEntries();
            PreviewStatus = string.IsNullOrEmpty(err) ? $"共 {entries.Count} 个条目（勾选条目可定向提取）" : $"读取提示: {err}";
        });
    }

    private void FilterPreviewEntries()
    {
        PreviewEntries.Clear();
        IEnumerable<ArchivePreviewRow> seq = _allPreviewEntries;
        if (!string.IsNullOrWhiteSpace(PreviewFilter))
            seq = seq.Where(x => x.Name.Contains(PreviewFilter.Trim(), StringComparison.OrdinalIgnoreCase));
        foreach (var e in seq.Take(1000)) PreviewEntries.Add(e);
    }

    private void ToggleSelectAllPreviewEntries()
    {
        if (PreviewEntries.Count == 0) return;
        bool targetState = PreviewEntries.Any(r => !r.IsSelected);
        foreach (var row in PreviewEntries) row.IsSelected = targetState;
    }

    private async Task ExtractSelectedPreviewEntriesAsync()
    {
        if (string.IsNullOrWhiteSpace(_previewArchivePath) || !File.Exists(_previewArchivePath)) return;
        var selectedNames = _allPreviewEntries.Where(r => r.IsSelected).Select(r => r.Name).ToList();
        if (selectedNames.Count == 0)
        {
            _host.ShowToast("请先勾选至少一个要定向提取的压缩包内文件或目录", isError: true);
            return;
        }
        string? destDir = await _host.FilePicker.PickDirectoryAsync("选择定向提取输出目录", CurrentPath);
        if (string.IsNullOrWhiteSpace(destDir)) return;

        IsPreviewModalOpen = false;
        string arcPath = _previewArchivePath;

        ConflictStrategy conflictStrategy = ConflictStrategy.Overwrite;
        var conflict = await ArchiveEngine.DetectExtractConflictsAsync(
            arcPath, destDir, ExtractPassword, 0,
            extractToSubfolder: false, smartUnwrapSingleFolder: false, selectedEntryNames: selectedNames);
        if (conflict.HasConflicts)
        {
            var chosen = await AskDecompressConflictStrategyAsync(destDir, conflict);
            if (chosen == null) return;
            conflictStrategy = chosen.Value;
        }

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"定向提取 {selectedNames.Count} 项", async (report, ct) =>
        {
            res = await ArchiveEngine.ExtractSelectedEntriesAsync(
                arcPath, destDir, selectedNames, ExtractPassword, 0, report, ct,
                conflictStrategy: conflictStrategy, autoTryPasswordBook: false);
        });
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success, actionPath: res.Success ? res.OutputPath : null);
    }

    private async Task DetectMagicSelectedAsync()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个文件进行魔数检测", isError: true); return; }
        var (res, plan) = await Task.Run(() =>
        {
            var m = FileDetector.InspectFile(sel[0].FullPath);
            var p = SplitArchiveBinaryInspector.PlanBatchCorrections([sel[0].FullPath]).FirstOrDefault();
            return (m, p);
        });
        string msg = $"真实格式: {res.FormatName} (.{res.DetectedExt})";
        if (plan != null && plan.NeedsFix)
            msg += $" · 【{plan.CategoryBadge}】建议改为 {plan.SuggestedName}（{plan.Reason}）";
        else if (res.EmbeddedArchiveOffset > 0)
            msg += $" · 发现尾部嵌套包 ({res.EmbeddedArchiveFormat})";
        else
            msg += " · 格式与后缀一致";
        _host.ShowToast(msg, isError: plan?.NeedsFix == true, durationMs: 6500);
    }

    private void OpenHexViewerForSelected()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个文件", isError: true); return; }
        bool isText = sel[0].Extension is "txt" or "md" or "json" or "xml" or "cs" or "kt" or "cpp" or "h" or "yml" or "yaml" or "ini" or "log" or "bat";
        OpenHexViewerForPath(sel[0].FullPath, isText);
    }

    private void OpenHexViewerForPath(string filePath, bool textMode)
    {
        _hexFilePath = filePath;
        HexFileTitle = Path.GetFileName(filePath);
        HexIsTextMode = textMode;
        _hexPageIndex = 0;
        HexIsEditMode = false;
        HexSearchKeyword = string.Empty;
        HexSearchStatus = string.Empty;
        LoadHexOrTextContent();
        IsHexModalOpen = true;
    }

    private void CloseHexViewer()
    {
        string path = _hexFilePath;
        HexIsEditMode = false;
        IsHexModalOpen = false;
        if (!string.IsNullOrEmpty(path)) MarkRecentlyViewedAndScroll(path);
    }

    private void LoadHexOrTextContent()
    {
        if (!File.Exists(_hexFilePath)) return;
        try
        {
            var res = HexIsTextMode
                ? TextViewerEngine.ReadTextChunk(_hexFilePath, _hexPageIndex, HexEncoding)
                : TextViewerEngine.ReadHexChunk(_hexFilePath, _hexPageIndex);
            _hexPageIndex = res.PageIndex;
            _hexTotalPages = res.TotalPages;
            HexContent = res.Text;
            HexCanEdit = HexIsTextMode && !res.IsTruncatedForEdit && res.TotalPages == 1;
            HexPageSummary = $"第 {res.PageIndex + 1} / {res.TotalPages} 页 · {FormatBytes(res.TotalBytes)} · {res.EncodingName}";
            RaisePropertyChanged(nameof(HexHasMultiPages));
        }
        catch (Exception ex)
        {
            HexContent = $"读取失败: {ex.Message}";
            HexCanEdit = false;
        }
    }

    private async Task SearchInHexFileAsync()
    {
        if (!File.Exists(_hexFilePath) || string.IsNullOrWhiteSpace(HexSearchKeyword)) return;
        string path = _hexFilePath, kw = HexSearchKeyword, enc = HexEncoding;
        var (count, firstPage, snippet) = await Task.Run(() => TextViewerEngine.SearchInFile(path, kw, enc));
        if (count == 0)
        {
            HexSearchStatus = $"未找到 \"{kw}\"";
            return;
        }
        HexSearchStatus = $"全文件共找到 {count} 处匹配（首次出现在第 {firstPage + 1} 页）：{snippet}";
        if (firstPage >= 0 && firstPage != _hexPageIndex && HexIsTextMode)
        {
            _hexPageIndex = firstPage;
            LoadHexOrTextContent();
        }
    }

    private void ToggleHexEditMode()
    {
        if (!HexIsTextMode) return;
        if (!HexCanEdit)
        {
            _host.ShowToast("该文件超过 2MB 或分多页加载，为保护原文件已锁定为只读分页浏览", isError: true);
            return;
        }
        HexIsEditMode = !HexIsEditMode;
    }

    private void SaveHexTextFile()
    {
        if (!File.Exists(_hexFilePath) || !HexIsEditMode) return;
        try
        {
            TextViewerEngine.SaveTextFile(_hexFilePath, HexContent, HexEncoding);
            HexIsEditMode = false;
            TroubleshootLogEngine.Info("TextEditor", $"已保存文本文件: {Path.GetFileName(_hexFilePath)} ({HexEncoding})");
            _host.ShowToast($"已按 {HexEncoding} 编码保存 {Path.GetFileName(_hexFilePath)}", isSuccess: true);
            LoadHexOrTextContent();
        }
        catch (Exception ex)
        {
            _host.ShowToast($"保存失败: {ex.Message}", isError: true);
        }
    }

    private async Task OpenPropertiesForSelectedAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        var item = sel[0];
        _propsFilePath = item.FullPath;
        PropsTitle = item.Name;
        var lines = new List<string>
        {
            $"完整路径: {item.FullPath}",
            $"类型: {(item.IsDirectory ? "文件夹" : item.TypeLabel)}",
            $"大小: {item.SizeText} ({item.SizeBytes:N0} 字节)",
            $"修改时间: {item.ModifiedText}"
        };
        if (!item.IsDirectory)
        {
            var magic = FileDetector.InspectFile(item.FullPath);
            lines.Add($"二进制魔数: {magic.FormatName} (.{magic.DetectedExt})");
            if (magic.IsDisguised) lines.Add($"伪装警告: {magic.Recommendation}");
        }
        PropsBody = string.Join(Environment.NewLine, lines);
        PropsSha256 = item.IsDirectory ? "（文件夹不计算 SHA-256）" : "正在流式计算 SHA-256...";
        IsPropsModalOpen = true;

        if (!item.IsDirectory)
        {
            string sha = await FileOperationsEngine.ComputeSha256Async(item.FullPath);
            Dispatcher.UIThread.Post(() => PropsSha256 = sha);
        }
    }

    private void ClosePropertiesModal()
    {
        string path = _propsFilePath;
        IsPropsModalOpen = false;
        if (!string.IsNullOrEmpty(path)) MarkRecentlyViewedAndScroll(path);
    }

    public void HandleDroppedPaths(IEnumerable<string> paths)
    {
        var list = paths.Where(p => File.Exists(p) || Directory.Exists(p)).ToList();
        if (list.Count == 0) return;
        if (list.Count == 1 && Directory.Exists(list[0])) { NavigateTo(list[0], pushHistory: true); return; }
        if (list.Count == 1 && File.Exists(list[0]))
        {
            var magic = FileDetector.InspectFile(list[0]);
            if (magic.IsArchive || magic.EmbeddedArchiveOffset > 0) { OpenExtractModal(list[0]); return; }
        }

        _ = HandleDroppedTransferAsync(list);
    }

    private async Task HandleDroppedTransferAsync(List<string> list)
    {
        var (transferred, skipped, cancelled) = await TransferWithConflictResolutionAsync(list, CurrentPath, isMove: false);
        LoadDirectoryAsync(CurrentPath);
        if (cancelled)
            _host.ShowToast($"已取消剩余拖入冲突处理（已复制 {transferred} 项，跳过 {skipped} 项）");
        else if (transferred > 0 || skipped > 0)
            _host.ShowToast(skipped > 0 ? $"已复制 {transferred} 项，跳过 {skipped} 项" : $"已复制拖入的 {transferred} 项", isSuccess: transferred > 0);
    }
}
