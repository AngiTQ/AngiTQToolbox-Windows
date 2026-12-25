using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Windows.Input;
using Avalonia;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Input.Platform;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using AngiTQToolbox.Core.Archive;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class WindowsAppRowViewModel : ViewModelBase
{
    private Bitmap? _iconBitmap;

    public WindowsAppRowViewModel(InstalledWindowsApp app)
    {
        App = app;
        InstallDir = WindowsAppManagerEngine.ResolveInstallDirectory(app);
    }

    public InstalledWindowsApp App { get; }
    public string DisplayName => App.DisplayName;
    public string DisplayVersion => string.IsNullOrWhiteSpace(App.DisplayVersion) ? "未知版本" : $"v{App.DisplayVersion}";
    public string Publisher => string.IsNullOrWhiteSpace(App.Publisher) ? "未知发布者" : App.Publisher;
    public string Scope => App.Scope;
    public string? InstallDir { get; }
    public bool HasInstallDir => !string.IsNullOrEmpty(InstallDir);
    public bool HasUninstall => !string.IsNullOrWhiteSpace(App.UninstallString);
    public string InitialLetter => string.IsNullOrWhiteSpace(App.DisplayName) ? "A" : App.DisplayName.Trim()[0].ToString().ToUpperInvariant();

    public string SizeText => App.EstimatedSizeKb > 0
        ? FileManagerViewModel.FormatBytes(App.EstimatedSizeKb * 1024L)
        : string.Empty;

    public string FormattedDate
    {
        get
        {
            string raw = App.InstallDate?.Trim() ?? string.Empty;
            if (raw.Length == 8 && raw.All(char.IsDigit))
                return $"{raw[..4]}-{raw[4..6]}-{raw[6..8]}";
            return raw;
        }
    }

    public string MetadataLine
    {
        get
        {
            var parts = new List<string> { Publisher };
            if (!string.IsNullOrEmpty(SizeText)) parts.Add(SizeText);
            if (!string.IsNullOrEmpty(FormattedDate)) parts.Add($"安装于 {FormattedDate}");
            parts.Add(Scope);
            return string.Join("  ·  ", parts);
        }
    }

    public Bitmap? IconBitmap
    {
        get => _iconBitmap;
        set
        {
            var prev = _iconBitmap;
            if (SetProperty(ref _iconBitmap, value))
            {
                RaisePropertyChanged(nameof(HasIcon));
                if (!ReferenceEquals(prev, value))
                    try { prev?.Dispose(); } catch { }
            }
        }
    }

    public void DisposeIcon()
    {
        IconBitmap = null;
    }

    public bool HasIcon => _iconBitmap != null;
}

public sealed class AppManagerViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private readonly List<WindowsAppRowViewModel> _allApps = [];
    private CancellationTokenSource? _iconLoadCts;

    private int _subTabIndex; // 0=Windows Software, 1=APK/XAPK
    private bool _isScanning;
    private string _searchQuery = string.Empty;
    private int _scopeFilterIndex; // 0=全部, 1=系统(64位), 2=系统(32位), 3=当前用户
    private int _sortModeIndex; // 0=按名称, 1=按大小, 2=按安装日期
    private string _statusText = "点击刷新扫描本机已安装的 Windows 软件";

    // APK / XAPK state
    private string _apkFilePath = string.Empty;
    private bool _hasApkResult;
    private string _apkName = string.Empty;
    private string _apkPackage = string.Empty;
    private string _apkVersion = string.Empty;
    private string _apkSdk = string.Empty;
    private string _apkSizeText = string.Empty;
    private Bitmap? _apkIconBitmap;

    public AppManagerViewModel(MainWindowViewModel host)
    {
        _host = host;
        // Always default to "全部" (0) scope when opening App Manager
        _scopeFilterIndex = 0;
        _sortModeIndex = Math.Clamp(AppSettingsStore.Current.AppManagerSortMode, 0, 2);

        SetSubTabCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int i)) SubTabIndex = i; });
        RefreshAppsCommand = new RelayCommand(async () => await ScanAppsAsync());
        SetScopeFilterCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int s)) ScopeFilterIndex = s; });
        SetSortModeCommand = new RelayCommand(p => { if (int.TryParse(p?.ToString(), out int s)) SortModeIndex = s; });
        ClearSearchCommand = new RelayCommand(() => SearchQuery = string.Empty);

        OpenInstallDirCommand = new RelayCommand(p =>
        {
            if (p is WindowsAppRowViewModel row && !string.IsNullOrEmpty(row.InstallDir) && Directory.Exists(row.InstallDir))
            {
                try { Process.Start(new ProcessStartInfo("explorer.exe", $"\"{row.InstallDir}\"") { UseShellExecute = true }); }
                catch (Exception ex) { _host.ShowToast($"打开目录失败：{ex.Message}", isError: true); }
            }
        });

        CopyUninstallCommand = new RelayCommand(async p =>
        {
            if (p is WindowsAppRowViewModel row && !string.IsNullOrWhiteSpace(row.App.UninstallString))
            {
                try
                {
                    var lifetime = Application.Current?.ApplicationLifetime as IClassicDesktopStyleApplicationLifetime;
                    var clipboard = lifetime?.MainWindow?.Clipboard;
                    if (clipboard != null)
                        await clipboard.SetTextAsync(row.App.UninstallString);
                    _host.ShowToast("已复制卸载命令到剪贴板", isSuccess: true);
                }
                catch (Exception ex)
                {
                    _host.ShowToast($"复制失败：{ex.Message}", isError: true);
                }
            }
        });

        UninstallAppCommand = new RelayCommand(p =>
        {
            if (p is WindowsAppRowViewModel row && row.HasUninstall)
            {
                bool ok = WindowsAppManagerEngine.LaunchUninstaller(row.App.UninstallString);
                _host.ShowToast(ok ? $"已启动 {row.DisplayName} 卸载程序" : "无法启动卸载程序", isError: !ok, isSuccess: ok);
            }
        });

        PickApkFileCommand = new RelayCommand(async () =>
        {
            string? file = await _host.FilePicker.PickSingleFileAsync("选择 APK / XAPK / APKS 安装包", null, ["apk", "xapk", "apks"]);
            if (!string.IsNullOrEmpty(file))
            {
                ApkFilePath = file;
                await AnalyzeApkAsync();
            }
        });

        AnalyzeApkCommand = new RelayCommand(async () => await AnalyzeApkAsync());
        UnpackApkCommand = new RelayCommand(async () => await UnpackApkAsync());
    }

    public ObservableCollection<WindowsAppRowViewModel> InstalledApps { get; } = [];
    public ObservableCollection<string> ApkPermissions { get; } = [];

    public int SubTabIndex
    {
        get => _subTabIndex;
        set
        {
            if (SetProperty(ref _subTabIndex, value))
            {
                RaisePropertyChanged(nameof(IsWindowsAppsTab));
                RaisePropertyChanged(nameof(IsApkTab));
            }
        }
    }
    public bool IsWindowsAppsTab => _subTabIndex == 0;
    public bool IsApkTab => _subTabIndex == 1;

    public string WindowsTabLabel => $"Windows 软件 ({_allApps.Count})";
    public string FilteredCountText => InstalledApps.Count == _allApps.Count
        ? $"共 {_allApps.Count} 款应用"
        : $"已筛选 {InstalledApps.Count} / {_allApps.Count} 款";

    public bool IsScanning { get => _isScanning; private set => SetProperty(ref _isScanning, value); }
    public string StatusText { get => _statusText; private set => SetProperty(ref _statusText, value); }

    public string SearchQuery
    {
        get => _searchQuery;
        set
        {
            if (SetProperty(ref _searchQuery, value))
                ApplyFilterAndSort();
        }
    }

    public int ScopeFilterIndex
    {
        get => _scopeFilterIndex;
        set
        {
            if (SetProperty(ref _scopeFilterIndex, value))
            {
                AppSettingsStore.Update(st => st.AppManagerScopeFilter = value);
                RaisePropertyChanged(nameof(IsScopeAll));
                RaisePropertyChanged(nameof(IsScope64));
                RaisePropertyChanged(nameof(IsScope32));
                RaisePropertyChanged(nameof(IsScopeUser));
                ApplyFilterAndSort();
            }
        }
    }
    public bool IsScopeAll => _scopeFilterIndex == 0;
    public bool IsScope64 => _scopeFilterIndex == 1;
    public bool IsScope32 => _scopeFilterIndex == 2;
    public bool IsScopeUser => _scopeFilterIndex == 3;

    public int SortModeIndex
    {
        get => _sortModeIndex;
        set
        {
            if (SetProperty(ref _sortModeIndex, value))
            {
                AppSettingsStore.Update(st => st.AppManagerSortMode = value);
                RaisePropertyChanged(nameof(IsSortName));
                RaisePropertyChanged(nameof(IsSortSize));
                RaisePropertyChanged(nameof(IsSortDate));
                ApplyFilterAndSort();
            }
        }
    }
    public bool IsSortName => _sortModeIndex == 0;
    public bool IsSortSize => _sortModeIndex == 1;
    public bool IsSortDate => _sortModeIndex == 2;

    // APK Properties
    public string ApkFilePath { get => _apkFilePath; set => SetProperty(ref _apkFilePath, value); }
    public bool HasApkResult { get => _hasApkResult; private set => SetProperty(ref _hasApkResult, value); }
    public string ApkName { get => _apkName; private set => SetProperty(ref _apkName, value); }
    public string ApkPackage { get => _apkPackage; private set => SetProperty(ref _apkPackage, value); }
    public string ApkVersion { get => _apkVersion; private set => SetProperty(ref _apkVersion, value); }
    public string ApkSdk { get => _apkSdk; private set => SetProperty(ref _apkSdk, value); }
    public string ApkSizeText { get => _apkSizeText; private set => SetProperty(ref _apkSizeText, value); }
    public Bitmap? ApkIconBitmap
    {
        get => _apkIconBitmap;
        private set
        {
            var prev = _apkIconBitmap;
            if (SetProperty(ref _apkIconBitmap, value) && !ReferenceEquals(prev, value))
                try { prev?.Dispose(); } catch { }
        }
    }

    // Commands
    public ICommand SetSubTabCommand { get; }
    public ICommand RefreshAppsCommand { get; }
    public ICommand SetScopeFilterCommand { get; }
    public ICommand SetSortModeCommand { get; }
    public ICommand ClearSearchCommand { get; }
    public ICommand OpenInstallDirCommand { get; }
    public ICommand CopyUninstallCommand { get; }
    public ICommand UninstallAppCommand { get; }
    public ICommand PickApkFileCommand { get; }
    public ICommand AnalyzeApkCommand { get; }
    public ICommand UnpackApkCommand { get; }

    private async Task ScanAppsAsync()
    {
        if (IsScanning) return;
        IsScanning = true;
        StatusText = "正在扫描注册表与 7 层真实应用图标...";
        _iconLoadCts?.Cancel();

        try
        {
            var apps = await WindowsAppManagerEngine.ScanInstalledAppsAsync();
            foreach (var oldRow in _allApps) oldRow.DisposeIcon();
            _allApps.Clear();
            foreach (var app in apps)
                _allApps.Add(new WindowsAppRowViewModel(app));

            RaisePropertyChanged(nameof(WindowsTabLabel));
            ApplyFilterAndSort();
            StatusText = $"共扫描到 {_allApps.Count} 个 Windows 软件 · 已启用 7 层图标深度解析";

            var cts = new CancellationTokenSource();
            _iconLoadCts = cts;
            _ = LoadIconsInBackgroundAsync(_allApps.ToList(), cts.Token);
        }
        catch (Exception ex)
        {
            StatusText = $"扫描失败：{ex.Message}";
            _host.ShowToast($"扫描软件失败：{ex.Message}", isError: true);
        }
        finally
        {
            IsScanning = false;
        }
    }

    private static async Task LoadIconsInBackgroundAsync(List<WindowsAppRowViewModel> rows, CancellationToken ct)
    {
        using var gate = new SemaphoreSlim(6);
        var tasks = rows.Select(async row =>
        {
            if (ct.IsCancellationRequested) return;
            await gate.WaitAsync(ct);
            try
            {
                if (ct.IsCancellationRequested) return;
                byte[]? png = await WindowsAppManagerEngine.ExtractAppIconPngAsync(row.App, 64);
                if (png != null && png.Length > 0 && !ct.IsCancellationRequested)
                {
                    await Dispatcher.UIThread.InvokeAsync(() =>
                    {
                        try
                        {
                            using var ms = new MemoryStream(png);
                            row.IconBitmap = new Bitmap(ms);
                        }
                        catch { }
                    });
                }
            }
            catch { }
            finally
            {
                gate.Release();
            }
        });
        try { await Task.WhenAll(tasks); } catch { }
    }

    private void ApplyFilterAndSort()
    {
        IEnumerable<WindowsAppRowViewModel> q = _allApps;

        q = _scopeFilterIndex switch
        {
            1 => q.Where(x => x.Scope.Contains("64", StringComparison.OrdinalIgnoreCase)),
            2 => q.Where(x => x.Scope.Contains("32", StringComparison.OrdinalIgnoreCase)),
            3 => q.Where(x => x.Scope.Contains("用户", StringComparison.OrdinalIgnoreCase)),
            _ => q
        };

        string kw = _searchQuery.Trim();
        if (!string.IsNullOrEmpty(kw))
        {
            q = q.Where(x =>
                x.DisplayName.Contains(kw, StringComparison.OrdinalIgnoreCase) ||
                x.Publisher.Contains(kw, StringComparison.OrdinalIgnoreCase) ||
                x.DisplayVersion.Contains(kw, StringComparison.OrdinalIgnoreCase));
        }

        q = _sortModeIndex switch
        {
            1 => q.OrderByDescending(x => x.App.EstimatedSizeKb).ThenBy(x => x.DisplayName, StringComparer.OrdinalIgnoreCase),
            2 => q.OrderByDescending(x => x.App.InstallDate ?? string.Empty).ThenBy(x => x.DisplayName, StringComparer.OrdinalIgnoreCase),
            _ => q.OrderBy(x => x.DisplayName, StringComparer.OrdinalIgnoreCase)
        };

        InstalledApps.Clear();
        foreach (var item in q) InstalledApps.Add(item);
        RaisePropertyChanged(nameof(FilteredCountText));
    }

    public async Task AnalyzeApkAsync()
    {
        if (string.IsNullOrWhiteSpace(ApkFilePath) || !File.Exists(ApkFilePath))
        {
            _host.ShowToast("请先选择有效的 APK / XAPK / APKS 文件", isError: true);
            return;
        }

        try
        {
            var info = await Task.Run(() => ApkAnalyzerEngine.Analyze(ApkFilePath));
            ApkName = info.FileName;
            ApkPackage = info.PackageName;
            ApkVersion = $"{info.VersionName} (Code {info.VersionCode})";
            ApkSdk = $"Min SDK {info.MinSdk} / Target SDK {info.TargetSdk}";
            ApkSizeText = FileManagerViewModel.FormatBytes(info.FileSize);

            ApkPermissions.Clear();
            foreach (string perm in info.Permissions) ApkPermissions.Add(perm);

            var old = _apkIconBitmap;
            if (info.IconBytes != null && info.IconBytes.Length > 0)
            {
                try
                {
                    using var ms = new MemoryStream(info.IconBytes);
                    ApkIconBitmap = new Bitmap(ms);
                }
                catch { ApkIconBitmap = null; }
            }
            else ApkIconBitmap = null;
            old?.Dispose();

            HasApkResult = true;
            _host.ShowToast($"解析完成：{info.PackageName}", isSuccess: true);
        }
        catch (Exception ex)
        {
            _host.ShowToast($"解析 APK 失败：{ex.Message}", isError: true);
        }
    }

    private async Task UnpackApkAsync()
    {
        if (string.IsNullOrWhiteSpace(ApkFilePath) || !File.Exists(ApkFilePath))
        {
            _host.ShowToast("请先选择 APK / XAPK 安装包", isError: true);
            return;
        }

        string? outDir = await _host.FilePicker.PickDirectoryAsync("选择安装包解包输出目录", Path.GetDirectoryName(ApkFilePath));
        if (string.IsNullOrEmpty(outDir)) return;

        string target = FileOperationsEngine.DeduplicatePath(
            Path.Combine(outDir, Path.GetFileNameWithoutExtension(ApkFilePath) + "_unpacked"));
        string src = ApkFilePath;

        await _host.RunGlobalTaskAsync($"解包 {Path.GetFileName(src)}", async (report, ct) =>
        {
            var res = await ArchiveEngine.ExtractAsync(src, target, new ExtractOptions(ExtractToSubfolder: false, NestedExtract: false), report, ct);
            _host.ShowToast(
                res.Success ? $"安装包已解包至：{target}" : res.Message,
                isError: !res.Success,
                isSuccess: res.Success,
                actionPath: res.Success ? target : null);
        });
    }
}
