using System.Collections.ObjectModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Windows.Input;
using Avalonia.Threading;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class BackgroundTaskItem : ViewModelBase
{
    private readonly CancellationTokenSource _cts = new();
    private string _title;
    private string _status = "准备中...";
    private string _eta = string.Empty;
    private double _progress;

    public BackgroundTaskItem(string title)
    {
        _title = title;
        CancelCommand = new RelayCommand(Cancel);
    }

    public CancellationToken Token => _cts.Token;
    public ICommand CancelCommand { get; }

    public string Title { get => _title; set => SetProperty(ref _title, value); }
    public string Status { get => _status; set => SetProperty(ref _status, value); }
    public string Eta { get => _eta; set => SetProperty(ref _eta, value); }
    public double Progress { get => _progress; set => SetProperty(ref _progress, value); }

    public void Cancel()
    {
        try
        {
            if (!_cts.IsCancellationRequested)
            {
                _cts.Cancel();
                Status = "正在取消...";
            }
        }
        catch { }
    }

    public void Dispose()
    {
        try { _cts.Dispose(); } catch { }
    }
}

public sealed class MainWindowViewModel : ViewModelBase
{
    private readonly Action<int> _onThemeChanged;
    private CancellationTokenSource? _toastCts;

    private int _selectedTabIndex;
    private int _themeModeIndex;
    private bool _isSettingsDialogOpen;
    private bool _isTaskRunning;
    private string _taskTitle = string.Empty;
    private string _taskStatus = string.Empty;
    private string _taskEta = string.Empty;
    private double _taskProgress;
    private bool _isToastVisible;
    private string _toastMessage = string.Empty;
    private bool _toastIsError;
    private bool _toastIsSuccess;
    private string? _toastActionPath;
    private bool _autoNestedExtract;
    private bool _smartUnwrapSingleFolder;
    private bool _autoTryPasswordBook;
    private bool _isLogDialogOpen;
    private string _troubleshootLogText = string.Empty;
    private string _engineSummary = "正在加载原生引擎...";
    private string _ffmpegSummary = "检测中...";
    private string _customFfmpegPath;
    private string _newCommonPassword = string.Empty;
    private bool _isClearAllPwdConfirming;

    public MainWindowViewModel(string? initialPathArg, Action<int> onThemeChanged)
    {
        _onThemeChanged = onThemeChanged;
        var s = AppSettingsStore.Current;
        _themeModeIndex = s.ThemeMode;
        _customFfmpegPath = s.CustomFfmpegPath;
        _selectedTabIndex = Math.Clamp(s.LastActiveTab, 0, 2);
        _autoNestedExtract = s.AutoNestedExtract;
        _smartUnwrapSingleFolder = s.SmartUnwrapSingleFolder;
        _autoTryPasswordBook = s.AutoTryPasswordBook;

        CommonPasswords = new ObservableCollection<string>(AppSettingsStore.GetCommonPasswords());

        FileManager = new FileManagerViewModel(this, initialPathArg);
        AdvancedTools = new AdvancedToolsViewModel(this);
        AppManager = new AppManagerViewModel(this);
        if (_selectedTabIndex == 2) AppManager.RefreshAppsCommand.Execute(null);

        SelectTabCommand = new RelayCommand(p =>
        {
            int idx = p is string str && int.TryParse(str, out int parsed) ? parsed : (p is int i ? i : 0);
            if (idx == 1 && SelectedTabIndex == 1)
            {
                // Exact v2.0.11 behavior: clicking Tools tab while on Tools returns to the 8-card Tool Hub
                AdvancedTools.ReturnToHubCommand.Execute(null);
            }
            SelectedTabIndex = idx;
        });
        ToggleQuickThemeCommand = new RelayCommand(() =>
        {
            bool currentlyDark = ThemeModeIndex == 2 || (ThemeModeIndex == 0 && AppSettingsStore.Current.LastSystemDark);
            ThemeModeIndex = currentlyDark ? 1 : 2;
        });
        OpenSettingsCommand = new RelayCommand(() => IsSettingsDialogOpen = true);
        CloseSettingsCommand = new RelayCommand(() => IsSettingsDialogOpen = false);
        OpenLogsDialogCommand = new RelayCommand(() => { RefreshTroubleshootLogs(); IsLogDialogOpen = true; });
        CloseLogsDialogCommand = new RelayCommand(() => IsLogDialogOpen = false);
        RefreshLogsCommand = new RelayCommand(RefreshTroubleshootLogs);
        ClearLogsCommand = new RelayCommand(() => { TroubleshootLogEngine.Clear(); RefreshTroubleshootLogs(); ShowToast("已清空诊断日志", isSuccess: true); });
        ExportLogsCommand = new AsyncRelayCommand(ExportTroubleshootLogsAsync);
        CancelTaskCommand = new RelayCommand(CancelActiveTask, () => IsTaskRunning);
        AddCommonPasswordCommand = new RelayCommand(AddCommonPassword);
        RemoveCommonPasswordCommand = new RelayCommand(p => { if (p is string pwd) RemoveCommonPassword(pwd); });
        SaveFfmpegPathCommand = new RelayCommand(SaveFfmpegPath);
        PickFfmpegPathCommand = new RelayCommand(async () =>
        {
            string? exe = await FilePicker.PickSingleFileAsync("选择 ffmpeg.exe 可执行文件", null, ["exe"]);
            if (!string.IsNullOrEmpty(exe))
            {
                CustomFfmpegPath = exe;
                SaveFfmpegPath();
            }
        });
        RequestClearAllPasswordsCommand = new RelayCommand(() =>
        {
            if (CommonPasswords.Count == 0) return;
            if (!IsClearAllPwdConfirming)
            {
                IsClearAllPwdConfirming = true;
                return;
            }
            AppSettingsStore.ClearAllCommonPasswords();
            CommonPasswords.Clear();
            IsClearAllPwdConfirming = false;
            NotifyPasswordBookChanged();
            ShowToast("已清空全部常用密码", isSuccess: true);
        });
        CancelClearAllPasswordsCommand = new RelayCommand(() => IsClearAllPwdConfirming = false);
        ToastJumpToFileCommand = new RelayCommand(() =>
        {
            if (!string.IsNullOrWhiteSpace(ToastActionPath))
                JumpToPathInFileManager(ToastActionPath);
        });
        ToastRevealInExplorerCommand = new RelayCommand(() =>
        {
            if (!string.IsNullOrWhiteSpace(ToastActionPath))
                RevealInExplorer(ToastActionPath);
        });
        DismissToastCommand = new RelayCommand(() =>
        {
            _toastCts?.Cancel();
            IsToastVisible = false;
        });
    }

    public FilePickerViewModel FilePicker { get; } = new();
    public FileManagerViewModel FileManager { get; }
    public AdvancedToolsViewModel AdvancedTools { get; }
    public AppManagerViewModel AppManager { get; }

    public string AppTitle => "AngiTQ工具箱 v3.0.2";
    public string VersionTag => "v3.0.2";
    public string ArchBadge => $"Windows {RuntimeInformation.OSArchitecture} · .NET 9 NativeAOT";

    public ObservableCollection<string> CommonPasswords { get; }
    public ObservableCollection<BackgroundTaskItem> ActiveTasks { get; } = new();
    public bool HasActiveTasks => ActiveTasks.Count > 0;

    public ICommand SelectTabCommand { get; }
    public ICommand ToggleQuickThemeCommand { get; }
    public ICommand OpenSettingsCommand { get; }
    public ICommand CloseSettingsCommand { get; }
    public ICommand OpenLogsDialogCommand { get; }
    public ICommand CloseLogsDialogCommand { get; }
    public ICommand RefreshLogsCommand { get; }
    public ICommand ClearLogsCommand { get; }
    public ICommand ExportLogsCommand { get; }
    public RelayCommand CancelTaskCommand { get; }
    public ICommand AddCommonPasswordCommand { get; }
    public ICommand RemoveCommonPasswordCommand { get; }
    public ICommand SaveFfmpegPathCommand { get; }
    public ICommand PickFfmpegPathCommand { get; }
    public ICommand RequestClearAllPasswordsCommand { get; }
    public ICommand CancelClearAllPasswordsCommand { get; }
    public ICommand ToastJumpToFileCommand { get; }
    public ICommand ToastRevealInExplorerCommand { get; }
    public ICommand DismissToastCommand { get; }

    public bool HasCommonPasswords => CommonPasswords.Count > 0;
    public string PasswordBookCountText => $"已存 {CommonPasswords.Count} 条";
    public bool IsClearAllPwdConfirming
    {
        get => _isClearAllPwdConfirming;
        set
        {
            if (SetProperty(ref _isClearAllPwdConfirming, value))
                RaisePropertyChanged(nameof(ClearAllPwdButtonText));
        }
    }
    public string ClearAllPwdButtonText => _isClearAllPwdConfirming ? "确认清空？" : "清空全部";

    public int SelectedTabIndex
    {
        get => _selectedTabIndex;
        set
        {
            if (SetProperty(ref _selectedTabIndex, value))
            {
                AppSettingsStore.Update(st => st.LastActiveTab = value);
                RaisePropertyChanged(nameof(IsFilesTab));
                RaisePropertyChanged(nameof(IsToolsTab));
                RaisePropertyChanged(nameof(IsAppsTab));
                if (value == 2 && AppManager.InstalledApps.Count == 0 && !AppManager.IsScanning)
                {
                    AppManager.RefreshAppsCommand.Execute(null);
                }
            }
        }
    }

    public bool IsFilesTab => _selectedTabIndex == 0;
    public bool IsToolsTab => _selectedTabIndex == 1;
    public bool IsAppsTab => _selectedTabIndex == 2;

    public bool IsSettingsDialogOpen
    {
        get => _isSettingsDialogOpen;
        set => SetProperty(ref _isSettingsDialogOpen, value);
    }

    public int ThemeModeIndex
    {
        get => _themeModeIndex;
        set
        {
            if (SetProperty(ref _themeModeIndex, value))
                _onThemeChanged(value);
        }
    }

    public bool IsTaskRunning
    {
        get => _isTaskRunning;
        private set
        {
            if (SetProperty(ref _isTaskRunning, value))
                CancelTaskCommand.NotifyCanExecuteChanged();
        }
    }

    public string TaskTitle { get => _taskTitle; private set => SetProperty(ref _taskTitle, value); }
    public string TaskStatus { get => _taskStatus; private set => SetProperty(ref _taskStatus, value); }
    public string TaskEta { get => _taskEta; private set => SetProperty(ref _taskEta, value); }
    public double TaskProgress { get => _taskProgress; private set => SetProperty(ref _taskProgress, value); }

    public bool IsToastVisible { get => _isToastVisible; private set => SetProperty(ref _isToastVisible, value); }
    public string ToastMessage { get => _toastMessage; private set => SetProperty(ref _toastMessage, value); }
    public bool ToastIsError { get => _toastIsError; private set => SetProperty(ref _toastIsError, value); }
    public bool ToastIsSuccess { get => _toastIsSuccess; private set => SetProperty(ref _toastIsSuccess, value); }
    public string? ToastActionPath
    {
        get => _toastActionPath;
        private set
        {
            if (SetProperty(ref _toastActionPath, value))
                RaisePropertyChanged(nameof(HasToastAction));
        }
    }
    public bool HasToastAction => !string.IsNullOrWhiteSpace(_toastActionPath);

    public bool AutoNestedExtract
    {
        get => _autoNestedExtract;
        set
        {
            if (SetProperty(ref _autoNestedExtract, value))
            {
                AppSettingsStore.Update(st => st.AutoNestedExtract = value);
                FileManager.SyncAutoNestedExtractSetting(value);
            }
        }
    }

    public bool SmartUnwrapSingleFolder
    {
        get => _smartUnwrapSingleFolder;
        set
        {
            if (SetProperty(ref _smartUnwrapSingleFolder, value))
            {
                AppSettingsStore.Update(st => st.SmartUnwrapSingleFolder = value);
                FileManager.SyncSmartUnwrapSetting(value);
            }
        }
    }

    public bool AutoTryPasswordBook
    {
        get => _autoTryPasswordBook;
        set
        {
            if (SetProperty(ref _autoTryPasswordBook, value))
            {
                AppSettingsStore.Update(st => st.AutoTryPasswordBook = value);
                FileManager.SyncAutoPasswordBookSetting(value);
            }
        }
    }

    public bool IsLogDialogOpen { get => _isLogDialogOpen; set => SetProperty(ref _isLogDialogOpen, value); }
    public string TroubleshootLogText { get => _troubleshootLogText; private set => SetProperty(ref _troubleshootLogText, value); }

    private void RefreshTroubleshootLogs() => TroubleshootLogText = TroubleshootLogEngine.FormatAllText();

    private async Task ExportTroubleshootLogsAsync()
    {
        string? dir = await FilePicker.PickDirectoryAsync("选择排查日志导出目录", Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory));
        if (string.IsNullOrWhiteSpace(dir)) return;
        string dest = Path.Combine(dir, $"AngiTQ_Diagnostics_{DateTime.Now:yyyyMMdd_HHmmss}.txt");
        try
        {
            TroubleshootLogEngine.ExportToFile(dest);
            ShowToast($"诊断日志已导出至 {Path.GetFileName(dest)}", isSuccess: true, actionPath: dest);
        }
        catch (Exception ex)
        {
            ShowToast($"导出日志失败: {ex.Message}", isError: true);
        }
    }

    public string EngineSummary { get => _engineSummary; private set => SetProperty(ref _engineSummary, value); }
    public string FfmpegSummary { get => _ffmpegSummary; private set => SetProperty(ref _ffmpegSummary, value); }
    public string CustomFfmpegPath { get => _customFfmpegPath; set => SetProperty(ref _customFfmpegPath, value); }
    public string NewCommonPassword { get => _newCommonPassword; set => SetProperty(ref _newCommonPassword, value); }

    public void SendFilesToTool(string toolId, IReadOnlyList<string> paths)
    {
        SelectedTabIndex = 1;
        AdvancedTools.OpenToolWithFiles(toolId, paths);
    }

    public void AnalyzeApkInAppManager(string apkPath)
    {
        SelectedTabIndex = 2;
        AppManager.SubTabIndex = 1;
        AppManager.ApkFilePath = apkPath;
        _ = AppManager.AnalyzeApkAsync();
    }

    /// <summary>
    /// Jumps directly into the in-app File Manager for any processed output file or folder.
    /// If target is a directory, opens it directly; if target is a file, navigates to its parent
    /// folder and highlights + scrolls to the exact item.
    /// </summary>
    public void JumpToPathInFileManager(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        string? resolved = path;
        if (!File.Exists(resolved) && !Directory.Exists(resolved))
        {
            string? parent = Path.GetDirectoryName(resolved);
            if (!string.IsNullOrEmpty(parent) && Directory.Exists(parent))
                resolved = parent;
            else
            {
                ShowToast("目标文件或目录不存在", isError: true);
                return;
            }
        }
        _toastCts?.Cancel();
        IsToastVisible = false;
        SelectedTabIndex = 0;
        FileManager.NavigateAndHighlightPath(resolved);
    }

    public void RevealInExplorer(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        try
        {
            if (File.Exists(path))
            {
                Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{path}\"") { UseShellExecute = true });
            }
            else if (Directory.Exists(path))
            {
                Process.Start(new ProcessStartInfo("explorer.exe", $"\"{path}\"") { UseShellExecute = true });
            }
            else
            {
                string? parent = Path.GetDirectoryName(path);
                if (!string.IsNullOrEmpty(parent) && Directory.Exists(parent))
                    Process.Start(new ProcessStartInfo("explorer.exe", $"\"{parent}\"") { UseShellExecute = true });
            }
            _toastCts?.Cancel();
            IsToastVisible = false;
        }
        catch (Exception ex)
        {
            ShowToast($"打开资源管理器失败：{ex.Message}", isError: true);
        }
    }

    public void RefreshRuntimeInfoAsync()
    {
        _ = Task.Run(() =>
        {
            bool loaded = NativeCoreBridge.EnsureLoaded();
            string eng = loaded
                ? $"7-Zip {NativeCoreBridge.Get7zVersion()} · bit7z {NativeCoreBridge.GetBit7zVersion()} · UnRAR {NativeCoreBridge.GetUnrarVersion()} (C ABI 原生直连)"
                : "原生引擎 angitq-core.dll 未在当前目录找到（ZIP 托管回退可用）";
            var ff = FfmpegLocator.Detect(AppSettingsStore.Current.CustomFfmpegPath, forceRefresh: true);
            string ffText = ff.Available ? $"已就绪 · {ff.VersionInfo} ({ff.ExecutablePath})" : ff.VersionInfo;

            Dispatcher.UIThread.Post(() =>
            {
                EngineSummary = eng;
                FfmpegSummary = ffText;
            });
        });
    }

    public void OnStorageDevicesChanged()
    {
        Dispatcher.UIThread.Post(() =>
        {
            FileManager.RefreshDrives(checkCurrentPath: true);
            FilePicker.RefreshDrives(checkCurrentDir: true);
        });
    }

    public async Task RunGlobalTaskAsync(string title, Func<Action<float, string>, CancellationToken, Task> work)
    {
        var taskItem = new BackgroundTaskItem(title);
        var watch = Stopwatch.StartNew();

        await Dispatcher.UIThread.InvokeAsync(() =>
        {
            ActiveTasks.Add(taskItem);
            IsTaskRunning = ActiveTasks.Count > 0;
            RaisePropertyChanged(nameof(HasActiveTasks));
            TaskTitle = title;
            TaskStatus = "准备中...";
            TaskEta = string.Empty;
            TaskProgress = 0;
        });

        try
        {
            await work((progress, status) =>
            {
                double clamped = Math.Clamp(progress, 0f, 1f);
                string eta = string.Empty;
                if (clamped > 0.03 && clamped < 0.995)
                {
                    double remSec = watch.Elapsed.TotalSeconds * (1.0 - clamped) / clamped;
                    eta = remSec >= 60 ? $"预计剩余 {(int)(remSec / 60)}分{(int)(remSec % 60)}秒" : $"预计剩余 {Math.Max(1, (int)remSec)}秒";
                }
                Dispatcher.UIThread.Post(() =>
                {
                    taskItem.Progress = clamped * 100.0;
                    if (!string.IsNullOrEmpty(status)) taskItem.Status = status;
                    taskItem.Eta = eta;
                    if (ActiveTasks.Count == 1)
                    {
                        TaskProgress = taskItem.Progress;
                        TaskStatus = taskItem.Status;
                        TaskEta = eta;
                    }
                });
            }, taskItem.Token);
        }
        catch (OperationCanceledException)
        {
            ShowToast($"已取消：{title}");
        }
        catch (Exception ex)
        {
            ShowToast($"操作失败 ({title}): {ex.Message}", isError: true);
        }
        finally
        {
            watch.Stop();
            await Dispatcher.UIThread.InvokeAsync(() =>
            {
                ActiveTasks.Remove(taskItem);
                IsTaskRunning = ActiveTasks.Count > 0;
                RaisePropertyChanged(nameof(HasActiveTasks));
            });
            taskItem.Dispose();
        }
    }

    private void CancelActiveTask()
    {
        foreach (var t in ActiveTasks.ToList())
            t.Cancel();
    }

    public void ShowToast(string message, bool isError = false, int durationMs = 3600, bool isSuccess = false, string? actionPath = null)
    {
        Dispatcher.UIThread.Post(() =>
        {
            _toastCts?.Cancel();
            var cts = new CancellationTokenSource();
            _toastCts = cts;
            ToastMessage = message;
            ToastIsError = isError;
            ToastIsSuccess = !isError && (isSuccess || message.Contains("完成") || message.Contains("成功") || message.Contains("已保存"));
            bool hasAction = !isError && !string.IsNullOrWhiteSpace(actionPath) &&
                             (File.Exists(actionPath) || Directory.Exists(actionPath) ||
                              (!string.IsNullOrEmpty(Path.GetDirectoryName(actionPath)) && Directory.Exists(Path.GetDirectoryName(actionPath))));
            ToastActionPath = hasAction ? actionPath : null;
            IsToastVisible = true;

            int effectiveMs = hasAction && durationMs <= 4000 ? 7800 : durationMs;
            _ = Task.Delay(effectiveMs, cts.Token).ContinueWith(t =>
            {
                if (!t.IsCanceled)
                    Dispatcher.UIThread.Post(() => IsToastVisible = false);
            }, TaskScheduler.Default);
        });
    }

    private void NotifyPasswordBookChanged()
    {
        RaisePropertyChanged(nameof(HasCommonPasswords));
        RaisePropertyChanged(nameof(PasswordBookCountText));
        if (CommonPasswords.Count == 0) IsClearAllPwdConfirming = false;
    }

    public void RememberPasswordIfNeeded(string pwd)
    {
        if (string.IsNullOrWhiteSpace(pwd)) return;
        var list = AppSettingsStore.SaveCommonPassword(pwd.Trim());
        Dispatcher.UIThread.Post(() =>
        {
            CommonPasswords.Clear();
            foreach (string item in list) CommonPasswords.Add(item);
            NotifyPasswordBookChanged();
        });
    }

    private void AddCommonPassword()
    {
        string pwd = NewCommonPassword.Trim();
        if (string.IsNullOrEmpty(pwd)) return;
        var list = AppSettingsStore.SaveCommonPassword(pwd);
        CommonPasswords.Clear();
        foreach (string item in list) CommonPasswords.Add(item);
        NewCommonPassword = string.Empty;
        NotifyPasswordBookChanged();
        ShowToast("已加密保存到常用密码本", isSuccess: true);
    }

    private void RemoveCommonPassword(string pwd)
    {
        var list = AppSettingsStore.DeleteCommonPassword(pwd);
        CommonPasswords.Clear();
        foreach (string item in list) CommonPasswords.Add(item);
        NotifyPasswordBookChanged();
        ShowToast("已从密码本移除");
    }

    private void SaveFfmpegPath()
    {
        AppSettingsStore.Update(s => s.CustomFfmpegPath = CustomFfmpegPath.Trim());
        FfmpegLocator.InvalidateCache();
        RefreshRuntimeInfoAsync();
        ShowToast("FFmpeg 路径配置已保存", isSuccess: true);
    }
}
