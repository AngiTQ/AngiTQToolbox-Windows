using System;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class AdvancedToolsView : UserControl
{
    private Point? _confusionSwipeStart;

    public AdvancedToolsView()
    {
        InitializeComponent();
    }

    private void OnBiliCheckClicked(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm)
            vm.NotifyBiliSelectionChanged();
    }

    private void OnRenameCheckClicked(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm)
            vm.NotifyRenameSelectionChanged();
    }

    private void OnMagicCheckClicked(object? sender, RoutedEventArgs e)
    {
        if (DataContext is AdvancedToolsViewModel vm)
            vm.NotifyMagicSelectionChanged();
    }

    private void OnConfusionPreviewPointerPressed(object? sender, PointerPressedEventArgs e)
    {
        _confusionSwipeStart = e.GetPosition(this);
    }

    private void OnConfusionPreviewPointerReleased(object? sender, PointerReleasedEventArgs e)
    {
        if (DataContext is not AdvancedToolsViewModel vm || !_confusionSwipeStart.HasValue) return;
        var end = e.GetPosition(this);
        double dx = end.X - _confusionSwipeStart.Value.X;
        double dy = end.Y - _confusionSwipeStart.Value.Y;
        _confusionSwipeStart = null;
        if (Math.Abs(dx) > 65 && Math.Abs(dx) > Math.Abs(dy) * 1.4)
        {
            vm.StepConfusionImage(dx < 0 ? 1 : -1);
            e.Handled = true;
        }
    }
}
