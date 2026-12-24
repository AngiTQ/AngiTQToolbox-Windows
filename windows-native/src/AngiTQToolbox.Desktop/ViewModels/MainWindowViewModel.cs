using System.Collections.ObjectModel;
using System.Runtime.InteropServices;
using System.Windows.Input;
using Avalonia.Threading;
using AngiTQToolbox.Core.Native;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop.ViewModels;

public sealed class MainWindowViewModel : ViewModelBase
{
    private readonly Action<int> _onThemeChanged;
    private CancellationTokenSource? _activeTaskCts;
    private CancellationTokenSource? _toastCts;

    private int _selectedTabIndex;
    private int _themeModeIndex;
    private bool _isTaskRunning;
    private string _taskTitle = string.Empty;
    private string _taskStatus = string.Empty;
    private double _taskProgress;
    private bool _isToastVisible;
    private string _toastMessage = string.Empty;
    private bool _toastIsError;
    private string _engineSummary = "正在加载原生引擎...";
    private string _ffmpegSummary = "检测中...";
    private string _customFfmpegPath;
    private string _newCommonPassword = string.Empty;

    public MainWindowViewModel(string? initialPathArg, Action<int> onThemeChanged)
    {
        _onThemeChanged = onThemeChanged;
        var s = AppSettingsStore.Current;
        _themeModeIndex = s.ThemeMode;
        _customFfmpegPath = s.CustomFfmpegPath;

        CommonPasswords = new ObservableCollection<string>(AppSettingsStore.GetCommonPasswords());

        FileManager = new FileManagerViewModel(this, initialPathArg);
        AdvancedTools = new AdvancedToolsViewModel(this);
        AppManager = new AppManagerViewModel(this);

        SelectTabCommand = new RelayCommand(p =>
        {
            if (p is string str && int.TryParse(str, out int idx)) SelectedTabIndex = idx;
            else if (p is int i) SelectedTabIndex = i;
        });
        CancelTaskCommand = new RelayCommand(CancelActiveTask, () => IsTaskRunning);
        AddCommonPasswordCommand = new RelayCommand(AddCommonPassword);
        RemoveCommonPasswordCommand = new RelayCommand(p => { if (p is string pwd) RemoveCommonPassword(pwd); });
        SaveFfmpegPathCommand = new RelayCommand(SaveFfmpegPath);
    }

    public FileManagerViewModel FileManager { get; }
    public AdvancedToolsViewModel AdvancedTools { get; }
    public AppManagerViewModel AppManager { get; }

    public string AppTitle => "AngiTQ工具箱 v3.0.0 NativeAOT";
    public string ArchBadge => $"Windows {RuntimeInformation.OSArchitecture} · .NET 9 NativeAOT";

    public ObservableCollection<string> CommonPasswords { get; }

    public ICommand SelectTabCommand { get; }
    public RelayCommand CancelTaskCommand { get; }
    public ICommand AddCommonPasswordCommand { get; }
    public ICommand RemoveCommonPasswordCommand { get; }
    public ICommand SaveFfmpegPathCommand { get; }

    public int SelectedTabIndex
    {
        get => _selectedTabIndex;
        set
        {
            if (SetProperty(ref _selectedTabIndex, value))
            {
                RaisePropertyChanged(nameof(IsFilesTab));
                RaisePropertyChanged(nameof(IsToolsTab));
                RaisePropertyChanged(nameof(IsAppsTab));
                RaisePropertyChanged(nameof(IsSettingsTab));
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
    public bool IsSettingsTab => _selectedTabIndex == 3;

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

    public string TaskTitle
    {
        get => _taskTitle;
        private set => SetProperty(ref _taskTitle, value);
    }

    public string TaskStatus
    {
        get => _taskStatus;
        private set => SetProperty(ref _taskStatus, value);
    }

    public double TaskProgress
    {
        get => _taskProgress;
        private set => SetProperty(ref _taskProgress, value);
    }

    public bool IsToastVisible
    {
        get => _isToastVisible;
        private set => SetProperty(ref _isToastVisible, value);
    }

    public string ToastMessage
    {
        get => _toastMessage;
        private set => SetProperty(ref _toastMessage, value);
    }

    public bool ToastIsError
    {
        get => _toastIsError;
        private set => SetProperty(ref _toastIsError, value);
    }

    public string EngineSummary
    {
        get => _engineSummary;
        private set => SetProperty(ref _engineSummary, value);
    }

    public string FfmpegSummary
    {
        get => _ffmpegSummary;
        private set => SetProperty(ref _ffmpegSummary, value);
    }

    public string CustomFfmpegPath
    {
        get => _customFfmpegPath;
        set => SetProperty(ref _customFfmpegPath, value);
    }

    public string NewCommonPassword
    {
        get => _newCommonPassword;
        set => SetProperty(ref _newCommonPassword, value);
    }

    public void RefreshRuntimeInfoAsync()
    {
        _ = Task.Run(() =>
        {
            bool loaded = NativeCoreBridge.EnsureLoaded();
            string eng = loaded
                ? $"7-Zip {NativeCoreBridge.Get7zVersion()} · bit7z {NativeCoreBridge.GetBit7zVersion()} · UnRAR {NativeCoreBridge.GetUnrarVersion()} (C ABI 已就绪)"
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

    public async Task RunGlobalTaskAsync(string title, Func<Action<float, string>, CancellationToken, Task> work)
    {
        if (IsTaskRunning)
        {
            ShowToast("已有后台任务正在执行，请等待完成或取消", isError: true);
            return;
        }

        using var cts = new CancellationTokenSource();
        _activeTaskCts = cts;
        IsTaskRunning = true;
        TaskTitle = title;
        TaskStatus = "准备中...";
        TaskProgress = 0;

        try
        {
            await work((progress, status) =>
            {
                Dispatcher.UIThread.Post(() =>
                {
                    TaskProgress = Math.Clamp(progress * 100.0, 0, 100);
                    if (!string.IsNullOrEmpty(status)) TaskStatus = status;
                });
            }, cts.Token);
        }
        catch (OperationCanceledException)
        {
            ShowToast("任务已取消");
        }
        catch (Exception ex)
        {
            ShowToast($"操作失败: {ex.Message}", isError: true);
        }
        finally
        {
            _activeTaskCts = null;
            IsTaskRunning = false;
        }
    }

    private void CancelActiveTask()
    {
        _activeTaskCts?.Cancel();
        TaskStatus = "正在取消...";
    }

    public void ShowToast(string message, bool isError = false, int durationMs = 3600)
    {
        Dispatcher.UIThread.Post(() =>
        {
            _toastCts?.Cancel();
            var cts = new CancellationTokenSource();
            _toastCts = cts;
            ToastMessage = message;
            ToastIsError = isError;
            IsToastVisible = true;

            _ = Task.Delay(durationMs, cts.Token).ContinueWith(t =>
            {
                if (!t.IsCanceled)
                    Dispatcher.UIThread.Post(() => IsToastVisible = false);
            }, TaskScheduler.Default);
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
        ShowToast("已加密保存到常用密码本");
    }

    private void RemoveCommonPassword(string pwd)
    {
        var list = AppSettingsStore.DeleteCommonPassword(pwd);
        CommonPasswords.Clear();
        foreach (string item in list) CommonPasswords.Add(item);
        ShowToast("已从密码本移除");
    }

    private void SaveFfmpegPath()
    {
        AppSettingsStore.Update(s => s.CustomFfmpegPath = CustomFfmpegPath.Trim());
        FfmpegLocator.InvalidateCache();
        RefreshRuntimeInfoAsync();
        ShowToast("FFmpeg 路径配置已保存");
    }
}
