using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows.Onboarding;

public partial class OnboardingWindow : Window
{
    private readonly MainViewModel _model;
    private readonly OnboardingStateStore _store;
    private readonly Func<Task<bool>> _registrationProbe;
    private readonly Func<CompatLayerAssessment> _compatAssessor;
    private readonly Func<BundledCompatPayload> _payloadFinder;
    private readonly Func<CompatLayerAction, Task<CompatActionResult>> _compatActionRunner;
    private readonly List<WizardEntry> _entries;
    private int _step;
    private bool _registered;
    private bool _checking;
    private bool _runningCompatAction;
    private CompatLayerAssessment? _lastCompat;
    private CompatLayerAction? _primaryCompatAction;

    public int CurrentStep => _step;

    public OnboardingWindow(
        MainViewModel model,
        OnboardingStateStore? store = null,
        Func<Task<bool>>? registrationProbe = null,
        Func<CompatLayerAssessment>? compatAssessor = null,
        Func<BundledCompatPayload>? payloadFinder = null,
        Func<CompatLayerAction, Task<CompatActionResult>>? compatActionRunner = null)
    {
        _model = model;
        _store = store ?? new OnboardingStateStore();
        _registrationProbe = registrationProbe ?? ShareRegistrationProbe.CheckAsync;
        _compatAssessor = compatAssessor ?? CompatLayerStatus.AssessCurrentSystem;
        _payloadFinder = payloadFinder ?? (() => CompatLayerStatus.FindBundledCompatPayload());
        _compatActionRunner = compatActionRunner ?? (action => CompatLayerStatus.RunBundledCompatActionAsync(action));
        InitializeComponent();
        Width = Math.Min(Width, SystemParameters.WorkArea.Width - 32);
        Height = Math.Min(Height, SystemParameters.WorkArea.Height - 32);
        _model.RebuildEntries();
        _entries = _model.Entries.Where(row => row.Action != ShareAction.Custom)
            .Select(row => new WizardEntry(row, _model, RefreshSummary)).ToList();
        EntriesList.ItemsSource = _entries;
        StartupToggle.IsChecked = _model.AutoStartEnabled;
        ShowStep(Math.Clamp(_store.Load().Step, 0, 3));
        Loaded += async (_, _) => await CheckRegistrationAsync();
    }

    private void ShowStep(int step)
    {
        _step = Math.Clamp(step, 0, 3);
        var pages = new UIElement[] { StepWelcome, StepEntries, StepResidency, StepDone };
        for (var i = 0; i < pages.Length; i++) pages[i].Visibility = i == _step ? Visibility.Visible : Visibility.Collapsed;
        StepList.SelectedIndex = _step;
        StepCount.Text = L10n.Format($"第 {_step + 1} 步，共 4 步");
        BackButton.Visibility = _step > 0 ? Visibility.Visible : Visibility.Hidden;
        NextButton.Content = L10n.Text(_step switch { 0 => "开始设置", 3 => "完成设置", _ => "下一步" });
        PageScroll.ScrollToTop();
        RefreshSummary();
        _store.SaveStep(_step);
    }

    private void SetButtonsEnabled(bool enabled)
    {
        RefreshButton.IsEnabled = enabled;
        CompatActionButton.IsEnabled = enabled;
        CompatUninstallButton.IsEnabled = enabled;
        CompatDocsButton.IsEnabled = enabled;
    }

    private async Task CheckRegistrationAsync()
    {
        if (_checking) return;
        _checking = true;
        SetButtonsEnabled(false);
        RegistrationTitle.Text = L10n.Text("正在检查分享入口…");
        CompatLayerAssessment compat;
        BundledCompatPayload payload;
        bool hasFallbackUninstaller;
        try
        {
            _registered = await _registrationProbe();
            (compat, payload, hasFallbackUninstaller) = await Task.Run(() =>
            {
                var a = _compatAssessor();
                var p = _payloadFinder();
                var fallbackUninstall = p.CanUninstall || CompatLayerStatus.ResolveUninstallArguments() is not null;
                return (a, p, fallbackUninstall);
            });
        }
        catch
        {
            _registered = false;
            compat = _compatAssessor();
            payload = _payloadFinder();
            hasFallbackUninstaller = payload.CanUninstall;
        }
        finally
        {
            _checking = false;
            SetButtonsEnabled(!_runningCompatAction);
        }

        _lastCompat = compat;
        _primaryCompatAction = null;
        CompatActionButton.Visibility = Visibility.Collapsed;
        CompatUninstallButton.Visibility = Visibility.Collapsed;
        CompatDocsButton.Visibility = Visibility.Collapsed;

        switch (compat.State)
        {
            case CompatLayerState.NativeReady:
                RegistrationTitle.Text = L10n.Text(_registered ? "Windows 分享入口已注册" : "未检测到 Windows 分享入口");
                RegistrationDetail.Text = _registered
                    ? L10n.Format($"当前系统（Windows {compat.FormattedBuild}）已原生支持微信「选择电脑中的应用」，无需兼容层。请彻底退出托盘中的微信并重新打开，在「转发到其他应用」里确认「微信流」。")
                    : L10n.Format($"当前系统（Windows {compat.FormattedBuild}）已原生支持微信「选择电脑中的应用」，无需兼容层。请使用完整安装包重新安装并允许管理员授权，也可以先完成目标配置。");
                RegistrationMark.Text = _registered ? "✓" : "!";
                RegistrationMark.Foreground = (Brush)FindResource(_registered ? "BrandColor" : "WarnInkColor");
                break;

            case CompatLayerState.CompatActive:
                RegistrationTitle.Text = L10n.Text(_registered ? "Windows 分享入口与兼容层已就绪" : "未检测到 Windows 分享入口（兼容层已生效）");
                RegistrationDetail.Text = _registered
                    ? L10n.Format($"已自动内置安装兼容层并生效（Windows {compat.FormattedBuild}）；若微信已打开，请彻底退出后重启微信即可看到入口。")
                    : L10n.Format($"已自动内置安装兼容层并生效（Windows {compat.FormattedBuild}），但未检测到分享入口。请使用完整安装包重新安装，若微信已打开请彻底退出后重启微信。");
                RegistrationMark.Text = _registered ? "✓" : "!";
                RegistrationMark.Foreground = (Brush)FindResource(_registered ? "BrandColor" : "WarnInkColor");
                break;

            case CompatLayerState.CompatLeftover:
                RegistrationTitle.Text = L10n.Text("当前系统已原生支持，检测到旧版兼容层残留");
                RegistrationDetail.Text = L10n.Format($"当前系统（Windows {compat.FormattedBuild}）已原生支持微信「选择电脑中的应用」，检测到旧版兼容层残留（{compat.CompatEvidence}），建议一键清理。");
                if (hasFallbackUninstaller)
                {
                    _primaryCompatAction = CompatLayerAction.Uninstall;
                    CompatActionButton.Content = L10n.Text("一键清理残留");
                    CompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    CompatDocsButton.Visibility = Visibility.Visible;
                }
                RegistrationMark.Text = "!";
                RegistrationMark.Foreground = (Brush)FindResource("WarnInkColor");
                break;

            case CompatLayerState.NeedsCompatX64:
            case CompatLayerState.NeedsCompatArm64:
                RegistrationTitle.Text = compat.State == CompatLayerState.NeedsCompatArm64
                    ? L10n.Text("当前系统需要 ARM64 精简模式兼容层")
                    : L10n.Text("当前系统需要兼容层支持");
                if (payload.CanInstallOrRepair)
                {
                    RegistrationDetail.Text = compat.State == CompatLayerState.NeedsCompatArm64
                        ? L10n.Format($"当前为 ARM64 Windows（{compat.FormattedBuild}），x64 微信加载系统组件会报 {compat.FormattedHResult}。可直接点击下方按钮离线一键安装内置兼容层，完成后彻底退出并重启微信即可看到入口。")
                        : L10n.Format($"当前系统（Windows {compat.FormattedBuild}）需要兼容层支持，微信「选择电脑中的应用」才能看到微信流。可直接点击下方按钮离线一键安装内置兼容层，完成后彻底退出并重启微信即可看到入口。");
                    _primaryCompatAction = CompatLayerAction.Install;
                    CompatActionButton.Content = L10n.Text("离线一键安装");
                    CompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    RegistrationDetail.Text = compat.State == CompatLayerState.NeedsCompatArm64
                        ? L10n.Format($"当前为 ARM64 Windows（{compat.FormattedBuild}），x64 微信加载系统组件会报 {compat.FormattedHResult}。未找到内置兼容层组件，请查看兼容层说明或使用系统「共享」面板。")
                        : L10n.Format($"当前系统（Windows {compat.FormattedBuild}）需要兼容层支持。未找到内置兼容层组件，请查看兼容层说明或重新运行完整安装包。");
                    CompatDocsButton.Visibility = Visibility.Visible;
                }
                RegistrationMark.Text = "!";
                RegistrationMark.Foreground = (Brush)FindResource("WarnInkColor");
                break;

            case CompatLayerState.CompatBroken:
                RegistrationTitle.Text = compat.LaunchHooksMissing
                    ? L10n.Text("兼容层没有装完整，微信里还看不到入口")
                    : L10n.Text("检测到兼容层异常");
                if (payload.CanInstallOrRepair)
                {
                    RegistrationDetail.Text = compat.LaunchHooksMissing
                        ? CompatLayerStatus.DescribeLaunchHooksMissing(compat)
                        : L10n.Format($"检测到兼容层异常（{compat.CompatEvidence}，错误码 {compat.FormattedHResult}）。可点击下方按钮离线一键修复，或卸载后重试。");
                    _primaryCompatAction = CompatLayerAction.Repair;
                    CompatActionButton.Content = L10n.Text("离线一键修复");
                    CompatActionButton.Visibility = Visibility.Visible;
                }
                else
                {
                    RegistrationDetail.Text = L10n.Format($"检测到兼容层异常（{compat.CompatEvidence}，错误码 {compat.FormattedHResult}）。未找到内置兼容层组件，请查看兼容层说明或重新运行完整安装包。");
                    CompatDocsButton.Visibility = Visibility.Visible;
                }
                if (hasFallbackUninstaller)
                    CompatUninstallButton.Visibility = Visibility.Visible;
                RegistrationMark.Text = "!";
                RegistrationMark.Foreground = (Brush)FindResource("WarnInkColor");
                break;

            case CompatLayerState.UnsupportedArm64Pre26100:
                RegistrationTitle.Text = L10n.Text("当前为 ARM64 早期系统，暂不支持微信面板枚举");
                RegistrationDetail.Text = L10n.Format($"当前为 ARM64 早期系统（Windows {compat.FormattedBuild}），微信暂不调用该接口，可通过右键「系统共享」使用 WeChatBridge。");
                RegistrationMark.Text = "!";
                RegistrationMark.Foreground = (Brush)FindResource("WarnInkColor");
                break;
        }

        _model.RefreshCompatHint();
        RefreshSummary();
    }

    private async Task ExecuteCompatActionAsync(CompatLayerAction action)
    {
        if (_runningCompatAction || _checking)
            return;
        _runningCompatAction = true;
        SetButtonsEnabled(false);
        CompatActionFeedback.Visibility = Visibility.Visible;
        CompatActionFeedback.Foreground = (Brush)FindResource("InkSecondaryColor");
        CompatActionFeedback.Text = action switch
        {
            CompatLayerAction.Repair => L10n.Text("正在离线修复内置兼容层，请在弹出的授权窗口中允许管理员权限…"),
            CompatLayerAction.Uninstall => L10n.Text("正在清理卸载兼容层，请在弹出的授权窗口中允许管理员权限…"),
            _ => L10n.Text("正在离线安装内置兼容层，请在弹出的授权窗口中允许管理员权限…"),
        };

        try
        {
            var result = await _compatActionRunner(action);
            CompatActionFeedback.Text = result.Message;
            CompatActionFeedback.Foreground = (Brush)FindResource(result.Succeeded ? "LiveInkColor" : "WarnInkColor");
        }
        catch (Exception ex)
        {
            CompatActionFeedback.Text = L10n.Format($"执行兼容层操作失败：{ex.Message}");
            CompatActionFeedback.Foreground = (Brush)FindResource("WarnInkColor");
        }
        finally
        {
            _runningCompatAction = false;
            SetButtonsEnabled(true);
        }

        await CheckRegistrationAsync();
    }

    private void RefreshSummary()
    {
        if (SelectedSummary is null) return;
        var enabled = _entries.Where(row => row.Enabled).Select(row => row.Title).ToArray();
        SelectedSummary.Text = enabled.Length > 0 ? string.Join("、", enabled) : L10n.Text("尚未开启目标，可稍后在「入口」页设置。");
        SummaryStartup.Text = L10n.Text(_model.AutoStartEnabled ? "登录后在后台运行" : "需要时再启动");
        SummaryRegistration.Text = _lastCompat?.State switch
        {
            CompatLayerState.CompatActive => L10n.Text("已内置安装兼容层并生效；请彻底退出并重启微信后确认。"),
            CompatLayerState.CompatLeftover => L10n.Text("当前系统已原生支持，检测到旧版兼容层残留，建议一键清理。"),
            CompatLayerState.NeedsCompatX64 or CompatLayerState.NeedsCompatArm64 => L10n.Text("当前系统需要兼容层支持，可返回第一步或前往「通用」页离线一键安装。"),
            CompatLayerState.CompatBroken => L10n.Text("检测到兼容层异常，可返回第一步或前往「通用」页一键修复。"),
            CompatLayerState.UnsupportedArm64Pre26100 => L10n.Text("当前为 ARM64 早期系统，可通过右键「系统共享」使用 WeChatBridge。"),
            _ => L10n.Text(_registered ? "已注册到 Windows（原生支持），下一步请在微信中确认。" : "分享入口待检查；目标配置仍会保存。"),
        };
        SelectionCount.Text = L10n.Format($"已开启 {_entries.Count(row => row.Enabled)} 个目标");
    }

    private async void OnRefreshClicked(object sender, RoutedEventArgs e) => await CheckRegistrationAsync();

    private async void OnCompatActionClicked(object sender, RoutedEventArgs e)
    {
        if (_primaryCompatAction is { } action)
            await ExecuteCompatActionAsync(action);
    }

    private async void OnCompatUninstallClicked(object sender, RoutedEventArgs e) =>
        await ExecuteCompatActionAsync(CompatLayerAction.Uninstall);

    private void OnCompatDocsClicked(object sender, RoutedEventArgs e) => _model.OpenCompatLayerDocs();
    private void OnCloseClicked(object sender, RoutedEventArgs e) => Close();
    private void OnBackClicked(object sender, RoutedEventArgs e) => ShowStep(_step - 1);
    private void OnDragMove(object sender, MouseButtonEventArgs e) { if (e.LeftButton == MouseButtonState.Pressed) DragMove(); }

    private void OnNextClicked(object sender, RoutedEventArgs e)
    {
        if (_step < 3) { ShowStep(_step + 1); return; }
        foreach (var entry in _entries.Where(entry => !entry.Available)) _model.SetEntryEnabled(entry.Action, false);
        _store.MarkCompleted();
        Close();
    }

    private void OnStartupClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            var requested = StartupToggle.IsChecked == true;
            _model.AutoStartEnabled = requested;
            StartupToggle.IsChecked = _model.AutoStartEnabled;
            StartupFeedback.Text = L10n.Text(requested != _model.AutoStartEnabled
                ? "系统未允许修改启动设置，请稍后在「通用」页重试。"
                : _model.AutoStartEnabled ? "已开启，登录 Windows 后自动在后台运行。" : "已关闭，需要时再启动微信流。");
        }
        catch
        {
            StartupToggle.IsChecked = _model.AutoStartEnabled;
            StartupFeedback.Text = L10n.Text("系统未允许修改启动设置，请稍后在「通用」页重试。");
        }
        RefreshSummary();
    }

    public sealed class WizardEntry : INotifyPropertyChanged
    {
        private readonly MainViewModel _model;
        private readonly Action _changed;
        private bool _enabled;
        public ShareAction Action { get; }
        public string Title { get; }
        public string Detail { get; }
        public bool Available { get; }
        public event PropertyChangedEventHandler? PropertyChanged;
        public bool Enabled
        {
            get => _enabled;
            set
            {
                if (_enabled == value || !Available) return;
                _model.SetEntryEnabled(Action, value);
                _enabled = _model.IsEntryEnabled(Action);
                PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Enabled)));
                _changed();
            }
        }
        public WizardEntry(EntryRow row, MainViewModel model, Action changed)
        {
            _model = model; _changed = changed; Action = row.Action; Title = row.Title;
            // Installed-app gating arrives with the destination-aware entry catalog;
            // until then every built-in entry is offerable, matching the Entries pane.
            Available = true;
            _enabled = Available && row.IsEnabled;
            Detail = row.Detail;
        }
    }
}
