using System;
using System.Collections.Generic;
using System.Windows.Input;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Controls.Primitives;
using Avalonia.Input;
using Avalonia.Input.Platform;
using Avalonia.Platform.Storage;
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

    // Touch ergonomics state (tap slop & long-press without fighting ScrollViewer)
    private FileEntryItem? _touchDownItem;
    private Border? _touchDownBorder;
    private Point _touchDownPos;
    private DateTime _touchDownUtc;
    private FileEntryItem? _lastTouchTapItem;
    private DateTime _lastTouchTapUtc;

    // Touch/Pointer Checkbox-Column Vertical Slide-to-Multi-Select state (Issue 10)
    private bool _isCheckSwipeActive;
    private int _checkSwipePointerId = -1;
    private bool _checkSwipeTargetState;
    private readonly HashSet<FileEntryItem> _checkSwipeVisited = new();

    // Single shared MenuFlyout for BOTH item & empty-space context menus (guarantees zero overlap & zero deadlock)
    private MenuFlyout? _activeFlyout;

    // Image viewer swipe gesture state
    private Point? _viewerSwipeStart;

    public FileManagerView()
    {
        InitializeComponent();
        AddHandler(DragDrop.DropEvent, OnFilesDropped);
        AddHandler(KeyDownEvent, OnViewKeyDown, RoutingStrategies.Tunnel);
        AddHandler(PointerPressedEvent, OnCheckboxZoneTunnelPressed, RoutingStrategies.Tunnel);
        AddHandler(PointerMovedEvent, OnCheckboxZoneTunnelMoved, RoutingStrategies.Tunnel);
        AddHandler(PointerReleasedEvent, OnCheckboxZoneTunnelReleased, RoutingStrategies.Tunnel);
        AddHandler(PointerCaptureLostEvent, OnCheckboxZoneCaptureLost, RoutingStrategies.Bubble);
        DataContextChanged += OnDataContextChanged;
        Loaded += (_, _) => OnScrollToTopRequested();
    }

    private FileManagerViewModel? Vm => DataContext as FileManagerViewModel;

    private void OnDataContextChanged(object? sender, EventArgs e)
    {
        if (_subscribedVm != null)
        {
            _subscribedVm.ScrollToItemRequested -= OnScrollToItemRequested;
            _subscribedVm.ScrollToTopRequested -= OnScrollToTopRequested;
        }
        _subscribedVm = Vm;
        if (_subscribedVm != null)
        {
            _subscribedVm.ScrollToItemRequested += OnScrollToItemRequested;
            _subscribedVm.ScrollToTopRequested += OnScrollToTopRequested;
            OnScrollToTopRequested();
        }
    }

    private void OnScrollToTopRequested()
    {
        void ResetOffset()
        {
            ListScrollViewer.Offset = Vector.Zero;
            GridScrollViewer.Offset = Vector.Zero;
        }
        ResetOffset();
        Dispatcher.UIThread.Post(ResetOffset, DispatcherPriority.Loaded);
        Dispatcher.UIThread.Post(ResetOffset, DispatcherPriority.Background);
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
                    return;
                }
            }
            int idx = vm.VisibleEntries.IndexOf(target);
            if (!vm.IsGridView && idx >= 0)
            {
                ListScrollViewer.Offset = new Vector(0, Math.Max(0, idx * 54.0 - 108.0));
                Dispatcher.UIThread.Post(() =>
                {
                    foreach (var d in ListItemsControl.GetVisualDescendants())
                    {
                        if (d is Border { Name: "ItemContainer", Tag: FileEntryItem entry } b && ReferenceEquals(entry, target))
                        {
                            b.BringIntoView();
                            break;
                        }
                    }
                }, DispatcherPriority.Loaded);
            }
        }, DispatcherPriority.Background);
    }

    private void OnFilesDropped(object? sender, DragEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;
        var files = e.DataTransfer.TryGetFiles();
        if (files == null) return;
        var paths = new List<string>();
        foreach (var f in files)
        {
            string? local = f.TryGetLocalPath();
            if (!string.IsNullOrEmpty(local)) paths.Add(local);
        }
        if (paths.Count > 0) vm.HandleDroppedPaths(paths);
    }

    private void OnViewKeyDown(object? sender, KeyEventArgs e)
    {
        var vm = Vm;
        if (vm == null) return;

        if (e.Key == Key.Escape && vm.TryHandleEscape())
        {
            e.Handled = true;
            return;
        }

        if (vm.IsImageViewerOpen)
        {
            if (e.Key == Key.Left) { vm.StepImageViewer(-1); e.Handled = true; return; }
            if (e.Key == Key.Right) { vm.StepImageViewer(1); e.Handled = true; return; }
            if (e.Key == Key.Add || e.Key == Key.OemPlus) { vm.ImageViewerZoomInCommand.Execute(null); e.Handled = true; return; }
            if (e.Key == Key.Subtract || e.Key == Key.OemMinus) { vm.ImageViewerZoomOutCommand.Execute(null); e.Handled = true; return; }
            if (e.Key == Key.D0) { vm.ImageViewerResetZoomCommand.Execute(null); e.Handled = true; return; }
        }

        if (e.Source is TextBox || vm.HasAnyModalOpen) return;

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

    // ==================== CHECKBOX COLUMN VERTICAL SLIDE-TO-MULTI-SELECT (TOUCH & MOUSE) ====================
    private static Border? FindCheckboxSwipeZone(Visual? start)
    {
        Visual? cur = start;
        while (cur != null)
        {
            if (cur is Border { Name: "CheckboxSwipeZone", Tag: FileEntryItem } z) return z;
            cur = cur.GetVisualParent();
        }
        return null;
    }

    private void OnCheckboxZoneTunnelPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || vm.HasAnyModalOpen) return;
        if (e.Source is not Visual src) return;

        var zone = FindCheckboxSwipeZone(src);
        if (zone == null || zone.Tag is not FileEntryItem item) return;

        var pt = e.GetCurrentPoint(this);
        if (e.Pointer.Type == PointerType.Mouse && !pt.Properties.IsLeftButtonPressed) return;

        _isCheckSwipeActive = true;
        _checkSwipePointerId = e.Pointer.Id;
        _checkSwipeTargetState = !item.IsSelected;
        _checkSwipeVisited.Clear();
        _checkSwipeVisited.Add(item);

        vm.SetItemSelected(item, _checkSwipeTargetState);

        // Capture pointer on ViewportRoot & mark Handled BEFORE ScrollViewer/CheckBox so vertical touch drag
        // along the checkbox column sweeps multi-select smoothly without triggering ScrollViewer scrolling!
        e.Pointer.Capture(ViewportRoot);
        e.Handled = true;
    }

    private void OnCheckboxZoneTunnelMoved(object? sender, PointerEventArgs e)
    {
        if (!_isCheckSwipeActive || e.Pointer.Id != _checkSwipePointerId) return;
        var vm = Vm;
        if (vm == null) { EndCheckSwipe(e.Pointer); return; }

        var pos = e.GetPosition(ViewportRoot);
        var activeHost = vm.IsGridView ? GridItemsControl : ListItemsControl;

        // Auto-scroll smoothly when finger/pointer reaches near the top or bottom edge during checkbox slide
        var activeScroller = vm.IsGridView ? GridScrollViewer : ListScrollViewer;
        const double edgeZone = 42.0;
        if (pos.Y < edgeZone && activeScroller.Offset.Y > 0)
            activeScroller.Offset = new Vector(activeScroller.Offset.X, Math.Max(0, activeScroller.Offset.Y - 14));
        else if (pos.Y > ViewportRoot.Bounds.Height - edgeZone)
            activeScroller.Offset = new Vector(activeScroller.Offset.X, activeScroller.Offset.Y + 14);

        foreach (var d in activeHost.GetVisualDescendants())
        {
            if (d is Border { Name: "ItemContainer", Tag: FileEntryItem entry } b && b.IsVisible)
            {
                var tl = b.TranslatePoint(new Point(0, 0), ViewportRoot);
                if (!tl.HasValue) continue;
                var rect = new Rect(tl.Value, b.Bounds.Size);
                // In List View, match full row vertical band so sliding slightly left/right still hits the row!
                bool hit = vm.IsGridView
                    ? rect.Contains(pos)
                    : (pos.Y >= rect.Top && pos.Y <= rect.Bottom);
                if (hit && _checkSwipeVisited.Add(entry))
                {
                    vm.SetItemSelected(entry, _checkSwipeTargetState);
                }
            }
        }
        e.Handled = true;
    }

    private void OnCheckboxZoneTunnelReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (!_isCheckSwipeActive || e.Pointer.Id != _checkSwipePointerId) return;
        EndCheckSwipe(e.Pointer);
        e.Handled = true;
    }

    private void OnCheckboxZoneCaptureLost(object? sender, PointerCaptureLostEventArgs e)
    {
        if (_isCheckSwipeActive && e.Pointer.Id == _checkSwipePointerId)
        {
            _isCheckSwipeActive = false;
            _checkSwipePointerId = -1;
            _checkSwipeVisited.Clear();
        }
    }

    private void EndCheckSwipe(IPointer pointer)
    {
        _isCheckSwipeActive = false;
        _checkSwipePointerId = -1;
        _checkSwipeVisited.Clear();
        if (ReferenceEquals(pointer.Captured, ViewportRoot))
            pointer.Capture(null);
    }

    // ==================== SAFE ZERO-CRASH MENU FLYOUT FOR ⋮ BUTTON / RIGHT-CLICK / TOUCH LONG-PRESS ====================
    private void OnItemMoreClick(object? sender, RoutedEventArgs e)
    {
        if (Vm == null || sender is not Button { Tag: FileEntryItem item } btn) return;
        Vm.EnsureRightClickedSelected(item);
        e.Handled = true;
        // Post after Button.Click finishes releasing pointer capture to prevent Win32/Avalonia popup deadlock
        Dispatcher.UIThread.Post(() => ShowItemContextMenu(btn, item, showAtPointer: false), DispatcherPriority.Input);
    }

    private void ShowItemContextMenu(Control anchor, FileEntryItem item, bool showAtPointer)
    {
        var vm = Vm;
        if (vm == null || !anchor.IsEffectivelyVisible) return;

        try { _activeFlyout?.Hide(); } catch { }

        var flyout = new MenuFlyout
        {
            Placement = showAtPointer ? PlacementMode.Pointer : PlacementMode.BottomEdgeAlignedRight
        };

        MenuItem MakeItem(string header, Action onClick)
        {
            var mi = new MenuItem { Header = header };
            mi.Click += (_, _) => onClick();
            return mi;
        }

        MenuItem MakeCmd(string header, ICommand cmd, object? param = null)
        {
            var mi = new MenuItem { Header = header };
            mi.Click += (_, _) => { if (cmd.CanExecute(param)) cmd.Execute(param); };
            return mi;
        }

        flyout.Items.Add(MakeItem("打开 / 预览 (Enter)", () => vm.OpenSingleSelected()));
        flyout.Items.Add(MakeCmd("系统默认程序打开", vm.OpenWithSystemDefaultCommand));
        flyout.Items.Add(new Separator());
        flyout.Items.Add(MakeCmd("零解压预览压缩包", vm.PreviewSelectedArchiveCommand));
        flyout.Items.Add(MakeCmd("解压此压缩包...", vm.OpenExtractModalCommand));
        flyout.Items.Add(MakeCmd("智能批量解压...", vm.OpenBatchExtractModalCommand));
        flyout.Items.Add(MakeCmd("压缩 / 分卷打包...", vm.OpenCompressModalCommand));
        flyout.Items.Add(MakeCmd("批量压缩 (合并/分别)...", vm.OpenBatchCompressModalCommand));
        flyout.Items.Add(new Separator());
        flyout.Items.Add(MakeCmd("复制 (Ctrl+C)", vm.CopySelectedCommand));
        flyout.Items.Add(MakeCmd("剪切 (Ctrl+X)", vm.CutSelectedCommand));
        flyout.Items.Add(MakeCmd("重命名 (F2)", vm.RenameSelectedCommand));
        flyout.Items.Add(MakeCmd("移入回收站 (Del)", vm.DeleteSelectedCommand));
        flyout.Items.Add(MakeCmd("永久删除 (Shift+Del)", vm.PermanentDeleteSelectedCommand));
        flyout.Items.Add(new Separator());

        var toolsSub = new MenuItem { Header = "发送到高级工具箱" };
        toolsSub.Items.Add(MakeCmd("批量压缩引擎", vm.SendSelectedToToolCommand, "batch_compress"));
        toolsSub.Items.Add(MakeCmd("音视频格式转换", vm.SendSelectedToToolCommand, "media_convert"));
        toolsSub.Items.Add(MakeCmd("图片像素混淆 & 还原", vm.SendSelectedToToolCommand, "image_confusion"));
        toolsSub.Items.Add(MakeCmd("EXIF 编辑 & 隐私去 GPS", vm.SendSelectedToToolCommand, "exif_editor"));
        toolsSub.Items.Add(MakeCmd("文件伪装 / 图种加密", vm.SendSelectedToToolCommand, "disguise"));
        toolsSub.Items.Add(MakeCmd("批量重命名引擎", vm.SendSelectedToToolCommand, "batch_rename"));
        toolsSub.Items.Add(MakeCmd("魔数检测与后缀修复", vm.SendSelectedToToolCommand, "magic_detect"));
        toolsSub.Items.Add(MakeCmd("解析 Android APK", vm.SendSelectedToToolCommand, "apk"));
        flyout.Items.Add(toolsSub);

        flyout.Items.Add(new Separator());
        flyout.Items.Add(MakeCmd("文本 / Hex 十六进制查看器", vm.OpenHexViewerCommand));
        flyout.Items.Add(MakeCmd("二进制魔数格式快检", vm.DetectMagicSelectedCommand));
        flyout.Items.Add(MakeItem("复制完整路径", () => OnCopyPathClick(this, new RoutedEventArgs())));
        flyout.Items.Add(MakeCmd("在资源管理器中定位", vm.RevealSelectedInExplorerCommand));
        flyout.Items.Add(MakeCmd("属性与 SHA-256 校验...", vm.OpenPropertiesCommand));

        _activeFlyout = flyout;
        flyout.ShowAt(anchor, showAtPointer);
    }

    private void ShowEmptySpaceContextMenu(Control anchor, bool showAtPointer)
    {
        var vm = Vm;
        if (vm == null || !anchor.IsEffectivelyVisible) return;

        try { _activeFlyout?.Hide(); } catch { }

        var flyout = new MenuFlyout
        {
            Placement = showAtPointer ? PlacementMode.Pointer : PlacementMode.Center
        };

        MenuItem MakeCmd(string header, ICommand cmd, bool isEnabled = true)
        {
            var mi = new MenuItem { Header = header, IsEnabled = isEnabled };
            mi.Click += (_, _) => { if (cmd.CanExecute(null)) cmd.Execute(null); };
            return mi;
        }

        flyout.Items.Add(MakeCmd("新建文件夹 (Ctrl+Shift+N)", vm.NewFolderCommand));
        flyout.Items.Add(MakeCmd("粘贴 (Ctrl+V)", vm.PasteCommand, vm.HasClipboard));
        flyout.Items.Add(new Separator());
        flyout.Items.Add(MakeCmd("刷新目录 (F5)", vm.RefreshCommand));
        flyout.Items.Add(MakeCmd("全选所有项 (Ctrl+A)", vm.SelectAllCommand));
        flyout.Items.Add(MakeCmd("切换列表 / 网格视图", vm.ToggleViewModeCommand));
        flyout.Items.Add(MakeCmd("显示 / 隐藏系统隐藏文件", vm.ToggleShowHiddenCommand));
        flyout.Items.Add(new Separator());
        flyout.Items.Add(MakeCmd("在系统资源管理器中打开", vm.OpenCurrentInExplorerCommand));

        _activeFlyout = flyout;
        flyout.ShowAt(anchor, showAtPointer);
    }

    private void OnViewportContextRequested(object? sender, ContextRequestedEventArgs e)
    {
        e.Handled = true;
        var vm = Vm;
        if (vm == null || vm.HasAnyModalOpen) return;

        Border? itemBorder = e.Source is Visual src ? FindParentItemBorder(src) : null;
        bool hasPointerPos = e.TryGetPosition(ViewportRoot, out var pointerPos);
        if (itemBorder == null && hasPointerPos && ViewportRoot.InputHitTest(pointerPos) is Visual hitVisual)
        {
            itemBorder = FindParentItemBorder(hitVisual);
        }

        if (itemBorder is { Tag: FileEntryItem item })
        {
            vm.EnsureRightClickedSelected(item);
            ShowItemContextMenu(itemBorder, item, showAtPointer: hasPointerPos);
        }
        else
        {
            ShowEmptySpaceContextMenu(ViewportRoot, showAtPointer: hasPointerPos);
        }
    }

    private void OnFileItemPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        var vm = Vm;
        if (vm == null || sender is not Border { Tag: FileEntryItem item } border) return;
        if (_isCheckSwipeActive) return;

        // Right-click anywhere on the row (including over a checked CheckBox) selects the row if unselected;
        // the single MenuFlyout is opened strictly once by OnViewportContextRequested on release (no dual overlap!).
        var props = e.GetCurrentPoint(this).Properties;
        if (e.Pointer.Type != PointerType.Touch && props.IsRightButtonPressed)
        {
            Focus();
            vm.EnsureRightClickedSelected(item);
            e.Handled = true;
            return;
        }

        if (e.Source is CheckBox || (e.Source is Visual v && v.FindAncestorOfType<CheckBox>() != null)) return;
        if (e.Source is Button || (e.Source is Visual v2 && v2.FindAncestorOfType<Button>() != null)) return;

        Focus();

        // Touch ergonomics: DO NOT mark e.Handled on touch PointerPressed on row body so ScrollViewer scrolls smoothly!
        if (e.Pointer.Type == PointerType.Touch)
        {
            _touchDownItem = item;
            _touchDownBorder = border;
            _touchDownPos = e.GetPosition(ViewportRoot);
            _touchDownUtc = DateTime.UtcNow;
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
        if (vm == null || e.Pointer.Type != PointerType.Touch || _isCheckSwipeActive) return;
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

        // Touch Long-Press (>= 480ms) -> open context menu safely via MenuFlyout
        if (elapsedMs >= 480 && downBorder != null)
        {
            vm.EnsureRightClickedSelected(item);
            e.Handled = true;
            Dispatcher.UIThread.Post(() => ShowItemContextMenu(downBorder, item, showAtPointer: false), DispatcherPriority.Input);
            return;
        }

        // Quick Touch Tap: second tap on same item within 420ms opens it; single tap selects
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
        if (vm == null || _isCheckSwipeActive) return;
        Focus();

        // Touch ergonomics: Touch drag on viewport always scrolls smoothly instead of starting mouse marquee!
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
        if (!_isMarqueeCandidate || _isCheckSwipeActive || Vm == null) return;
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
