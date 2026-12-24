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
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class InstalledAppItem : ViewModelBase
{
    private Bitmap? _appIcon;

    public InstalledAppItem(InstalledWindowsApp app)
    {
        App = app;
    }

    public InstalledWindowsApp App { get; }
    public string DisplayName => App.DisplayName;
    public string DisplayVersion => string.IsNullOrWhiteSpace(App.DisplayVersion) ? "—" : App.DisplayVersion;
    public string Publisher => string.IsNullOrWhiteSpace(App.Publisher) ? "未知发布者" : App.Publisher;
    public string Scope => App.Scope;
    public string InstallLocation => App.InstallLocation;
    public string UninstallString => App.UninstallString;
    public string DisplayIcon => App.DisplayIcon;

    public Bitmap? AppIcon
    {
        get => _appIcon;
        set => SetProperty(ref _appIcon, value);
    }
}

public sealed class AppManagerViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private int _subTabIndex; // 0 = Windows Apps, 1 = APK Analyzer
    private string _appSearchQuery = string.Empty;
    private bool _isScanning;
    private string _appsSummary = "正在扫描已安装软件...";
    private List<InstalledAppItem> _allApps = [];
    private CancellationTokenSource? _iconLoadCts;

    private string _apkFilePath = string.Empty;
    private ApkPackageInfo? _apkInfo;
    private Bitmap? _apkIconBitmap;

    public AppManagerViewModel(MainWindowViewModel host)
    {
        _host = host;
        InstalledApps = new ObservableCollection<InstalledAppItem>();
        ApkPermissions = new ObservableCollection<string>();

        SelectSubTabCommand = new RelayCommand(p =>
        {
            if (p is string s && int.TryParse(s, out int idx)) SubTabIndex = idx;
        });
        RefreshAppsCommand = new AsyncRelayCommand(RefreshAppsAsync);
        OpenInstallFolderCommand = new RelayCommand(p =>
        {
            if (p is InstalledAppItem item)
            {
                if (string.IsNullOrWhiteSpace(item.InstallLocation) || !Directory.Exists(item.InstallLocation))
                {
                    _host.ShowToast("该软件未注册安装目录", isError: true);
                    return;
                }
                FileOperationsEngine.RevealInExplorer(item.InstallLocation);
            }
        });
        UninstallAppCommand = new RelayCommand(p =>
        {
            if (p is InstalledAppItem item)
            {
                bool ok = WindowsAppManagerEngine.LaunchUninstaller(item.UninstallString);
                _host.ShowToast(ok ? $"已启动卸载程序: {item.DisplayName}" : "无法启动该软件的卸载命令", isError: !ok);
            }
        });
        AnalyzeApkCommand = new AsyncRelayCommand(AnalyzeApkAsync);

        _ = RefreshAppsAsync();
    }

    public ObservableCollection<InstalledAppItem> InstalledApps { get; }
    public ObservableCollection<string> ApkPermissions { get; }

    public ICommand SelectSubTabCommand { get; }
    public ICommand RefreshAppsCommand { get; }
    public ICommand OpenInstallFolderCommand { get; }
    public ICommand UninstallAppCommand { get; }
    public ICommand AnalyzeApkCommand { get; }

    public int SubTabIndex
    {
        get => _subTabIndex;
        set
        {
            if (SetProperty(ref _subTabIndex, value))
            {
                RaisePropertyChanged(nameof(IsWindowsAppsTab));
                RaisePropertyChanged(nameof(IsApkAnalyzerTab));
            }
        }
    }

    public bool IsWindowsAppsTab => _subTabIndex == 0;
    public bool IsApkAnalyzerTab => _subTabIndex == 1;

    public string AppSearchQuery
    {
        get => _appSearchQuery;
        set { if (SetProperty(ref _appSearchQuery, value)) ApplyAppFilter(); }
    }

    public string AppsSummary
    {
        get => _appsSummary;
        private set => SetProperty(ref _appsSummary, value);
    }

    public string ApkFilePath { get => _apkFilePath; set => SetProperty(ref _apkFilePath, value); }
    public ApkPackageInfo? ApkInfo
    {
        get => _apkInfo;
        private set
        {
            if (SetProperty(ref _apkInfo, value))
            {
                RaisePropertyChanged(nameof(HasApkInfo));
                RaisePropertyChanged(nameof(ApkSizeText));
            }
        }
    }
    public bool IsScanning { get => _isScanning; private set => SetProperty(ref _isScanning, value); }
    public bool HasApkInfo => _apkInfo != null;
    public string ApkSizeText => _apkInfo == null ? "" : FileOperationsEngine.FormatSize(_apkInfo.FileSize);
    public Bitmap? ApkIconBitmap { get => _apkIconBitmap; private set => SetProperty(ref _apkIconBitmap, value); }

    public async Task RefreshAppsAsync()
    {
        _iconLoadCts?.Cancel();
        _iconLoadCts = new CancellationTokenSource();
        var ct = _iconLoadCts.Token;

        IsScanning = true;
        AppsSummary = "正在从 Windows 注册表枚举已装软件...";
        List<InstalledWindowsApp> raw;
        try { raw = await WindowsAppManagerEngine.ScanInstalledAppsAsync(ct); }
        finally { IsScanning = false; }
        var wrapped = raw.Select(a => new InstalledAppItem(a)).ToList();

        Dispatcher.UIThread.Post(() =>
        {
            _allApps = wrapped;
            ApplyAppFilter();
        });

        // Bounded background HiDPI Win32 icon extraction (3 parallel workers)
        _ = Task.Run(async () =>
        {
            using var gate = new SemaphoreSlim(3);
            var tasks = wrapped.Select(async item =>
            {
                if (ct.IsCancellationRequested) return;
                string spec = !string.IsNullOrWhiteSpace(item.DisplayIcon)
                    ? item.DisplayIcon
                    : item.InstallLocation;
                if (string.IsNullOrWhiteSpace(spec)) return;

                await gate.WaitAsync(ct);
                try
                {
                    if (ct.IsCancellationRequested) return;
                    byte[]? png = await ThumbnailEngine.GetAppIconPngAsync(spec, 48);
                    if (png is { Length: > 0 } && !ct.IsCancellationRequested)
                    {
                        using var ms = new MemoryStream(png);
                        var bmp = new Bitmap(ms);
                        Dispatcher.UIThread.Post(() => item.AppIcon = bmp);
                    }
                }
                catch { }
                finally { gate.Release(); }
            });
            try { await Task.WhenAll(tasks); } catch { }
        }, ct);
    }

    private void ApplyAppFilter()
    {
        string q = AppSearchQuery.Trim();
        var filtered = string.IsNullOrEmpty(q)
            ? _allApps
            : _allApps.Where(a =>
                a.DisplayName.Contains(q, StringComparison.OrdinalIgnoreCase) ||
                a.Publisher.Contains(q, StringComparison.OrdinalIgnoreCase)).ToList();

        InstalledApps.Clear();
        foreach (var app in filtered) InstalledApps.Add(app);
        AppsSummary = $"共 {filtered.Count} 款软件（总计 {_allApps.Count}）";
    }

    public async Task AnalyzeApkAsync()
    {
        if (!File.Exists(ApkFilePath))
        {
            _host.ShowToast("请先选择有效的 .apk 文件", isError: true);
            return;
        }
        var info = await Task.Run(() => ApkAnalyzerEngine.Analyze(ApkFilePath));
        Dispatcher.UIThread.Post(() =>
        {
            ApkInfo = info;
            ApkPermissions.Clear();
            foreach (string perm in info.Permissions) ApkPermissions.Add(perm);
            if (info.IconBytes is { Length: > 0 })
            {
                try
                {
                    using var ms = new MemoryStream(info.IconBytes);
                    ApkIconBitmap = new Bitmap(ms);
                }
                catch { ApkIconBitmap = null; }
            }
            else ApkIconBitmap = null;
            _host.ShowToast($"解析完成: {info.PackageName}", isSuccess: true);
        });
    }
}
