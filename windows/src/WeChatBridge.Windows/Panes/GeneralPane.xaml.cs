using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Onboarding;
using System.Diagnostics;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;

namespace WeChatBridge.Windows.Panes;

/// <summary>通用 pane: status, share health diagnostics, retention window, version.</summary>
public partial class GeneralPane : UserControl
{
    private ShareHealthReport? _lastReport;
    private bool _checkingShare;

    public GeneralPane()
    {
        InitializeComponent();
        var informational = Assembly.GetExecutingAssembly()
            .GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
        VersionText.Text = L10n.Format($"当前版本 {ShortVersion(informational)}");
        Loaded += async (_, _) => await RefreshShareHealthAsync();
    }

    /// <summary>1.0.0+commithash → 1.0.0 (short hash) — same rule as AboutPane.</summary>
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

    private MainViewModel? Model => DataContext as MainViewModel;

    private async Task RefreshShareHealthAsync()
    {
        if (_checkingShare)
            return;
        _checkingShare = true;
        ShareDiagRefreshButton.IsEnabled = false;
        ShareRepairButton.IsEnabled = false;
        ShareHealthHeadline.Text = L10n.Text("正在检查分享入口与系统兼容性…");
        try
        {
            var report = await ShareRegistrationProbe.DiagnoseAsync();
            _lastReport = report;
            ShareHealthHeadline.Text = report.Headline;
            ShareHealthDetail.Text = report.Detail;
            ShareRepairButton.Visibility = (!report.PackageRegistered || !report.ExternalAssetsOk) && report.CanAttemptRepair
                ? Visibility.Visible
                : Visibility.Collapsed;
            ShareCompatDocsButton.Visibility = report.Compat.CanInstallCompatLayer
                ? Visibility.Visible
                : Visibility.Collapsed;
            Model?.RefreshCompatHint();
        }
        catch (Exception ex)
        {
            ShareHealthHeadline.Text = L10n.Text("自检未能完成");
            ShareHealthDetail.Text = ex.Message;
        }
        finally
        {
            _checkingShare = false;
            ShareDiagRefreshButton.IsEnabled = true;
            ShareRepairButton.IsEnabled = true;
        }
    }

    private async void RunShareDiagnostics_Click(object sender, RoutedEventArgs e) =>
        await RefreshShareHealthAsync();

    private async void RepairShareRegistration_Click(object sender, RoutedEventArgs e)
    {
        if (_lastReport is null)
            return;
        ShareRepairButton.IsEnabled = false;
        ShareDiagRefreshButton.IsEnabled = false;
        ShareHealthHeadline.Text = L10n.Text("正在重新注册分享入口…");
        try
        {
            var result = await ShareRegistrationProbe.TryRepairRegistrationAsync(_lastReport);
            ShareHealthDetail.Text = result.Message;
            await RefreshShareHealthAsync();
            if (!result.Succeeded)
                ShareHealthDetail.Text = result.Message;
        }
        finally
        {
            ShareRepairButton.IsEnabled = true;
            ShareDiagRefreshButton.IsEnabled = true;
        }
    }

    private async void ExportShareDiagnostics_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var report = _lastReport ?? await ShareRegistrationProbe.DiagnoseAsync();
            _lastReport = report;
            var path = ShareRegistrationProbe.ExportDiagnosticsReport(report);
            ShareHealthDetail.Text = L10n.Format($"诊断报告已导出：{path}");
            Process.Start(new ProcessStartInfo
            {
                FileName = "explorer.exe",
                Arguments = $"/select,\"{path}\"",
                UseShellExecute = true,
            });
        }
        catch (Exception ex)
        {
            ShareHealthDetail.Text = L10n.Format($"导出诊断报告失败：{ex.Message}");
        }
    }

    private void OpenCompatDocs_Click(object sender, RoutedEventArgs e) => Model?.OpenCompatLayerDocs();

    private void RevealInbox_Click(object sender, RoutedEventArgs e) => Model?.RevealInbox();

    /// <summary>重新运行设置向导 — macOS SettingsActions.restartOnboarding.</summary>
    private void RestartOnboarding_Click(object sender, RoutedEventArgs e) =>
        (Application.Current as App)?.RestartOnboarding();

    private void OpenProject_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo
            {
                FileName = "https://github.com/freestylefly/WeChatBridge",
                UseShellExecute = true,
            });
        }
        catch
        {
            // A missing browser is not worth an error dialog in settings.
        }
    }
}
