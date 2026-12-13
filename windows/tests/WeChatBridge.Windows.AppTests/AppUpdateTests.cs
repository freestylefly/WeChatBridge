using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Updates;
using WeChatBridge.Windows.Services;
using WeChatBridge.Windows.Tests;

namespace WeChatBridge.Windows.AppTests;

public sealed class AppUpdateTests
{
    private const string SampleSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static UpdateManifest MakeManifest(string version = "1.2.0", string? notes = "修复若干问题\n优化稳定性") => new()
    {
        SchemaVersion = UpdateManifest.CurrentSchemaVersion,
        Version = version,
        Tag = $"v{version}",
        PublishedAt = new DateTimeOffset(2026, 12, 13, 12, 0, 0, TimeSpan.Zero),
        Notes = notes,
        MinimumOsBuild = 19041,
        Installer = new UpdateInstallerAsset
        {
            FileName = $"WeChatBridge-Setup-{version}.exe",
            Size = 40 * 1024 * 1024,
            Sha256 = SampleSha256,
            Urls = [$"https://cnb.cool/freestylefly/WeChatBridge-Releases/-/releases/download/v{version}/WeChatBridge-Setup-{version}.exe"],
        },
    };

    private static AppUpdateBackend CreateBackend(
        Func<UpdateSourceConfig, UpdateVersion, int?, CancellationToken, Task<UpdateCheckResult>>? checkAsync = null,
        Func<UpdateManifest, IProgress<UpdateDownloadProgress>?, CancellationToken, Task<UpdateDownloadResult>>? downloadAsync = null,
        Func<string, string, UpdateHandoffResult>? handoff = null,
        Action<string>? openUrl = null,
        Action? shutdownApp = null,
        Func<DateTimeOffset>? utcNow = null,
        UpdateVersion? currentVersion = null,
        int? currentOsBuild = 26100) => new()
        {
            CheckAsync = checkAsync ?? ((_, current, _, _) => Task.FromResult(new UpdateCheckResult
            {
                Status = UpdateCheckStatus.UpToDate,
                Source = UpdateSourceKind.Cnb,
                CurrentVersion = current,
                AvailableVersion = current,
                CanDirectInstall = false,
            })),
            DownloadAsync = downloadAsync ?? ((_, _, _) => Task.FromResult(new UpdateDownloadResult
            {
                Succeeded = false,
                ErrorMessage = "Not configured",
            })),
            VerifyAndLaunchHandoff = handoff ?? ((_, _) => new UpdateHandoffResult(false, null, "Not configured")),
            OpenUrl = openUrl ?? (_ => { }),
            ShutdownApp = shutdownApp ?? (() => { }),
            UtcNow = utcNow ?? (() => new DateTimeOffset(2026, 12, 13, 12, 0, 0, TimeSpan.Zero)),
            CurrentVersion = () => currentVersion ?? new UpdateVersion(1, 1, 17),
            CurrentOsBuild = () => currentOsBuild,
        };

    [Fact]
    public async Task AppSettings_UpdateCnbRepo_PersistsAndFeedsSourceResolution()
    {
        using var fixture = new TempInbox();
        var configDir = Path.Combine(fixture.Root, "config");
        var store = new AppSettingsStore(configDir);

        var defaults = store.Load();
        Assert.True(defaults.AutoCheckUpdates);
        Assert.Null(defaults.UpdateCnbRepo);

        defaults.UpdateCnbRepo = "my-org/WeChatBridge-Mirror";
        store.Save(defaults);

        var reloaded = store.Load();
        Assert.Equal("my-org/WeChatBridge-Mirror", reloaded.UpdateCnbRepo);

        UpdateSourceConfig? observedConfig = null;
        var backend = CreateBackend(checkAsync: (cfg, current, _, _) =>
        {
            observedConfig = cfg;
            return Task.FromResult(new UpdateCheckResult
            {
                Status = UpdateCheckStatus.UpToDate,
                Source = UpdateSourceKind.Cnb,
                CurrentVersion = current,
                AvailableVersion = current,
            });
        });

        var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
        Assert.Equal("my-org/WeChatBridge-Mirror", model.UpdateCnbRepo);

        var outcome = await model.CheckForUpdatesAsync(manual: true);
        Assert.Equal(UpdateCheckOutcome.UpToDate, outcome);
        Assert.NotNull(observedConfig);
        Assert.Equal("my-org/WeChatBridge-Mirror", observedConfig.CnbRepo);
        Assert.Contains("my-org/WeChatBridge-Mirror", observedConfig.CnbManifestUrl);
        model.DisposeServices();
    }

    [Fact]
    public void TrayMenu_Build_ReflectsAvailableUpdateVersionAndKeepsBackwardCompatibility()
    {
        var originalLanguage = L10n.Language;
        try
        {
            L10n.Language = "zh-Hans";
            var now = DateTimeOffset.Now;

            // Default (backward-compatible 4-arg call) shows 检查更新…
            var defaultMenu = TrayMenu.Build([], windowVisible: false, now: now, current: null);
            var defaultUpdateItem = Assert.Single(defaultMenu, e => e.Action == TrayMenu.Command.CheckForUpdates);
            Assert.Equal("检查更新…", defaultUpdateItem.Title);

            // Bare version and v-prefixed version both render 发现新版本 vX.Y.Z…
            var bareMenu = TrayMenu.Build([], windowVisible: true, now: now, current: null, availableUpdateVersion: "1.1.18");
            var bareItem = Assert.Single(bareMenu, e => e.Action == TrayMenu.Command.CheckForUpdates);
            Assert.Equal("发现新版本 v1.1.18…", bareItem.Title);

            var prefixedMenu = TrayMenu.Build([], windowVisible: true, now: now, current: null, availableUpdateVersion: "v1.1.18");
            var prefixedItem = Assert.Single(prefixedMenu, e => e.Action == TrayMenu.Command.CheckForUpdates);
            Assert.Equal("发现新版本 v1.1.18…", prefixedItem.Title);

            L10n.Language = "en";
            var enMenu = TrayMenu.Build([], windowVisible: true, now: now, current: null, availableUpdateVersion: "1.1.18");
            var enItem = Assert.Single(enMenu, e => e.Action == TrayMenu.Command.CheckForUpdates);
            Assert.Equal("Update available: v1.1.18…", enItem.Title);
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }

    [Fact]
    public async Task DirectInstallFlow_UpdatesProgressVerifiesLaunchesHandoffAndShutsDown()
    {
        var originalLanguage = L10n.Language;
        L10n.Language = "zh-Hans";
        try
        {
            using var fixture = new TempInbox();
            var configDir = Path.Combine(fixture.Root, "config");
            var manifest = MakeManifest("1.2.0", "新增自动更新支持");
            var downloadedPath = Path.Combine(fixture.Root, "WeChatBridge-Setup-1.2.0.exe");

            var observedStates = new List<UpdateUiState>();
            string? observedProgressStatus = null;
            string? observedProgressDetail = null;
            bool observedCancelableDuringDownload = false;
            bool observedCheckDisabledDuringDownload = false;
            string? handoffPath = null;
            string? handoffSha = null;
            var shutdownCalled = false;

            MainViewModel? model = null;
            var backend = CreateBackend(
                checkAsync: (_, current, _, _) => Task.FromResult(new UpdateCheckResult
                {
                    Status = UpdateCheckStatus.UpdateAvailable,
                    Source = UpdateSourceKind.Cnb,
                    CurrentVersion = current,
                    AvailableVersion = new UpdateVersion(1, 2, 0),
                    Manifest = manifest,
                    DownloadPageUrl = UpdateSourceConfig.BuildCnbReleasesPageUrl(UpdateSourceConfig.DefaultCnbRepo),
                    ReleaseNotes = manifest.Notes,
                    CanDirectInstall = true,
                    IsOsCompatible = true,
                }),
                downloadAsync: (_, progress, _) =>
                {
                    progress?.Report(new UpdateDownloadProgress(
                        BytesReceived: 20 * 1024 * 1024,
                        TotalBytes: 40 * 1024 * 1024,
                        Percentage: 50.0,
                        BytesPerSecond: 4 * 1024 * 1024,
                        CurrentUrl: manifest.Installer!.Urls[0]));

                    var vm = model!;
                    observedProgressStatus = vm.UpdateStatusText;
                    observedProgressDetail = vm.UpdateProgressDetailText;
                    observedCancelableDuringDownload = vm.CanCancelUpdateDownload;
                    observedCheckDisabledDuringDownload = !vm.CanCheckForUpdates;

                    return Task.FromResult(new UpdateDownloadResult
                    {
                        Succeeded = true,
                        FilePath = downloadedPath,
                        SourceUrl = manifest.Installer!.Urls[0],
                        ActualSha256 = SampleSha256,
                        BytesDownloaded = 40 * 1024 * 1024,
                    });
                },
                handoff: (path, sha) =>
                {
                    handoffPath = path;
                    handoffSha = sha;
                    return new UpdateHandoffResult(true, null, null);
                },
                shutdownApp: () => shutdownCalled = true);

            model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
            model.PropertyChanged += (_, e) =>
            {
                if (e.PropertyName == nameof(MainViewModel.UpdateState))
                    observedStates.Add(model.UpdateState);
            };

            Assert.Equal(UpdateUiState.NotChecked, model.UpdateState);
            Assert.Equal("未检查", model.UpdateStatusText);
            Assert.True(model.CanCheckForUpdates);

            var outcome = await model.CheckForUpdatesAsync(manual: true);
            Assert.Equal(UpdateCheckOutcome.Newer, outcome);
            Assert.Equal(UpdateUiState.UpdateAvailable, model.UpdateState);
            Assert.Equal("发现新版本 v1.2.0", model.UpdateStatusText);
            Assert.Equal("1.2.0", model.AvailableUpdateVersion);
            Assert.Equal("腾讯 CNB", model.UpdateSourceLabel);
            Assert.Equal("新增自动更新支持", model.UpdateReleaseNotes);
            Assert.True(model.CanInstallUpdateNow);
            Assert.False(model.CanOpenDownloadPage);

            var launched = await model.StartUpdateDownloadAndInstallAsync();
            Assert.True(launched);
            Assert.Equal("下载中 50%", observedProgressStatus);
            Assert.Contains("/s", observedProgressDetail);
            Assert.True(observedCancelableDuringDownload);
            Assert.True(observedCheckDisabledDuringDownload);
            Assert.Equal(downloadedPath, handoffPath);
            Assert.Equal(SampleSha256, handoffSha);
            Assert.True(shutdownCalled);
            Assert.Equal(UpdateUiState.ReadyToInstall, model.UpdateState);
            Assert.Contains(UpdateUiState.Downloading, observedStates);
            Assert.Contains(UpdateUiState.Verifying, observedStates);
            Assert.Contains(UpdateUiState.ReadyToInstall, observedStates);
            model.DisposeServices();
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }

    [Fact]
    public async Task LanzouFallback_ShowsPasscodeAndOpensBrowserWithoutDirectInstall()
    {
        var originalLanguage = L10n.Language;
        L10n.Language = "zh-Hans";
        try
        {
            using var fixture = new TempInbox();
            var configDir = Path.Combine(fixture.Root, "config");
            string? openedUrl = null;
            var backend = CreateBackend(
                checkAsync: (_, current, _, _) => Task.FromResult(new UpdateCheckResult
                {
                    Status = UpdateCheckStatus.UpdateAvailable,
                    Source = UpdateSourceKind.Lanzou,
                    CurrentVersion = current,
                    AvailableVersion = new UpdateVersion(1, 2, 1),
                    DownloadPageUrl = UpdateSourceConfig.DefaultLanzouShareUrl,
                    LanzouPassword = UpdateSourceConfig.DefaultLanzouPassword,
                    ReleaseNotes = "蓝奏云网盘最新安装包：WeChatBridge-Setup-1.2.1.exe",
                    CanDirectInstall = false,
                }),
                openUrl: url => openedUrl = url);

            var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
            var outcome = await model.CheckForUpdatesAsync(manual: true);

            Assert.Equal(UpdateCheckOutcome.Newer, outcome);
            Assert.Equal(UpdateUiState.UpdateAvailable, model.UpdateState);
            Assert.Equal("发现新版本 v1.2.1", model.UpdateStatusText);
            Assert.Equal("蓝奏云", model.UpdateSourceLabel);
            Assert.False(model.CanInstallUpdateNow);
            Assert.True(model.CanOpenDownloadPage);
            Assert.Contains("向明", model.UpdateDetailText);

            model.OpenUpdateDownloadPage();
            Assert.Equal(UpdateSourceConfig.DefaultLanzouShareUrl, openedUrl);
            model.DisposeServices();
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }

    [Fact]
    public async Task UpToDateAndSourceLabels_MapEverySourceKindCleanly()
    {
        var originalLanguage = L10n.Language;
        L10n.Language = "zh-Hans";
        try
        {
            Assert.Equal("腾讯 CNB", AppUpdateBackend.FormatSourceLabel(UpdateSourceKind.Cnb));
            Assert.Equal("GitHub", AppUpdateBackend.FormatSourceLabel(UpdateSourceKind.GitHub));
            Assert.Equal("蓝奏云", AppUpdateBackend.FormatSourceLabel(UpdateSourceKind.Lanzou));
            Assert.Equal("自定义源", AppUpdateBackend.FormatSourceLabel(UpdateSourceKind.CustomFeed));
            Assert.Equal(string.Empty, AppUpdateBackend.FormatSourceLabel(null));

            using var fixture = new TempInbox();
            var configDir = Path.Combine(fixture.Root, "config");
            var backend = CreateBackend(
                checkAsync: (_, current, _, _) => Task.FromResult(new UpdateCheckResult
                {
                    Status = UpdateCheckStatus.UpToDate,
                    Source = UpdateSourceKind.GitHub,
                    CurrentVersion = current,
                    AvailableVersion = current,
                    CanDirectInstall = false,
                }));

            var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
            var outcome = await model.CheckForUpdatesAsync(manual: true);

            Assert.Equal(UpdateCheckOutcome.UpToDate, outcome);
            Assert.Equal(UpdateUiState.UpToDate, model.UpdateState);
            Assert.Equal("已是最新版本", model.UpdateStatusText);
            Assert.Equal("GitHub", model.UpdateSourceLabel);
            Assert.Null(model.AvailableUpdateVersion);
            Assert.False(model.CanInstallUpdateNow);
            Assert.False(model.CanOpenDownloadPage);
            model.DisposeServices();
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }

    [Fact]
    public async Task AutoCheck_Enforces24HourThrottleAndStaysCompletelySilent()
    {
        using var fixture = new TempInbox();
        var configDir = Path.Combine(fixture.Root, "config");
        var now = new DateTimeOffset(2026, 12, 13, 8, 0, 0, TimeSpan.Zero);
        var checkCalls = 0;

        var backend = CreateBackend(
            checkAsync: (_, current, _, _) =>
            {
                checkCalls++;
                return Task.FromResult(new UpdateCheckResult
                {
                    Status = UpdateCheckStatus.UpdateAvailable,
                    Source = UpdateSourceKind.Cnb,
                    CurrentVersion = current,
                    AvailableVersion = new UpdateVersion(1, 3, 0),
                    Manifest = MakeManifest("1.3.0"),
                    CanDirectInstall = true,
                });
            },
            utcNow: () => now);

        var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
        var toastCount = 0;
        model.ToastRequested += (_, _, _, _) => toastCount++;

        // First automatic check runs and updates LastUpdateCheckUtc without raising any toast
        var first = await model.CheckForUpdatesAsync(manual: false);
        Assert.Equal(UpdateCheckOutcome.Newer, first);
        Assert.Equal(1, checkCalls);
        Assert.Equal(0, toastCount);
        Assert.Equal("1.3.0", model.AvailableUpdateVersion);
        Assert.Equal(now, new AppSettingsStore(configDir).Load().LastUpdateCheckUtc);

        // 12 hours later -> throttled
        now = now.AddHours(12);
        var throttled = await model.CheckForUpdatesAsync(manual: false);
        Assert.Equal(UpdateCheckOutcome.Skipped, throttled);
        Assert.Equal(1, checkCalls);

        // 24 hours after first check -> allowed again
        now = now.AddHours(12);
        var second = await model.CheckForUpdatesAsync(manual: false);
        Assert.Equal(UpdateCheckOutcome.Newer, second);
        Assert.Equal(2, checkCalls);
        Assert.Equal(0, toastCount);

        // Turning off AutoUpdateCheckEnabled skips automatic checks even after 48h,
        // while manual checks remain available.
        model.AutoUpdateCheckEnabled = false;
        now = now.AddHours(48);
        Assert.Equal(UpdateCheckOutcome.Skipped, await model.CheckForUpdatesAsync(manual: false));
        Assert.Equal(2, checkCalls);

        Assert.Equal(UpdateCheckOutcome.Newer, await model.CheckForUpdatesAsync(manual: true));
        Assert.Equal(3, checkCalls);
        model.DisposeServices();
    }

    [Fact]
    public async Task CancelUpdateDownload_AbortsInFlightDownloadAndRestoresAvailableState()
    {
        var originalLanguage = L10n.Language;
        L10n.Language = "zh-Hans";
        try
        {
            using var fixture = new TempInbox();
            var configDir = Path.Combine(fixture.Root, "config");
            var manifest = MakeManifest("1.4.0");
            var downloadStarted = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);

            var backend = CreateBackend(
                checkAsync: (_, current, _, _) => Task.FromResult(new UpdateCheckResult
                {
                    Status = UpdateCheckStatus.UpdateAvailable,
                    Source = UpdateSourceKind.Cnb,
                    CurrentVersion = current,
                    AvailableVersion = new UpdateVersion(1, 4, 0),
                    Manifest = manifest,
                    CanDirectInstall = true,
                }),
                downloadAsync: async (_, progress, ct) =>
                {
                    progress?.Report(new UpdateDownloadProgress(5 * 1024 * 1024, 40 * 1024 * 1024, 12.5, 1024 * 1024, manifest.Installer!.Urls[0]));
                    downloadStarted.TrySetResult();
                    await Task.Delay(Timeout.InfiniteTimeSpan, ct);
                    return new UpdateDownloadResult { Succeeded = false };
                });

            var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
            await model.CheckForUpdatesAsync(manual: true);

            var downloadTask = model.StartUpdateDownloadAndInstallAsync();
            await downloadStarted.Task.WaitAsync(TimeSpan.FromSeconds(5));

            Assert.Equal(UpdateUiState.Downloading, model.UpdateState);
            Assert.True(model.CanCancelUpdateDownload);
            Assert.False(model.CanCheckForUpdates);

            model.CancelUpdateDownload();
            var result = await downloadTask.WaitAsync(TimeSpan.FromSeconds(5));

            Assert.False(result);
            Assert.Equal(UpdateUiState.UpdateAvailable, model.UpdateState);
            Assert.True(model.CanInstallUpdateNow);
            Assert.True(model.CanCheckForUpdates);
            Assert.False(model.CanCancelUpdateDownload);
            Assert.Contains("已取消下载", model.UpdateDetailText);
            model.DisposeServices();
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }

    [Fact]
    public async Task DelayedAutoCheck_RespectsCancellationBeforeDelayExpires()
    {
        using var fixture = new TempInbox();
        var configDir = Path.Combine(fixture.Root, "config");
        var checkCalls = 0;
        var backend = CreateBackend(checkAsync: (_, current, _, _) =>
        {
            checkCalls++;
            return Task.FromResult(new UpdateCheckResult
            {
                Status = UpdateCheckStatus.UpToDate,
                Source = UpdateSourceKind.Cnb,
                CurrentVersion = current,
                AvailableVersion = current,
            });
        });

        var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
        using var cts = new CancellationTokenSource();
        var delayedTask = model.RunDelayedAutoUpdateCheckAsync(cts.Token, TimeSpan.FromSeconds(15));
        cts.Cancel();

        var outcome = await delayedTask.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(UpdateCheckOutcome.Skipped, outcome);
        Assert.Equal(0, checkCalls);
        model.DisposeServices();
    }

    [Fact]
    public async Task Failures_ManualShowsReasonWhileBackgroundStaysSilentAndDownloadFailureAllowsRetry()
    {
        var originalLanguage = L10n.Language;
        L10n.Language = "zh-Hans";
        try
        {
            using var fixture = new TempInbox();
            var configDir = Path.Combine(fixture.Root, "config");
            var mode = "fail-check";
            var backend = CreateBackend(
                checkAsync: (_, current, _, _) =>
                {
                    if (mode == "fail-check")
                    {
                        return Task.FromResult(new UpdateCheckResult
                        {
                            Status = UpdateCheckStatus.Failed,
                            CurrentVersion = current,
                            ErrorMessage = "Cnb: HTTP 503 | GitHub: timeout",
                        });
                    }
                    return Task.FromResult(new UpdateCheckResult
                    {
                        Status = UpdateCheckStatus.UpdateAvailable,
                        Source = UpdateSourceKind.Cnb,
                        CurrentVersion = current,
                        AvailableVersion = new UpdateVersion(1, 6, 0),
                        Manifest = MakeManifest("1.6.0"),
                        CanDirectInstall = true,
                    });
                },
                downloadAsync: (_, _, _) => Task.FromResult(new UpdateDownloadResult
                {
                    Succeeded = false,
                    ErrorMessage = "SHA-256 mismatch",
                }));

            var model = new MainViewModel(fixture.Paths, configDir, manageLogin: false, updateBackend: backend);
            var toastCount = 0;
            model.ToastRequested += (_, _, _, _) => toastCount++;

            // Silent background failure preserves NotChecked and never pops a toast
            Assert.Equal(UpdateCheckOutcome.Failed, await model.CheckForUpdatesAsync(manual: false));
            Assert.Equal(UpdateUiState.NotChecked, model.UpdateState);
            Assert.Equal(0, toastCount);

            // Manual failure reports clear reason
            Assert.Equal(UpdateCheckOutcome.Failed, await model.CheckForUpdatesAsync(manual: true));
            Assert.Equal(UpdateUiState.Failed, model.UpdateState);
            Assert.Contains("检查更新失败", model.UpdateStatusText);
            Assert.Contains("HTTP 503", model.UpdateDetailText);

            // Next check succeeds, download fails -> Failed state but CanInstallUpdateNow stays true for retry
            mode = "ok";
            Assert.Equal(UpdateCheckOutcome.Newer, await model.CheckForUpdatesAsync(manual: true));
            Assert.False(await model.StartUpdateDownloadAndInstallAsync());
            Assert.Equal(UpdateUiState.Failed, model.UpdateState);
            Assert.Contains("下载更新失败", model.UpdateStatusText);
            Assert.True(model.CanInstallUpdateNow);
            Assert.True(model.CanCheckForUpdates);

            model.DisposeServices();
        }
        finally
        {
            L10n.Language = originalLanguage;
        }
    }
}
