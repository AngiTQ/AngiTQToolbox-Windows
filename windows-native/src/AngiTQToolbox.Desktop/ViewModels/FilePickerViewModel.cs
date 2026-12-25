using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows.Input;
using Avalonia.Threading;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public enum LiquidPickerMode
{
    SingleFile,
    MultipleFiles,
    Directory,
    MultipleDirectories,
    SaveFile
}

public sealed class PickerEntryItem : ViewModelBase
{
    private bool _isSelected;
    private bool _isRecentExited;
    public string FullPath { get; init; } = string.Empty;
    public string Name { get; init; } = string.Empty;
    public string Extension { get; init; } = string.Empty;
    public bool IsDirectory { get; init; }
    public string SizeText { get; init; } = string.Empty;
    public string ModifiedText { get; init; } = string.Empty;
    public bool IsSelected { get => _isSelected; set => SetProperty(ref _isSelected, value); }
    public bool IsRecentExited { get => _isRecentExited; set => SetProperty(ref _isRecentExited, value); }
}

public sealed class FilePickerViewModel : ViewModelBase
{
    private bool _isOpen;
    private LiquidPickerMode _mode = LiquidPickerMode.SingleFile;
    private string _title = "选择文件";
    private string _currentDir = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
    private string _pathInput = string.Empty;
    private bool _isEditingPath;
    private string _searchQuery = string.Empty;
    private string _saveFileName = string.Empty;
    private bool _isCreatingNewFolder;
    private string _newFolderName = string.Empty;
    private string _newFolderError = string.Empty;
    private string _filterSummary = "全部文件 (*.*)";
    private HashSet<string> _allowedExts = new(StringComparer.OrdinalIgnoreCase);
    private bool _allowDirectoriesInMulti;
    private List<PickerEntryItem> _allEntries = [];
    private readonly Stack<string> _backStack = new();
    private string? _lastVisitedDir;
    private string? _lastExitedPath;
    private TaskCompletionSource<IReadOnlyList<string>?>? _pendingTcs;

    public event Action<PickerEntryItem>? ScrollToEntryRequested;
    public event Action? ScrollToTopRequested;

    public FilePickerViewModel()
    {
        QuickPlaces = new ObservableCollection<QuickPlaceItem>();
        Drives = new ObservableCollection<QuickPlaceItem>();
        Breadcrumbs = new ObservableCollection<BreadcrumbItem>();
        VisibleEntries = new ObservableCollection<PickerEntryItem>();

        NavigateToCommand = new RelayCommand(p => { if (p is string path) NavigateTo(path, recordBack: true); });
        NavigateBackCommand = new RelayCommand(NavigateBack);
        NavigateUpCommand = new RelayCommand(NavigateUp);
        RefreshCommand = new RelayCommand(() => { RefreshDrives(checkCurrentDir: true); LoadDir(_currentDir); });
        ToggleEditPathCommand = new RelayCommand(() => { IsEditingPath = !IsEditingPath; PathInput = _currentDir; });
        GoToPathInputCommand = new RelayCommand(() => { IsEditingPath = false; if (Directory.Exists(PathInput)) NavigateTo(PathInput, recordBack: true); });
        ToggleSelectAllCommand = new RelayCommand(ToggleSelectAll);
        ToggleNewFolderCommand = new RelayCommand(ToggleNewFolder);
        ConfirmNewFolderCommand = new RelayCommand(ConfirmCreateNewFolder);
        CancelNewFolderCommand = new RelayCommand(() => { IsCreatingNewFolder = false; NewFolderError = string.Empty; });
        ConfirmCommand = new RelayCommand(Confirm);
        CancelCommand = new RelayCommand(Cancel);

        InitPlaces();
    }

    public ObservableCollection<QuickPlaceItem> QuickPlaces { get; }
    public ObservableCollection<QuickPlaceItem> Drives { get; }
    public ObservableCollection<BreadcrumbItem> Breadcrumbs { get; }
    public ObservableCollection<PickerEntryItem> VisibleEntries { get; }

    public ICommand NavigateToCommand { get; }
    public ICommand NavigateBackCommand { get; }
    public ICommand NavigateUpCommand { get; }
    public ICommand RefreshCommand { get; }
    public ICommand ToggleEditPathCommand { get; }
    public ICommand GoToPathInputCommand { get; }
    public ICommand ToggleSelectAllCommand { get; }
    public ICommand ToggleNewFolderCommand { get; }
    public ICommand ConfirmNewFolderCommand { get; }
    public ICommand CancelNewFolderCommand { get; }
    public ICommand ConfirmCommand { get; }
    public ICommand CancelCommand { get; }

    public bool IsOpen { get => _isOpen; private set => SetProperty(ref _isOpen, value); }
    public string Title { get => _title; private set => SetProperty(ref _title, value); }
    public string CurrentDir { get => _currentDir; private set => SetProperty(ref _currentDir, value); }
    public string PathInput { get => _pathInput; set => SetProperty(ref _pathInput, value); }
    public bool IsEditingPath { get => _isEditingPath; set => SetProperty(ref _isEditingPath, value); }
    public string FilterSummary { get => _filterSummary; private set => SetProperty(ref _filterSummary, value); }
    public string SaveFileName { get => _saveFileName; set => SetProperty(ref _saveFileName, value); }

    public bool IsSaveMode => _mode == LiquidPickerMode.SaveFile;
    public bool IsMultiMode => _mode is LiquidPickerMode.MultipleFiles or LiquidPickerMode.MultipleDirectories;
    public bool IsDirectoryMode => _mode is LiquidPickerMode.Directory or LiquidPickerMode.MultipleDirectories;
    public bool CanCreateNewFolder => IsDirectoryMode || IsSaveMode;
    public bool IsCreatingNewFolder { get => _isCreatingNewFolder; set => SetProperty(ref _isCreatingNewFolder, value); }
    public string NewFolderName
    {
        get => _newFolderName;
        set
        {
            if (SetProperty(ref _newFolderName, value) && !string.IsNullOrEmpty(_newFolderError))
                NewFolderError = string.Empty;
        }
    }
    public string NewFolderError
    {
        get => _newFolderError;
        set
        {
            if (SetProperty(ref _newFolderError, value))
                RaisePropertyChanged(nameof(HasNewFolderError));
        }
    }
    public bool HasNewFolderError => !string.IsNullOrEmpty(_newFolderError);
    public string ConfirmButtonText => _mode switch
    {
        LiquidPickerMode.Directory => "选择当前文件夹",
        LiquidPickerMode.MultipleDirectories => VisibleEntries.Count(x => x.IsSelected && x.IsDirectory) is int dc && dc > 0
            ? $"添加已选文件夹 ({dc})"
            : "选择当前文件夹",
        LiquidPickerMode.SaveFile => "保存到此处",
        LiquidPickerMode.MultipleFiles => $"确定选择 ({VisibleEntries.Count(x => x.IsSelected)})",
        _ => "确定选择"
    };

    public string SearchQuery
    {
        get => _searchQuery;
        set { if (SetProperty(ref _searchQuery, value)) ApplyFilter(); }
    }

    private void InitPlaces()
    {
        QuickPlaces.Clear();
        string user = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        void AddPlace(string name, string path, string iconKey)
        {
            if (!string.IsNullOrWhiteSpace(path) && Directory.Exists(path))
                QuickPlaces.Add(new QuickPlaceItem { Name = name, Path = path, IconKey = iconKey });
        }
        AddPlace("桌面", Environment.GetFolderPath(Environment.SpecialFolder.Desktop), "desktop");
        AddPlace("下载", Path.Combine(user, "Downloads"), "download");
        AddPlace("文档", Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments), "document");
        AddPlace("图片", Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "image");
        AddPlace("视频", Environment.GetFolderPath(Environment.SpecialFolder.MyVideos), "video");
        AddPlace("音乐", Environment.GetFolderPath(Environment.SpecialFolder.MyMusic), "music");
        AddPlace("用户目录", user, "home");

        RefreshDrives(checkCurrentDir: false);
    }

    public void RefreshDrives(bool checkCurrentDir = true)
    {
        var fresh = new List<QuickPlaceItem>();
        foreach (var d in DriveInfo.GetDrives())
        {
            try
            {
                if (!d.IsReady) continue;
                string root = d.RootDirectory.FullName;
                if (!Directory.Exists(root)) continue;
                string letter = d.Name.TrimEnd('\\');
                string typePrefix = d.DriveType == DriveType.Removable ? "可移动磁盘" :
                                    d.DriveType == DriveType.Network ? "网络驱动器" :
                                    d.DriveType == DriveType.CDRom ? "光盘驱动器" : "本地磁盘";
                string lbl = string.IsNullOrWhiteSpace(d.VolumeLabel) ? $"{typePrefix} ({letter})" : $"{d.VolumeLabel} ({letter})";
                fresh.Add(new QuickPlaceItem { Name = lbl, Path = root, IconKey = "drive" });
            }
            catch { }
        }
        Drives.Clear();
        foreach (var item in fresh)
            Drives.Add(item);

        if (checkCurrentDir && IsOpen && !string.IsNullOrWhiteSpace(_currentDir) && !Directory.Exists(_currentDir))
        {
            string fallback = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            if (!Directory.Exists(fallback) && fresh.Count > 0) fallback = fresh[0].Path;
            if (Directory.Exists(fallback)) LoadDir(fallback);
        }
        else if (!string.IsNullOrEmpty(_currentDir))
        {
            UpdateActiveSidebar(_currentDir);
        }
    }

    public Task<string?> PickSingleFileAsync(string title = "选择文件", string? initialDir = null, string[]? extensions = null) =>
        ShowInternalAsync(LiquidPickerMode.SingleFile, title, initialDir, extensions, "", false)
            .ContinueWith(t => t.Result?.FirstOrDefault());

    public Task<IReadOnlyList<string>> PickMultipleFilesAsync(string title = "选择文件（可多选）", string? initialDir = null, string[]? extensions = null, bool allowDirectories = false) =>
        ShowInternalAsync(LiquidPickerMode.MultipleFiles, title, initialDir, extensions, "", allowDirectories)
            .ContinueWith(t => t.Result ?? (IReadOnlyList<string>)[]);

    public Task<string?> PickDirectoryAsync(string title = "选择文件夹", string? initialDir = null) =>
        ShowInternalAsync(LiquidPickerMode.Directory, title, initialDir, null, "", true)
            .ContinueWith(t => t.Result?.FirstOrDefault());

    public Task<IReadOnlyList<string>> PickMultipleDirectoriesAsync(string title = "选择文件夹（可多选：勾选或鼠标框选）", string? initialDir = null) =>
        ShowInternalAsync(LiquidPickerMode.MultipleDirectories, title, initialDir, null, "", true)
            .ContinueWith(t => t.Result ?? (IReadOnlyList<string>)[]);

    public Task<string?> PickSaveFileAsync(string title = "保存文件", string defaultFileName = "output.png", string? initialDir = null, string[]? extensions = null) =>
        ShowInternalAsync(LiquidPickerMode.SaveFile, title, initialDir, extensions, defaultFileName, false)
            .ContinueWith(t => t.Result?.FirstOrDefault());

    private Task<IReadOnlyList<string>?> ShowInternalAsync(
        LiquidPickerMode mode, string title, string? initialDir, string[]? extensions, string defaultFileName, bool allowDirs)
    {
        _pendingTcs?.TrySetResult(null);
        var tcs = new TaskCompletionSource<IReadOnlyList<string>?>();
        _pendingTcs = tcs;

        Dispatcher.UIThread.Post(() =>
        {
            _mode = mode;
            Title = title;
            _allowDirectoriesInMulti = allowDirs;
            _allowedExts = new HashSet<string>(
                (extensions ?? []).Select(e => e.TrimStart('.').ToLowerInvariant()).Where(e => e.Length > 0),
                StringComparer.OrdinalIgnoreCase);
            FilterSummary = _allowedExts.Count == 0
                ? (mode == LiquidPickerMode.Directory ? "仅浏览文件夹" : "全部文件 (*.*)")
                : "筛选格式: " + string.Join(", ", _allowedExts.Select(e => "." + e));
            SaveFileName = defaultFileName;
            SearchQuery = string.Empty;
            IsEditingPath = false;
            IsCreatingNewFolder = false;
            NewFolderName = string.Empty;
            NewFolderError = string.Empty;
            _backStack.Clear();

            string start = !string.IsNullOrWhiteSpace(initialDir) && Directory.Exists(initialDir)
                ? initialDir
                : (!string.IsNullOrWhiteSpace(_lastVisitedDir) && Directory.Exists(_lastVisitedDir)
                    ? _lastVisitedDir
                    : Environment.GetFolderPath(Environment.SpecialFolder.UserProfile));

            RaisePropertyChanged(nameof(IsSaveMode));
            RaisePropertyChanged(nameof(IsMultiMode));
            RaisePropertyChanged(nameof(IsDirectoryMode));
            RaisePropertyChanged(nameof(CanCreateNewFolder));
            RaisePropertyChanged(nameof(ConfirmButtonText));

            RefreshDrives(checkCurrentDir: false);
            LoadDir(start);
            IsOpen = true;
        });

        return tcs.Task;
    }

    public void NavigateTo(string dir, bool recordBack)
    {
        if (!Directory.Exists(dir)) return;
        string prev = _currentDir;
        if (recordBack && !string.IsNullOrEmpty(prev) && !prev.Equals(dir, StringComparison.OrdinalIgnoreCase))
            _backStack.Push(prev);
        DetectExitedFolder(dir, prev);
        LoadDir(dir);
    }

    private void DetectExitedFolder(string targetDir, string previousDir)
    {
        _lastExitedPath = null;
        if (string.IsNullOrWhiteSpace(targetDir) || string.IsNullOrWhiteSpace(previousDir)) return;
        string normParent = Path.GetFullPath(targetDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        string normChild = Path.GetFullPath(previousDir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        if (normParent.Equals(normChild, StringComparison.OrdinalIgnoreCase)) return;
        string prefix = normParent + Path.DirectorySeparatorChar;
        if (!normChild.StartsWith(prefix, StringComparison.OrdinalIgnoreCase)) return;
        string rest = normChild[prefix.Length..];
        int sep = rest.IndexOfAny([Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar]);
        string firstSeg = sep >= 0 ? rest[..sep] : rest;
        if (!string.IsNullOrEmpty(firstSeg))
            _lastExitedPath = Path.Combine(targetDir, firstSeg);
    }

    private void NavigateBack()
    {
        if (_backStack.Count == 0) return;
        string prev = _currentDir;
        string next = _backStack.Pop();
        DetectExitedFolder(next, prev);
        LoadDir(next);
    }

    private void NavigateUp()
    {
        var parent = Directory.GetParent(_currentDir);
        if (parent != null) NavigateTo(parent.FullName, recordBack: true);
    }

    private void ToggleNewFolder()
    {
        if (IsCreatingNewFolder)
        {
            IsCreatingNewFolder = false;
            NewFolderError = string.Empty;
            return;
        }
        NewFolderName = string.Empty;
        NewFolderError = string.Empty;
        IsCreatingNewFolder = true;
    }

    private void ConfirmCreateNewFolder()
    {
        if (string.IsNullOrWhiteSpace(_currentDir) || !Directory.Exists(_currentDir))
        {
            NewFolderError = "当前目录无效，无法创建文件夹";
            return;
        }
        string trimmed = NewFolderName.Trim();
        string? err = FileOperationsEngine.ValidateFileName(trimmed);
        if (err is not null)
        {
            NewFolderError = err;
            return;
        }
        string targetPath = Path.Combine(_currentDir, trimmed);
        if (Directory.Exists(targetPath) || File.Exists(targetPath))
        {
            NewFolderError = "该名称已存在，请更换文件夹名称";
            return;
        }
        try
        {
            Directory.CreateDirectory(targetPath);
            IsCreatingNewFolder = false;
            NewFolderName = string.Empty;
            NewFolderError = string.Empty;
            NavigateTo(targetPath, recordBack: true);
        }
        catch (Exception ex)
        {
            NewFolderError = $"创建失败：{ex.Message}";
        }
    }

    private void LoadDir(string dir)
    {
        if (!Directory.Exists(dir)) return;
        IsCreatingNewFolder = false;
        NewFolderError = string.Empty;
        CurrentDir = dir;
        PathInput = dir;
        _lastVisitedDir = dir;
        AppSettingsStore.Update(st => st.PickerLastDirectory = dir);
        UpdateActiveSidebar(dir);

        // Breadcrumbs
        Breadcrumbs.Clear();
        var segs = new List<(string Label, string Full)>();
        var cur = new DirectoryInfo(dir);
        while (cur != null)
        {
            segs.Add((cur.Parent == null ? cur.Name.TrimEnd('\\') : cur.Name, cur.FullName));
            cur = cur.Parent;
        }
        segs.Reverse();
        for (int i = 0; i < segs.Count; i++)
            Breadcrumbs.Add(new BreadcrumbItem { Label = segs[i].Label, FullPath = segs[i].Full, IsLast = i == segs.Count - 1 });

        var list = new List<PickerEntryItem>();
        try
        {
            var di = new DirectoryInfo(dir);
            foreach (var sub in di.EnumerateDirectories().OrderBy(d => d.Name, StringComparer.OrdinalIgnoreCase))
            {
                if ((sub.Attributes & FileAttributes.System) != 0) continue;
                list.Add(new PickerEntryItem
                {
                    FullPath = sub.FullName,
                    Name = sub.Name,
                    IsDirectory = true,
                    SizeText = "文件夹",
                    ModifiedText = sub.LastWriteTime.ToString("yyyy-MM-dd HH:mm"),
                    IsRecentExited = !string.IsNullOrEmpty(_lastExitedPath) && sub.FullName.Equals(_lastExitedPath, StringComparison.OrdinalIgnoreCase)
                });
            }
            if (_mode is not (LiquidPickerMode.Directory or LiquidPickerMode.MultipleDirectories))
            {
                foreach (var fi in di.EnumerateFiles().OrderBy(f => f.Name, StringComparer.OrdinalIgnoreCase))
                {
                    string ext = fi.Extension.TrimStart('.').ToLowerInvariant();
                    if (_allowedExts.Count > 0 && !_allowedExts.Contains(ext)) continue;
                    list.Add(new PickerEntryItem
                    {
                        FullPath = fi.FullName,
                        Name = fi.Name,
                        Extension = ext,
                        IsDirectory = false,
                        SizeText = FileOperationsEngine.FormatSize(fi.Length),
                        ModifiedText = fi.LastWriteTime.ToString("yyyy-MM-dd HH:mm")
                    });
                }
            }
        }
        catch { }

        _allEntries = list;
        ApplyFilter();
        bool scrolledToExited = false;
        if (!string.IsNullOrEmpty(_lastExitedPath))
        {
            var match = VisibleEntries.FirstOrDefault(e => e.IsRecentExited);
            if (match != null)
            {
                ScrollToEntryRequested?.Invoke(match);
                scrolledToExited = true;
            }
        }
        if (!scrolledToExited)
        {
            ScrollToTopRequested?.Invoke();
        }
    }

    private void ApplyFilter()
    {
        VisibleEntries.Clear();
        string q = SearchQuery.Trim();
        foreach (var e in _allEntries)
        {
            if (string.IsNullOrEmpty(q) || e.Name.Contains(q, StringComparison.OrdinalIgnoreCase))
                VisibleEntries.Add(e);
        }
        RaisePropertyChanged(nameof(ConfirmButtonText));
    }

    public void HandleEntryClick(PickerEntryItem item)
    {
        if (_mode == LiquidPickerMode.MultipleFiles)
        {
            if (!item.IsDirectory || _allowDirectoriesInMulti)
                item.IsSelected = !item.IsSelected;
        }
        else if (_mode == LiquidPickerMode.MultipleDirectories)
        {
            if (item.IsDirectory)
                item.IsSelected = !item.IsSelected;
        }
        else
        {
            foreach (var e in VisibleEntries) e.IsSelected = ReferenceEquals(e, item);
            if (_mode == LiquidPickerMode.SaveFile && !item.IsDirectory)
                SaveFileName = item.Name;
        }
        RaisePropertyChanged(nameof(ConfirmButtonText));
    }

    public void HandleEntryDoubleClick(PickerEntryItem item)
    {
        if (item.IsDirectory)
        {
            NavigateTo(item.FullPath, recordBack: true);
            return;
        }
        if (_mode == LiquidPickerMode.SingleFile)
        {
            Finish([item.FullPath]);
        }
        else if (_mode == LiquidPickerMode.SaveFile)
        {
            SaveFileName = item.Name;
            Confirm();
        }
    }

    public void NotifySelectionChanged() => RaisePropertyChanged(nameof(ConfirmButtonText));

    public void ClearSelection()
    {
        foreach (var e in VisibleEntries) e.IsSelected = false;
        RaisePropertyChanged(nameof(ConfirmButtonText));
    }

    public void ApplyMarqueeSelection(HashSet<PickerEntryItem> hits, bool additive)
    {
        if (!IsMultiMode) return;
        foreach (var e in VisibleEntries)
        {
            bool eligible = _mode == LiquidPickerMode.MultipleDirectories
                ? e.IsDirectory
                : (!e.IsDirectory || _allowDirectoriesInMulti);
            if (!eligible) continue;
            if (hits.Contains(e)) e.IsSelected = true;
            else if (!additive) e.IsSelected = false;
        }
        RaisePropertyChanged(nameof(ConfirmButtonText));
    }

    private void UpdateActiveSidebar(string dir)
    {
        string norm = Path.GetFullPath(dir).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
        QuickPlaceItem? best = null;
        int bestLen = -1;
        foreach (var q in QuickPlaces)
        {
            q.IsActive = false;
            string qp = q.Path.TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
            if ((norm.Equals(qp, StringComparison.OrdinalIgnoreCase) || norm.StartsWith(qp + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase)) && qp.Length > bestLen)
            {
                bestLen = qp.Length;
                best = q;
            }
        }
        if (best != null) best.IsActive = true;
        foreach (var d in Drives)
            d.IsActive = dir.StartsWith(d.Path, StringComparison.OrdinalIgnoreCase);
    }

    private void ToggleSelectAll()
    {
        var selectable = VisibleEntries.Where(e => _mode == LiquidPickerMode.MultipleDirectories
            ? e.IsDirectory
            : (!e.IsDirectory || _allowDirectoriesInMulti)).ToList();
        bool allSel = selectable.Count > 0 && selectable.All(e => e.IsSelected);
        foreach (var e in selectable) e.IsSelected = !allSel;
        RaisePropertyChanged(nameof(ConfirmButtonText));
    }

    private void Confirm()
    {
        switch (_mode)
        {
            case LiquidPickerMode.Directory:
                var selDir = VisibleEntries.FirstOrDefault(e => e.IsSelected && e.IsDirectory);
                Finish([selDir?.FullPath ?? _currentDir]);
                break;

            case LiquidPickerMode.MultipleDirectories:
                var selDirs = VisibleEntries.Where(e => e.IsSelected && e.IsDirectory).Select(e => e.FullPath).ToList();
                Finish(selDirs.Count > 0 ? selDirs : [_currentDir]);
                break;

            case LiquidPickerMode.SaveFile:
                string fn = SaveFileName.Trim();
                if (string.IsNullOrWhiteSpace(fn)) return;
                Finish([Path.Combine(_currentDir, fn)]);
                break;

            case LiquidPickerMode.SingleFile:
                var sel = VisibleEntries.FirstOrDefault(e => e.IsSelected && !e.IsDirectory);
                if (sel != null) Finish([sel.FullPath]);
                break;

            case LiquidPickerMode.MultipleFiles:
                var picked = VisibleEntries.Where(e => e.IsSelected && (!e.IsDirectory || _allowDirectoriesInMulti)).Select(e => e.FullPath).ToList();
                if (picked.Count > 0) Finish(picked);
                break;
        }
    }

    private void Finish(IReadOnlyList<string> results)
    {
        IsOpen = false;
        _pendingTcs?.TrySetResult(results);
        _pendingTcs = null;
    }

    private void Cancel()
    {
        IsOpen = false;
        _pendingTcs?.TrySetResult(null);
        _pendingTcs = null;
    }
}
