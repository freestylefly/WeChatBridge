using System.IO.Compression;
using System.Text;
using System.Text.Json;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Core.Delivery;
using WeChatBridge.Windows.Services;
using WeChatBridge.Windows.Tests;

namespace WeChatBridge.Windows.AppTests;

/// <summary>
/// B-04 regression tests verifying that no share failure, expired intent,
/// compat-layer fallback handoff, or tray notification is silently dropped.
/// </summary>
public sealed class B04NotificationAndRecoveryTests
{
    [Fact]
    public void ReloadConsumesShareFailureAndRaisesWarningToast()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var config = Path.Combine(fixture.Root, "config");
        var model = new MainViewModel(fixture.Paths, config, manageLogin: false);
        var toasts = new List<(string Message, string? Action, bool Warning)>();
        model.ToastRequested += (message, action, _, warning) => toasts.Add((message, action, warning));

        ShareFailure.Record(
            new ShareFailure(DateTimeOffset.UtcNow, ShareAction.Hub, "仅支持合并转发压缩包"),
            fixture.Paths);

        model.Reload();

        var toast = Assert.Single(toasts);
        Assert.True(toast.Warning);
        Assert.Contains("仅支持合并转发压缩包", toast.Message);

        // Consumed once: subsequent Reload does not duplicate the toast.
        toasts.Clear();
        model.Reload();
        Assert.Empty(toasts);
    }

    [Fact]
    public async Task ReloadRescuesFreshCompatFallbackBatchMissingIntentJsonOnce()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);
        var batchId = WriteManifestOnlyBatch(fixture, ShareAction.WorkBuddy, DateTimeOffset.UtcNow);

        var config = Path.Combine(fixture.Root, "config");
        using var scenes = DisabledScenes(config);
        var delivered = new TaskCompletionSource<bool>();
        var engine = new DeliveryEngine(new DeliveryEnvironment
        {
            ResolveTarget = spec => new ResolvedTarget(spec, 100, 200, null),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => 200,
            WindowProcessId = _ => 100,
            ThisProcessId = () => 999,
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            SendCtrlV = () => { delivered.TrySetResult(true); return true; },
            DelayAsync = (_, _) => Task.CompletedTask,
        }, reader);

        var model = new MainViewModel(fixture.Paths, config, manageLogin: false, delivery: engine, scenes: scenes, copyPayload: _ => { });
        model.Reload();

        var completed = await Task.WhenAny(delivered.Task, Task.Delay(TimeSpan.FromSeconds(5)));
        Assert.Same(delivered.Task, completed);

        // Wait briefly for state.json outcome update.
        await WaitUntilAsync(() => reader.StateFor(batchId)?.Outcome?.Kind == BatchOutcomeKind.Delivered);
        Assert.Equal(BatchOutcomeKind.Delivered, reader.StateFor(batchId)?.Outcome?.Kind);

        // One-shot guarantee: a second Reload must not replay the synthesized forward.
        var replayCount = 0;
        var secondEngine = new DeliveryEngine(new DeliveryEnvironment
        {
            ResolveTarget = spec => new ResolvedTarget(spec, 100, 200, null),
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => 200,
            WindowProcessId = _ => 100,
            ThisProcessId = () => 999,
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            SendCtrlV = () => { replayCount++; return true; },
            DelayAsync = (_, _) => Task.CompletedTask,
        }, reader);
        var reloaded = new MainViewModel(fixture.Paths, config, manageLogin: false, delivery: secondEngine, scenes: scenes, copyPayload: _ => { });
        reloaded.Reload();
        await Task.Delay(100);
        Assert.Equal(0, replayCount);
    }

    [Fact]
    public void ReloadWarnsUserWhenBatchIntentIsExpiredOrStale()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);

        // Stale batch with no intent.json (> 90s old)
        var staleId = WriteManifestOnlyBatch(fixture, ShareAction.Codex, DateTimeOffset.UtcNow.AddMinutes(-5));

        // Fresh batch with an explicitly expired intent.json
        var expiredId = WriteManifestOnlyBatch(fixture, ShareAction.WorkBuddy, DateTimeOffset.UtcNow);
        var expiredIntent = new BatchIntent
        {
            Action = ShareAction.WorkBuddy,
            RequestedAt = DateTimeOffset.UtcNow.AddMinutes(-3),
        };
        File.WriteAllText(
            Path.Combine(fixture.Paths.Ready, expiredId.ToString("D"), BatchIntent.FileName),
            JsonSerializer.Serialize(expiredIntent, BatchManifest.JsonOptions));

        var config = Path.Combine(fixture.Root, "config");
        var model = new MainViewModel(fixture.Paths, config, manageLogin: false);
        var toasts = new List<(string Message, string? Action, bool Warning)>();
        model.ToastRequested += (message, action, _, warning) => toasts.Add((message, action, warning));

        model.Reload();

        Assert.Equal(2, toasts.Count);
        Assert.All(toasts, t =>
        {
            Assert.True(t.Warning);
            Assert.Equal(L10n.Text("查看记录"), t.Action);
        });
        Assert.Equal(BatchOutcomeKind.Expired, reader.StateFor(staleId)?.Outcome?.Kind);
        Assert.Equal(BatchOutcomeKind.Expired, reader.StateFor(expiredId)?.Outcome?.Kind);
    }

    [Fact]
    public async Task FailedDeliveryAndFailedCollectionDeliveryBothRaiseWarningToast()
    {
        using var fixture = new TempInbox();
        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);
        var batchId = WriteManifestOnlyBatch(fixture, ShareAction.Clipboard, DateTimeOffset.UtcNow);
        var batch = reader.LoadBatches().Single(b => b.Id == batchId);

        var config = Path.Combine(fixture.Root, "config");
        using var scenes = DisabledScenes(config);
        var failingEngine = new DeliveryEngine(new DeliveryEnvironment
        {
            ResolveTarget = _ => null, // NotInstalled -> non-throwing failure result
            ActivateAsync = (target, _) => Task.FromResult(target),
            ForegroundWindow = () => 0,
            WindowProcessId = _ => 0,
            SendCtrlV = () => false,
            WriteFileDropList = _ => true,
            WriteClipboardText = _ => true,
            DelayAsync = (_, _) => Task.CompletedTask,
        }, reader);

        var model = new MainViewModel(fixture.Paths, config, manageLogin: false, delivery: failingEngine, scenes: scenes, copyPayload: _ => { });
        var toasts = new List<(string Message, string? Action, bool Warning)>();
        model.ToastRequested += (message, action, _, warning) => toasts.Add((message, action, warning));

        await model.PerformForward(batch, ShareAction.WorkBuddy, null);
        Assert.Single(toasts);
        Assert.True(toasts[0].Warning);
        Assert.Contains("WorkBuddy", toasts[0].Message);
        Assert.Equal(L10n.Text("查看记录"), toasts[0].Action);

        toasts.Clear();
        var collectionId = model.Collections.Append(batch, null);
        await model.DeliverCollection(collectionId, ShareAction.WorkBuddy, null);
        Assert.Single(toasts);
        Assert.True(toasts[0].Warning);
        Assert.Contains("WorkBuddy", toasts[0].Message);
    }

    [Fact]
    public void TrayBalloonPolicyCoversHiddenMinimizedAndBackgroundObscuredWarnings()
    {
        // Hidden window -> always show balloon
        Assert.True(TrayIconService.ShouldShowBalloon(windowVisible: false, windowMinimized: false, windowActive: false, warning: false));
        Assert.True(TrayIconService.ShouldShowBalloon(windowVisible: false, windowMinimized: false, windowActive: false, warning: true));

        // Minimized window -> always show balloon
        Assert.True(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: true, windowActive: false, warning: false));
        Assert.True(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: true, windowActive: false, warning: true));

        // Visible window obscured behind WeChat (inactive): warnings MUST still pop a balloon!
        Assert.True(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: false, windowActive: false, warning: true));
        Assert.False(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: false, windowActive: false, warning: false));

        // Visible and active foreground window -> in-window capsule suffices
        Assert.False(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: false, windowActive: true, warning: true));
        Assert.False(TrayIconService.ShouldShowBalloon(windowVisible: true, windowMinimized: false, windowActive: true, warning: false));
    }

    [Fact]
    public void TrayNotifyFlagsPreserveGuidConsistencyAndTruncateLongMessages()
    {
        const uint nifInfo = 0x10;
        const uint nifVersion = 0x08;
        const uint nifGuid = 0x20;

        Assert.Equal(nifInfo | nifGuid, TrayIconService.BuildNotifyFlags(nifInfo, useGuid: true));
        Assert.Equal(nifVersion | nifGuid, TrayIconService.BuildNotifyFlags(nifVersion, useGuid: true));
        Assert.Equal(nifGuid, TrayIconService.BuildNotifyFlags(0, useGuid: true));

        Assert.Equal(nifInfo, TrayIconService.BuildNotifyFlags(nifInfo | nifGuid, useGuid: false));
        Assert.Equal(0u, TrayIconService.BuildNotifyFlags(nifGuid, useGuid: false));

        var longText = new string('错', 300);
        var formatted = TrayIconService.FormatBalloonInfo(longText, "查看记录");
        Assert.True(formatted.Length <= 255);
        Assert.EndsWith("...", formatted);
    }

    private static Guid WriteManifestOnlyBatch(TempInbox fixture, ShareAction action, DateTimeOffset createdAt)
    {
        var batchId = Guid.NewGuid();
        var batchDir = Path.Combine(fixture.Paths.Ready, batchId.ToString("D"));
        var filesDir = Path.Combine(batchDir, "files");
        Directory.CreateDirectory(filesDir);
        var zipPath = Path.Combine(filesDir, "chat.zip");
        using (var stream = File.Open(zipPath, FileMode.Create))
        using (var archive = new ZipArchive(stream, ZipArchiveMode.Create))
        using (var writer = new StreamWriter(archive.CreateEntry("聊天记录.txt", CompressionLevel.NoCompression).Open(), new UTF8Encoding(false)))
            writer.Write("·甲\n2026年9月20日 09:10\n测试消息\n");

        var manifest = new BatchManifest(
            BatchManifest.CurrentSchemaVersion,
            batchId,
            createdAt,
            action.RawValue(),
            [new ManifestItem(Guid.NewGuid(), "chat.zip", "files/chat.zip", "application/zip", new FileInfo(zipPath).Length, 0, 0)]);
        File.WriteAllText(
            Path.Combine(batchDir, "manifest.json"),
            JsonSerializer.Serialize(manifest, BatchManifest.JsonOptions));
        return batchId;
    }

    private static SceneService DisabledScenes(string directory)
    {
        var service = new SceneService(directory, titleReader: _ => Task.FromResult<GroupTitleParser.Title?>(null));
        var settings = service.LoadSettings();
        foreach (var scene in settings.Scenes) scene.Enabled = false;
        service.Scenes.Save(settings);
        return service;
    }

    private static async Task WaitUntilAsync(Func<bool> predicate, int timeoutMs = 3000)
    {
        var deadline = Environment.TickCount64 + timeoutMs;
        while (Environment.TickCount64 < deadline)
        {
            if (predicate())
                return;
            await Task.Delay(25);
        }
    }
}
