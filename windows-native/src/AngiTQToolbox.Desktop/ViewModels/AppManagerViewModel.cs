using System.Collections.ObjectModel;
using System.Windows.Input;
using Avalonia.Media.Imaging;
using Avalonia.Threading;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class AppManagerViewModel : ViewModelBase
{
    private readonly MainWindowViewModel _host;
    private readonly List<InstalledWindowsApp> _allApps = [];

    private int _subTabIndex;
    private bool _isScanning;
    private string _appSearchQuery = string.Empty;
    private string _appsSummary = "点击刷新扫描已安装软件";

    private string _apkFilePath = string.Empty;
    private ApkPackageInfo? _apkInfo;
    private Bitmap? _apkIconBitmap;

    public AppManagerViewModel(MainWindowViewModel host)
    {
        _host = host;
        InstalledApps = new ObservableCollection<InstalledWindowsApp>();
        ApkPermissions = new ObservableCollection<string>();

        SelectSubTabCommand = new RelayCommand(p =>
        {
            if (p is string s && int.TryParse(s, out int idx)) SubTabIndex = idx;
        });
        RefreshAppsCommand = new AsyncRelayCommand(RefreshAppsAsync);
        UninstallAppCommand = new RelayCommand(p =>
        {
            if (p is InstalledWindowsApp app)
            {
                bool ok = WindowsAppManagerEngine.LaunchUninstaller(app.UninstallString);
                _host.ShowToast(ok ? $"已启动 {app.DisplayName} 卸载程序" : "无法启动卸载程序", isError: !ok);
            }
        });
        OpenInstallFolderCommand = new RelayCommand(p =>
        {
            if (p is InstalledWindowsApp app && Directory.Exists(app.InstallLocation))
            {
                NativeCoreBridge.ShellExecuteOpen(app.InstallLocation);
            }
            else
            {
                _host.ShowToast("该软件未登记安装目录", isError: true);
            }
        });
        AnalyzeApkCommand = new AsyncRelayCommand(AnalyzeApkAsync);
    }

    public ObservableCollection<InstalledWindowsApp> InstalledApps { get; }
    public ObservableCollection<string> ApkPermissions { get; }

    public ICommand SelectSubTabCommand { get; }
    public ICommand RefreshAppsCommand { get; }
    public ICommand UninstallAppCommand { get; }
    public ICommand OpenInstallFolderCommand { get; }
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

    public bool IsScanning { get => _isScanning; private set => SetProperty(ref _isScanning, value); }
    public string AppsSummary { get => _appsSummary; private set => SetProperty(ref _appsSummary, value); }

    public string AppSearchQuery
    {
        get => _appSearchQuery;
        set
        {
            if (SetProperty(ref _appSearchQuery, value)) ApplyAppFilter();
        }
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

    public bool HasApkInfo => _apkInfo != null;
    public string ApkSizeText => _apkInfo != null ? FileOperationsEngine.FormatSize(_apkInfo.FileSize) : string.Empty;

    public Bitmap? ApkIconBitmap
    {
        get => _apkIconBitmap;
        private set
        {
            _apkIconBitmap?.Dispose();
            SetProperty(ref _apkIconBitmap, value);
        }
    }

    private async Task RefreshAppsAsync()
    {
        IsScanning = true;
        AppsSummary = "正在通过 Win32 Registry 极速扫描...";
        var apps = await WindowsAppManagerEngine.ScanInstalledAppsAsync();
        Dispatcher.UIThread.Post(() =>
        {
            _allApps.Clear();
            _allApps.AddRange(apps);
            ApplyAppFilter();
            IsScanning = false;
        });
    }

    private void ApplyAppFilter()
    {
        IEnumerable<InstalledWindowsApp> seq = _allApps;
        if (!string.IsNullOrWhiteSpace(AppSearchQuery))
        {
            string q = AppSearchQuery.Trim();
            seq = seq.Where(a =>
                a.DisplayName.Contains(q, StringComparison.OrdinalIgnoreCase) ||
                a.Publisher.Contains(q, StringComparison.OrdinalIgnoreCase));
        }

        InstalledApps.Clear();
        foreach (var item in seq) InstalledApps.Add(item);
        AppsSummary = $"已发现 {_allApps.Count} 个 Windows 应用（当前显示 {InstalledApps.Count} 个）";
    }

    public async Task AnalyzeApkAsync()
    {
        if (!File.Exists(ApkFilePath))
        {
            _host.ShowToast("请先选择有效的 .apk 安装包文件", isError: true);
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
            _host.ShowToast($"解析完成: {info.PackageName}");
        });
    }
}
