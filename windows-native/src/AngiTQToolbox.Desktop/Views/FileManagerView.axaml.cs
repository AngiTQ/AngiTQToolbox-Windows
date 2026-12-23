using Avalonia.Controls;
using Avalonia.Input;
using AngiTQToolbox.Desktop.ViewModels;

namespace AngiTQToolbox.Desktop.Views;

public partial class FileManagerView : UserControl
{
    public FileManagerView()
    {
        InitializeComponent();
    }

    private void OnPathKeyDown(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && DataContext is FileManagerViewModel vm)
        {
            vm.GoToPathInputCommand.Execute(null);
        }
    }

    private void OnListDoubleTapped(object? sender, TappedEventArgs e)
    {
        if (sender is ListBox lb && lb.SelectedItem is FileEntryItem item && DataContext is FileManagerViewModel vm)
        {
            vm.OpenItem(item);
        }
    }
}
