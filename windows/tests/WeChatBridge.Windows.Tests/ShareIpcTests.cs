using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using WeChatBridge.Windows.Core;

namespace WeChatBridge.Windows.Tests;

/// <summary>
/// B-04 regression tests for ShareTarget named-pipe IPC, non-C-drive host
/// discovery, atomic failure reporting, and Inbox pending-work detection.
/// </summary>
public sealed class ShareIpcTests
{
    [Fact]
    public async Task SendAsyncReturnsNotListeningWhenNoServerExists()
    {
        var pipeName = "wcb-b04-none-" + Guid.NewGuid().ToString("N");
        var payload = new ShareIpcPayload([new ShareIpcItem(@"C:\tmp\a.zip", "a.zip", "application/zip")], null, "hub");

        var result = await SharePipeTransport.SendAsync(
            pipeName,
            payload,
            connectTimeout: TimeSpan.FromMilliseconds(200),
            connectRetryDelay: TimeSpan.FromMilliseconds(25));

        Assert.Equal(SharePipeSendStatus.NotListening, result.Status);
        Assert.Null(result.Reply);
    }

    [Fact]
    public async Task SendAsyncRetriesConnectUntilDelayedServerStartsListening()
    {
        var pipeName = "wcb-b04-retry-" + Guid.NewGuid().ToString("N");
        var received = new TaskCompletionSource<ShareIpcPayload?>();

        var serverTask = Task.Run(async () =>
        {
            await Task.Delay(180);
            await using var server = new NamedPipeServerStream(
                pipeName, PipeDirection.InOut,
                NamedPipeServerStream.MaxAllowedServerInstances,
                PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
            await server.WaitForConnectionAsync();
            var line = await BoundedLineReader.ReadAsync(server);
            received.SetResult(line is null ? null : JsonSerializer.Deserialize<ShareIpcPayload>(line, SharePipeTransport.JsonOptions));
            await SharePipeTransport.WriteReplyAsync(server, new ShareIpcReply(true, null));
        });

        var payload = new ShareIpcPayload([new ShareIpcItem(@"D:\聊天\记录.zip", "记录.zip", "application/zip")], null, "hub");
        var result = await SharePipeTransport.SendAsync(
            pipeName,
            payload,
            connectTimeout: TimeSpan.FromSeconds(2),
            replyTimeout: TimeSpan.FromSeconds(5),
            connectRetryDelay: TimeSpan.FromMilliseconds(30));

        await serverTask;
        Assert.Equal(SharePipeSendStatus.Replied, result.Status);
        Assert.True(result.Reply?.Ok);
        var serverPayload = await received.Task;
        Assert.NotNull(serverPayload);
        Assert.Equal("hub", serverPayload!.Action);
        Assert.Single(serverPayload.Items!);
        Assert.Equal(@"D:\聊天\记录.zip", serverPayload.Items![0].Path);
    }

    [Fact]
    public async Task SendAsyncHandlesConcurrentClientsAgainstMultiInstanceServer()
    {
        var pipeName = "wcb-b04-concurrent-" + Guid.NewGuid().ToString("N");
        const int clientCount = 6;
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        var handled = 0;

        var acceptTask = Task.Run(async () =>
        {
            var workers = new List<Task>();
            for (var i = 0; i < clientCount; i++)
            {
                var server = new NamedPipeServerStream(
                    pipeName, PipeDirection.InOut,
                    NamedPipeServerStream.MaxAllowedServerInstances,
                    PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
                await server.WaitForConnectionAsync(cts.Token);
                workers.Add(Task.Run(async () =>
                {
                    await using (server)
                    {
                        var line = await BoundedLineReader.ReadAsync(server, cancellationToken: cts.Token);
                        var req = JsonSerializer.Deserialize<ShareIpcPayload>(line!, SharePipeTransport.JsonOptions)!;
                        await Task.Delay(40, cts.Token);
                        Interlocked.Increment(ref handled);
                        await SharePipeTransport.WriteReplyAsync(
                            server,
                            new ShareIpcReply(true, req.Items![0].Name),
                            cts.Token);
                    }
                }, cts.Token));
            }
            await Task.WhenAll(workers);
        }, cts.Token);

        var clients = Enumerable.Range(0, clientCount).Select(index =>
            SharePipeTransport.SendAsync(
                pipeName,
                new ShareIpcPayload([new ShareIpcItem($@"D:\batch\{index}.zip", $"{index}.zip", "application/zip")], null, "hub"),
                connectTimeout: TimeSpan.FromSeconds(3),
                replyTimeout: TimeSpan.FromSeconds(5),
                cancellationToken: cts.Token)).ToArray();

        var results = await Task.WhenAll(clients);
        await acceptTask;

        Assert.Equal(clientCount, handled);
        for (var i = 0; i < clientCount; i++)
        {
            Assert.Equal(SharePipeSendStatus.Replied, results[i].Status);
            Assert.True(results[i].Reply?.Ok);
            Assert.Equal($"{i}.zip", results[i].Reply?.Error);
        }
    }

    [Fact]
    public async Task SendAsyncReturnsReplyTimedOutWhenServerStalls()
    {
        var pipeName = "wcb-b04-timeout-" + Guid.NewGuid().ToString("N");
        using var release = new ManualResetEventSlim(false);

        var serverTask = Task.Run(async () =>
        {
            await using var server = new NamedPipeServerStream(
                pipeName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
            await server.WaitForConnectionAsync();
            _ = await BoundedLineReader.ReadAsync(server);
            release.Wait(TimeSpan.FromSeconds(5));
        });

        try
        {
            var result = await SharePipeTransport.SendAsync(
                pipeName,
                new ShareIpcPayload([new ShareIpcItem(@"C:\a.zip", "a.zip", "application/zip")], null),
                connectTimeout: TimeSpan.FromSeconds(2),
                replyTimeout: TimeSpan.FromMilliseconds(200));

            Assert.Equal(SharePipeSendStatus.ReplyTimedOut, result.Status);
        }
        finally
        {
            release.Set();
            await serverTask;
        }
    }

    [Fact]
    public async Task SendAsyncReturnsDisconnectedBeforeReplyWhenServerDropsPipe()
    {
        var pipeName = "wcb-b04-drop-" + Guid.NewGuid().ToString("N");
        var serverTask = Task.Run(async () =>
        {
            await using var server = new NamedPipeServerStream(
                pipeName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
            await server.WaitForConnectionAsync();
            _ = await BoundedLineReader.ReadAsync(server);
        });

        var result = await SharePipeTransport.SendAsync(
            pipeName,
            new ShareIpcPayload([new ShareIpcItem(@"C:\a.zip", "a.zip", "application/zip")], null),
            connectTimeout: TimeSpan.FromSeconds(2),
            replyTimeout: TimeSpan.FromSeconds(3));

        await serverTask;
        Assert.Equal(SharePipeSendStatus.DisconnectedBeforeReply, result.Status);
    }

    [Fact]
    public async Task WireFormatRemainsCompatibleWithCppInboxHandoffShim()
    {
        // C++ InboxHandoff.cpp omits "action" and checks reply for literal "\"ok\":true".
        const string cppLine = "{\"items\":[{\"path\":\"D:\\\\微信\\\\chat.zip\",\"name\":\"chat.zip\",\"contentType\":\"application/zip\"}],\"abort\":null}";
        var parsed = JsonSerializer.Deserialize<ShareIpcPayload>(cppLine, SharePipeTransport.JsonOptions);
        Assert.NotNull(parsed);
        Assert.Null(parsed!.Action);
        Assert.Null(parsed.Abort);
        Assert.Single(parsed.Items!);
        Assert.Equal(@"D:\微信\chat.zip", parsed.Items![0].Path);

        using var ms = new MemoryStream();
        await SharePipeTransport.WriteReplyAsync(ms, new ShareIpcReply(true, null));
        var wire = Encoding.UTF8.GetString(ms.ToArray());
        Assert.Contains("\"ok\":true", wire);
        Assert.EndsWith("\n", wire);
    }

    [Fact]
    public void PayloadSupportsOptionalTextAndUriFieldsAlongsideLegacyWireFormat()
    {
        const string textLine = "{\"items\":[],\"abort\":null,\"action\":\"hub\",\"text\":\"hello wechat\",\"uri\":null}";
        var parsedText = JsonSerializer.Deserialize<ShareIpcPayload>(textLine, SharePipeTransport.JsonOptions);
        Assert.NotNull(parsedText);
        Assert.Empty(parsedText!.Items!);
        Assert.Equal("hub", parsedText.Action);
        Assert.Equal("hello wechat", parsedText.Text);
        Assert.Null(parsedText.Uri);

        const string uriLine = "{\"items\":[],\"abort\":null,\"action\":\"hub\",\"text\":null,\"uri\":\"https://example.com/chat\"}";
        var parsedUri = JsonSerializer.Deserialize<ShareIpcPayload>(uriLine, SharePipeTransport.JsonOptions);
        Assert.NotNull(parsedUri);
        Assert.Equal("https://example.com/chat", parsedUri!.Uri);
        Assert.Null(parsedUri.Text);

        var serialized = JsonSerializer.Serialize(
            new ShareIpcPayload([], null, "hub", Text: "纯文本", Uri: "https://example.com"),
            SharePipeTransport.JsonOptions);
        Assert.Contains("\"text\":\"纯文本\"", serialized);
        Assert.Contains("\"uri\":\"https://example.com\"", serialized);
    }

    [Fact]
    public void MainProcessLocatorFindsNonCDriveInstallFromBaseParentRegistryAndRunKey()
    {
        var nonCBase = @"D:\Apps\微信流\";
        var nonCExe = @"D:\Apps\微信流\WeChatBridge.Windows.exe";
        Assert.Equal(
            nonCExe,
            MainProcessLocator.FindExecutable(
                nonCBase,
                fileExists: p => string.Equals(p, nonCExe, StringComparison.OrdinalIgnoreCase),
                readHkcuString: (_, _) => null,
                getLocalAppData: () => @"C:\Users\u\AppData\Local"));

        // Legacy share-target subdirectory layout on D:
        var legacyBase = @"D:\Apps\WeChatBridge\share-target\";
        var legacyExe = @"D:\Apps\WeChatBridge\WeChatBridge.Windows.exe";
        Assert.Equal(
            legacyExe,
            MainProcessLocator.FindExecutable(
                legacyBase,
                fileExists: p => string.Equals(p, legacyExe, StringComparison.OrdinalIgnoreCase),
                readHkcuString: (_, _) => null,
                getLocalAppData: () => @"C:\Users\u\AppData\Local"));

        // Fallback via HKCU\Software\WeChatBridge\InstallDir when helper runs elsewhere
        var regExe = @"E:\Tools\WeChatBridge\WeChatBridge.Windows.exe";
        Assert.Equal(
            regExe,
            MainProcessLocator.FindExecutable(
                @"C:\Program Files\WindowsApps\pkg",
                fileExists: p => string.Equals(p, regExe, StringComparison.OrdinalIgnoreCase),
                readHkcuString: (subKey, name) => subKey == MainProcessLocator.AppRegistrySubKey && name == "InstallDir"
                    ? @"E:\Tools\WeChatBridge\"
                    : null,
                getLocalAppData: () => @"C:\Users\u\AppData\Local"));

        // Fallback via HKCU Run key quoted command line with spaces
        var runExe = @"D:\Program Files\WeChatBridge App\WeChatBridge.Windows.exe";
        Assert.Equal(
            runExe,
            MainProcessLocator.FindExecutable(
                @"C:\other",
                fileExists: p => string.Equals(p, runExe, StringComparison.OrdinalIgnoreCase),
                readHkcuString: (subKey, name) => subKey == MainProcessLocator.RunRegistrySubKey && name == MainProcessLocator.RunRegistryValueName
                    ? $"\"{runExe}\" --background"
                    : null,
                getLocalAppData: () => @"C:\Users\u\AppData\Local"));

        // Missing everywhere returns null
        Assert.Null(MainProcessLocator.FindExecutable(
            @"C:\missing",
            fileExists: _ => false,
            readHkcuString: (_, _) => null,
            getLocalAppData: () => @"C:\Users\u\AppData\Local"));
    }

    [Fact]
    public async Task CapturePendingSnapshotDetectsUnprocessedReadyBatchesAndFailures()
    {
        using var fixture = new TempInbox();
        fixture.Paths.EnsureCreated();
        var reader = new InboxReader(fixture.Paths, InboxReader.Removal.Delete);

        var initial = reader.CapturePendingSnapshot();
        Assert.False(initial.HasUnprocessedReady);
        Assert.False(initial.HasFailures);

        var source = fixture.WriteSource("chat.zip", "zip-bytes");
        var committed = await InboxWriter.CommitAsync(
            fixture.Paths,
            [new InboxSourceFile(source, "chat.zip", "application/zip", 0, 0)],
            action: ShareAction.Hub,
            intent: new BatchIntent { Action = ShareAction.WorkBuddy, RequestedAt = DateTimeOffset.UtcNow });

        var afterCommit = reader.CapturePendingSnapshot();
        Assert.True(afterCommit.HasUnprocessedReady);
        Assert.NotEqual(initial.Fingerprint, afterCommit.Fingerprint);

        // Once LoadBatches writes state.json and intent.json is consumed, no unprocessed ready work remains.
        _ = reader.LoadBatches();
        _ = reader.ConsumeIntent(committed.BatchId);
        var settled = reader.CapturePendingSnapshot();
        Assert.False(settled.HasUnprocessedReady);

        // Recording a ShareFailure flips HasFailures until ConsumeFailures drains it.
        ShareFailure.Record(new ShareFailure(DateTimeOffset.UtcNow, ShareAction.Hub, "仅支持压缩包"), fixture.Paths);
        Assert.True(reader.CapturePendingSnapshot().HasFailures);
        Assert.Single(reader.ConsumeFailures());
        Assert.False(reader.CapturePendingSnapshot().HasFailures);
    }
}
