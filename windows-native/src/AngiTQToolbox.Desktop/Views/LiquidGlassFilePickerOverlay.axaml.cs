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

public partial class LiquidGlassFilePickerOverlay : UserControl
{
    private FilePickerViewModel? _subscribedVm;
    private bool _marqueeCandidate;
    private bool _marqueeActive;
    private Point _marqueeStart;
    private bool _marqueeAdditive;

    // Touch ergonomics state
    private PickerEntryItem? _touchDownItem;
    private Point _touchDownPos;
    private PickerEntryItem? _lastTouchTapItem;
    private DateTime _lastTouchTapUtc;

    public LiquidGlassFilePickerOverlay()
    {
        InitializeComponent();
        DataContextChanged += OnDataContextChanged;
    }

    private FilePickerViewModel? Vm => DataContext as FilePickerViewModel;

    private void OnDataContextChanged(object? sender, EventArgs e)
    {
        if (_subscribedVm != null)
        {
            _subscribedVm.ScrollToEntryRequested -= OnScrollToEntry;
            _subscribedVm.ScrollToTopRequested -= OnScrollToTop;
        }
        _subscribedVm = Vm;
        if (_subscribedVm != null)
        {
            _subscribedVm.ScrollToEntryRequested += OnScrollToEntry;
            _subscribedVm.ScrollToTopRequested += OnScrollToTop;
        }
    }

    private void OnScrollToTop()
    {
        void Reset() => PickerScrollViewer.Offset = Vector.Zero;
        Reset();
        Dispatcher.UIThread.Post(Reset, DispatcherPriority.Loaded);
        Dispatcher.UIThread.Post(Reset, DispatcherPriority.Background);
    }

    private void OnScrollToEntry(PickerEntryItem target)
    {
        Dispatcher.UIThread.Post(() =>
        {
            foreach (var d in PickerItemsControl.GetVisualDescendants())
            {
                if (d is Border { Name: "PickerItemBorder", Tag: PickerEntryItem entry } b && ReferenceEquals(entry, target))
                {
                    b.BringIntoView();
                    return;
                }
            }
            var vm = Vm;
            if (vm == null) return;
            int idx = vm.VisibleEntries.IndexOf(target);
            if (idx >= 0)
            {
                PickerScrollViewer.Offset = new Vector(0, Math.Max(0, idx * 48.0 - 96.0));
                Dispatcher.UIThread.Post(() =>
                {
                    foreach (var d in PickerItemsControl.GetVisualDescendants())
                    {
                        if (d is Border { Name: "PickerItemBorder", Tag: PickerEntryItem entry } b && ReferenceEquals(entry, target))
                        {
                            b.BringIntoView();
                            break;
                        }
                    }
                }, DispatcherPriority.Loaded);
            }
        }, DispatcherPriority.Background);
    }

    private void OnPathKeyDown(object? sender, KeyEventArgs e)
    {
        if (Vm == null) return;
        if (e.Key == Key.Enter) { Vm.GoToPathInputCommand.Execute(null); e.Handled = true; }
        else if (e.Key == Key.Escape) { Vm.IsEditingPath = false; e.Handled = true; }
    }

    private void OnNewFolderKeyDown(object? sender, KeyEventArgs e)
    {
        if (Vm == null) return;
        if (e.Key == Key.Enter) { Vm.ConfirmNewFolderCommand.Execute(null); e.Handled = true; }
        else if (e.Key == Key.Escape) { Vm.CancelNewFolderCommand.Execute(null); e.Handled = true; }
    }

    private void OnItemPressed(object? sender, PointerPressedEventArgs e)
    {
        if (Vm == null || sender is not Border { Tag: PickerEntryItem item }) return;
        if (e.Source is CheckBox || (e.Source is Visual v && v.FindAncestorOfType<CheckBox>() != null)) return;

        // Touch ergonomics: do not consume PointerPressed so touch scrolling works seamlessly
        if (e.Pointer.Type == PointerType.Touch)
        {
            _touchDownItem = item;
            _touchDownPos = e.GetPosition(PickerViewport);
            return;
        }

        if (e.GetCurrentPoint(this).Properties.IsLeftButtonPressed)
        {
            Vm.HandleEntryClick(item);
            e.Handled = true;
        }
    }

    private void OnItemReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (Vm == null || e.Pointer.Type != PointerType.Touch) return;
        if (_touchDownItem == null || sender is not Border { Tag: PickerEntryItem item } || !ReferenceEquals(_touchDownItem, item))
        {
            _touchDownItem = null;
            return;
        }

        var pos = e.GetPosition(PickerViewport);
        double dx = pos.X - _touchDownPos.X;
        double dy = pos.Y - _touchDownPos.Y;
        _touchDownItem = null;
        if (dx * dx + dy * dy > 16.0 * 16.0) return;

        var now = DateTime.UtcNow;
        if (ReferenceEquals(_lastTouchTapItem, item) && (now - _lastTouchTapUtc).TotalMilliseconds <= 420)
        {
            _lastTouchTapItem = null;
            Vm.HandleEntryDoubleClick(item);
        }
        else
        {
            _lastTouchTapItem = item;
            _lastTouchTapUtc = now;
            Vm.HandleEntryClick(item);
        }
        e.Handled = true;
    }

    private void OnItemDoubleTapped(object? sender, TappedEventArgs e)
    {
        if (Vm == null || sender is not Border { Tag: PickerEntryItem item }) return;
        if (e.Source is CheckBox || (e.Source is Visual v && v.FindAncestorOfType<CheckBox>() != null)) return;
        Vm.HandleEntryDoubleClick(item);
        e.Handled = true;
    }

    private void OnCheckClicked(object? sender, RoutedEventArgs e)
    {
        Vm?.NotifySelectionChanged();
    }

    private void OnViewportPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || e.Pointer.Type == PointerType.Touch) return;
        if (!e.GetCurrentPoint(PickerViewport).Properties.IsLeftButtonPressed) return;
        if (e.Source is Visual src && FindParentPickerItem(src) != null) return;

        if (!vm.IsMultiMode)
        {
            vm.ClearSelection();
            return;
        }

        _marqueeStart = e.GetPosition(PickerViewport);
        _marqueeAdditive = e.KeyModifiers.HasFlag(KeyModifiers.Control);
        _marqueeCandidate = true;
        _marqueeActive = false;
        if (!_marqueeAdditive) vm.ClearSelection();
    }

    private void OnViewportMoved(object? sender, PointerEventArgs e)
    {
        if (!_marqueeCandidate || Vm == null) return;
        var current = e.GetPosition(PickerViewport);
        if (!_marqueeActive && Math.Abs(current.X - _marqueeStart.X) < 5 && Math.Abs(current.Y - _marqueeStart.Y) < 5) return;

        _marqueeActive = true;
        double left = Math.Min(_marqueeStart.X, current.X);
        double top = Math.Min(_marqueeStart.Y, current.Y);
        double width = Math.Abs(current.X - _marqueeStart.X);
        double height = Math.Abs(current.Y - _marqueeStart.Y);

        Canvas.SetLeft(PickerMarqueeBox, left);
        Canvas.SetTop(PickerMarqueeBox, top);
        PickerMarqueeBox.Width = width;
        PickerMarqueeBox.Height = height;
        PickerMarqueeBox.IsVisible = true;

        var rect = new Rect(left, top, width, height);
        var hits = new HashSet<PickerEntryItem>();
        foreach (var d in PickerItemsControl.GetVisualDescendants())
        {
            if (d is Border { Name: "PickerItemBorder", Tag: PickerEntryItem entry } b && b.IsVisible)
            {
                var tl = b.TranslatePoint(new Point(0, 0), PickerViewport);
                if (tl.HasValue && new Rect(tl.Value, b.Bounds.Size).Intersects(rect))
                    hits.Add(entry);
            }
        }
        Vm.ApplyMarqueeSelection(hits, _marqueeAdditive);
    }

    private void OnViewportReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (!_marqueeCandidate) return;
        _marqueeCandidate = false;
        _marqueeActive = false;
        PickerMarqueeBox.IsVisible = false;
    }

    private static Border? FindParentPickerItem(Visual start)
    {
        Visual? cur = start;
        while (cur != null)
        {
            if (cur is Border { Name: "PickerItemBorder", Tag: PickerEntryItem } b) return b;
            cur = cur.GetVisualParent();
        }
        return null;
    }
}
