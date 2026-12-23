using System.Collections.ObjectModel;
using System.Windows.Input;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class QuickPlaceItem
{
    public string Name { get; init; } = string.Empty;
    public string Path { get; init; } = string.Empty;
    public string IconGlyph { get; init; } = "📁";
}

public sealed class FileEntryItem : ViewModelBase
{
    private bool _isSelected;
    public string FullPath { get; init; } = string.Empty;
    public string Name { get; init; } = string.Empty;
    public bool IsDirectory { get; init; }
    public long SizeBytes { get; init; }
    public string SizeText { get; init; } = string.Empty;
    public DateTime LastModified { get; init; }
    public string ModifiedText => LastModified.ToString("yyyy-MM-dd HH:mm");
    public string TypeLabel { get; init; } = string.Empty;
    public string IconGlyph { get; init; } = "📄";
    public bool IsArchiveCandidate { get; init; }

    public bool IsSelected
    {
        get => _isSelected;
        set => SetProperty(ref _isSelected, value);
    }
}

public sealed class FileManagerViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private readonly List<FileEntryItem> _allEntries = [];
    private List<string> _clipboardPaths = [];
    private bool _clipboardIsCut;

    private string _currentPath;
    private string _pathInput;
    private string _searchQuery = string.Empty;
    private int _sortModeIndex;
    private bool _isGridView;
    private bool _showHidden;
    private bool _isLoading;
    private string _statusSummary = string.Empty;

    // Inline modal state for Compress / Extract / Preview / Rename / NewFolder / MagicDetect
    private bool _isCompressModalOpen;
    private string _compressArchiveName = "新建压缩包";
    private int _compressFormatIndex;
    private int _compressLevel = 5;
    private string _compressPassword = string.Empty;
    private bool _compressSolid = true;
    private string _compressSplitMb = "0";
    private bool _compressZipNumberedSplit = true;

    private bool _isExtractModalOpen;
    private string _extractTargetArchive = string.Empty;
    private string _extractDestDir = string.Empty;
    private string _extractPassword = string.Empty;
    private bool _extractToSubfolder = true;
    private int _extractCodePageIndex;

    private bool _isPreviewModalOpen;
    private string _previewArchiveTitle = string.Empty;
    private string _previewStatus = string.Empty;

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
        VisibleEntries = new ObservableCollection<FileEntryItem>();
        PreviewEntries = new ObservableCollection<ArchiveEntryInfo>();

        NavigateToCommand = new RelayCommand(p => { if (p is string path) NavigateTo(path); });
        NavigateUpCommand = new RelayCommand(NavigateUp);
        GoToPathInputCommand = new RelayCommand(() => NavigateTo(PathInput));
        RefreshCommand = new RelayCommand(() => LoadDirectoryAsync(CurrentPath));
        ToggleViewModeCommand = new RelayCommand(() =>
        {
            IsGridView = !IsGridView;
            AppSettingsStore.Update(s => s.IsGridView = IsGridView);
        });
        SelectAllCommand = new RelayCommand(ToggleSelectAll);
        AddFavoriteCommand = new RelayCommand(AddCurrentToFavorites);

        NewFolderCommand = new RelayCommand(OpenNewFolderPrompt);
        RenameSelectedCommand = new RelayCommand(OpenRenamePrompt);
        CopySelectedCommand = new RelayCommand(() => CaptureClipboard(cut: false));
        CutSelectedCommand = new RelayCommand(() => CaptureClipboard(cut: true));
        PasteCommand = new AsyncRelayCommand(PasteClipboardAsync);
        DeleteSelectedCommand = new AsyncRelayCommand(() => DeleteSelectedAsync(permanent: false));

        OpenCompressModalCommand = new RelayCommand(OpenCompressModal);
        ConfirmCompressCommand = new AsyncRelayCommand(ConfirmCompressAsync);
        CloseCompressModalCommand = new RelayCommand(() => IsCompressModalOpen = false);

        OpenExtractModalCommand = new RelayCommand(OpenExtractModalForSelection);
        ConfirmExtractCommand = new AsyncRelayCommand(ConfirmExtractAsync);
        CloseExtractModalCommand = new RelayCommand(() => IsExtractModalOpen = false);

        PreviewSelectedArchiveCommand = new AsyncRelayCommand(PreviewSelectedArchiveAsync);
        ClosePreviewModalCommand = new RelayCommand(() => IsPreviewModalOpen = false);

        DetectMagicSelectedCommand = new AsyncRelayCommand(DetectMagicSelectedAsync);

        ConfirmPromptCommand = new RelayCommand(() =>
        {
            var cb = _promptOnConfirm;
            string val = PromptValue.Trim();
            IsPromptModalOpen = false;
            if (!string.IsNullOrEmpty(val)) cb?.Invoke(val);
        });
        CancelPromptCommand = new RelayCommand(() => IsPromptModalOpen = false);

        UseCommonPasswordForExtractCommand = new RelayCommand(p =>
        {
            if (p is string pwd) ExtractPassword = pwd;
        });

        LoadPlacesAsync();
        LoadDirectoryAsync(_currentPath);

        if (autoArchiveToOpen != null)
        {
            Dispatcher.UIThread.Post(() => OpenExtractModal(autoArchiveToOpen));
        }
    }

    public ObservableCollection<QuickPlaceItem> QuickPlaces { get; }
    public ObservableCollection<QuickPlaceItem> Drives { get; }
    public ObservableCollection<QuickPlaceItem> Favorites { get; }
    public ObservableCollection<FileEntryItem> VisibleEntries { get; }
    public ObservableCollection<ArchiveEntryInfo> PreviewEntries { get; }
    public ObservableCollection<string> CommonPasswords => _host.CommonPasswords;

    public static string[] CompressFormats { get; } = ["7z", "zip", "tar", "gz", "xz", "wim"];
    public static string[] SortModes { get; } = ["按名称", "按大小", "按修改时间", "按类型"];
    public static string[] CodePageOptions { get; } = ["自动检测 (UTF-8 / 系统)", "简体中文 GBK (CP936)", "日语 Shift-JIS (CP932)", "韩语 EUC-KR (CP949)", "繁体中文 Big5 (CP950)"];

    public ICommand NavigateToCommand { get; }
    public ICommand NavigateUpCommand { get; }
    public ICommand GoToPathInputCommand { get; }
    public ICommand RefreshCommand { get; }
    public ICommand ToggleViewModeCommand { get; }
    public ICommand SelectAllCommand { get; }
    public ICommand AddFavoriteCommand { get; }
    public ICommand NewFolderCommand { get; }
    public ICommand RenameSelectedCommand { get; }
    public ICommand CopySelectedCommand { get; }
    public ICommand CutSelectedCommand { get; }
    public ICommand PasteCommand { get; }
    public ICommand DeleteSelectedCommand { get; }
    public ICommand OpenCompressModalCommand { get; }
    public ICommand ConfirmCompressCommand { get; }
    public ICommand CloseCompressModalCommand { get; }
    public ICommand OpenExtractModalCommand { get; }
    public ICommand ConfirmExtractCommand { get; }
    public ICommand CloseExtractModalCommand { get; }
    public ICommand PreviewSelectedArchiveCommand { get; }
    public ICommand ClosePreviewModalCommand { get; }
    public ICommand DetectMagicSelectedCommand { get; }
    public ICommand ConfirmPromptCommand { get; }
    public ICommand CancelPromptCommand { get; }
    public ICommand UseCommonPasswordForExtractCommand { get; }

    public string CurrentPath
    {
        get => _currentPath;
        private set => SetProperty(ref _currentPath, value);
    }

    public string PathInput
    {
        get => _pathInput;
        set => SetProperty(ref _pathInput, value);
    }

    public string SearchQuery
    {
        get => _searchQuery;
        set
        {
            if (SetProperty(ref _searchQuery, value)) ApplyFilterAndSort();
        }
    }

    public int SortModeIndex
    {
        get => _sortModeIndex;
        set
        {
            if (SetProperty(ref _sortModeIndex, value)) ApplyFilterAndSort();
        }
    }

    public bool IsGridView
    {
        get => _isGridView;
        set => SetProperty(ref _isGridView, value);
    }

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

    public bool IsLoading
    {
        get => _isLoading;
        private set => SetProperty(ref _isLoading, value);
    }

    public string StatusSummary
    {
        get => _statusSummary;
        private set => SetProperty(ref _statusSummary, value);
    }

    // Compress modal bindings
    public bool IsCompressModalOpen { get => _isCompressModalOpen; set => SetProperty(ref _isCompressModalOpen, value); }
    public string CompressArchiveName { get => _compressArchiveName; set => SetProperty(ref _compressArchiveName, value); }
    public int CompressFormatIndex { get => _compressFormatIndex; set => SetProperty(ref _compressFormatIndex, value); }
    public int CompressLevel { get => _compressLevel; set => SetProperty(ref _compressLevel, value); }
    public string CompressPassword { get => _compressPassword; set => SetProperty(ref _compressPassword, value); }
    public bool CompressSolid { get => _compressSolid; set => SetProperty(ref _compressSolid, value); }
    public string CompressSplitMb { get => _compressSplitMb; set => SetProperty(ref _compressSplitMb, value); }
    public bool CompressZipNumberedSplit { get => _compressZipNumberedSplit; set => SetProperty(ref _compressZipNumberedSplit, value); }

    // Extract modal bindings
    public bool IsExtractModalOpen { get => _isExtractModalOpen; set => SetProperty(ref _isExtractModalOpen, value); }
    public string ExtractTargetArchive { get => _extractTargetArchive; set => SetProperty(ref _extractTargetArchive, value); }
    public string ExtractDestDir { get => _extractDestDir; set => SetProperty(ref _extractDestDir, value); }
    public string ExtractPassword { get => _extractPassword; set => SetProperty(ref _extractPassword, value); }
    public bool ExtractToSubfolder { get => _extractToSubfolder; set => SetProperty(ref _extractToSubfolder, value); }
    public int ExtractCodePageIndex { get => _extractCodePageIndex; set => SetProperty(ref _extractCodePageIndex, value); }

    // Preview modal bindings
    public bool IsPreviewModalOpen { get => _isPreviewModalOpen; set => SetProperty(ref _isPreviewModalOpen, value); }
    public string PreviewArchiveTitle { get => _previewArchiveTitle; set => SetProperty(ref _previewArchiveTitle, value); }
    public string PreviewStatus { get => _previewStatus; set => SetProperty(ref _previewStatus, value); }

    // Generic input prompt bindings
    public bool IsPromptModalOpen { get => _isPromptModalOpen; set => SetProperty(ref _isPromptModalOpen, value); }
    public string PromptTitle { get => _promptTitle; set => SetProperty(ref _promptTitle, value); }
    public string PromptValue { get => _promptValue; set => SetProperty(ref _promptValue, value); }

    public void OpenItem(FileEntryItem item)
    {
        if (item.IsDirectory)
        {
            NavigateTo(item.FullPath);
            return;
        }
        if (item.IsArchiveCandidate)
        {
            OpenExtractModal(item.FullPath);
            return;
        }
        NativeCoreBridge.ShellExecuteOpen(item.FullPath, CurrentPath);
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
        LoadDirectoryAsync(trimmed);
    }

    private void NavigateUp()
    {
        var parent = Directory.GetParent(CurrentPath);
        if (parent != null) NavigateTo(parent.FullName);
    }

    private void LoadPlacesAsync()
    {
        _ = Task.Run(() =>
        {
            var quick = new List<QuickPlaceItem>();
            void TryAdd(string name, string glyph, string p)
            {
                if (!string.IsNullOrEmpty(p) && Directory.Exists(p))
                    quick.Add(new QuickPlaceItem { Name = name, IconGlyph = glyph, Path = p });
            }

            string home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            TryAdd("桌面", "🖥️", Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory));
            TryAdd("下载", "⬇️", Path.Combine(home, "Downloads"));
            TryAdd("文档", "📄", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments));
            TryAdd("图片", "🖼️", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures));
            TryAdd("主目录", "🏠", home);

            var drives = new List<QuickPlaceItem>();
            try
            {
                foreach (var d in DriveInfo.GetDrives())
                {
                    if (!d.IsReady) continue;
                    string label = string.IsNullOrWhiteSpace(d.VolumeLabel) ? d.Name : $"{d.VolumeLabel} ({d.Name.TrimEnd('\\')})";
                    drives.Add(new QuickPlaceItem { Name = label, IconGlyph = "💾", Path = d.RootDirectory.FullName });
                }
            }
            catch { }

            var favs = AppSettingsStore.Current.Favorites
                .Where(Directory.Exists)
                .Select(p => new QuickPlaceItem { Name = Path.GetFileName(p.TrimEnd('\\', '/')), IconGlyph = "⭐", Path = p })
                .ToList();

            Dispatcher.UIThread.Post(() =>
            {
                QuickPlaces.Clear();
                foreach (var q in quick) QuickPlaces.Add(q);
                Drives.Clear();
                foreach (var d in drives) Drives.Add(d);
                Favorites.Clear();
                foreach (var f in favs) Favorites.Add(f);
            });
        });
    }

    private void LoadDirectoryAsync(string dirPath)
    {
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
                    if (!includeHidden && (sub.Attributes.HasFlag(FileAttributes.Hidden) || sub.Name.StartsWith('.')))
                        continue;
                    list.Add(new FileEntryItem
                    {
                        FullPath = sub.FullName,
                        Name = sub.Name,
                        IsDirectory = true,
                        SizeBytes = 0,
                        SizeText = "文件夹",
                        LastModified = sub.LastWriteTime,
                        TypeLabel = "文件夹",
                        IconGlyph = "📁"
                    });
                }

                foreach (var fi in di.EnumerateFiles())
                {
                    if (!includeHidden && (fi.Attributes.HasFlag(FileAttributes.Hidden) || fi.Name.StartsWith('.')))
                        continue;
                    string ext = fi.Extension.TrimStart('.').ToLowerInvariant();
                    bool isArch = FileDetector.ArchiveExtensions.Contains(ext) ||
                                  fi.Name.EndsWith(".part1.rar", StringComparison.OrdinalIgnoreCase);
                    list.Add(new FileEntryItem
                    {
                        FullPath = fi.FullName,
                        Name = fi.Name,
                        IsDirectory = false,
                        SizeBytes = fi.Length,
                        SizeText = FileOperationsEngine.FormatSize(fi.Length),
                        LastModified = fi.LastWriteTime,
                        TypeLabel = string.IsNullOrEmpty(ext) ? "文件" : ext.ToUpperInvariant(),
                        IconGlyph = PickIcon(ext, isArch),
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
            });
        });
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
        StatusSummary = $"共 {dirs} 个文件夹，{files} 个文件 · 总计 {FileOperationsEngine.FormatSize(totalSize)}";
    }

    private List<FileEntryItem> GetSelectedItems() => VisibleEntries.Where(x => x.IsSelected).ToList();

    private void ToggleSelectAll()
    {
        bool anyUnselected = VisibleEntries.Any(x => !x.IsSelected);
        foreach (var item in VisibleEntries) item.IsSelected = anyUnselected;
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
        _host.ShowToast("已收藏当前目录");
    }

    private void OpenNewFolderPrompt()
    {
        PromptTitle = "新建文件夹";
        PromptValue = "新建文件夹";
        _promptOnConfirm = name =>
        {
            try
            {
                Directory.CreateDirectory(Path.Combine(CurrentPath, name));
                LoadDirectoryAsync(CurrentPath);
                _host.ShowToast($"已创建文件夹: {name}");
            }
            catch (Exception ex) { _host.ShowToast($"创建失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    private void OpenRenamePrompt()
    {
        var sel = GetSelectedItems();
        if (sel.Count != 1)
        {
            _host.ShowToast("请先勾选 1 个文件或文件夹进行重命名", isError: true);
            return;
        }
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
                _host.ShowToast("重命名成功");
            }
            catch (Exception ex) { _host.ShowToast($"重命名失败: {ex.Message}", isError: true); }
        };
        IsPromptModalOpen = true;
    }

    private void CaptureClipboard(bool cut)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先勾选文件", isError: true); return; }
        _clipboardPaths = sel.Select(x => x.FullPath).ToList();
        _clipboardIsCut = cut;
        _host.ShowToast(cut ? $"已剪切 {sel.Count} 项" : $"已复制 {sel.Count} 项");
    }

    private async Task PasteClipboardAsync()
    {
        if (_clipboardPaths.Count == 0) { _host.ShowToast("剪贴板为空", isError: true); return; }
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
                    if (isCut) FileOperationsEngine.MoveEntry(paths[i], dest);
                    else FileOperationsEngine.CopyEntry(paths[i], dest);
                }
            }, ct);
        });

        if (isCut) _clipboardPaths.Clear();
        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(isCut ? "移动完成" : "粘贴完成");
    }

    private async Task DeleteSelectedAsync(bool permanent)
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先勾选要删除的项目", isError: true); return; }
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
        _host.ShowToast($"已删除 {sel.Count} 项");
    }

    private void OpenCompressModal()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) { _host.ShowToast("请先勾选要压缩的文件或文件夹", isError: true); return; }
        CompressArchiveName = sel.Count == 1
            ? Path.GetFileNameWithoutExtension(sel[0].Name)
            : Path.GetFileName(CurrentPath.TrimEnd('\\', '/')) is { Length: > 0 } dirName ? dirName : "Archive";
        IsCompressModalOpen = true;
    }

    private async Task ConfirmCompressAsync()
    {
        var sel = GetSelectedItems();
        if (sel.Count == 0) return;
        IsCompressModalOpen = false;

        string format = CompressFormats[Math.Clamp(CompressFormatIndex, 0, CompressFormats.Length - 1)];
        string baseName = string.IsNullOrWhiteSpace(CompressArchiveName) ? "Archive" : CompressArchiveName.Trim();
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
        _host.ShowToast(res.Message, isError: !res.Success);
    }

    private void OpenExtractModalForSelection()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先勾选要解压的压缩包", isError: true); return; }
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

        uint cp = ExtractCodePageIndex switch
        {
            1 => 936,
            2 => 932,
            3 => 949,
            4 => 950,
            _ => 0
        };
        var opt = new ExtractOptions(
            Password: ExtractPassword,
            CodePage: cp,
            ExtractToSubfolder: ExtractToSubfolder);

        OperationResult res = new(false, "未执行");
        await _host.RunGlobalTaskAsync($"正在解压 {Path.GetFileName(ExtractTargetArchive)}", async (report, ct) =>
        {
            res = await ArchiveEngine.ExtractAsync(ExtractTargetArchive, ExtractDestDir, opt, report, ct);
        });

        LoadDirectoryAsync(CurrentPath);
        _host.ShowToast(res.Message, isError: !res.Success);
        if (res.IsPasswordError)
        {
            IsExtractModalOpen = true;
        }
    }

    private async Task PreviewSelectedArchiveAsync()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先勾选一个压缩包以预览内容", isError: true); return; }
        string target = sel[0].FullPath;

        PreviewArchiveTitle = Path.GetFileName(target);
        PreviewStatus = "正在零解压读取目录...";
        PreviewEntries.Clear();
        IsPreviewModalOpen = true;

        var (entries, err) = await ArchiveEngine.ListEntriesAsync(target, ExtractPassword);
        Dispatcher.UIThread.Post(() =>
        {
            PreviewEntries.Clear();
            foreach (var e in entries.Take(1000)) PreviewEntries.Add(e);
            PreviewStatus = string.IsNullOrEmpty(err)
                ? $"共 {entries.Count} 个条目{(entries.Count > 1000 ? "（仅展示前 1000 条）" : "")}"
                : $"读取提示: {err}";
        });
    }

    private async Task DetectMagicSelectedAsync()
    {
        var sel = GetSelectedItems().Where(x => !x.IsDirectory).ToList();
        if (sel.Count == 0) { _host.ShowToast("请先勾选一个文件进行深度魔数检测", isError: true); return; }
        string target = sel[0].FullPath;
        var res = await Task.Run(() => FileDetector.InspectFile(target));
        string msg = $"真实格式: {res.FormatName} (.{res.DetectedExt})";
        if (res.IsDisguised) msg += $" · ⚠️ 检测到伪装！{res.Recommendation}";
        if (res.EmbeddedArchiveOffset > 0) msg += $" · 发现尾部图种/视频种 ({res.EmbeddedArchiveFormat}, 偏移 {res.EmbeddedArchiveOffset}B)";
        _host.ShowToast(msg, isError: res.IsDisguised, durationMs: 6000);
    }

    public void HandleDroppedPaths(IEnumerable<string> paths)
    {
        var list = paths.Where(p => File.Exists(p) || Directory.Exists(p)).ToList();
        if (list.Count == 0) return;

        if (list.Count == 1 && Directory.Exists(list[0]))
        {
            NavigateTo(list[0]);
            return;
        }
        if (list.Count == 1 && File.Exists(list[0]))
        {
            var magic = FileDetector.InspectFile(list[0]);
            if (magic.IsArchive || magic.EmbeddedArchiveOffset > 0)
            {
                OpenExtractModal(list[0]);
                return;
            }
        }

        _ = _host.RunGlobalTaskAsync("正在复制拖入文件", async (report, ct) =>
        {
            await Task.Run(() =>
            {
                for (int i = 0; i < list.Count; i++)
                {
                    ct.ThrowIfCancellationRequested();
                    report((float)i / list.Count, Path.GetFileName(list[i]));
                    FileOperationsEngine.CopyEntry(list[i], CurrentPath);
                }
            }, ct);
        }).ContinueWith(_ => Dispatcher.UIThread.Post(() => LoadDirectoryAsync(CurrentPath)));
    }

    private static string PickIcon(string ext, bool isArchive) => ext switch
    {
        _ when isArchive => "📦",
        "png" or "jpg" or "jpeg" or "gif" or "webp" or "bmp" => "🖼️",
        "mp4" or "mkv" or "mov" or "avi" or "webm" or "m4s" => "🎬",
        "mp3" or "flac" or "wav" or "aac" or "ogg" => "🎵",
        "pdf" or "doc" or "docx" or "xls" or "xlsx" or "ppt" or "pptx" => "📘",
        "exe" or "msi" or "dll" => "⚙️",
        "apk" => "🤖",
        _ => "📄"
    };
}
