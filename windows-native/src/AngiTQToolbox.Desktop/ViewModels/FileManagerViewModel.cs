using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Windows.Input;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class QuickPlaceItem
{
    public string Name { get; init; } = string.Empty;
    public string Path { get; init; } = string.Empty;
    public string Tag { get; init; } = "DIR";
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
    public bool IsArchiveCandidate { get; init; }
    public bool IsApk => Extension.Equals("apk", StringComparison.OrdinalIgnoreCase);
    public bool IsImage => FileDetector.ImageExtensions.Contains(Extension);
    public bool IsMedia => Extension is "mp4" or "mkv" or "mov" or "avi" or "webm" or "mp3" or "flac" or "wav" or "aac" or "m4s";

    public bool IsSelected
    {
        get => _isSelected;
        set => SetProperty(ref _isSelected, value);
    }

    public Bitmap? Thumbnail
    {
        get => _thumbnail;
        set => SetProperty(ref _thumbnail, value);
    }
}

public sealed class FileManagerViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private readonly List<FileEntryItem> _allEntries = [];
    private List<ArchiveEntryInfo> _allPreviewEntries = [];
    private List<string> _clipboardPaths = [];
    private bool _clipboardIsCut;
    private CancellationTokenSource? _thumbLoadCts;
    private int _lastClickedIndex = -1;

    private string _currentPath;
    private string _pathInput;
    private bool _isEditingPath;
    private string _searchQuery = string.Empty;
    private int _sortModeIndex;
    private bool _isGridView;
    private bool _showHidden;
    private bool _isLoading;
    private string _statusSummary = string.Empty;
    private int _selectedCount;
    private int _selectedArchiveCount;

    // Single Compress Modal
    private bool _isCompressModalOpen;
    private string _compressArchiveName = "Archive";
    private int _compressFormatIndex;
    private int _compressLevel = 5;
    private string _compressPassword = string.Empty;
    private bool _compressRememberPassword;
    private bool _compressSolid = true;
    private string _compressSplitMb = "0";
    private bool _compressZipNumberedSplit = true;

    // Batch Compress Modal (exact v2.0.11)
    private bool _isBatchCompressModalOpen;
    private int _batchCompressFormatIndex; // 0 = ZIP, 1 = 7Z
    private bool _batchCompressSeparate;   // false = 合并打包, true = 分别打包
    private string _batchCompressMergedName = string.Empty;
    private string _batchCompressPassword = string.Empty;
    private bool _batchCompressRememberPassword;

    // Single Extract Modal
    private bool _isExtractModalOpen;
    private string _extractTargetArchive = string.Empty;
    private string _extractDestDir = string.Empty;
    private string _extractPassword = string.Empty;
    private bool _extractToSubfolder = true;
    private int _extractCodePageIndex;

    // Smart Batch Extract Config + Live Progress + Interactive Recovery Modal (exact v2.0.11)
    private bool _isBatchExtractConfigOpen;
    private int _batchExtractTargetCount;
    private bool _batchExtractToTodayFolder;
    private string _batchExtractPassword = string.Empty;
    private bool _isBatchExtractRunning;
    private double _batchExtractProgress;
    private string _batchExtractCurrentFile = string.Empty;
    private string _batchExtractCounterText = string.Empty;
    private string _batchExtractEtaText = string.Empty;
    private CancellationTokenSource? _batchExtractCts;

    private bool _isBatchRecoveryOpen;
    private string _batchRecoveryFileName = string.Empty;
    private string _batchRecoveryError = string.Empty;
    private string _batchRecoveryPassword = string.Empty;
    private bool _batchRecoveryApplyToAll = true;
    private TaskCompletionSource<int>? _batchRecoveryTcs; // 0=retry, 1=skip&move, 2=abort

    // Conflict Strategy Modal (exact v2.0.11 for Paste & Extract)
    private bool _isConflictModalOpen;
    private string _conflictTitle = string.Empty;
    private string _conflictSummary = string.Empty;
    private bool _conflictHasSamePath;
    private Action<ConflictStrategy>? _onConflictResolved;

    // Archive Entry Preview Modal
    private bool _isPreviewModalOpen;
    private string _previewArchiveTitle = string.Empty;
    private string _previewStatus = string.Empty;
    private string _previewFilter = string.Empty;

    // Hex / Text Viewer Modal (exact v2.0.11)
    private bool _isHexModalOpen;
    private string _hexFileTitle = string.Empty;
    private bool _hexIsTextMode;
    private string _hexContent = string.Empty;
    private string _hexFilePath = string.Empty;

    // Properties & SHA-256 Modal (exact v2.0.11)
    private bool _isPropsModalOpen;
    private string _propsTitle = string.Empty;
    private string _propsBody = string.Empty;
    private string _propsSha256 = "计算中...";

    // Prompt Modal (New Folder / Rename)
    private bool _isPromptModalOpen;
    private string _promptTitle = string.Empty;
    private string _promptValue = string.Empty;
    private Action<string>? _promptOnConfirm;

    public FileManagerViewModel(MainWindowViewModel host, string? initialPathArg)
    {
        _host = host;
        var settings = AppSettingsStore.Current;
        _isGridView = settings.IsGridView;
        _showHidden = settings.ShowHidden;
        _compressRememberPassword = settings.RememberCompressPassword;
        _batchCompressRememberPassword = settings.RememberCompressPassword;
        if (settings.RememberCompressPassword && !string.IsNullOrEmpty(settings.SavedCompressPasswordEnc))
        {
            string saved = AppSettingsStore.DecryptPassword(settings.SavedCompressPasswordEnc);
            _compressPassword = saved;
            _batchCompressPassword = saved;
        }

        string startDir = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        if (string.IsNullOrEmpty(startDir) || !Directory.Exists(startDir))
            startDir = Directory.GetCurrentDirectory();

        string? autoArchiveToOpen = null;
        if (!string.IsNullOrWhiteSpace(initialPathArg))
        {
            if (Directory.Exists(initialPathArg)) startDir = initialPathArg;
            else if (File.Exists(initialPathArg))
            {
                startDir = Path.GetDirectoryName(initialPathArg) ?? startDir;
                autoArchiveToOpen = initialPathArg;
            }
        }

        _currentPath = startDir;
        _pathInput = startDir;

        QuickPlaces = new ObservableCollection<QuickPlaceItem>();
        Drives = new ObservableCollection<QuickPlaceItem>();
        Favorites = new ObservableCollection<QuickPlaceItem>();
        Breadcrumbs = new ObservableCollection<BreadcrumbItem>();
        VisibleEntries = new ObservableCollection<FileEntryItem>();
        PreviewEntries = new ObservableCollection<ArchiveEntryInfo>();

        NavigateToCommand = new RelayCommand(p => { if (p is string path) NavigateTo(path); });
        NavigateUpCommand = new RelayCommand(NavigateUp);
        GoToPathInputCommand = new RelayCommand(() => { IsEditingPath = false; NavigateTo(PathInput); });
        ToggleEditPathCommand = new RelayCommand(() => IsEditingPath = !IsEditingPath);
        RefreshCommand = new RelayCommand(() => LoadDirectoryAsync(CurrentPath));
        ToggleViewModeCommand = new RelayCommand(() =>
        {
            IsGridView = !IsGridView;
            AppSettingsStore.Update(s => s.IsGridView = IsGridView);
        });
        SelectAllCommand = new RelayCommand(SelectAll);
        ClearSelectionCommand = new RelayCommand(ClearSelection);
        AddFavoriteCommand = new RelayCommand(AddCurrentToFavorites);
        OpenCurrentInExplorerCommand = new RelayCommand(() => FileOperationsEngine.RevealInExplorer(CurrentPath));

        NewFolderCommand = new RelayCommand(OpenNewFolderPrompt);
        RenameSelectedCommand = new RelayCommand(OpenRenamePrompt);
        CopySelectedCommand = new RelayCommand(() => CaptureClipboard(cut: false));
        CutSelectedCommand = new RelayCommand(() => CaptureClipboard(cut: true));
        PasteCommand = new RelayCommand(RequestPaste);
        DeleteSelectedCommand = new AsyncRelayCommand(() => DeleteSelectedAsync(permanent: false));
        PermanentDeleteSelectedCommand = new AsyncRelayCommand(() => DeleteSelectedAsync(permanent: true));

        OpenCompressModalCommand = new RelayCommand(OpenCompressModal);
        ConfirmCompressCommand = new AsyncRelayCommand(ConfirmCompressAsync);
        CloseCompressModalCommand = new RelayCommand(() => IsCompressModalOpen = false);

        OpenBatchCompressModalCommand = new RelayCommand(OpenBatchCompressModal);
        ConfirmBatchCompressCommand = new AsyncRelayCommand(ConfirmBatchCompressAsync);
        CloseBatchCompressModalCommand = new RelayCommand(() => IsBatchCompressModalOpen = false);

        OpenExtractModalCommand = new RelayCommand(OpenExtractModalForSelection);
        ConfirmExtractCommand = new AsyncRelayCommand(ConfirmExtractAsync);
        CloseExtractModalCommand = new RelayCommand(() => IsExtractModalOpen = false);

        OpenBatchExtractModalCommand = new RelayCommand(OpenBatchExtractModal);
        StartBatchExtractCommand = new AsyncRelayCommand(RunSmartBatchExtractAsync);
        CloseBatchExtractModalCommand = new RelayCommand(() => IsBatchExtractConfigOpen = false);
        CancelBatchExtractCommand = new RelayCommand(() => _batchExtractCts?.Cancel());
        BatchRecoveryRetryCommand = new RelayCommand(() => { IsBatchRecoveryOpen = false; _batchRecoveryTcs?.TrySetResult(0); });
        BatchRecoverySkipCommand = new RelayCommand(() => { IsBatchRecoveryOpen = false; _batchRecoveryTcs?.TrySetResult(1); });
        BatchRecoveryAbortCommand = new RelayCommand(() => { IsBatchRecoveryOpen = false; _batchRecoveryTcs?.TrySetResult(2); });

        ResolveConflictOverwriteCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Overwrite));
        ResolveConflictRenameCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Rename));
        ResolveConflictSkipCommand = new RelayCommand(() => ResolveConflict(ConflictStrategy.Skip));
        CancelConflictCommand = new RelayCommand(() => { IsConflictModalOpen = false; _onConflictResolved = null; });

        PreviewSelectedArchiveCommand = new AsyncRelayCommand(PreviewSelectedArchiveAsync);
        ClosePreviewModalCommand = new RelayCommand(() => IsPreviewModalOpen = false);
        DetectMagicSelectedCommand = new AsyncRelayCommand(DetectMagicSelectedAsync);

        OpenHexViewerCommand = new RelayCommand(OpenHexViewerForSelected);
        ToggleHexModeCommand = new RelayCommand(() => { HexIsTextMode = !HexIsTextMode; LoadHexOrTextContent(); });
        CloseHexModalCommand = new RelayCommand(() => IsHexModalOpen = false);

        OpenPropertiesCommand = new AsyncRelayCommand(OpenPropertiesForSelectedAsync);
        ClosePropsModalCommand = new RelayCommand(() => IsPropsModalOpen = false);

        RevealSelectedInExplorerCommand = new RelayCommand(() =>
        {
            var sel = GetSelectedItems();
            if (sel.Count > 0) FileOperationsEngine.RevealInExplorer(sel[0].FullPath);
        });
        OpenWithSystemDefaultCommand = new RelayCommand(() =>
        {
            var sel = GetSelectedItems();
            if (sel.Count > 0) NativeCoreBridge.ShellExecuteOpen(sel[0].FullPath, CurrentPath);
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

        RebuildBreadcrumbs(_currentPath);
        LoadPlacesAsync();
        LoadDirectoryAsync(_currentPath);

        if (autoArchiveToOpen != null)
            Dispatcher.UIThread.Post(() => OpenExtractModal(autoArchiveToOpen));
    }

    public ObservableCollection<QuickPlaceItem> QuickPlaces { get; }
    public ObservableCollection<QuickPlaceItem> Drives { get; }
    public ObservableCollection<QuickPlaceItem> Favorites { get; }
    public ObservableCollection<BreadcrumbItem> Breadcrumbs { get; }
    public ObservableCollection<FileEntryItem> VisibleEntries { get; }
    public ObservableCollection<ArchiveEntryInfo> PreviewEntries { get; }
    public ObservableCollection<string> CommonPasswords => _host.CommonPasswords;

    public static string[] CompressFormats { get; } = ["7z", "zip", "tar", "gz", "xz", "wim"];
    public static string[] BatchCompressFormats { get; } = ["ZIP 归档 (.zip)", "7Z 归档 (.7z)"];
    public static string[] SortModes { get; } = ["按名称", "按大小", "按修改时间", "按类型"];
    public static string[] CodePageOptions { get; } = ["自动检测 (UTF-8 / 系统)", "简体中文 GBK (CP936)", "日语 Shift-JIS (CP932)", "韩语 EUC-KR (CP949)", "繁体中文 Big5 (CP950)"];

    public ICommand NavigateToCommand { get; }
    public ICommand NavigateUpCommand { get; }
    public ICommand GoToPathInputCommand { get; }
    public ICommand ToggleEditPathCommand { get; }
    public ICommand RefreshCommand { get; }
    public ICommand ToggleViewModeCommand { get; }
    public ICommand SelectAllCommand { get; }
    public ICommand ClearSelectionCommand { get; }
    public ICommand AddFavoriteCommand { get; }
    public ICommand OpenCurrentInExplorerCommand { get; }
    public ICommand NewFolderCommand { get; }
    public ICommand RenameSelectedCommand { get; }
    public ICommand CopySelectedCommand { get; }
    public ICommand CutSelectedCommand { get; }
    public ICommand PasteCommand { get; }
    public ICommand DeleteSelectedCommand { get; }
    public ICommand PermanentDeleteSelectedCommand { get; }
    public ICommand OpenCompressModalCommand { get; }
    public ICommand ConfirmCompressCommand { get; }
    public ICommand CloseCompressModalCommand { get; }
    public ICommand OpenBatchCompressModalCommand { get; }
    public ICommand ConfirmBatchCompressCommand { get; }
    public ICommand CloseBatchCompressModalCommand { get; }
    public ICommand OpenExtractModalCommand { get; }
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
    public ICommand PreviewSelectedArchiveCommand { get; }
    public ICommand ClosePreviewModalCommand { get; }
    public ICommand DetectMagicSelectedCommand { get; }
    public ICommand OpenHexViewerCommand { get; }
    public ICommand ToggleHexModeCommand { get; }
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

    public string CurrentPath { get => _currentPath; private set => SetProperty(ref _currentPath, value); }
    public string PathInput { get => _pathInput; set => SetProperty(ref _pathInput, value); }
    public bool IsEditingPath { get => _isEditingPath; set => SetProperty(ref _isEditingPath, value); }

    public string SearchQuery
    {
        get => _searchQuery;
        set { if (SetProperty(ref _searchQuery, value)) ApplyFilterAndSort(); }
    }

    public int SortModeIndex
    {
        get => _sortModeIndex;
        set { if (SetProperty(ref _sortModeIndex, value)) ApplyFilterAndSort(); }
    }

    public bool IsGridView
    {
        get => _isGridView;
        set
        {
            if (SetProperty(ref _isGridView, value))
            {
                RaisePropertyChanged(nameof(IsListView));
                RaisePropertyChanged(nameof(ViewToggleLabel));
            }
        }
    }
    public bool IsListView => !_isGridView;
    public string ViewToggleLabel => _isGridView ? "列表视图" : "网格视图";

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
        private set { if (SetProperty(ref _selectedCount, value)) RaisePropertyChanged(nameof(HasSelection)); }
    }
    public bool HasSelection => _selectedCount > 0;
    public int SelectedArchiveCount
    {
        get => _selectedArchiveCount;
        private set { if (SetProperty(ref _selectedArchiveCount, value)) RaisePropertyChanged(nameof(HasSelectedArchives)); }
    }
    public bool HasSelectedArchives => _selectedArchiveCount > 0;
    public bool HasClipboard => _clipboardPaths.Count > 0;

    // Compress modal bindings
    public bool IsCompressModalOpen { get => _isCompressModalOpen; set => SetProperty(ref _isCompressModalOpen, value); }
    public string CompressArchiveName { get => _compressArchiveName; set => SetProperty(ref _compressArchiveName, value); }
    public int CompressFormatIndex { get => _compressFormatIndex; set => SetProperty(ref _compressFormatIndex, value); }
    public int CompressLevel { get => _compressLevel; set => SetProperty(ref _compressLevel, value); }
    public string CompressPassword { get => _compressPassword; set => SetProperty(ref _compressPassword, value); }
    public bool CompressRememberPassword { get => _compressRememberPassword; set => SetProperty(ref _compressRememberPassword, value); }
    public bool CompressSolid { get => _compressSolid; set => SetProperty(ref _compressSolid, value); }
    public string CompressSplitMb { get => _compressSplitMb; set => SetProperty(ref _compressSplitMb, value); }
    public bool CompressZipNumberedSplit { get => _compressZipNumberedSplit; set => SetProperty(ref _compressZipNumberedSplit, value); }

    // Batch Compress bindings
    public bool IsBatchCompressModalOpen { get => _isBatchCompressModalOpen; set => SetProperty(ref _isBatchCompressModalOpen, value); }
    public int BatchCompressFormatIndex { get => _batchCompressFormatIndex; set => SetProperty(ref _batchCompressFormatIndex, value); }
    public bool BatchCompressSeparate
    {
        get => _batchCompressSeparate;
        set { if (SetProperty(ref _batchCompressSeparate, value)) RaisePropertyChanged(nameof(BatchCompressMerged)); }
    }
    public bool BatchCompressMerged => !_batchCompressSeparate;
    public string BatchCompressMergedName { get => _batchCompressMergedName; set => SetProperty(ref _batchCompressMergedName, value); }
    public string BatchCompressPassword { get => _batchCompressPassword; set => SetProperty(ref _batchCompressPassword, value); }
    public bool BatchCompressRememberPassword { get => _batchCompressRememberPassword; set => SetProperty(ref _batchCompressRememberPassword, value); }

    // Single Extract bindings
    public bool IsExtractModalOpen { get => _isExtractModalOpen; set => SetProperty(ref _isExtractModalOpen, value); }
    public string ExtractTargetArchive { get => _extractTargetArchive; set => SetProperty(ref _extractTargetArchive, value); }
    public string ExtractDestDir { get => _extractDestDir; set => SetProperty(ref _extractDestDir, value); }
    public string ExtractPassword { get => _extractPassword; set => SetProperty(ref _extractPassword, value); }
    public bool ExtractToSubfolder { get => _extractToSubfolder; set => SetProperty(ref _extractToSubfolder, value); }
    public int ExtractCodePageIndex { get => _extractCodePageIndex; set => SetProperty(ref _extractCodePageIndex, value); }

    // Smart Batch Extract bindings
    public bool IsBatchExtractConfigOpen { get => _isBatchExtractConfigOpen; set => SetProperty(ref _isBatchExtractConfigOpen, value); }
    public int BatchExtractTargetCount { get => _batchExtractTargetCount; set => SetProperty(ref _batchExtractTargetCount, value); }
    public bool BatchExtractToTodayFolder { get => _batchExtractToTodayFolder; set => SetProperty(ref _batchExtractToTodayFolder, value); }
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

    // Conflict modal bindings
    public bool IsConflictModalOpen { get => _isConflictModalOpen; set => SetProperty(ref _isConflictModalOpen, value); }
    public string ConflictTitle { get => _conflictTitle; set => SetProperty(ref _conflictTitle, value); }
    public string ConflictSummary { get => _conflictSummary; set => SetProperty(ref _conflictSummary, value); }
    public bool ConflictHasSamePath { get => _conflictHasSamePath; set => SetProperty(ref _conflictHasSamePath, value); }

    // Preview modal bindings
    public bool IsPreviewModalOpen { get => _isPreviewModalOpen; set => SetProperty(ref _isPreviewModalOpen, value); }
    public string PreviewArchiveTitle { get => _previewArchiveTitle; set => SetProperty(ref _previewArchiveTitle, value); }
    public string PreviewStatus { get => _previewStatus; set => SetProperty(ref _previewStatus, value); }
    public string PreviewFilter
    {
        get => _previewFilter;
        set { if (SetProperty(ref _previewFilter, value)) FilterPreviewEntries(); }
    }

    // Hex / Text viewer bindings
    public bool IsHexModalOpen { get => _isHexModalOpen; set => SetProperty(ref _isHexModalOpen, value); }
    public string HexFileTitle { get => _hexFileTitle; set => SetProperty(ref _hexFileTitle, value); }
    public bool HexIsTextMode
    {
        get => _hexIsTextMode;
        set { if (SetProperty(ref _hexIsTextMode, value)) RaisePropertyChanged(nameof(HexModeButtonText)); }
    }
    public string HexModeButtonText => _hexIsTextMode ? "切换 Hex 十六进制" : "切换 UTF-8 文本";
    public string HexContent { get => _hexContent; set => SetProperty(ref _hexContent, value); }

    // Properties modal bindings
    public bool IsPropsModalOpen { get => _isPropsModalOpen; set => SetProperty(ref _isPropsModalOpen, value); }
    public string PropsTitle { get => _propsTitle; set => SetProperty(ref _propsTitle, value); }
    public string PropsBody { get => _propsBody; set => SetProperty(ref _propsBody, value); }
    public string PropsSha256 { get => _propsSha256; set => SetProperty(ref _propsSha256, value); }

    // Generic input prompt bindings
    public bool IsPromptModalOpen { get => _isPromptModalOpen; set => SetProperty(ref _isPromptModalOpen, value); }
    public string PromptTitle { get => _promptTitle; set => SetProperty(ref _promptTitle, value); }
    public string PromptValue { get => _promptValue; set => SetProperty(ref _promptValue, value); }

    public string? GetFirstSelectedPath() => GetSelectedItems().FirstOrDefault()?.FullPath;

    public void UpdateSelectionCounts()
    {
        int total = 0, arch = 0;
        foreach (var item in VisibleEntries)
        {
            if (item.IsSelected)
            {
                total++;
                if (!item.IsDirectory && item.IsArchiveCandidate && !SplitArchiveHelper.IsContinuationVolume(item.FullPath))
                    arch++;
            }
        }
        SelectedCount = total;
        SelectedArchiveCount = arch;
    }

    public void HandleItemClick(FileEntryItem item, bool ctrl, bool shift)
    {
        int idx = VisibleEntries.IndexOf(item);
        if (shift && _lastClickedIndex >= 0 && idx >= 0)
        {
            int lo = Math.Min(_lastClickedIndex, idx);
            int hi = Math.Max(_lastClickedIndex, idx);
            if (!ctrl) foreach (var e in VisibleEntries) e.IsSelected = false;
            for (int i = lo; i <= hi; i++) VisibleEntries[i].IsSelected = true;
        }
        else if (ctrl)
        {
            item.IsSelected = !item.IsSelected;
            _lastClickedIndex = idx;
        }
        else
        {
            foreach (var e in VisibleEntries) e.IsSelected = ReferenceEquals(e, item);
            _lastClickedIndex = idx;
        }
        UpdateSelectionCounts();
    }

    public void EnsureRightClickedSelected(FileEntryItem item)
    {
        if (!item.IsSelected)
        {
            foreach (var e in VisibleEntries) e.IsSelected = ReferenceEquals(e, item);
            UpdateSelectionCounts();
        }
    }

    public void ApplyMarqueeSelection(HashSet<FileEntryItem> hitItems, bool additiveCtrl)
    {
        foreach (var item in VisibleEntries)
        {
            if (additiveCtrl)
            {
                if (hitItems.Contains(item)) item.IsSelected = true;
            }
            else
            {
                item.IsSelected = hitItems.Contains(item);
            }
        }
        UpdateSelectionCounts();
    }

    public void OpenItem(FileEntryItem item)
    {
        if (item.IsDirectory) { NavigateTo(item.FullPath); return; }
        if (item.IsApk) { _host.AnalyzeApkInAppManager(item.FullPath); return; }
        if (item.IsArchiveCandidate) { OpenExtractModal(item.FullPath); return; }
        NativeCoreBridge.ShellExecuteOpen(item.FullPath, CurrentPath);
    }

    public void OpenSingleSelected()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 1) OpenItem(sel[0]);
    }

    public bool CloseTopModalOrClearSelection()
    {
        if (IsPromptModalOpen) { IsPromptModalOpen = false; return true; }
        if (IsConflictModalOpen) { IsConflictModalOpen = false; return true; }
        if (IsHexModalOpen) { IsHexModalOpen = false; return true; }
        if (IsPropsModalOpen) { IsPropsModalOpen = false; return true; }
        if (IsPreviewModalOpen) { IsPreviewModalOpen = false; return true; }
        if (IsCompressModalOpen) { IsCompressModalOpen = false; return true; }
        if (IsBatchCompressModalOpen) { IsBatchCompressModalOpen = false; return true; }
        if (IsExtractModalOpen) { IsExtractModalOpen = false; return true; }
        if (IsBatchExtractConfigOpen) { IsBatchExtractConfigOpen = false; return true; }
        if (HasSelection) { ClearSelection(); return true; }
        return false;
    }

    public void NavigateTo(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        string trimmed = path.Trim();
        if (!Directory.Exists(trimmed))
        {
            _host.ShowToast($"目录不存在: {trimmed}", isError: true);
            return;
        }
        CurrentPath = trimmed;
        PathInput = trimmed;
        RebuildBreadcrumbs(trimmed);
        LoadDirectoryAsync(trimmed);
    }

    public void NavigateUp()
    {
        var parent = Directory.GetParent(CurrentPath);
        if (parent != null) NavigateTo(parent.FullName);
    }

    private void RebuildBreadcrumbs(string fullPath)
    {
        Breadcrumbs.Clear();
        var stack = new Stack<(string Label, string Path)>();
        var cur = new DirectoryInfo(fullPath);
        while (cur != null)
        {
            string label = string.IsNullOrEmpty(cur.Name) ? cur.FullName : cur.Name.TrimEnd('\\', '/');
            if (string.IsNullOrEmpty(label)) label = cur.FullName;
            stack.Push((label, cur.FullName));
            cur = cur.Parent;
        }
        int total = stack.Count, idx = 0;
        while (stack.Count > 0)
        {
            var (label, path) = stack.Pop();
            Breadcrumbs.Add(new BreadcrumbItem { Label = label, FullPath = path, IsLast = (++idx == total) });
        }
    }

    private void LoadPlacesAsync()
    {
        _ = Task.Run(() =>
        {
            var quick = new List<QuickPlaceItem>();
            void TryAdd(string name, string tag, string p)
            {
                if (!string.IsNullOrEmpty(p) && Directory.Exists(p))
                    quick.Add(new QuickPlaceItem { Name = name, Tag = tag, Path = p });
            }

            string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            TryAdd("桌面", "DESK", Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory));
            TryAdd("下载", "DL", Path.Combine(home, "Downloads"));
            TryAdd("文档", "DOC", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments));
            TryAdd("图片", "IMG", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures));
            TryAdd("主目录", "HOME", home);

            var drives = new List<QuickPlaceItem>();
            try
            {
                foreach (var d in DriveInfo.GetDrives())
                {
                    if (!d.IsReady) continue;
                    string label = string.IsNullOrWhiteSpace(d.VolumeLabel) ? d.Name.TrimEnd('\\') : $"{d.VolumeLabel} ({d.Name.TrimEnd('\\')})";
                    drives.Add(new QuickPlaceItem { Name = label, Tag = "DISK", Path = d.RootDirectory.FullName });
                }
            }
            catch { }

            var favs = AppSettingsStore.Current.Favorites
                .Where(Directory.Exists)
                .Select(p => new QuickPlaceItem { Name = Path.GetFileName(p.TrimEnd('\\', '/')), Tag = "STAR", Path = p })
                .ToList();

            Dispatcher.UIThread.Post(() =>
            {
                QuickPlaces.Clear(); foreach (var q in quick) QuickPlaces.Add(q);
                Drives.Clear(); foreach (var d in drives) Drives.Add(d);
                Favorites.Clear(); foreach (var f in favs) Favorites.Add(f);
            });
        });
    }

    private void LoadDirectoryAsync(string dirPath)
    {
        _thumbLoadCts?.Cancel();
        _thumbLoadCts = new CancellationTokenSource();
        var ct = _thumbLoadCts.Token;

        IsLoading = true;
        bool includeHidden = ShowHidden;
        _ = Task.Run(() =>
        {
            var list = new List<FileEntryItem>();
            try
            {
                var di = new DirectoryInfo(dirPath);
                foreach (var sub in di.EnumerateDirectories())
                {
                    if (!includeHidden && (sub.Attributes.HasFlag(FileAttributes.Hidden) || sub.Name.StartsWith('.'))) continue;
                    list.Add(new FileEntryItem
                    {
                        FullPath = sub.FullName,
                        Name = sub.Name,
                        IsDirectory = true,
                        SizeBytes = 0,
                        SizeText = "文件夹",
                        LastModified = sub.LastWriteTime,
                        TypeLabel = "文件夹"
                    });
                }

                foreach (var fi in di.EnumerateFiles())
                {
                    if (!includeHidden && (fi.Attributes.HasFlag(FileAttributes.Hidden) || fi.Name.StartsWith('.'))) continue;
                    string ext = fi.Extension.TrimStart('.').ToLowerInvariant();
                    bool isArch = FileDetector.ArchiveExtensions.Contains(ext) ||
                                  fi.Name.EndsWith(".part1.rar", StringComparison.OrdinalIgnoreCase);
                    list.Add(new FileEntryItem
                    {
                        FullPath = fi.FullName,
                        Name = fi.Name,
                        Extension = ext,
                        IsDirectory = false,
                        SizeBytes = fi.Length,
                        SizeText = FileOperationsEngine.FormatSize(fi.Length),
                        LastModified = fi.LastWriteTime,
                        TypeLabel = string.IsNullOrEmpty(ext) ? "文件" : ext.ToUpperInvariant(),
                        IsArchiveCandidate = isArch
                    });
                }
            }
            catch (Exception ex)
            {
                Dispatcher.UIThread.Post(() => _host.ShowToast($"读取目录失败: {ex.Message}", isError: true));
            }

            Dispatcher.UIThread.Post(() =>
            {
                _allEntries.Clear();
                _allEntries.AddRange(list);
                ApplyFilterAndSort();
                IsLoading = false;
                StartAsyncThumbnailLoading(list, ct);
            });
        }, ct);
    }

    private void StartAsyncThumbnailLoading(List<FileEntryItem> items, CancellationToken ct)
    {
        var thumbCandidates = items.Where(x => !x.IsDirectory && ThumbnailEngine.SupportsPreviewThumbnail(x.FullPath)).Take(120).ToList();
        if (thumbCandidates.Count == 0) return;

        _ = Task.Run(async () =>
        {
            foreach (var item in thumbCandidates)
            {
                if (ct.IsCancellationRequested) break;
                byte[]? png = await ThumbnailEngine.GetFileThumbnailPngAsync(item.FullPath, 144, ct);
                if (png is { Length: > 0 } && !ct.IsCancellationRequested)
                {
                    try
                    {
                        using var ms = new MemoryStream(png);
                        var bmp = new Bitmap(ms);
                        Dispatcher.UIThread.Post(() => item.Thumbnail = bmp);
                    }
                    catch { }
                }
            }
        }, ct);
    }

    private void ApplyFilterAndSort()
    {
        IEnumerable<FileEntryItem> seq = _allEntries;
        if (!string.IsNullOrWhiteSpace(SearchQuery))
        {
            string q = SearchQuery.Trim();
            seq = seq.Where(x => x.Name.Contains(q, StringComparison.OrdinalIgnoreCase));
        }

        seq = SortModeIndex switch
        {
            1 => seq.OrderByDescending(x => x.IsDirectory).ThenByDescending(x => x.SizeBytes).ThenBy(x => x.Name, StringComparer.OrdinalIgnoreCase),
            2 => seq.OrderByDescending(x => x.IsDirectory).ThenByDescending(x => x.LastModified),
            3 => seq.OrderByDescending(x => x.IsDirectory).ThenBy(x => x.TypeLabel, StringComparer.OrdinalIgnoreCase).ThenBy(x => x.Name, StringComparer.OrdinalIgnoreCase),
            _ => seq.OrderByDescending(x => x.IsDirectory).ThenBy(x => x.Name, StringComparer.OrdinalIgnoreCase)
        };

        VisibleEntries.Clear();
        long totalSize = 0;
        int dirs = 0, files = 0;
        foreach (var item in seq)
        {
            VisibleEntries.Add(item);
            if (item.IsDirectory) dirs++;
            else { files++; totalSize += item.SizeBytes; }
        }
        UpdateSelectionCounts();
        StatusSummary = $"共 {dirs} 个文件夹，{files} 个文件 · 总计 {FileOperationsEngine.FormatSize(totalSize)}";
    }

    public List<FileEntryItem> GetSelectedItems() => VisibleEntries.Where(x => x.IsSelected).ToList();

    public void SelectAll()
    {
        foreach (var item in VisibleEntries) item.IsSelected = true;
        UpdateSelectionCounts();
    }

    public void ClearSelection()
    {
        foreach (var item in VisibleEntries) item.IsSelected = false;
        UpdateSelectionCounts();
    }

    private void AddCurrentToFavorites()
    {
        if (string.IsNullOrEmpty(CurrentPath)) return;
        AppSettingsStore.Update(s =>
        {
            if (!s.Favorites.Contains(CurrentPath, StringComparer.OrdinalIgnoreCase))
                s.Favorites.Add(CurrentPath);
        });
        LoadPlacesAsync();
        _host.ShowToast("已收藏当前目录", isSuccess: true);
    }

    public void OpenNewFolderPrompt()
    {
        PromptTitle = "新建文件夹";
        PromptValue = "新建文件夹";
        _promptOnConfirm = name =>
        {
            try
            {
                Directory.CreateDirectory(Path.Combine(CurrentPath, name));
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast($"已创建文件夹: {name}", isSuccess: true);
            }
            catch (Exception ex) { _host.ShowToast($"创建失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    public void OpenRenamePrompt()
    {
        var sel = GetSelectedItems();
        if (sel.Count != 1) { _host.ShowToast("请先选择 1 个文件或文件夹进行重命名", isError: true); return; }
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
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast("重命名成功", isSuccess: true);
            }
            catch (Exception ex) { _host.ShowToast($"重命名失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    private void CaptureClipboard(bool cut)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择文件", isError: true); return; }
        _clipboardPaths = sel.Select(x => x.FullPath).ToList();
        _clipboardIsCut = cut;
        RaisePropertyChanged(nameof(HasClipboard));
        _host.ShowToast(cut ? $"已剪切 {sel.Count} 项" : $"已复制 {sel.Count} 项");
    }

    private void RequestPaste()
    {
        if (_clipboardPaths.Count == 0) { _host.ShowToast("剪贴板为空", isError: true); return; }
        var check = FileOperationsEngine.DetectPasteConflicts(_clipboardPaths, CurrentPath);
        if (check.HasConflicts)
        {
            ConflictTitle = _clipboardIsCut ? "移动文件冲突" : "复制文件冲突";
            ConflictSummary = $"目标目录中已有 {check.TotalConflicts} 个同名项目：{string.Join("、", check.SampleNames)}";
            ConflictHasSamePath = check.HasSamePathConflict;
            _onConflictResolved = strategy => _ = ExecutePasteAsync(strategy);
            IsConflictModalOpen = true;
        }
        else
        {
            _ = ExecutePasteAsync(ConflictStrategy.Overwrite);
        }
    }

    private void ResolveConflict(ConflictStrategy strategy)
    {
        var cb = _onConflictResolved;
        IsConflictModalOpen = false;
        _onConflictResolved = null;
        cb?.Invoke(strategy);
    }

    private async Task ExecutePasteAsync(ConflictStrategy strategy)
    {
        var paths = _clipboardPaths.ToList();
        bool isCut = _clipboardIsCut;
        string dest = CurrentPath;

        await _host.RunGlobalTaskAsync(isCut ? "正在移动文件" : "正在复制文件", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                for (int i = 0; i < paths.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / paths.Count, Path.GetFileName(paths[i]));
                    FileOperationsEngine.ExecuteTransfer(paths[i], dest, isCut, strategy);
                }
                report(1f, "完成");
            }, ct);
        });

        if (isCut) { _clipboardPaths.Clear(); RaisePropertyChanged(nameof(HasClipboard)); }
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(isCut ? "移动完成" : "粘贴完成", isSuccess: true);
    }

    private async Task DeleteSelectedAsync(bool permanent)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择要删除的项目", isError: true); return; }
        await _host.RunGlobalTaskAsync(permanent ? "正在彻底删除" : "正在移至回收站", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                for (int i = 0; i < sel.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / sel.Count, sel[i].Name);
                    FileOperationsEngine.DeleteEntry(sel[i].FullPath, permanent);
                }
            }, ct);
        });
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(permanent ? $"已彻底删除 {sel.Count} 项" : $"已将 {sel.Count} 项移至回收站", isSuccess: true);
    }

    private void OpenCompressModal()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择要压缩的文件或文件夹", isError: true); return; }
        // Exact v2.0.11 / Android naming: single item -> item name, multi-select -> yyyyMMdd
        CompressArchiveName = sel.Count == 1
            ? (sel[0].IsDirectory ? sel[0].Name : Path.GetFileNameWithoutExtension(sel[0].Name))
            : DateTime.Now.ToString("yyyyMMdd");
        IsCompressModalOpen = true;
    }

    private async Task ConfirmCompressAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        IsCompressModalOpen = false;

        AppSettingsStore.Update(s =>
        {
            s.RememberCompressPassword = CompressRememberPassword;
            s.SavedCompressPasswordEnc = CompressRememberPassword && !string.IsNullOrEmpty(CompressPassword)
                ? AppSettingsStore.EncryptPassword(CompressPassword) : string.Empty;
        });

        string format = CompressFormats[Math.Clamp(CompressFormatIndex, 0, CompressFormats.Length - 1)];
        string baseName = string.IsNullOrWhiteSpace(CompressArchiveName) ? DateTime.Now.ToString("yyyyMMdd") : CompressArchiveName.Trim();
        string outputPath = FileOperationsEngine.DeduplicatePath(Path.Combine(CurrentPath, $"{baseName}.{format}"));
        ulong splitBytes = double.TryParse(CompressSplitMb, out double mb) && mb > 0 ? (ulong)(mb * 1024 * 1024) : 0;

        var opt = new CompressOptions(
            Format: format,
            Level: Math.Clamp(CompressLevel, 0, 9),
            Password: CompressPassword,
            Solid: CompressSolid,
            VolumeSizeBytes: splitBytes,
            ZipNumberedSplit: CompressZipNumberedSplit);

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在压缩 ({format.ToUpperInvariant()})", async (report, ct) =>
        {
            res = await ArchiveEngine.CompressAsync(sel.Select(x => x.FullPath).ToList(), outputPath, opt, report, ct);
        });

        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
    }

    private void OpenBatchCompressModal()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先选择要批量压缩的文件或文件夹", isError: true); return; }
        BatchCompressMergedName = sel.Count == 1
            ? (sel[0].IsDirectory ? sel[0].Name : Path.GetFileNameWithoutExtension(sel[0].Name))
            : DateTime.Now.ToString("yyyyMMdd");
        IsBatchCompressModalOpen = true;
    }

    private async Task ConfirmBatchCompressAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        IsBatchCompressModalOpen = false;

        string fmt = BatchCompressFormatIndex == 0 ? "zip" : "7z";
        AppSettingsStore.Update(s =>
        {
            s.RememberCompressPassword = BatchCompressRememberPassword;
            s.SavedCompressPasswordEnc = BatchCompressRememberPassword && !string.IsNullOrEmpty(BatchCompressPassword)
                ? AppSettingsStore.EncryptPassword(BatchCompressPassword) : string.Empty;
        });

        var opt = new CompressOptions(Format: fmt, Level: 5, Password: BatchCompressPassword, Solid: fmt == "7z");

        if (!BatchCompressSeparate)
        {
            string name = string.IsNullOrWhiteSpace(BatchCompressMergedName) ? DateTime.Now.ToString("yyyyMMdd") : BatchCompressMergedName.Trim();
            string outFile = FileOperationsEngine.DeduplicatePath(Path.Combine(CurrentPath, $"{name}.{fmt}"));
            OperationResult res = new(false, "未执行");
            await _host.RunGlobalTaskAsync($"批量合并打包 ({fmt.ToUpperInvariant()})", async (report, ct) =>
            {
                res = await ArchiveEngine.CompressAsync(sel.Select(x => x.FullPath).ToList(), outFile, opt, report, ct);
            });
            LoadDirectoryAsync(CurrentPath);
            _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
        }
        else
        {
            int ok = 0;
            await _host.RunGlobalTaskAsync($"分别打包 {sel.Count} 项 ({fmt.ToUpperInvariant()})", async (report, ct) =>
            {
                for (int i = 0; i < sel.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    var item = sel[i];
                    string baseName = item.IsDirectory ? item.Name : Path.GetFileNameWithoutExtension(item.Name);
                    string outFile = FileOperationsEngine.DeduplicatePath(Path.Combine(CurrentPath, $"{baseName}.{fmt}"));
                    var r = await ArchiveEngine.CompressAsync([item.FullPath], outFile, opt, (p, _) =>
                    {
                        report((i + p) / sel.Count, $"[{i + 1}/{sel.Count}] {item.Name}");
                    }, ct);
                    if (r.Success) ok++;
                }
            });
            LoadDirectoryAsync(CurrentPath);
            _host.ShowToast($"批量分别打包完成：成功 {ok} / {sel.Count} 项", isError: ok == 0, isSuccess: ok > 0);
        }
    }

    private void OpenExtractModalForSelection()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择要解压的压缩包", isError: true); return; }
        OpenExtractModal(sel[0].FullPath);
    }

    public void OpenExtractModal(string archivePath)
    {
        ExtractTargetArchive = archivePath;
        ExtractDestDir = Path.GetDirectoryName(archivePath) ?? CurrentPath;
        ExtractPassword = string.Empty;
        ExtractToSubfolder = true;
        IsExtractModalOpen = true;
    }

    private async Task ConfirmExtractAsync()
    {
        if (string.IsNullOrWhiteSpace(ExtractTargetArchive)) return;
        IsExtractModalOpen = false;

        uint cp = ExtractCodePageIndex switch { 1 => 936, 2 => 932, 3 => 949, 4 => 950, _ => 0 };
        var conflicts = await ArchiveEngine.DetectExtractConflictsAsync(ExtractTargetArchive, ExtractDestDir, ExtractPassword, cp, ExtractToSubfolder);
        if (conflicts.HasConflicts)
        {
            ConflictTitle = "解压目标文件冲突";
            ConflictSummary = $"解压目录中已存在 {conflicts.TotalConflicts} 个同名文件：{string.Join("、", conflicts.SampleNames)}";
            ConflictHasSamePath = false;
            _onConflictResolved = strategy =>
            {
                string target = strategy == ConflictStrategy.Rename
                    ? FileOperationsEngine.DeduplicatePath(Path.Combine(ExtractDestDir, SplitArchiveHelper.GetArchiveBaseName(ExtractTargetArchive)))
                    : ExtractDestDir;
                bool sub = strategy != ConflictStrategy.Rename && ExtractToSubfolder;
                if (strategy != ConflictStrategy.Skip) _ = ExecuteSingleExtractAsync(target, cp, sub);
            };
            IsConflictModalOpen = true;
        }
        else
        {
            await ExecuteSingleExtractAsync(ExtractDestDir, cp, ExtractToSubfolder);
        }
    }

    private async Task ExecuteSingleExtractAsync(string destDir, uint cp, bool toSubfolder)
    {
        var opt = new ExtractOptions(Password: ExtractPassword, CodePage: cp, ExtractToSubfolder: toSubfolder);
        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在解压 {Path.GetFileName(ExtractTargetArchive)}", async (report, ct) =>
        {
            res = await ArchiveEngine.ExtractAsync(ExtractTargetArchive, destDir, opt, report, ct);
        });

        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success, isSuccess: res.Success);
        if (res.IsPasswordError) IsExtractModalOpen = true;
    }

    private void OpenBatchExtractModal()
    {
        var archives = GetSelectedItems()
            .Where(x => !x.IsDirectory && !SplitArchiveHelper.IsContinuationVolume(x.FullPath))
            .ToList();
        if (archives.Count == 0) { _host.ShowToast("请先勾选一个或多个压缩包", isError: true); return; }
        BatchExtractTargetCount = archives.Count;
        BatchExtractPassword = string.Empty;
        IsBatchExtractConfigOpen = true;
    }

    private async Task RunSmartBatchExtractAsync()
    {
        var archives = GetSelectedItems()
            .Where(x => !x.IsDirectory && !SplitArchiveHelper.IsContinuationVolume(x.FullPath))
            .Select(x => x.FullPath)
            .ToList();
        if (archives.Count == 0) return;

        IsBatchExtractConfigOpen = false;
        IsBatchExtractRunning = true;
        BatchExtractProgress = 0;
        using var cts = new CancellationTokenSource();
        _batchExtractCts = cts;

        string activePassword = BatchExtractPassword;
        string baseDest = BatchExtractToTodayFolder
            ? Path.Combine(CurrentPath, DateTime.Now.ToString("yyyy-MM-dd"))
            : CurrentPath;
        if (BatchExtractToTodayFolder) Directory.CreateDirectory(baseDest);
        string failedDir = Path.Combine(CurrentPath, "批量解压失败存档");

        var sw = Stopwatch.StartNew();
        int succeeded = 0, skipped = 0;

        try
        {
            for (int i = 0; i < archives.Count; i++)
            {
                if (cts.IsCancellationRequested) break;
                string arch = archives[i];
                string fileName = Path.GetFileName(arch);
                string pwdForThis = activePassword;

                while (!cts.IsCancellationRequested)
                {
                    int idxSnapshot = i;
                    var opt = new ExtractOptions(Password: pwdForThis, CodePage: 0, ExtractToSubfolder: !BatchExtractToTodayFolder);
                    var res = await ArchiveEngine.ExtractAsync(arch, baseDest, opt, (p, msg) =>
                    {
                        double overall = (idxSnapshot + p) / archives.Count;
                        string eta = overall > 0.03
                            ? $"预计剩余 {Math.Max(1, (int)(sw.Elapsed.TotalSeconds * (1 - overall) / overall))} 秒"
                            : "正在计算剩余时间...";
                        Dispatcher.UIThread.Post(() =>
                        {
                            BatchExtractProgress = Math.Clamp(overall * 100.0, 0, 100);
                            BatchExtractCurrentFile = string.IsNullOrEmpty(msg) ? fileName : $"{fileName} · {msg}";
                            BatchExtractCounterText = $"第 {idxSnapshot + 1} / {archives.Count} 个（成功 {succeeded}，跳过 {skipped}）";
                            BatchExtractEtaText = eta;
                        });
                    }, cts.Token);

                    if (res.Success)
                    {
                        succeeded++;
                        break;
                    }
                    if (res.IsCancelled) break;

                    // Pause and ask user via exact v2.0.11 interactive recovery modal
                    _batchRecoveryTcs = new TaskCompletionSource<int>();
                    Dispatcher.UIThread.Post(() =>
                    {
                        BatchRecoveryFileName = fileName;
                        BatchRecoveryError = res.IsPasswordError ? "密码错误或需要解压密码" : res.Message;
                        BatchRecoveryPassword = pwdForThis;
                        BatchRecoveryApplyToAll = true;
                        IsBatchRecoveryOpen = true;
                    });

                    int action = await _batchRecoveryTcs.Task;
                    if (action == 0)
                    {
                        pwdForThis = BatchRecoveryPassword;
                        if (BatchRecoveryApplyToAll) activePassword = BatchRecoveryPassword;
                        continue;
                    }
                    if (action == 1)
                    {
                        skipped++;
                        ArchiveEngine.MoveArchiveAndVolumesToFailedDir(arch, failedDir);
                        break;
                    }
                    // action == 2 -> abort
                    cts.Cancel();
                    break;
                }
            }
        }
        finally
        {
            _batchExtractCts = null;
            IsBatchExtractRunning = false;
            IsBatchRecoveryOpen = false;
            LoadDirectoryAsync(CurrentPath);
            _host.ShowToast($"批量解压结束：成功 {succeeded} 个，跳过/移入失败目录 {skipped} 个", isError: succeeded == 0 && skipped > 0, isSuccess: succeeded > 0);
        }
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
        IsPreviewModalOpen = true;

        var (entries, err) = await ArchiveEngine.ListEntriesAsync(target, ExtractPassword);
        Dispatcher.UIThread.Post(() =>
        {
            _allPreviewEntries = entries;
            FilterPreviewEntries();
            PreviewStatus = string.IsNullOrEmpty(err)
                ? $"共 {entries.Count} 个条目"
                : $"读取提示: {err}";
        });
    }

    private void FilterPreviewEntries()
    {
        PreviewEntries.Clear();
        IEnumerable<ArchiveEntryInfo> seq = _allPreviewEntries;
        if (!string.IsNullOrWhiteSpace(PreviewFilter))
        {
            string q = PreviewFilter.Trim();
            seq = seq.Where(x => x.Name.Contains(q, StringComparison.OrdinalIgnoreCase));
        }
        foreach (var e in seq.Take(1000)) PreviewEntries.Add(e);
    }

    private async Task DetectMagicSelectedAsync()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个文件进行魔数检测", isError: true); return; }
        string target = sel[0].FullPath;
        var res = await Task.Run(() => FileDetector.InspectFile(target));
        string msg = $"真实格式: {res.FormatName} (.{res.DetectedExt})";
        if (res.IsDisguised) msg += $" · 检测到后缀伪装！{res.Recommendation}";
        if (res.EmbeddedArchiveOffset > 0) msg += $" · 发现尾部嵌套压缩包 ({res.EmbeddedArchiveFormat}, 偏移 {res.EmbeddedArchiveOffset}B)";
        _host.ShowToast(msg, isError: res.IsDisguised, durationMs: 6000);
    }

    private void OpenHexViewerForSelected()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先选择一个文件", isError: true); return; }
        _hexFilePath = sel[0].FullPath;
        HexFileTitle = sel[0].Name;
        HexIsTextMode = sel[0].Extension is "txt" or "md" or "json" or "xml" or "cs" or "kt" or "cpp" or "h" or "yml" or "yaml" or "ini" or "log" or "bat";
        LoadHexOrTextContent();
        IsHexModalOpen = true;
    }

    private void LoadHexOrTextContent()
    {
        if (!File.Exists(_hexFilePath)) return;
        HexContent = HexIsTextMode
            ? FileOperationsEngine.ReadTextPreview(_hexFilePath)
            : FileOperationsEngine.ReadHexDump(_hexFilePath);
    }

    private async Task OpenPropertiesForSelectedAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        var item = sel[0];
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

    public void HandleDroppedPaths(IEnumerable<string> paths)
    {
        var list = paths.Where(p => File.Exists(p) || Directory.Exists(p)).ToList();
        if (list.Count == 0) return;

        if (list.Count == 1 && Directory.Exists(list[0])) { NavigateTo(list[0]); return; }
        if (list.Count == 1 && File.Exists(list[0]))
        {
            var magic = FileDetector.InspectFile(list[0]);
            if (magic.IsArchive || magic.EmbeddedArchiveOffset > 0) { OpenExtractModal(list[0]); return; }
        }

        _ = _host.RunGlobalTaskAsync("正在复制拖入文件", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                for (int i = 0; i < list.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / list.Count, Path.GetFileName(list[i]));
                    FileOperationsEngine.ExecuteTransfer(list[i], CurrentPath, isMove: false, ConflictStrategy.Rename);
                }
            }, ct);
        }).ContinueWith(_ => Dispatcher.UIThread.Post(() => LoadDirectoryAsync(CurrentPath)));
    }
}
