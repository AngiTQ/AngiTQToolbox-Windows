using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class LiquidGlassFilePickerOverlay : UserControl
{
    public LiquidGlassFilePickerOverlay()
    {
        InitializeComponent();
    }

    private FilePickerViewModel? Vm => DataContext as FilePickerViewModel;

    private void OnPathKeyDown(object? sender, KeyEventArgs e)
    {
        if (Vm == null) return;
        if (e.Key == Key.Enter) { Vm.GoToPathInputCommand.Execute(null); e.Handled = true; }
        else if (e.Key == Key.Escape) { Vm.IsEditingPath = false; e.Handled = true; }
    }

    private void OnItemPressed(object? sender, PointerPressedEventArgs e)
    {
        if (Vm == null || sender is not Border { Tag: PickerEntryItem item }) return;
        if (e.Source is CheckBox) return;
        if (e.GetCurrentPoint(this).Properties.IsLeftButtonPressed)
        {
            Vm.HandleEntryClick(item);
            e.Handled = true;
        }
    }

    private void OnItemDoubleTapped(object? sender, TappedEventArgs e)
    {
        if (Vm == null || sender is not Border { Tag: PickerEntryItem item }) return;
        Vm.HandleEntryDoubleClick(item);
        e.Handled = true;
    }

    private void OnCheckClicked(object? sender, RoutedEventArgs e)
    {
        Vm?.NotifySelectionChanged();
    }
}
