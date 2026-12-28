using System.Diagnostics;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Onboarding;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.Panes;

/// <summary>通用 pane: status, share health & offline compat-layer diagnostics, retention window, version.</summary>
public partial class GeneralPane : UserControl
{
    private ShareHealthReport? _lastReport;
    private CompatLayerAction? _primaryCompatAction;
    private bool _checkingShare;
    private bool _runningCompatAction;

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

    private void SetShareButtonsEnabled(bool enabled)
    {
        ShareDiagRefreshButton.IsEnabled = enabled;
        ShareExportButton.IsEnabled = enabled;
        ShareRepairButton.IsEnabled = enabled;
        ShareCompatActionButton.IsEnabled = enabled;
        ShareCompatUninstallButton.IsEnabled = enabled;
        ShareCompatDocsButton.IsEnabled = enabled;
    }

    private async Task RefreshShareHealthAsync()
    {
        if (_checkingShare)
            return;
        _checkingShare = true;
        SetShareButtonsEnabled(false);
        ShareHealthHeadline.Text = L10n.Text("正在检查分享入口与系统兼容性…");
        try
        {
            var report = await ShareRegistrationProbe.DiagnoseAsync();
            var (payload, canCleanup) = await Task.Run(() =>
            {
                var p = CompatLayerStatus.FindBundledCompatPayload();
                var cleanup = p.CanUninstall || CompatLayerStatus.ResolveUninstallArguments() is not null;
                return (p, cleanup);
            });
            _lastReport = report;
            ApplyHealthReport(report, payload, canCleanup);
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
            SetShareButtonsEnabled(!_runningCompatAction);
        }
    }

    internal void ApplyHealthReport(ShareHealthReport report, BundledCompatPayload payload, bool canCleanup)
    {
        ShareHealthHeadline.Text = report.Headline;
        ShareHealthDetail.Text = report.Detail;

        ShareRepairButton.Visibility = (!report.PackageRegistered || !report.ExternalAssetsOk) && report.CanAttemptRepair
            ? Visibility.Visible
            : Visibility.Collapsed;

        _primaryCompatAction = null;
        ShareCompatActionButton.Visibility = Visibility.Collapsed;
        ShareCompatUninstallButton.Visibility = Visibility.Collapsed;
        ShareCompatDocsButton.Visibility = Visibility.Collapsed;

        switch (report.Compat.State)
        {
            case CompatLayerState.NeedsCompatX64:
            case CompatLayerState.NeedsCompatArm64:
                if (payload.CanInstallOrRepair)
                {
                    _primaryCompatAction = CompatLayerAction.Install;
                    ShareCompatActionButton.Content = L10n.Text("离线一键安装兼容层");
                    ShareCompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    ShareCompatDocsButton.Visibility = Visibility.Visible;
                }
                break;

            case CompatLayerState.CompatBroken:
                if (payload.CanInstallOrRepair)
                {
                    _primaryCompatAction = CompatLayerAction.Repair;
                    ShareCompatActionButton.Content = L10n.Text("离线一键修复兼容层");
                    ShareCompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    ShareCompatDocsButton.Visibility = Visibility.Visible;
                }
                if (canCleanup)
                    ShareCompatUninstallButton.Visibility = Visibility.Visible;
                break;

            case CompatLayerState.CompatLeftover:
                if (canCleanup)
                {
                    _primaryCompatAction = CompatLayerAction.Uninstall;
                    ShareCompatActionButton.Content = L10n.Text("一键清理残留");
                    ShareCompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    ShareCompatDocsButton.Visibility = Visibility.Visible;
                }
                break;

            case CompatLayerState.CompatActive:
                if (canCleanup)
                    ShareCompatUninstallButton.Visibility = Visibility.Visible;
                break;
        }

        var hasAnyAction = ShareRepairButton.Visibility == Visibility.Visible
            || ShareCompatActionButton.Visibility == Visibility.Visible
            || ShareCompatUninstallButton.Visibility == Visibility.Visible
            || ShareCompatDocsButton.Visibility == Visibility.Visible;
        ShareActionBar.Visibility = hasAnyAction ? Visibility.Visible : Visibility.Collapsed;
    }

    private async Task ExecuteCompatActionAsync(CompatLayerAction action)
    {
        if (_runningCompatAction || _checkingShare)
            return;
        _runningCompatAction = true;
        SetShareButtonsEnabled(false);
        ShareActionFeedback.Visibility = Visibility.Visible;
        ShareActionFeedback.Foreground = (Brush)FindResource("InkSecondaryColor");
        ShareActionFeedback.Text = action switch
        {
            CompatLayerAction.Repair => L10n.Text("正在离线修复内置兼容层，请在弹出的授权窗口中允许管理员权限…"),
            CompatLayerAction.Uninstall => L10n.Text("正在清理卸载兼容层，请在弹出的授权窗口中允许管理员权限…"),
            _ => L10n.Text("正在离线安装内置兼容层，请在弹出的授权窗口中允许管理员权限…"),
        };
        try
        {
            var result = await CompatLayerStatus.RunBundledCompatActionAsync(action);
            ShareActionFeedback.Text = result.Message;
            ShareActionFeedback.Foreground = (Brush)FindResource(result.Succeeded ? "LiveInkColor" : "WarnInkColor");
        }
        catch (Exception ex)
        {
            ShareActionFeedback.Text = L10n.Format($"执行兼容层操作失败：{ex.Message}");
            ShareActionFeedback.Foreground = (Brush)FindResource("WarnInkColor");
        }
        finally
        {
            _runningCompatAction = false;
            SetShareButtonsEnabled(true);
        }

        await RefreshShareHealthAsync();
    }

    private async void RunShareDiagnostics_Click(object sender, RoutedEventArgs e) =>
        await RefreshShareHealthAsync();

    private async void CompatAction_Click(object sender, RoutedEventArgs e)
    {
        if (_primaryCompatAction is { } action)
            await ExecuteCompatActionAsync(action);
    }

    private async void CompatUninstall_Click(object sender, RoutedEventArgs e) =>
        await ExecuteCompatActionAsync(CompatLayerAction.Uninstall);

    private async void RepairShareRegistration_Click(object sender, RoutedEventArgs e)
    {
        if (_lastReport is null || _runningCompatAction)
            return;
        SetShareButtonsEnabled(false);
        ShareHealthHeadline.Text = L10n.Text("正在重新注册分享入口…");
        try
        {
            var result = await ShareRegistrationProbe.TryRepairRegistrationAsync(_lastReport);
            ShareActionFeedback.Visibility = Visibility.Visible;
            ShareActionFeedback.Text = result.Message;
            ShareActionFeedback.Foreground = (Brush)FindResource(result.Succeeded ? "LiveInkColor" : "WarnInkColor");
            await RefreshShareHealthAsync();
        }
        finally
        {
            SetShareButtonsEnabled(true);
        }
    }

    private async void ExportShareDiagnostics_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var report = _lastReport ?? await ShareRegistrationProbe.DiagnoseAsync();
            _lastReport = report;
            var path = ShareRegistrationProbe.ExportDiagnosticsReport(report);
            ShareActionFeedback.Visibility = Visibility.Visible;
            ShareActionFeedback.Foreground = (Brush)FindResource("InkSecondaryColor");
            ShareActionFeedback.Text = L10n.Format($"诊断报告已导出：{path}");
            Process.Start(new ProcessStartInfo
            {
                FileName = "explorer.exe",
                Arguments = $"/select,\"{path}\"",
                UseShellExecute = true,
            });
        }
        catch (Exception ex)
        {
            ShareActionFeedback.Visibility = Visibility.Visible;
            ShareActionFeedback.Foreground = (Brush)FindResource("WarnInkColor");
            ShareActionFeedback.Text = L10n.Format($"导出诊断报告失败：{ex.Message}");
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
