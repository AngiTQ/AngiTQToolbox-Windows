using System;
using System.Collections.Generic;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Threading;
using Avalonia.VisualTree;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class FileManagerView : UserControl
{
    private bool _isMarqueeCandidate;
    private bool _isMarqueeActive;
    private Point _marqueeStart;
    private bool _marqueeAdditiveCtrl;
    private FileManagerViewModel? _subscribedVm;

    // Touch ergonomics state (matches v2.0.11 PointerType.Touch tap slop & long-press)
    private FileEntryItem? _touchDownItem;
    private Border? _touchDownBorder;
    private Point _touchDownPos;
    private DateTime _touchDownUtc;
    private FileEntryItem? _lastTouchTapItem;
    private DateTime _lastTouchTapUtc;

    // Image viewer swipe gesture state
    private Point? _viewerSwipeStart;

    public FileManagerView()
    {
        InitializeComponent();
        AddHandler(DragDrop.DropEvent, OnFilesDropped);
        AddHandler(KeyDownEvent, OnViewKeyDown, RoutingStrategies.Tunnel);
        DataContextChanged += OnDataContextChanged;
    }

    private FileManagerViewModel? Vm => DataContext as FileManagerViewModel;

    private void OnDataContextChanged(object? sender, EventArgs e)
    {
        if (_subscribedVm != null) _subscribedVm.ScrollToItemRequested -= OnScrollToItemRequested;
        _subscribedVm = Vm;
        if (_subscribedVm != null) _subscribedVm.ScrollToItemRequested += OnScrollToItemRequested;
    }

    private void OnScrollToItemRequested(FileEntryItem target)
    {
        Dispatcher.UIThread.Post(() =>
        {
            var vm = Vm;
            if (vm == null) return;
            var host = vm.IsGridView ? GridItemsControl : ListItemsControl;
            foreach (var d in host.GetVisualDescendants())
            {
                if (d is Border { Name: "ItemContainer", Tag: FileEntryItem entry } b && ReferenceEquals(entry, target))
                {
                    b.BringIntoView();
                    break;
                }
            }
        }, DispatcherPriority.Background);
    }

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
            if (!string.IsNullOrWhiteSpace(local)) paths.Add(local);
        }
        if (paths.Count > 0) vm.HandleDroppedPaths(paths);
    }

    private void OnViewKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        if (vm.IsImageViewerOpen)
        {
            if (e.Key == Key.Left) { vm.StepImageViewer(-1); e.Handled = true; return; }
            if (e.Key == Key.Right) { vm.StepImageViewer(1); e.Handled = true; return; }
            if (e.Key == Key.Escape) { vm.CloseImageViewerCommand.Execute(null); e.Handled = true; return; }
        }
        if (e.Key == Key.Escape)
        {
            if (vm.CloseTopModalOrClearSelection()) e.Handled = true;
            return;
        }
        if (e.Source is TextBox) return;

        bool ctrl = e.KeyModifiers.HasFlag(KeyModifiers.Control);
        bool shift = e.KeyModifiers.HasFlag(KeyModifiers.Shift);

        switch (e.Key)
        {
            case Key.N when ctrl && shift: vm.NewFolderCommand.Execute(null); e.Handled = true; break;
            case Key.Z when ctrl: vm.UndoLastCommand.Execute(null); e.Handled = true; break;
            case Key.A when ctrl: vm.SelectAllCommand.Execute(null); e.Handled = true; break;
            case Key.C when ctrl: vm.CopySelectedCommand.Execute(null); e.Handled = true; break;
            case Key.X when ctrl: vm.CutSelectedCommand.Execute(null); e.Handled = true; break;
            case Key.V when ctrl: vm.PasteCommand.Execute(null); e.Handled = true; break;
            case Key.F2: vm.RenameSelectedCommand.Execute(null); e.Handled = true; break;
            case Key.F5: vm.RefreshCommand.Execute(null); e.Handled = true; break;
            case Key.Delete when shift: vm.PermanentDeleteSelectedCommand.Execute(null); e.Handled = true; break;
            case Key.Delete: vm.DeleteSelectedCommand.Execute(null); e.Handled = true; break;
            case Key.Back: vm.NavigateUpCommand.Execute(null); e.Handled = true; break;
            case Key.Enter: vm.OpenSingleSelected(); e.Handled = true; break;
        }
    }

    private void OnPathBoxKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        if (e.Key == Key.Enter) { vm.GoToPathInputCommand.Execute(null); e.Handled = true; }
        else if (e.Key == Key.Escape) { vm.IsEditingPath = false; e.Handled = true; }
    }

    private void OnPromptBoxKeyDown(object? sender, KeyEventArgs e)
    {
        if (Vm != null && e.Key == Key.Enter) { Vm.ConfirmPromptCommand.Execute(null); e.Handled = true; }
    }

    private void OnItemCheckboxClick(object? sender, RoutedEventArgs e)
    {
        if (Vm != null && sender is CheckBox { Tag: FileEntryItem item })
            Vm.ToggleItemCheckbox(item);
        e.Handled = true;
    }

    private void OnItemMoreClick(object? sender, RoutedEventArgs e)
    {
        if (Vm == null || sender is not Button { Tag: FileEntryItem item } btn) return;
        Vm.EnsureRightClickedSelected(item);
        var border = FindParentItemBorder(btn);
        border?.ContextMenu?.Open(btn);
        e.Handled = true;
    }

    private void OnFileItemPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || sender is not Border { Tag: FileEntryItem item } border) return;
        if (e.Source is CheckBox || (e.Source is Visual v && v.FindAncestorOfType<CheckBox>() != null)) return;
        if (e.Source is Button || (e.Source is Visual v2 && v2.FindAncestorOfType<Button>() != null)) return;

        Focus();

        // Touch ergonomics (v2.0.11 parity): DO NOT mark e.Handled on touch PointerPressed so ScrollViewer scrolls smoothly!
        if (e.Pointer.Type == PointerType.Touch)
        {
            _touchDownItem = item;
            _touchDownBorder = border;
            _touchDownPos = e.GetPosition(ViewportRoot);
            _touchDownUtc = DateTime.UtcNow;
            return;
        }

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

    private void OnFileItemPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || e.Pointer.Type != PointerType.Touch) return;
        if (_touchDownItem == null || sender is not Border { Tag: FileEntryItem item } || !ReferenceEquals(_touchDownItem, item))
        {
            _touchDownItem = null;
            _touchDownBorder = null;
            return;
        }

        var releasePos = e.GetPosition(ViewportRoot);
        double dx = releasePos.X - _touchDownPos.X;
        double dy = releasePos.Y - _touchDownPos.Y;
        double elapsedMs = (DateTime.UtcNow - _touchDownUtc).TotalMilliseconds;
        var downBorder = _touchDownBorder;
        _touchDownItem = null;
        _touchDownBorder = null;

        // Exceeded touch tap slop (16px) -> user was scrolling the list, ignore tap!
        if (dx * dx + dy * dy > 16.0 * 16.0) return;

        // Touch Long-Press (>= 480ms) -> open context menu for touch devices
        if (elapsedMs >= 480)
        {
            vm.EnsureRightClickedSelected(item);
            downBorder?.ContextMenu?.Open(downBorder);
            e.Handled = true;
            return;
        }

        // Quick Touch Tap: second tap on same item within 420ms opens it; single tap selects/toggles
        var now = DateTime.UtcNow;
        if (ReferenceEquals(_lastTouchTapItem, item) && (now - _lastTouchTapUtc).TotalMilliseconds <= 420)
        {
            _lastTouchTapItem = null;
            vm.OpenItem(item);
        }
        else
        {
            _lastTouchTapItem = item;
            _lastTouchTapUtc = now;
            vm.HandleItemClick(item, ctrl: false, shift: false);
        }
        e.Handled = true;
    }

    private void OnFileItemDoubleTapped(object? sender, TappedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || sender is not Border { Tag: FileEntryItem item }) return;
        if (e.Source is CheckBox || (e.Source is Visual v && v.FindAncestorOfType<CheckBox>() != null)) return;
        if (e.Source is Button || (e.Source is Visual v2 && v2.FindAncestorOfType<Button>() != null)) return;
        vm.OpenItem(item);
        e.Handled = true;
    }

    private void OnViewportPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        Focus();

        // Touch ergonomics (v2.0.11 parity): Touch drag always scrolls the viewport instead of starting mouse marquee selection!
        if (e.Pointer.Type == PointerType.Touch) return;

        if (!e.GetCurrentPoint(ViewportRoot).Properties.IsLeftButtonPressed) return;
        if (e.Source is Visual src && FindParentItemBorder(src) != null) return;

        _marqueeStart = e.GetPosition(ViewportRoot);
        _marqueeAdditiveCtrl = e.KeyModifiers.HasFlag(KeyModifiers.Control);
        _isMarqueeCandidate = true;
        _isMarqueeActive = false;
        if (!_marqueeAdditiveCtrl) vm.ClearSelection();
    }

    private void OnViewportPointerMoved(object? sender, PointerEventArgs e)
    {
        if (!_isMarqueeCandidate || Vm == null) return;
        var current = e.GetPosition(ViewportRoot);
        if (!_isMarqueeActive && Math.Abs(current.X - _marqueeStart.X) < 5 && Math.Abs(current.Y - _marqueeStart.Y) < 5) return;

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
        var activeHost = Vm.IsGridView ? GridItemsControl : ListItemsControl;
        var hits = new HashSet<FileEntryItem>();
        foreach (var d in activeHost.GetVisualDescendants())
        {
            if (d is Border { Name: "ItemContainer", Tag: FileEntryItem entry } b && b.IsVisible)
            {
                var tl = b.TranslatePoint(new Point(0, 0), ViewportRoot);
                if (tl.HasValue && new Rect(tl.Value, b.Bounds.Size).Intersects(marqueeRect))
                    hits.Add(entry);
            }
        }
        Vm.ApplyMarqueeSelection(hits, _marqueeAdditiveCtrl);
    }

    private void OnViewportPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (!_isMarqueeCandidate) return;
        _isMarqueeCandidate = false;
        _isMarqueeActive = false;
        MarqueeBox.IsVisible = false;
    }

    // Built-in Image Viewer touch/pointer swipe left/right & double-tap zoom
    private void OnImageViewerPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        _viewerSwipeStart = e.GetPosition(this);
    }

    private void OnImageViewerPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || !_viewerSwipeStart.HasValue) return;
        var end = e.GetPosition(this);
        double dx = end.X - _viewerSwipeStart.Value.X;
        double dy = end.Y - _viewerSwipeStart.Value.Y;
        _viewerSwipeStart = null;
        if (vm.ViewerZoom <= 1.05 && Math.Abs(dx) > 65 && Math.Abs(dx) > Math.Abs(dy) * 1.4)
        {
            vm.StepImageViewer(dx < 0 ? 1 : -1);
            e.Handled = true;
        }
    }

    private void OnImageViewerDoubleTapped(object? sender, TappedEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        if (vm.ViewerZoom > 1.05) vm.ImageViewerResetZoomCommand.Execute(null);
        else vm.ImageViewerZoomInCommand.Execute(null);
        e.Handled = true;
    }

    private static Border? FindParentItemBorder(Visual start)
    {
        Visual? cur = start;
        while (cur != null)
        {
            if (cur is Border { Name: "ItemContainer", Tag: FileEntryItem } b) return b;
            cur = cur.GetVisualParent();
        }
        return null;
    }

    private void OnContextOpenClick(object? sender, RoutedEventArgs e) => Vm?.OpenSingleSelected();

    private async void OnCopyPathClick(object? sender, RoutedEventArgs e)
    {
        string? path = Vm?.GetFirstSelectedPath();
        if (!string.IsNullOrEmpty(path) && TopLevel.GetTopLevel(this)?.Clipboard is { } cb)
            await cb.SetTextAsync(path);
    }

    private async void OnCopySha256Click(object? sender, RoutedEventArgs e)
    {
        string? sha = Vm?.PropsSha256;
        if (!string.IsNullOrEmpty(sha) && TopLevel.GetTopLevel(this)?.Clipboard is { } cb)
            await cb.SetTextAsync(sha);
    }
}
