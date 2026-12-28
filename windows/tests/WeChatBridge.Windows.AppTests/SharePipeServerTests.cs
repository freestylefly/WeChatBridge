using System.Diagnostics;
using System.IO.Compression;
using System.Text;
using System.Windows;
using System.Windows.Threading;
using WeChatBridge.Windows.Core;
using WeChatBridge.Windows.Services;
using WeChatBridge.Windows.Tests;

namespace WeChatBridge.Windows.AppTests;

public sealed class SharePipeServerTests
{
    [Fact]
    public void IsAllowedClientExecutablePermitsSameDirAndSubdirShareTargetOnly()
    {
        const string mainExe = @"D:\Apps\WeChatBridge\WeChatBridge.Windows.exe";

        Assert.True(SharePipeServer.IsAllowedClientExecutable(
            @"D:\Apps\WeChatBridge\WeChatBridge.ShareTarget.exe", mainExe));
        Assert.True(SharePipeServer.IsAllowedClientExecutable(
            @"D:\Apps\WeChatBridge\share-target\WeChatBridge.ShareTarget.exe", mainExe));

        // Different directory with shared prefix must be rejected.
        Assert.False(SharePipeServer.IsAllowedClientExecutable(
            @"D:\Apps\WeChatBridge2\WeChatBridge.ShareTarget.exe", mainExe));
        // Unrelated directory or unrelated executable name must be rejected.
        Assert.False(SharePipeServer.IsAllowedClientExecutable(
            @"C:\Temp\WeChatBridge.ShareTarget.exe", mainExe));
        Assert.False(SharePipeServer.IsAllowedClientExecutable(
            @"D:\Apps\WeChatBridge\cmd.exe", mainExe));
        Assert.False(SharePipeServer.IsAllowedClientExecutable(null, mainExe));
    }

    [Fact]
    public void IsAllowedCompatShimModuleRequiresWhitelistedHostAndTrustedRoot()
    {
        var trustedRoots = new[] { @"C:\Program Files", @"D:\Apps\WeChatBridge" };

        Assert.True(SharePipeServer.IsAllowedCompatShimModule(
            "shareSender.exe",
            [@"C:\Windows\System32\kernel32.dll", @"C:\Program Files\WeChatBridge\TransferTargetShim.dll"],
            trustedRoots));
        Assert.True(SharePipeServer.IsAllowedCompatShimModule(
            "Weixin.exe",
            [@"D:\Apps\WeChatBridge\TransferTargetShim.dll"],
            trustedRoots));

        // Untrusted DLL path must be rejected even for whitelisted host image.
        Assert.False(SharePipeServer.IsAllowedCompatShimModule(
            "shareSender.exe",
            [@"C:\Users\alice\Downloads\TransferTargetShim.dll"],
            trustedRoots));
        // Non-whitelisted host image must be rejected even with trusted DLL path.
        Assert.False(SharePipeServer.IsAllowedCompatShimModule(
            "powershell.exe",
            [@"C:\Program Files\WeChatBridge\TransferTargetShim.dll"],
            trustedRoots));
        // Missing shim module must be rejected.
        Assert.False(SharePipeServer.IsAllowedCompatShimModule(
            "Weixin.exe",
            [@"C:\Windows\System32\kernel32.dll"],
            trustedRoots));
    }

    [Fact]
    public async Task PipeServerRepliesImmediateAckBeforePickerCompletesThenCommitsAndRefreshes()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var zipPath = CreateSampleZip(fixture, "chat.zip");
        var pipeName = "wcb-main-ack-" + Guid.NewGuid().ToString("N");

        var pickerGate = new TaskCompletionSource<EntryPickerAnswer?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var pickerShown = new TaskCompletionSource<string?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var refreshed = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var prefetched = new TaskCompletionSource<Guid>(TaskCreationOptions.RunContinuationsAsynchronously);

        using var dispatcherHost = new StaDispatcherHost();
        using var server = new SharePipeServer(
            fixture.Paths,
            dispatcherHost.Dispatcher,
            onRefreshBatches: () => refreshed.TrySetResult(true),
            onPrefetchStaged: staged => prefetched.TrySetResult(staged.BatchId),
            pipeName: pipeName,
            clientValidator: _ => true,
            titleReader: () => Task.FromResult<GroupTitleParser.Title?>(new GroupTitleParser.Title("产品讨论群", 0)),
            entryPickerOverride: (_, context) =>
            {
                pickerShown.TrySetResult(context);
                return (pickerGate.Task, null);
            },
            clipboardWriter: (_, _) => true,
            entryConfigProvider: () => (new AppSettings(), []));
        server.Start();

        var sw = Stopwatch.StartNew();
        var sendResult = await SharePipeTransport.SendAsync(
            pipeName,
            new ShareIpcPayload([new ShareIpcItem(zipPath, "chat.zip", "application/zip")], null, "hub"),
            connectTimeout: TimeSpan.FromSeconds(3),
            replyTimeout: TimeSpan.FromSeconds(3));
        sw.Stop();

        // Immediate ack must arrive while picker is still waiting for user input.
        Assert.Equal(SharePipeSendStatus.Replied, sendResult.Status);
        Assert.True(sendResult.Reply?.Ok);
        Assert.False(pickerGate.Task.IsCompleted);
        Assert.True(sw.Elapsed < TimeSpan.FromSeconds(2), $"Expected immediate ack, took {sw.Elapsed}");

        var contextLine = await pickerShown.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.NotNull(contextLine);
        Assert.Contains("chat.zip", contextLine!);

        // Staging and prefetch complete while the picker is still open.
        var stagedId = await prefetched.Task.WaitAsync(TimeSpan.FromSeconds(3));
        Assert.NotEqual(Guid.Empty, stagedId);

        // Now user picks WorkBuddy: commit finishes and refreshes main window in-process.
        pickerGate.SetResult(EntryPickerAnswer.Picked(ShareAction.WorkBuddy, null));
        await refreshed.Task.WaitAsync(TimeSpan.FromSeconds(5));

        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);
        var batch = Assert.Single(reader.LoadBatches());
        Assert.Equal(stagedId, batch.Id);
        Assert.Equal("产品讨论群", batch.ChatName);
        var intent = reader.ConsumeIntent(batch.Id);
        Assert.Equal(ConsumedIntentKind.Ready, intent.Kind);
        Assert.Equal(ShareAction.WorkBuddy, intent.Intent?.Action);
    }

    [Fact]
    public async Task PipeServerRecordsFailureAndNotifiesHostForAbortTextAndUriPayloads()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var pipeName = "wcb-main-b04-" + Guid.NewGuid().ToString("N");
        var refreshCount = 0;

        using var dispatcherHost = new StaDispatcherHost();
        using var server = new SharePipeServer(
            fixture.Paths,
            dispatcherHost.Dispatcher,
            onRefreshBatches: () => Interlocked.Increment(ref refreshCount),
            pipeName: pipeName,
            clientValidator: _ => true);
        server.Start();

        var payloads = new[]
        {
            new ShareIpcPayload(null, "微信未提供文件", "hub"),
            new ShareIpcPayload([], null, "hub", Text: "这是一段纯文本"),
            new ShareIpcPayload([], null, "hub", Uri: "https://example.com/share"),
        };

        foreach (var payload in payloads)
        {
            var result = await SharePipeTransport.SendAsync(
                pipeName,
                payload,
                connectTimeout: TimeSpan.FromSeconds(3),
                replyTimeout: TimeSpan.FromSeconds(3));
            Assert.Equal(SharePipeSendStatus.Replied, result.Status);
            Assert.False(result.Reply?.Ok);
            Assert.False(string.IsNullOrWhiteSpace(result.Reply?.Error));
        }

        // Wait briefly for BeginInvoke refresh callbacks on the STA dispatcher.
        var deadline = Environment.TickCount64 + 3000;
        while (Volatile.Read(ref refreshCount) < payloads.Length && Environment.TickCount64 < deadline)
            await Task.Delay(20);
        Assert.True(Volatile.Read(ref refreshCount) >= payloads.Length);

        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);
        var failures = reader.ConsumeFailures();
        Assert.Equal(payloads.Length, failures.Count);
        Assert.Contains(failures, f => f.Message.Contains("微信未提供文件"));
        Assert.Contains(failures, f => f.Message.Contains("纯文本"));
        Assert.Contains(failures, f => f.Message.Contains("链接"));
    }

    [Fact]
    public async Task PipeServerRejectsUnauthorizedClientWithoutProcessingShare()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var zipPath = CreateSampleZip(fixture, "chat.zip");
        var pipeName = "wcb-main-unauth-" + Guid.NewGuid().ToString("N");
        var refreshed = false;

        using var dispatcherHost = new StaDispatcherHost();
        using var server = new SharePipeServer(
            fixture.Paths,
            dispatcherHost.Dispatcher,
            onRefreshBatches: () => refreshed = true,
            pipeName: pipeName,
            clientValidator: _ => false);
        server.Start();

        using var sendCts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
        var result = await SharePipeTransport.SendAsync(
            pipeName,
            new ShareIpcPayload([new ShareIpcItem(zipPath, "chat.zip", "application/zip")], null, "hub"),
            connectTimeout: TimeSpan.FromSeconds(3),
            replyTimeout: TimeSpan.FromSeconds(3),
            cancellationToken: sendCts.Token);

        // Server deliberately rejects and closes before reading an unauthorized client's
        // payload (preventing unauthenticated DoS), so the client observes either the
        // explicit error reply or an immediate pipe close (SendFailed).
        Assert.True(
            (result.Status == SharePipeSendStatus.Replied && result.Reply is { Ok: false })
            || result.Status == SharePipeSendStatus.SendFailed,
            $"Expected rejection reply or immediate close, got {result.Status} (ok={result.Reply?.Ok}).");
        await Task.Delay(100);
        Assert.False(refreshed);
        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);
        Assert.Empty(reader.LoadBatches());
    }

    [Fact]
    public void EntryPickerWindowPrewarmCreatesPooledInstanceAndReusesAcrossShows()
    {
        Exception? failure = null;
        var thread = new Thread(() =>
        {
            try
            {
                // Ensure pack:// URI scheme is registered when running this test standalone
                // without an Application instance having been constructed yet.
                if (!UriParser.IsKnownScheme("pack"))
                    _ = System.IO.Packaging.PackUriHelper.UriSchemePack;

                SynchronizationContext.SetSynchronizationContext(
                    new DispatcherSynchronizationContext(Dispatcher.CurrentDispatcher));

                EntryPickerWindow.ClearPoolForTest();
                Assert.False(EntryPickerWindow.HasPooledWindow);

                EntryPickerWindow.Prewarm();
                PumpUntil(() => EntryPickerWindow.HasPooledWindow, TimeSpan.FromSeconds(5));
                Assert.True(EntryPickerWindow.HasPooledWindow);

                var options1 = new List<EntryPickerOption>
                {
                    new(ShareAction.WorkBuddy, null, "WorkBuddy"),
                    new(ShareAction.Clipboard, null, "Clipboard"),
                };
                var first = EntryPickerWindow.Acquire(options1);
                Assert.False(EntryPickerWindow.HasPooledWindow);

                var answerTask = first.ShowAndAwait();
                first.Dismiss();
                PumpUntil(() => answerTask.IsCompleted, TimeSpan.FromSeconds(3));
                Assert.Equal(EntryPickerAnswerKind.Cancelled, answerTask.Result.Kind);
                Assert.True(EntryPickerWindow.HasPooledWindow);

                var options2 = new List<EntryPickerOption>
                {
                    new(ShareAction.Codex, null, "Codex"),
                    new(ShareAction.Claude, null, "Claude"),
                    new(ShareAction.Clipboard, null, "Clipboard"),
                };
                var second = EntryPickerWindow.Acquire(options2);
                Assert.Same(first, second);

                second.Dismiss();
                EntryPickerWindow.ClearPoolForTest();
                Assert.False(EntryPickerWindow.HasPooledWindow);
            }
            catch (Exception error)
            {
                failure = error;
            }
            finally
            {
                EntryPickerWindow.ClearPoolForTest();
                Dispatcher.CurrentDispatcher.InvokeShutdown();
            }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.Start();
        Assert.True(thread.Join(TimeSpan.FromSeconds(15)), "EntryPickerWindow prewarm test timed out.");
        Assert.Null(failure);
    }

    [Fact]
    public async Task PipeServerCapsSlowTitleReaderAtFiftyMillisecondsWithoutBlockingCommit()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var zipPath = CreateSampleZip(fixture, "chat.zip");
        var pipeName = "wcb-main-slowtitle-" + Guid.NewGuid().ToString("N");

        var pickerGate = new TaskCompletionSource<EntryPickerAnswer?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var refreshed = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var slowTitleGate = new TaskCompletionSource<GroupTitleParser.Title?>(TaskCreationOptions.RunContinuationsAsynchronously);

        using var dispatcherHost = new StaDispatcherHost();
        using var server = new SharePipeServer(
            fixture.Paths,
            dispatcherHost.Dispatcher,
            onRefreshBatches: () => refreshed.TrySetResult(true),
            pipeName: pipeName,
            clientValidator: _ => true,
            titleReader: () => slowTitleGate.Task,
            entryPickerOverride: (_, _) => (pickerGate.Task, null),
            clipboardWriter: (_, _) => true,
            entryConfigProvider: () => (new AppSettings(), []));
        server.Start();

        var sendResult = await SharePipeTransport.SendAsync(
            pipeName,
            new ShareIpcPayload([new ShareIpcItem(zipPath, "chat.zip", "application/zip")], null, "hub"),
            connectTimeout: TimeSpan.FromSeconds(3),
            replyTimeout: TimeSpan.FromSeconds(3));
        Assert.True(sendResult.Reply?.Ok);

        var sw = Stopwatch.StartNew();
        pickerGate.SetResult(EntryPickerAnswer.Picked(ShareAction.WorkBuddy, null));
        await refreshed.Task.WaitAsync(TimeSpan.FromSeconds(2));
        sw.Stop();

        Assert.True(sw.Elapsed < TimeSpan.FromMilliseconds(800),
            $"Expected commit to bypass stalled title reader within ~50ms, took {sw.Elapsed.TotalMilliseconds:F0}ms");
        slowTitleGate.TrySetResult(null);
    }

    private static string CreateSampleZip(TempInbox fixture, string fileName)
    {
        var path = fixture.WriteSource(fileName, "");
        using var stream = File.Open(path, FileMode.Create);
        using var archive = new ZipArchive(stream, ZipArchiveMode.Create);
        using var writer = new StreamWriter(archive.CreateEntry("聊天记录.txt", CompressionLevel.NoCompression).Open(), new UTF8Encoding(false));
        writer.Write("·甲\n2026年12月13日 10:00\n测试消息\n");
        return path;
    }

    private static void PumpUntil(Func<bool> condition, TimeSpan timeout)
    {
        var frame = new DispatcherFrame();
        var deadline = DateTime.UtcNow + timeout;
        var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(15) };
        timer.Tick += (_, _) =>
        {
            if (condition() || DateTime.UtcNow >= deadline)
                frame.Continue = false;
        };
        timer.Start();
        Dispatcher.PushFrame(frame);
        timer.Stop();
    }

    private sealed class StaDispatcherHost : IDisposable
    {
        private readonly Thread _thread;
        private readonly ManualResetEventSlim _ready = new(false);

        public Dispatcher Dispatcher { get; private set; } = null!;

        public StaDispatcherHost()
        {
            _thread = new Thread(() =>
            {
                Dispatcher = Dispatcher.CurrentDispatcher;
                SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext(Dispatcher));
                _ready.Set();
                Dispatcher.Run();
            });
            _thread.SetApartmentState(ApartmentState.STA);
            _thread.IsBackground = true;
            _thread.Start();
            _ready.Wait(TimeSpan.FromSeconds(5));
        }

        public void Dispose()
        {
            Dispatcher.BeginInvokeShutdown(DispatcherPriority.Background);
            _thread.Join(TimeSpan.FromSeconds(3));
            _ready.Dispose();
        }
    }
}
