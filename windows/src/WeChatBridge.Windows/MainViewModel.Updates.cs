using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Updates;
using WeChatBridge.Windows.Services;

namespace WeChatBridge.Windows;

/// <summary>Lifecycle states of the in-app Windows auto-update state machine.</summary>
public enum UpdateUiState
{
    NotChecked,
    Checking,
    UpToDate,
    UpdateAvailable,
    Downloading,
    Verifying,
    ReadyToInstall,
    Failed,
}

public sealed partial class MainViewModel
{
    public static readonly TimeSpan DefaultAutoUpdateStartupDelay = TimeSpan.FromSeconds(15);

    private readonly AppUpdateBackend _updateBackend;
    private UpdateUiState _updateState = UpdateUiState.NotChecked;
    private UpdateCheckResult? _lastUpdateCheck;
    private double? _downloadPercentage;
    private string _updateProgressDetailText = string.Empty;
    private string? _updateDetailText;
    private string? _updateErrorText;
    private CancellationTokenSource? _updateCheckCts;
    private CancellationTokenSource? _updateDownloadCts;

    /// <summary>Optional custom CNB repository slug stored in <see cref="AppSettings.UpdateCnbRepo"/>.</summary>
    public string? UpdateCnbRepo
    {
        get => _settings.UpdateCnbRepo;
        set
        {
            var normalized = string.IsNullOrWhiteSpace(value) ? null : value.Trim();
            if (string.Equals(normalized, _settings.UpdateCnbRepo, StringComparison.Ordinal))
                return;
            _settings.UpdateCnbRepo = normalized;
            SaveSettings();
            OnPropertyChanged(nameof(UpdateCnbRepo));
        }
    }

    public UpdateUiState UpdateState => _updateState;
    public UpdateCheckResult? LastUpdateCheckResult => _lastUpdateCheck;

    /// <summary>
    /// Canonical version string (e.g. <c>1.1.18</c>) when a newer release has
    /// been discovered; null when up to date or unchecked. Drives the tray menu
    /// label (<c>发现新版本 v1.1.18…</c>).
    /// </summary>
    public string? AvailableUpdateVersion =>
        _lastUpdateCheck is { Status: UpdateCheckStatus.UpdateAvailable, AvailableVersion: { } version }
            ? version.ToString()
            : null;

    public bool HasAvailableUpdate => AvailableUpdateVersion is not null;

    public string UpdateStatusText => _updateState switch
    {
        UpdateUiState.NotChecked => L10n.Text("未检查"),
        UpdateUiState.Checking => L10n.Text("正在检查更新…"),
        UpdateUiState.UpToDate => L10n.Text("已是最新版本"),
        UpdateUiState.UpdateAvailable when AvailableUpdateVersion is { } version =>
            L10n.Format($"发现新版本 v{version}"),
        UpdateUiState.Downloading when _downloadPercentage is { } pct =>
            L10n.Format($"下载中 {Math.Clamp((int)Math.Round(pct), 0, 100)}%"),
        UpdateUiState.Downloading => L10n.Text("下载中…"),
        UpdateUiState.Verifying => L10n.Text("校验中…"),
        UpdateUiState.ReadyToInstall => L10n.Text("准备安装…"),
        UpdateUiState.Failed => string.IsNullOrWhiteSpace(_updateErrorText)
            ? L10n.Text("检查更新失败，请稍后重试")
            : _updateErrorText,
        _ => L10n.Text("未检查"),
    };

    public StatusTone UpdateStatusTone => _updateState switch
    {
        UpdateUiState.UpToDate or UpdateUiState.UpdateAvailable or UpdateUiState.ReadyToInstall => StatusTone.Live,
        UpdateUiState.Failed => StatusTone.Warn,
        _ => StatusTone.Neutral,
    };

    public string UpdateSourceLabel => AppUpdateBackend.FormatSourceLabel(_lastUpdateCheck?.Source);
    public bool HasUpdateSource => !string.IsNullOrEmpty(UpdateSourceLabel);

    public string? UpdateReleaseNotes =>
        string.IsNullOrWhiteSpace(_lastUpdateCheck?.ReleaseNotes)
            ? null
            : _lastUpdateCheck.ReleaseNotes.Trim();

    public bool HasUpdateReleaseNotes =>
        _updateState is UpdateUiState.UpdateAvailable
            or UpdateUiState.Downloading
            or UpdateUiState.Verifying
            or UpdateUiState.ReadyToInstall
        && !string.IsNullOrWhiteSpace(UpdateReleaseNotes);

    public string? UpdateDetailText => _updateDetailText;
    public bool HasUpdateDetail => !string.IsNullOrWhiteSpace(_updateDetailText);

    public bool IsCheckingForUpdates => _updateState == UpdateUiState.Checking;
    public bool IsDownloadingUpdate => _updateState == UpdateUiState.Downloading;
    public bool IsUpdateBusy => _updateState is UpdateUiState.Checking
        or UpdateUiState.Downloading
        or UpdateUiState.Verifying
        or UpdateUiState.ReadyToInstall;

    public bool CanCheckForUpdates => !IsUpdateBusy;

    public bool CanInstallUpdateNow =>
        _lastUpdateCheck is { Status: UpdateCheckStatus.UpdateAvailable, CanDirectInstall: true, Manifest: not null }
        && _updateState is UpdateUiState.UpdateAvailable or UpdateUiState.Failed;

    public bool CanOpenDownloadPage =>
        _lastUpdateCheck is { Status: UpdateCheckStatus.UpdateAvailable, CanDirectInstall: false, DownloadPageUrl.Length: > 0 }
        && _updateState is UpdateUiState.UpdateAvailable or UpdateUiState.Failed;

    public bool ShowUpdateProgress => _updateState is UpdateUiState.Downloading
        or UpdateUiState.Verifying
        or UpdateUiState.ReadyToInstall;

    public bool IsUpdateProgressIndeterminate =>
        _updateState is UpdateUiState.Verifying or UpdateUiState.ReadyToInstall
        || (_updateState == UpdateUiState.Downloading && !_downloadPercentage.HasValue);

    public double UpdateDownloadPercent => _downloadPercentage ?? 0.0;
    public string UpdateProgressDetailText => _updateProgressDetailText;
    public bool CanCancelUpdateDownload => _updateState == UpdateUiState.Downloading;

    /// <summary>
    /// Runs the startup-delayed (15 s) silent daily update check. Never pops a
    /// dialog or toast and never steals focus — it only updates internal state
    /// so the tray menu and About pane quietly reflect any newer release.
    /// </summary>
    public async Task<UpdateCheckOutcome> RunDelayedAutoUpdateCheckAsync(
        CancellationToken cancellationToken,
        TimeSpan? delay = null)
    {
        try
        {
            var effectiveDelay = delay ?? DefaultAutoUpdateStartupDelay;
            if (effectiveDelay > TimeSpan.Zero)
                await Task.Delay(effectiveDelay, cancellationToken);
            if (cancellationToken.IsCancellationRequested)
                return UpdateCheckOutcome.Skipped;
            return await CheckForUpdatesAsync(manual: false, cancellationToken);
        }
        catch (OperationCanceledException)
        {
            return UpdateCheckOutcome.Skipped;
        }
        catch (Exception error)
        {
            InboxLogger.Write(_paths, "后台定时检查更新异常", error);
            return UpdateCheckOutcome.Failed;
        }
    }

    /// <summary>
    /// Multi-source update check (Custom feed → Tencent CNB → GitHub → Lanzou).
    /// Automatic checks (<paramref name="manual"/> = false) obey the 24-hour
    /// <see cref="UpdateThrottle"/> window and never raise toasts or dialogs.
    /// </summary>
    public async Task<UpdateCheckOutcome> CheckForUpdatesAsync(bool manual, CancellationToken cancellationToken = default)
    {
        if (IsUpdateBusy)
            return UpdateCheckOutcome.Skipped;

        var nowUtc = _updateBackend.UtcNow();
        if (!manual)
        {
            if (!UpdateThrottle.ShouldAutoCheck(_settings.AutoCheckUpdates, _settings.LastUpdateCheckUtc, nowUtc))
                return UpdateCheckOutcome.Skipped;

            _settings.LastUpdateCheckUtc = nowUtc;
            SaveSettings();
        }

        var previousState = _updateState;
        var previousCheck = _lastUpdateCheck;
        var previousDetail = _updateDetailText;
        var previousError = _updateErrorText;

        _updateCheckCts?.Cancel();
        _updateCheckCts?.Dispose();
        _updateCheckCts = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        var ct = _updateCheckCts.Token;

        if (manual)
        {
            _updateState = UpdateUiState.Checking;
            _updateDetailText = null;
            _updateErrorText = null;
            _downloadPercentage = null;
            _updateProgressDetailText = string.Empty;
            NotifyUpdatePropertiesChanged();
        }

        try
        {
            var config = UpdateSourceConfig.Resolve(_settings.UpdateCnbRepo);
            var currentVersion = _updateBackend.CurrentVersion();
            var currentOsBuild = _updateBackend.CurrentOsBuild();

            var result = await _updateBackend.CheckAsync(config, currentVersion, currentOsBuild, ct);

            switch (result.Status)
            {
                case UpdateCheckStatus.UpdateAvailable:
                    _lastUpdateCheck = result;
                    _updateState = UpdateUiState.UpdateAvailable;
                    _updateErrorText = null;
                    _updateDetailText = BuildAvailableDetailText(result);
                    NotifyUpdatePropertiesChanged();
                    return UpdateCheckOutcome.Newer;

                case UpdateCheckStatus.UpToDate:
                    _lastUpdateCheck = result;
                    _updateState = UpdateUiState.UpToDate;
                    _updateErrorText = null;
                    _updateDetailText = null;
                    NotifyUpdatePropertiesChanged();
                    return UpdateCheckOutcome.UpToDate;

                default:
                    if (manual)
                    {
                        _lastUpdateCheck = result;
                        _updateState = UpdateUiState.Failed;
                        _updateErrorText = string.IsNullOrWhiteSpace(result.ErrorMessage)
                            ? L10n.Text("检查更新失败，请稍后重试")
                            : L10n.Format($"检查更新失败：{SummarizeError(result.ErrorMessage)}");
                        _updateDetailText = result.ErrorMessage;
                        NotifyUpdatePropertiesChanged();
                    }
                    else
                    {
                        // Background failures stay silent and preserve prior state.
                        InboxLogger.Write(_paths, $"后台静默检查更新失败：{result.ErrorMessage ?? "unknown"}");
                        _updateState = previousState;
                        _lastUpdateCheck = previousCheck;
                        _updateDetailText = previousDetail;
                        _updateErrorText = previousError;
                        NotifyUpdatePropertiesChanged();
                    }
                    return UpdateCheckOutcome.Failed;
            }
        }
        catch (OperationCanceledException)
        {
            _updateState = previousState;
            _lastUpdateCheck = previousCheck;
            _updateDetailText = previousDetail;
            _updateErrorText = previousError;
            NotifyUpdatePropertiesChanged();
            return UpdateCheckOutcome.Skipped;
        }
        catch (Exception error)
        {
            InboxLogger.Write(_paths, "检查更新异常", error);
            if (manual)
            {
                _updateState = UpdateUiState.Failed;
                _updateErrorText = L10n.Format($"检查更新失败：{SummarizeError(error.Message)}");
                _updateDetailText = error.Message;
                NotifyUpdatePropertiesChanged();
            }
            else
            {
                _updateState = previousState;
                _lastUpdateCheck = previousCheck;
                _updateDetailText = previousDetail;
                _updateErrorText = previousError;
                NotifyUpdatePropertiesChanged();
            }
            return UpdateCheckOutcome.Failed;
        }
    }

    /// <summary>
    /// Downloads the installer for a direct-install release, verifies SHA-256 +
    /// PE header, launches the detached upgrade handoff script, and shuts down
    /// the current app instance so the installer can replace files cleanly.
    /// </summary>
    public async Task<bool> StartUpdateDownloadAndInstallAsync()
    {
        if (!CanInstallUpdateNow
            || _lastUpdateCheck is not { Manifest: { Installer: { } installer } manifest })
        {
            return false;
        }

        _updateDownloadCts?.Cancel();
        _updateDownloadCts?.Dispose();
        _updateDownloadCts = new CancellationTokenSource();
        var ct = _updateDownloadCts.Token;

        _updateState = UpdateUiState.Downloading;
        _downloadPercentage = null;
        _updateErrorText = null;
        _updateDetailText = null;
        _updateProgressDetailText = L10n.Text("正在连接下载服务器…");
        NotifyUpdatePropertiesChanged();

        var progress = new ContextAwareProgress<UpdateDownloadProgress>(OnUpdateDownloadProgress);

        try
        {
            var downloadResult = await _updateBackend.DownloadAsync(manifest, progress, ct);

            if (ct.IsCancellationRequested)
            {
                RestoreCancelledDownloadState();
                return false;
            }

            if (!downloadResult.Succeeded || string.IsNullOrWhiteSpace(downloadResult.FilePath))
            {
                _updateState = UpdateUiState.Failed;
                _downloadPercentage = null;
                _updateProgressDetailText = string.Empty;
                _updateErrorText = string.IsNullOrWhiteSpace(downloadResult.ErrorMessage)
                    ? L10n.Text("检查更新失败，请稍后重试")
                    : L10n.Format($"下载更新失败：{SummarizeError(downloadResult.ErrorMessage)}");
                _updateDetailText = downloadResult.ErrorMessage;
                NotifyUpdatePropertiesChanged();
                return false;
            }

            _updateState = UpdateUiState.Verifying;
            _downloadPercentage = 100.0;
            _updateProgressDetailText = L10n.Text("正在校验安装包完整性…");
            NotifyUpdatePropertiesChanged();

            var filePath = downloadResult.FilePath;
            var expectedSha256 = installer.Sha256;
            var handoff = await Task.Run(
                () => _updateBackend.VerifyAndLaunchHandoff(filePath, expectedSha256),
                CancellationToken.None);

            if (!handoff.Launched)
            {
                _updateState = UpdateUiState.Failed;
                _updateProgressDetailText = string.Empty;
                _updateErrorText = L10n.Format($"安装包校验或启动失败：{SummarizeError(handoff.ErrorMessage ?? "未知错误")}");
                _updateDetailText = handoff.ErrorMessage;
                NotifyUpdatePropertiesChanged();
                return false;
            }

            _updateState = UpdateUiState.ReadyToInstall;
            _updateProgressDetailText = L10n.Text("即将退出并自动完成安装…");
            NotifyUpdatePropertiesChanged();

            _updateBackend.ShutdownApp();
            return true;
        }
        catch (OperationCanceledException)
        {
            RestoreCancelledDownloadState();
            return false;
        }
        catch (Exception error)
        {
            InboxLogger.Write(_paths, "下载或安装更新异常", error);
            _updateState = UpdateUiState.Failed;
            _downloadPercentage = null;
            _updateProgressDetailText = string.Empty;
            _updateErrorText = L10n.Format($"下载更新失败：{SummarizeError(error.Message)}");
            _updateDetailText = error.Message;
            NotifyUpdatePropertiesChanged();
            return false;
        }
    }

    public void CancelUpdateDownload()
    {
        if (_updateDownloadCts is { IsCancellationRequested: false } cts)
            cts.Cancel();
    }

    public void OpenUpdateDownloadPage()
    {
        if (_lastUpdateCheck?.DownloadPageUrl is { Length: > 0 } url)
            _updateBackend.OpenUrl(url);
    }

    private void DisposeUpdates()
    {
        _updateCheckCts?.Cancel();
        _updateCheckCts?.Dispose();
        _updateCheckCts = null;

        _updateDownloadCts?.Cancel();
        _updateDownloadCts?.Dispose();
        _updateDownloadCts = null;
    }

    private void OnUpdateDownloadProgress(UpdateDownloadProgress progress)
    {
        if (_updateState != UpdateUiState.Downloading)
            return;

        _downloadPercentage = progress.Percentage;
        _updateProgressDetailText = AppUpdateBackend.FormatDownloadProgress(progress);
        OnPropertyChanged(nameof(UpdateStatusText));
        OnPropertyChanged(nameof(UpdateDownloadPercent));
        OnPropertyChanged(nameof(IsUpdateProgressIndeterminate));
        OnPropertyChanged(nameof(UpdateProgressDetailText));
    }

    private void RestoreCancelledDownloadState()
    {
        _updateState = HasAvailableUpdate ? UpdateUiState.UpdateAvailable : UpdateUiState.NotChecked;
        _downloadPercentage = null;
        _updateProgressDetailText = string.Empty;
        _updateErrorText = null;
        _updateDetailText = HasAvailableUpdate
            ? L10n.Text("已取消下载，可重新点击「立即更新」。")
            : null;
        NotifyUpdatePropertiesChanged();
    }

    private static string? BuildAvailableDetailText(UpdateCheckResult result)
    {
        if (result.CanDirectInstall)
            return null;

        if (result.Source == UpdateSourceKind.Lanzou)
        {
            var password = string.IsNullOrWhiteSpace(result.LanzouPassword)
                ? UpdateSourceConfig.DefaultLanzouPassword
                : result.LanzouPassword.Trim();
            return string.IsNullOrWhiteSpace(password)
                ? L10n.Text("当前为蓝奏云网盘分发，请点击「前往下载」手动下载安装。")
                : L10n.Format($"当前为蓝奏云网盘分发，请点击「前往下载」手动下载安装（提取码：{password}）。");
        }

        if (!result.IsOsCompatible && result.MinimumOsBuild is { } minBuild)
        {
            return L10n.Format($"该版本要求 Windows Build {minBuild} 及以上，当前系统暂不支持直接安装，请点击「前往下载」手动查看。");
        }

        return L10n.Text("当前版本暂不支持自动安装，请点击「前往下载」手动获取安装包。");
    }

    private static string SummarizeError(string message)
    {
        var singleLine = message.Replace('\r', ' ').Replace('\n', ' ').Trim();
        return singleLine.Length <= 120 ? singleLine : singleLine[..117] + "...";
    }

    private void NotifyUpdatePropertiesChanged()
    {
        OnPropertyChanged(nameof(UpdateState));
        OnPropertyChanged(nameof(LastUpdateCheckResult));
        OnPropertyChanged(nameof(AvailableUpdateVersion));
        OnPropertyChanged(nameof(HasAvailableUpdate));
        OnPropertyChanged(nameof(UpdateStatusText));
        OnPropertyChanged(nameof(UpdateStatusTone));
        OnPropertyChanged(nameof(UpdateSourceLabel));
        OnPropertyChanged(nameof(HasUpdateSource));
        OnPropertyChanged(nameof(UpdateReleaseNotes));
        OnPropertyChanged(nameof(HasUpdateReleaseNotes));
        OnPropertyChanged(nameof(UpdateDetailText));
        OnPropertyChanged(nameof(HasUpdateDetail));
        OnPropertyChanged(nameof(IsCheckingForUpdates));
        OnPropertyChanged(nameof(IsDownloadingUpdate));
        OnPropertyChanged(nameof(IsUpdateBusy));
        OnPropertyChanged(nameof(CanCheckForUpdates));
        OnPropertyChanged(nameof(CanInstallUpdateNow));
        OnPropertyChanged(nameof(CanOpenDownloadPage));
        OnPropertyChanged(nameof(ShowUpdateProgress));
        OnPropertyChanged(nameof(IsUpdateProgressIndeterminate));
        OnPropertyChanged(nameof(UpdateDownloadPercent));
        OnPropertyChanged(nameof(UpdateProgressDetailText));
        OnPropertyChanged(nameof(CanCancelUpdateDownload));
    }

    /// <summary>
    /// Marshals progress updates back to the captured UI SynchronizationContext
    /// when present (WPF), and invokes inline when none is captured (headless
    /// unit tests) to avoid thread-pool races.
    /// </summary>
    private sealed class ContextAwareProgress<T>(Action<T> handler) : IProgress<T>
    {
        private readonly SynchronizationContext? _context = SynchronizationContext.Current;
        private readonly Action<T> _handler = handler;

        public void Report(T value)
        {
            if (_context is not null && SynchronizationContext.Current != _context)
                _context.Post(static state =>
                {
                    var (cb, arg) = ((Action<T>, T))state!;
                    cb(arg);
                }, (_handler, value));
            else
                _handler(value);
        }
    }
}
