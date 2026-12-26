using System.IO.Pipes;
using System.Text;
using Avalonia;
using AngiTQToolbox.Core.Tools;

namespace AngiTQToolbox.Desktop;

internal static class Program
{
    private const string SingleInstanceMutexName = @"Local\AngiTQToolbox_SingleInstance_v3";
    private const string ActivationPipeName = "AngiTQToolbox_Activate_v3";
    private static CancellationTokenSource? _pipeServerCts;

    public static event Action<string?>? ActivationRequested;

    [STAThread]
    public static void Main(string[] args)
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);

        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            var ex = e.ExceptionObject as Exception;
            TroubleshootLogEngine.Error("Crash", $"未捕获全局异常 (Terminating={e.IsTerminating}): {ex?.GetType().Name}: {ex?.Message}\n{ex?.StackTrace ?? e.ExceptionObject?.ToString()}");
        };

        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            TroubleshootLogEngine.Error("Task", $"后台未观察异常: {e.Exception.GetBaseException().Message}\n{e.Exception}");
            e.SetObserved();
        };

        Mutex? instanceMutex = null;
        bool createdNew = true;
        if (OperatingSystem.IsWindows())
        {
            try
            {
                instanceMutex = new Mutex(initiallyOwned: true, SingleInstanceMutexName, out createdNew);
            }
            catch
            {
                createdNew = true;
            }
        }

        if (!createdNew)
        {
            TryNotifyRunningInstance(args is { Length: > 0 } ? args[0] : string.Empty);
            instanceMutex?.Dispose();
            return;
        }

        try
        {
            if (OperatingSystem.IsWindows())
            {
                _pipeServerCts = new CancellationTokenSource();
                StartActivationPipeServer(_pipeServerCts.Token);
            }

            BuildAvaloniaApp().StartWithClassicDesktopLifetime(args);
        }
        catch (Exception ex)
        {
            TroubleshootLogEngine.Error("Startup", $"应用启动或运行期异常: {ex.GetType().Name}: {ex.Message}\n{ex.StackTrace}");
            throw;
        }
        finally
        {
            try { _pipeServerCts?.Cancel(); } catch { }
            try { _pipeServerCts?.Dispose(); } catch { }
            try { instanceMutex?.ReleaseMutex(); } catch { }
            try { instanceMutex?.Dispose(); } catch { }
        }
    }

    private static void TryNotifyRunningInstance(string arg)
    {
        try
        {
            using var client = new NamedPipeClientStream(".", ActivationPipeName, PipeDirection.Out, PipeOptions.None);
            client.Connect(600);
            byte[] payload = Encoding.UTF8.GetBytes(arg ?? string.Empty);
            client.Write(payload, 0, payload.Length);
            client.Flush();
        }
        catch { }
    }

    private static void StartActivationPipeServer(CancellationToken ct)
    {
        _ = Task.Run(async () =>
        {
            while (!ct.IsCancellationRequested)
            {
                try
                {
                    await using var server = new NamedPipeServerStream(
                        ActivationPipeName, PipeDirection.In, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
                    await server.WaitForConnectionAsync(ct);
                    using var ms = new MemoryStream();
                    await server.CopyToAsync(ms, ct);
                    string arg = Encoding.UTF8.GetString(ms.ToArray()).Trim();
                    ActivationRequested?.Invoke(string.IsNullOrEmpty(arg) ? null : arg);
                }
                catch (OperationCanceledException)
                {
                    break;
                }
                catch
                {
                    try { await Task.Delay(250, ct); } catch { break; }
                }
            }
        }, CancellationToken.None);
    }

    public static AppBuilder BuildAvaloniaApp() =>
        AppBuilder.Configure<App>()
            .UsePlatformDetect()
            .LogToTrace();
}
