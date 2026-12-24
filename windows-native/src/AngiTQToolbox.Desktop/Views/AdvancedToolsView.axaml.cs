using Avalonia.Controls;
using Avalonia.Interactivity;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class AdvancedToolsView : UserControl
{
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
}
