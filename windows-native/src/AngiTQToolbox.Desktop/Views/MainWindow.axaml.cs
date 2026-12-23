using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Platform.Storage;
using AngiTQToolbox.Core.Tools;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class MainWindow : Window
{
    public MainWindow()
    {
        InitializeComponent();
        AddHandler(DragDrop.DragOverEvent, OnDragOver);
        AddHandler(DragDrop.DropEvent, OnDrop);
        Closing += OnWindowClosing;
    }

    private void OnDragOver(object? sender, DragEventArgs e)
    {
        e.DragEffects = e.Data.Contains(DataFormats.Files) ? DragDropEffects.Copy : DragDropEffects.None;
    }

    private void OnDrop(object? sender, DragEventArgs e)
    {
        if (DataContext is not MainWindowViewModel vm) return;
        var files = e.Data.GetFiles();
        if (files == null) return;
        var paths = files.Select(f => f.TryGetLocalPath()).Where(p => !string.IsNullOrEmpty(p)).Cast<string>().ToList();
        if (paths.Count > 0)
        {
            vm.SelectedTabIndex = 0;
            vm.FileManager.HandleDroppedPaths(paths);
        }
    }

    private void OnWindowClosing(object? sender, WindowClosingEventArgs e)
    {
        bool maximized = WindowState == WindowState.Maximized;
        int w = (int)Math.Round(Width);
        int h = (int)Math.Round(Height);
        AppSettingsStore.Update(s =>
        {
            s.WindowMaximized = maximized;
            if (!maximized && w >= 800 && h >= 550)
            {
                s.WindowWidth = w;
                s.WindowHeight = h;
            }
        });
    }
}
