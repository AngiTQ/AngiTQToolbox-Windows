using System;
using System.Collections.Generic;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.VisualTree;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class FileManagerView : UserControl
{
    private bool _isMarqueeCandidate;
    private bool _isMarqueeActive;
    private Point _marqueeStart;
    private bool _marqueeAdditiveCtrl;

    public FileManagerView()
    {
        InitializeComponent();
        AddHandler(DragDrop.DropEvent, OnFilesDropped);
        AddHandler(KeyDownEvent, OnViewKeyDown, RoutingStrategies.Tunnel);
    }

    private FileManagerViewModel? Vm => DataContext as FileManagerViewModel;

    private void OnFilesDropped(object? sender, DragEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        var items = e.Data.GetFiles();
        if (items == null) return;

        var paths = new List<string>();
        foreach (var item in items)
        {
            var local = item.Path.LocalPath;
            if (!string.IsNullOrWhiteSpace(local))
                paths.Add(local);
        }
        if (paths.Count > 0)
            vm.HandleDroppedPaths(paths);
    }

    private void OnViewKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;

        // Always allow Escape to close modals or exit path edit
        if (e.Key == Key.Escape)
        {
            if (vm.CloseTopModalOrClearSelection())
                e.Handled = true;
            return;
        }

        // Ignore file-manager hotkeys while typing in any TextBox
        if (e.Source is TextBox) return;

        bool ctrl = e.KeyModifiers.HasFlag(KeyModifiers.Control);
        bool shift = e.KeyModifiers.HasFlag(KeyModifiers.Shift);

        switch (e.Key)
        {
            case Key.N when ctrl && shift:
                vm.NewFolderCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.A when ctrl:
                vm.SelectAllCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.C when ctrl:
                vm.CopySelectedCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.X when ctrl:
                vm.CutSelectedCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.V when ctrl:
                vm.PasteCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.F2:
                vm.RenameSelectedCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.F5:
                vm.RefreshCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.Delete when shift:
                vm.PermanentDeleteSelectedCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.Delete:
                vm.DeleteSelectedCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.Back:
                vm.NavigateUpCommand.Execute(null);
                e.Handled = true;
                break;
            case Key.Enter:
                vm.OpenSingleSelected();
                e.Handled = true;
                break;
        }
    }

    private void OnPathBoxKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        if (e.Key == Key.Enter)
        {
            vm.GoToPathInputCommand.Execute(null);
            e.Handled = true;
        }
        else if (e.Key == Key.Escape)
        {
            vm.IsEditingPath = false;
            e.Handled = true;
        }
    }

    private void OnPromptBoxKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        if (e.Key == Key.Enter)
        {
            vm.ConfirmPromptCommand.Execute(null);
            e.Handled = true;
        }
    }

    private void OnFileItemPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || sender is not Border { Tag: FileEntryItem item }) return;

        Focus();
        var props = e.GetCurrentPoint(this).Properties;
        if (props.IsRightButtonPressed)
        {
            vm.EnsureRightClickedSelected(item);
            return;
        }

        if (props.IsLeftButtonPressed)
        {
            bool ctrl = e.KeyModifiers.HasFlag(KeyModifiers.Control);
            bool shift = e.KeyModifiers.HasFlag(KeyModifiers.Shift);
            vm.HandleItemClick(item, ctrl, shift);
            e.Handled = true;
        }
    }

    private void OnFileItemDoubleTapped(object? sender, TappedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || sender is not Border { Tag: FileEntryItem item }) return;
        vm.OpenItem(item);
        e.Handled = true;
    }

    private void OnViewportPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        Focus();

        var props = e.GetCurrentPoint(ViewportRoot).Properties;
        if (!props.IsLeftButtonPressed) return;

        // Only start marquee when pressing outside an item border
        if (e.Source is Visual src && FindParentItemBorder(src) != null)
            return;

        _marqueeStart = e.GetPosition(ViewportRoot);
        _marqueeAdditiveCtrl = e.KeyModifiers.HasFlag(KeyModifiers.Control);
        _isMarqueeCandidate = true;
        _isMarqueeActive = false;

        if (!_marqueeAdditiveCtrl)
            vm.ClearSelection();
    }

    private void OnViewportPointerMoved(object? sender, PointerEventArgs e)
    {
        if (!_isMarqueeCandidate) return;
        var vm = Vm;
        if (vm == null) return;

        var current = e.GetPosition(ViewportRoot);
        double dx = Math.Abs(current.X - _marqueeStart.X);
        double dy = Math.Abs(current.Y - _marqueeStart.Y);

        if (!_isMarqueeActive && dx < 5 && dy < 5)
            return;

        _isMarqueeActive = true;
        double left = Math.Min(_marqueeStart.X, current.X);
        double top = Math.Min(_marqueeStart.Y, current.Y);
        double width = Math.Abs(current.X - _marqueeStart.X);
        double height = Math.Abs(current.Y - _marqueeStart.Y);

        Canvas.SetLeft(MarqueeBox, left);
        Canvas.SetTop(MarqueeBox, top);
        MarqueeBox.Width = width;
        MarqueeBox.Height = height;
        MarqueeBox.IsVisible = true;

        var marqueeRect = new Rect(left, top, width, height);
        var activeItemsControl = vm.IsGridView ? GridItemsControl : ListItemsControl;
        var hits = new HashSet<FileEntryItem>();

        foreach (var descendant in activeItemsControl.GetVisualDescendants())
        {
            if (descendant is Border { Name: "ItemContainer", Tag: FileEntryItem entry } border && border.IsVisible)
            {
                var topLeft = border.TranslatePoint(new Point(0, 0), ViewportRoot);
                if (topLeft.HasValue)
                {
                    var itemRect = new Rect(topLeft.Value, border.Bounds.Size);
                    if (itemRect.Intersects(marqueeRect))
                        hits.Add(entry);
                }
            }
        }

        vm.ApplyMarqueeSelection(hits, _marqueeAdditiveCtrl);
    }

    private void OnViewportPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (!_isMarqueeCandidate) return;
        _isMarqueeCandidate = false;
        _isMarqueeActive = false;
        MarqueeBox.IsVisible = false;
    }

    private static Border? FindParentItemBorder(Visual start)
    {
        Visual? cur = start;
        while (cur != null)
        {
            if (cur is Border { Name: "ItemContainer", Tag: FileEntryItem } b)
                return b;
            cur = cur.GetVisualParent();
        }
        return null;
    }

    private void OnContextOpenClick(object? sender, RoutedEventArgs e)
    {
        Vm?.OpenSingleSelected();
    }

    private async void OnCopyPathClick(object? sender, RoutedEventArgs e)
    {
        string? path = Vm?.GetFirstSelectedPath();
        if (string.IsNullOrEmpty(path)) return;
        var clipboard = TopLevel.GetTopLevel(this)?.Clipboard;
        if (clipboard != null)
            await clipboard.SetTextAsync(path);
    }

    private async void OnCopySha256Click(object? sender, RoutedEventArgs e)
    {
        string? sha = Vm?.PropsSha256;
        if (string.IsNullOrEmpty(sha)) return;
        var clipboard = TopLevel.GetTopLevel(this)?.Clipboard;
        if (clipboard != null)
            await clipboard.SetTextAsync(sha);
    }
}
