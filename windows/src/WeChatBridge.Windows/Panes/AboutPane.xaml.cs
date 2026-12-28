using System.Diagnostics;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Panes;

public partial class AboutPane : UserControl
{
    public AboutPane()
    {
        InitializeComponent();
        var informational = Assembly.GetExecutingAssembly()
            .GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
        VersionText.Text = L10n.Format($"版本 {ShortVersion(informational)} · Windows");
    }

    /// <summary>1.0.0+commithash → 1.0.0 (short hash): the NuGet metadata stays, the label stays readable.</summary>
    private static string ShortVersion(string? informational)
    {
        if (string.IsNullOrEmpty(informational))
            return "0.1.0";
        var plus = informational.IndexOf('+');
        if (plus < 0)
            return informational;
        var hash = informational[(plus + 1)..Math.Min(plus + 8, informational.Length)];
        return $"{informational[..plus]} ({hash})";
    }

    private void Open(string url)
    {
        try
        {
            Process.Start(new ProcessStartInfo { FileName = url, UseShellExecute = true });
        }
        catch
        {
            // A missing browser is not worth an error dialog in settings.
        }
    }

    private void OpenProject_Click(object sender, RoutedEventArgs e) =>
        Open("https://github.com/freestylefly/WeChatBridge");

    private void OpenWebsite_Click(object sender, RoutedEventArgs e) =>
        Open("https://render.qmuse.pub/p/muse/2413870555736078");

    private void OpenIssues_Click(object sender, RoutedEventArgs e) =>
        Open("https://github.com/freestylefly/WeChatBridge/issues/new");

    private void OpenSupport_Click(object sender, RoutedEventArgs e) =>
        CreateSupportDialog().ShowDialog();

    /// <summary>
    /// 技术支持 dialog, built apart from <see cref="OpenSupport_Click"/> so the smoke
    /// tests can construct it without blocking on ShowDialog: every brush and style it
    /// looks up must exist in AppTheme.xaml, or the click crashes the whole app.
    /// </summary>
    internal Window CreateSupportDialog()
    {
        var dialog = new Window
        {
            Title = L10n.Text("技术支持"),
            Width = 520,
            SizeToContent = SizeToContent.Height,
            ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ShowInTaskbar = false,
            Owner = Window.GetWindow(this),
            Background = (Brush)FindResource("BackgroundColor"),
        };

        var root = new StackPanel { Margin = new Thickness(24) };

        root.Children.Add(new TextBlock
        {
            Text = L10n.Text("技术支持"),
            FontSize = 18,
            FontWeight = FontWeights.SemiBold,
            Foreground = (Brush)FindResource("InkColor"),
        });

        root.Children.Add(new TextBlock
        {
            Text = L10n.Text("微信扫码关注公众号「向明」，获取技术支持，请备注来意。"),
            Margin = new Thickness(0, 8, 0, 16),
            FontSize = 13,
            TextWrapping = TextWrapping.Wrap,
            Foreground = (Brush)FindResource("InkSecondaryColor"),
        });

        var qrImage = new Image
        {
            Source = new BitmapImage(new Uri("pack://application:,,,/WeChatBridge.Windows;component/Assets/SupportQR.jpg", UriKind.Absolute)),
            Stretch = Stretch.Uniform,
            MaxHeight = 200,
        };
        RenderOptions.SetBitmapScalingMode(qrImage, BitmapScalingMode.HighQuality);

        root.Children.Add(new Border
        {
            Background = Brushes.White,
            CornerRadius = new CornerRadius(12),
            Padding = new Thickness(16),
            BorderBrush = (Brush)FindResource("StrokeColor"),
            BorderThickness = new Thickness(1),
            Child = qrImage,
        });

        var closeButton = new Button
        {
            Content = L10n.Text("关闭"),
            MinWidth = 96,
            Margin = new Thickness(0, 18, 0, 0),
            HorizontalAlignment = HorizontalAlignment.Right,
            Style = (Style)FindResource("SettingsButton"),
            IsCancel = true,
            IsDefault = true,
        };
        closeButton.Click += (_, _) => dialog.Close();
        root.Children.Add(closeButton);

        dialog.Content = root;
        return dialog;
    }

    private async void CheckUpdates_Click(object sender, RoutedEventArgs e)
    {
        if (DataContext is not MainViewModel model)
            return;
        await model.CheckForUpdatesAsync(manual: true);
    }

    private async void InstallUpdate_Click(object sender, RoutedEventArgs e)
    {
        if (DataContext is not MainViewModel model)
            return;
        await model.StartUpdateDownloadAndInstallAsync();
    }

    private void OpenDownloadPage_Click(object sender, RoutedEventArgs e)
    {
        if (DataContext is not MainViewModel model)
            return;
        model.OpenUpdateDownloadPage();
    }

    private void CancelUpdate_Click(object sender, RoutedEventArgs e)
    {
        if (DataContext is not MainViewModel model)
            return;
        model.CancelUpdateDownload();
    }
}
